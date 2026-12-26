package com.kilon.agentvscreen.live.rtc

import android.content.Context
import android.media.AudioAttributes
import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.host.quiet
import com.kilon.agentvscreen.live.LiveFault
import com.kilon.agentvscreen.live.LiveScreen
import com.kilon.agentvscreen.live.LiveVoice
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.HardwareVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SoftwareVideoDecoderFactory
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * One WebRTC connection that sends the background screen as H.264, carries the user's voice both ways when asked, and
 * one data channel of JSON. Nothing in it belongs to a vendor: the vendor makes the signaling call between [offer] and
 * [answer], and may wrap the encoder ([encoders]).
 *
 * Everything that touches WebRTC runs on [thread]; [Events] come from it too. Structure learned from joyride (MIT).
 */
internal class RtcPeer(
    private val ctx: Context,
    private val screen: LiveScreen,
    private val voice: LiveVoice?,
    private val encoders: (VideoEncoderFactory) -> VideoEncoderFactory,
    private val events: Events,
) : AutoCloseable {
    interface Events {
        fun message(text: String)
        /** The connection is gone, and not because [close] was called. */
        fun lost(why: String)
    }

    companion object {
        private const val GATHER_MS = 5_000L
        /**
         * A changed page is one large picture. WebRTC would start at 300 kbit/s and, on a screen that mostly stands still,
         * never learn that the line takes more: every page change then took seconds to arrive.
         */
        private const val MIN_BITRATE = 600_000
        private const val START_BITRATE = 2_000_000
        private const val MAX_BITRATE = 3_000_000
        private const val STATS_S = 4L
        private const val MAX_MESSAGE = 1 shl 18
        private const val FAREWELL_MS = 500L
        private const val SILENCE_MS = 1_500L
        private var ready = false
        /** Loads the library, once. */
        @Synchronized fun initialize(ctx: Context) {
            if (ready) return
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext).createInitializationOptions())
            ready = true
        }
    }

    val thread: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "vscreen-live-rtc").apply { isDaemon = true } }
    @Volatile private var closed = false
    /** Whether the connection ever stood. */
    @Volatile var connected = false; private set
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var video: VideoSource? = null
    private var track: VideoTrack? = null
    private var audio: AudioSource? = null
    private var mic: AudioTrack? = null
    private var channel: DataChannel? = null
    private var feed: ScreenVideo? = null
    private val gathered = CompletableFuture<Unit>()

    private fun lost(why: String) { if (!closed) events.lost(why) }

    /**
     * Build the connection and describe it. On [thread]. [relayed]: the other side will be reached through loopback ports
     * (LiveRoute.answer), so WebRTC has to use the loopback interface it leaves out otherwise; its network monitor only
     * knows real networks and would hide it.
     */
    fun offer(relayed: Boolean): String {
        initialize(ctx)
        val hardware = HardwareVideoEncoderFactory(null, false, false)
        if (hardware.supportedCodecs.none { it.name == "H264" }) throw LiveFault(LiveFault.Kind.VIDEO, "H.264")
        val device = JavaAudioDeviceModule.builder(ctx.applicationContext)
            // The model answers through the loudspeaker (or headset), not the earpiece; the software canceller then has
            // to take its voice out of the microphone, because the hardware one only knows the call path.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setUseHardwareAcousticEchoCanceler(false).setUseHardwareNoiseSuppressor(false)
            // [LiveVoice] has the microphone, since before there was a connection; WebRTC's own recording thread asks it.
            .setInputSampleRate(LiveVoice.RATE).setAudioBufferCallback { sound, _, _, _, _, _ -> voice?.take(sound); 0L }
            .setPlaybackSamplesReadyCallback { voice?.played(it.data) }
            .createAudioDeviceModule()
        device.setAudioRecordEnabled(false)
        val f = try {
            PeerConnectionFactory.builder()
                .setOptions(PeerConnectionFactory.Options().apply { if (relayed) { networkIgnoreMask = 0; disableNetworkMonitor = true } })
                .setVideoEncoderFactory(encoders(hardware)).setVideoDecoderFactory(SoftwareVideoDecoderFactory())
                .setAudioDeviceModule(device).createPeerConnectionFactory()
        } finally { device.release() }
        factory = f
        val p = f.createPeerConnection(PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        }, observer) ?: throw LiveFault(LiveFault.Kind.PROTOCOL, "WebRTC")
        pc = p
        p.setAudioRecording(false)
        p.setAudioPlayout(voice != null && heard)
        // Audio, then video, then the channel: the order the known services expect the lines in.
        if (voice != null) {
            mic = f.createAudioTrack("mic", f.createAudioSource(MediaConstraints()).also { audio = it }).apply { setEnabled(false) }
            p.addTransceiver(mic, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV))
        } else p.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY))
        val source = f.createVideoSource(true).also { video = it }
        track = f.createVideoTrack("screen", source)
        val sender = p.addTransceiver(track, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)).sender
        // Commands come in the picture's own pixels: on a slow line drop frames, never change the size.
        sender.parameters = sender.parameters.apply {
            degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
            encodings.forEach { it.minBitrateBps = MIN_BITRATE; it.maxBitrateBps = MAX_BITRATE; it.maxFramerate = LiveScreen.MAX_FPS }
        }
        p.setBitrate(MIN_BITRATE, START_BITRATE, MAX_BITRATE)
        channel = p.createDataChannel("", DataChannel.Init().apply { negotiated = true; id = 0 }).also { it.registerObserver(inbox) }

        val made = Sdp().also { p.createOffer(it, MediaConstraints()) }.await()!!
        Sdp().also { p.setLocalDescription(it, made) }.await()
        // Whatever was found by then is enough: the other side has a public address, one way out does.
        try { gathered.get(GATHER_MS, TimeUnit.MILLISECONDS) } catch (_: TimeoutException) {}
        source.capturerObserver.onCapturerStarted(true)
        feed = ScreenVideo(screen, source.capturerObserver).also { screen.start(it) }
        return p.localDescription.description
    }

    /** The service's answer. On [thread]. */
    fun answer(sdp: String) {
        val p = pc ?: return
        Sdp().also { p.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, sdp)) }.await()
    }

    /** On [thread]. */
    fun send(text: String) {
        if (channel?.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false)) != true) lost("send")
    }

    @Volatile private var heard = true
    /** Whether what the other side says is played. */
    fun speaker(on: Boolean) { heard = on; post { if (voice != null) pc?.setAudioPlayout(on); if (!on) voice?.silent() } }

    /** Drop what is still waiting to be played: it was taken back. */
    fun hush() = post { if (voice != null && heard) { pc?.setAudioPlayout(false); voice.silent(); pc?.setAudioPlayout(true) } }

    /** The way to the other side and back, once measured. */
    @Volatile var rttMs: Int? = null; private set
    private fun measure() = post {
        pc?.getStats { r ->
            r.statsMap.values.filter { it.type == "candidate-pair" && it.members["nominated"] == true }
                .firstNotNullOfOrNull { it.members["currentRoundTripTime"] as? Double }?.let { rttMs = (it * 1000).toInt() }
        }
    }

    private var micTurn = 0
    /**
     * Whether the user's voice is sent. Switched off, what was said before still goes, and a silence after it: a voice that
     * breaks off in the middle leaves the other side waiting for the end of the sentence.
     */
    fun mic(on: Boolean) = post {
        val turn = ++micTurn
        fun put() { mic?.setEnabled(on); pc?.setAudioRecording(on) }
        if (on) put() else thread.schedule({ if (!closed && turn == micTurn) quiet("live-mic-off", ::put) }, (voice?.behindMs ?: 0) + SILENCE_MS, TimeUnit.MILLISECONDS)
    }

    /** Run on [thread]; dropped once closed. */
    fun post(block: () -> Unit) {
        if (closed) return
        try { thread.execute { if (!closed) quiet("live-rtc", block) } } catch (_: RejectedExecutionException) {}
    }

    override fun close() = close {}

    /** [farewell] runs on [thread] while the channel is still there; what it sends gets a moment to leave the phone. */
    fun close(farewell: () -> Unit) {
        synchronized(this) { if (closed) return; closed = true }
        thread.execute {
            quiet("rtc-farewell") {
                farewell()
                val w = Clock.Wait(FAREWELL_MS)
                while ((channel?.bufferedAmount() ?: 0) > 0 && w.remainingMs() > 0) Thread.sleep(20)
            }
            // In the order the native objects depend on each other; each on its own, so one failure leaks nothing else.
            quiet("rtc-feed") { feed?.close() }
            quiet("rtc-channel") { channel?.unregisterObserver(); channel?.dispose() }
            quiet("rtc-pc") { pc?.dispose() }
            quiet("rtc-track") { track?.dispose() }
            quiet("rtc-mic") { mic?.dispose() }
            quiet("rtc-audio") { audio?.dispose() }
            quiet("rtc-video") { video?.dispose() }
            quiet("rtc-factory") { factory?.dispose() }
        }
        thread.shutdown()
    }

    private val inbox = object : DataChannel.Observer {
        override fun onBufferedAmountChange(previous: Long) {}
        override fun onStateChange() = post { if (channel?.state() == DataChannel.State.CLOSED) lost("channel") }
        override fun onMessage(b: DataChannel.Buffer) {
            if (b.binary || b.data.remaining() > MAX_MESSAGE) { lost("message"); return }
            val text = Charsets.UTF_8.decode(b.data).toString()
            post { events.message(text) }
        }
    }

    private val observer = object : PeerConnection.Observer {
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) { if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.complete(Unit) }
        override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
            AppLogger.info("Live", "connection $s")
            if (s == PeerConnection.PeerConnectionState.CONNECTED && !connected) {
                connected = true
                quiet("live-stats") { thread.scheduleWithFixedDelay({ measure() }, 1, STATS_S, TimeUnit.SECONDS) }
            }
            // DISCONNECTED may recover by itself; FAILED follows when it does not.
            if (s == PeerConnection.PeerConnectionState.FAILED || s == PeerConnection.PeerConnectionState.CLOSED) lost("connection")
        }
        override fun onSignalingChange(s: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceCandidate(c: IceCandidate) {}
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
        override fun onAddStream(s: MediaStream) {}
        override fun onRemoveStream(s: MediaStream) {}
        override fun onDataChannel(c: DataChannel) {}
        override fun onRenegotiationNeeded() {}
    }

    private class Sdp : SdpObserver {
        private val done = CompletableFuture<SessionDescription?>()
        override fun onCreateSuccess(d: SessionDescription) { done.complete(d) }
        override fun onSetSuccess() { done.complete(null) }
        override fun onCreateFailure(why: String?) { done.completeExceptionally(LiveFault(LiveFault.Kind.PROTOCOL, "SDP")) }
        override fun onSetFailure(why: String?) = onCreateFailure(why)
        fun await(): SessionDescription? = done.get(10, TimeUnit.SECONDS)
    }
}
