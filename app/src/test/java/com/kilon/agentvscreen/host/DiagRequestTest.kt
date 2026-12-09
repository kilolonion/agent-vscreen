package com.kilon.agentvscreen.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagRequestTest {
    @Test
    fun unrelatedTopicsDoNotReadOrRunOcr() {
        for (topic in listOf(FeedbackTopic.CONNECT, FeedbackTopic.POWER)) {
            val request = DiagRequest(topic = topic)
            assertFalse(request.includes(DiagRequest.RECOGNITION))
            assertNull(request.ocr(cached = { error("unexpected cached OCR read") }, rerun = { error("unexpected OCR test") }))
        }
    }

    @Test
    fun copyAndRelatedFeedbackUseOnlyStoredResults() {
        var reads = 0
        for (topic in listOf(null, FeedbackTopic.ACTION, FeedbackTopic.CRASH, FeedbackTopic.OTHER)) {
            val request = DiagRequest(topic = topic)
            assertTrue(request.includes(DiagRequest.RECOGNITION))
            assertEquals("stored", request.ocr(cached = { reads++; "stored" }, rerun = { error("unexpected OCR test") }))
        }
        assertEquals(4, reads)
    }

    @Test
    fun explicitUnfilteredTestRunsExactlyOnce() {
        var runs = 0
        assertEquals("fresh", DiagRequest(rerunOcr = true).ocr(
            cached = { error("unexpected cache read") },
            rerun = { runs++; "fresh" },
        ))
        assertEquals(1, runs)
    }

    @Test(expected = IllegalArgumentException::class)
    fun topicReportsCannotOptIntoActiveTesting() {
        DiagRequest(topic = FeedbackTopic.ACTION, rerunOcr = true)
    }
}
