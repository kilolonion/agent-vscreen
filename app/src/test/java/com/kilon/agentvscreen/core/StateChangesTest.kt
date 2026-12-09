package com.kilon.agentvscreen.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StateChangesTest {
    @Test(timeout = 5_000)
    fun firstReadAndSourceChangesDoNotPollAndReentrySeedsAgain() = runBlocking {
        val current = MutableStateFlow(8)
        val revision = StateRevision()
        val reads = Channel<Pair<Int, Long>>(Channel.UNLIMITED)
        fun subscribe() = launch {
            snapshotChanges(listOf(current, revision.changes)).collect { reads.send(current.value to revision.changes.value) }
        }
        val first = subscribe()
        withTimeout(2_000) {
            assertEquals(8 to 0L, reads.receive())
            current.value = 8
            current.value = 9
            assertEquals(9 to 0L, reads.receive())
            revision.changed()
            assertEquals(9 to 1L, reads.receive())
        }
        first.cancelAndJoin()
        current.value = 10
        revision.changed()
        assertNull(reads.tryReceive().getOrNull())
        val resumed = subscribe()
        withTimeout(2_000) { assertEquals(10 to 2L, reads.receive()) }
        resumed.cancelAndJoin()
    }

    @Test(timeout = 5_000)
    fun nonReplaySourceIsNotDroppedAndBurstsQueueOneFollowUpRead() = runBlocking {
        val changed = MutableSharedFlow<Unit>()
        var status = 0
        val firstStarted = CompletableDeferred<Unit>()
        val allowReading = CompletableDeferred<Unit>()
        val observed = mutableListOf<Int>()
        val reader = launch {
            snapshotChanges(listOf(changed)).take(2).collect {
                observed += status
                if (observed.size == 1) {
                    firstStarted.complete(Unit)
                    allowReading.await()
                }
            }
        }
        withTimeout(2_000) {
            firstStarted.await()
            for (n in 1..20) { status = n; changed.emit(Unit) }
            allowReading.complete(Unit)
            reader.join()
        }
        assertEquals(listOf(0, 20), observed)
    }

    @Test(timeout = 5_000)
    fun optionalFallbackHasNoSourceStateAndCollectsOnlyWhileRegistered() = runBlocking {
        assertEquals(2, withTimeout(2_000) { snapshotChanges(emptyList(), 20L).take(2).toList().size })
        assertTrue(snapshotChanges(emptyList()).take(1).toList().size == 1)
    }
}
