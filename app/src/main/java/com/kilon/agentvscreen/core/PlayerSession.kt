package com.kilon.agentvscreen.core

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock

/** What a player says about itself: where it is, how long the piece is, and what it lets others do. */
data class Playing(
    val playing: Boolean,
    /** Still loading: the picture is not that of [atMs] yet. */
    val loading: Boolean,
    val atMs: Long,
    /** 0 = it does not say. */
    val lengthMs: Long,
    val speed: Float,
    val actions: Long,
    val title: String,
) {
    val seeks: Boolean get() = actions and PlaybackState.ACTION_SEEK_TO != 0L
    val pauses: Boolean get() = actions and (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE) != 0L
    val setsSpeed: Boolean get() = actions and PlaybackState.ACTION_SET_PLAYBACK_SPEED != 0L

    fun write(out: Parcel) {
        out.writeInt(if (playing) 1 else 0); out.writeInt(if (loading) 1 else 0); out.writeLong(atMs); out.writeLong(lengthMs)
        out.writeFloat(speed); out.writeLong(actions); out.writeString(title)
    }

    companion object {
        fun read(from: Parcel) = Playing(from.readInt() == 1, from.readInt() == 1, from.readLong(), from.readLong(), from.readFloat(), from.readLong(), from.readString().orEmpty())
    }
}

/**
 * The player of an app on our screen, through the media session most players keep for headset buttons and the lock
 * screen: it says to the millisecond where it is and goes where it is told, with no finger on a progress bar. Lives in
 * the screen service, because only the shell and root may see other apps' sessions. The app asks for one package only.
 */
@SuppressLint("PrivateApi")
internal class PlayerSession(private val context: () -> Context) {
    private fun controllers(pkg: String, user: Int): List<MediaController> {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, Context.MEDIA_SESSION_SERVICE) as? IBinder ?: return emptyList()
        // Not MediaSessionManager: in a process that is not an app its constructor finds no service.
        val service = Class.forName("android.media.session.ISessionManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val ask = service.javaClass.methods.first { it.name == "getSessions" }
        // Android 17 also takes the package whose sessions are wanted.
        val tokens = (if (ask.parameterCount == 2) ask.invoke(service, null, user) else ask.invoke(service, null, user, pkg)) as? List<*>
        return tokens.orEmpty().filterIsInstance<MediaSession.Token>().map { MediaController(context(), it) }
    }

    /** The session of [pkg] for [user]: the one that plays, else the one that knows how long its piece is. */
    private fun of(pkg: String, user: Int): MediaController? = controllers(pkg, user).filter { it.packageName == pkg }
        // One that plays on a TV or a speaker is not the picture on our screen.
        .filter { it.playbackInfo?.playbackType != MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE }
        .maxByOrNull { c -> (if (c.playbackState?.state == PlaybackState.STATE_PLAYING) 2 else 0) + (if (lengthOf(c) > 0L) 1 else 0) }

    private fun lengthOf(c: MediaController): Long = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L

    fun read(pkg: String, user: Int): Playing? = asOurselves { of(pkg, user)?.let(::read) }

    private fun read(c: MediaController): Playing? {
        val s = c.playbackState ?: return null
        val playing = s.state == PlaybackState.STATE_PLAYING
        val about = c.metadata
        val length = about?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
        val at = s.position + if (playing) ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong() else 0L
        return Playing(playing, s.state == PlaybackState.STATE_BUFFERING || s.state == PlaybackState.STATE_CONNECTING,
            at.coerceAtLeast(0L).let { if (length > 0L) it.coerceAtMost(length) else it }, length, s.playbackSpeed, s.actions,
            about?.description?.title?.toString().orEmpty())
    }

    /** False when the app has no session, or its player does not take [what]. */
    fun tell(pkg: String, user: Int, what: Int, value: Long): Boolean = asOurselves {
        val c = of(pkg, user) ?: return false
        val now = read(c) ?: return false
        val t = c.transportControls
        when (what) {
            SEEK -> if (now.seeks) t.seekTo(value.coerceAtLeast(0L)) else return false
            PLAY -> t.play()
            PAUSE -> if (now.pauses) t.pause() else return false
            SPEED -> if (now.setsSpeed) t.setPlaybackSpeed(value / 1000f) else return false
            else -> return false
        }
        true
    }

    private inline fun <T> asOurselves(block: () -> T): T {
        val caller = Binder.clearCallingIdentity()
        try { return block() } finally { Binder.restoreCallingIdentity(caller) }
    }

    companion object {
        const val SEEK = 1
        const val PLAY = 2
        const val PAUSE = 3
        /** In thousandths. */
        const val SPEED = 4
    }
}
