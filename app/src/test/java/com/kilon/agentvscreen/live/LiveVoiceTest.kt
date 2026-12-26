package com.kilon.agentvscreen.live

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** What the user says from the tap on reaches the model, in order and without the pauses it is behind by. */
@RunWith(RobolectricTestRunner::class)
class LiveVoiceTest {
    private val heard = CopyOnWriteArrayList<String>()
    private val clips = CopyOnWriteArrayList<Live.Clip?>()
    private val told = object : LiveVoice.Told {
        override fun began() { heard += "began" }
        override fun ended(clip: Live.Clip?) { heard += "ended"; clips += clip }
        override fun model(speaks: Boolean) { heard += "model $speaks" }
        override fun deaf() { heard += "deaf" }
    }
    /** Gives pieces of the loudness it is fed; without any it waits, as a microphone does. */
    private class Fed : LiveVoice.Mic {
        val pieces = LinkedBlockingQueue<Int>()
        @Volatile var closed = false
        override fun read(into: ShortArray): Boolean {
            while (!closed) pieces.poll(5, TimeUnit.MILLISECONDS)?.let { v -> into.fill(v.toShort()); return true }
            return false
        }
        override fun close() { closed = true }
        fun feed(n: Int, loud: Int) = repeat(n) { pieces += loud }
    }
    private val mic = Fed()
    private val voice = LiveVoice(told) { mic }
    @After fun close() { voice.record(false); mic.closed = true; voice.close(); Live.sound.user = 0f; Live.sound.model = 0f }

    private fun until(what: String, done: () -> Boolean) {
        val t = System.nanoTime()
        while (!done()) { assertTrue("$what: $heard", System.nanoTime() - t < 5_000_000_000L); Thread.sleep(2) }
    }
    private val out = ByteBuffer.allocateDirect(LiveVoice.PIECE * 2).order(ByteOrder.nativeOrder())
    private fun take(): Int { voice.take(out); return out.getShort(0).toInt() }

    @Test fun whatIsSaidBeforeThereIsAConnectionIsKept() {
        voice.record(true)
        for (v in 1..60) mic.feed(1, 8_000 + v)
        until("recorded") { voice.behindMs == 600 }
        voice.record(false)
        assertEquals("in order, also after the microphone was switched off", (8_001..8_060).toList(), List(60) { take() })
        assertEquals("then silence", 0, take())
    }

    @Test fun pausesAreShortenedWhileItIsBehindAndNoWordIsLost() {
        voice.record(true)
        mic.feed(40, 9_000); mic.feed(100, 5); mic.feed(40, 9_001)
        until("recorded") { voice.behindMs == 1_800 }
        val got = ArrayList<Int>()
        while (voice.behindMs > 0) got += take()
        assertEquals("the first words", 40, got.count { it == 9_000 }); assertEquals("the next", 40, got.count { it == 9_001 })
        val pause = got.count { it == 5 }
        assertTrue("a pause of $pause pieces", pause in 12..25)
    }

    @Test fun itGoesAtThePaceOfSpeech() {
        voice.record(true)
        mic.feed(40, 9_000)
        until("recorded") { voice.behindMs == 400 }
        val t = System.nanoTime()
        repeat(30) { take() }
        val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue("$ms ms for 300 ms of voice", ms in 200..600)
    }

    @Test fun theUserIsToldApartFromTheRoom() {
        voice.record(true)
        mic.feed(80, 40)
        until("quiet") { mic.pieces.isEmpty() }
        assertTrue(heard.isEmpty())
        mic.feed(50, 6_000)
        until("began") { "began" in heard }
        assertTrue(Live.sound.user > 0.5f)
        mic.feed(80, 40)
        until("ended") { "ended" in heard }
        assertEquals(500, clips.single()!!.ms)
        assertTrue(clips.single()!!.bars.all { it in 1..100 })
    }

    @Test fun theModelsVoiceInTheRoomIsNotTheUsers() {
        voice.record(true)
        val loud = ByteBuffer.allocate(960).order(ByteOrder.nativeOrder()).apply { while (hasRemaining()) putShort(7_000) }.array()
        voice.played(loud)
        assertTrue(Live.sound.model > 0f)
        mic.feed(20, 6_000)
        until("heard back") { mic.pieces.isEmpty() }
        assertEquals(listOf("model true"), heard.toList())
        voice.silent()
        assertEquals(listOf("model true", "model false"), heard.toList())
        assertEquals(0f, Live.sound.model)
        mic.feed(60, 6_000)
        until("the user speaks once it is silent") { "began" in heard }
    }

    @Test fun aSteadyNoiseIsTheRoomAfterAWhile() {
        val g = LiveVoice.Gate()
        repeat(1_500) { g.hear(-38.0) }
        assertFalse(g.open)
        repeat(20) { g.hear(-15.0) }
        assertTrue("someone speaks over it", g.open)
    }

    @Test fun aMicrophoneThatGivesNothingIsSaid() {
        voice.record(true)
        mic.feed(400, 0)
        until("deaf") { "deaf" in heard }
        val none = LiveVoice(told) { null }
        heard.clear()
        none.record(true)
        until("no microphone at all") { "deaf" in heard }
        none.close()
    }

    @Test fun whatWasSaidIsALineOfItsOwn() {
        val clip = Live.Clip(1_200, listOf(20, 90, 40))
        val open = Live.added(emptyList(), Live.Line(Live.Who.USER, "", "voice-1", open = true))
        assertTrue(open.single().spoken)
        val done = Live.added(open, Live.Line(Live.Who.USER, "", "voice-1", clip = clip))
        assertEquals(clip, done.single().clip)
        val all = listOf(LiveLog.Entry(5, "skydive", 3, true, done + Live.Line(Live.Who.MODEL, "Opened")))
        val back = LiveLog.parse(LiveLog.write(all)).single()
        assertNotNull(back.lines.first().clip); assertEquals(clip, back.lines.first().clip)
        assertEquals("known by what came of it", "Opened", back.title)
        assertNull("nothing was written by the user", back.lines.firstOrNull { it.who == Live.Who.USER && it.text.isNotEmpty() })
        assertEquals("gone on with after a breath", 2_400, (clip + clip).ms)
        assertEquals(26, squeezed(List(90) { it / 90f }).size)
    }
}
