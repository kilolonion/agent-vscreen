package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.core.BackgroundOperation.ActionError
import com.kilon.agentvscreen.core.Clock
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

class QueueAndTaskClockTest {
    @Test fun screenQueueExpiresOnMonotonicDeadlineNotOnEitherWallJump() {
        val mono = AtomicLong(1000)
        val wall = AtomicLong(1_800_000_000_000)
        val queue = ReentrantLock(true)
        // Poll the real JVM clock to bound the test even if Android/Robolectric time is frozen.
        val worker = Executors.newSingleThreadExecutor()
        queue.lock()
        try {
            Clock.withSourcesForTest(mono::get, wall::get) {
                val waiting = worker.submit<String> {
                    try {
                        VScreenOffloadHandler.awaitScreenLock(queue, 60_000) { false }
                        queue.unlock()
                        "acquired"
                    } catch (e: ActionError) {
                        e.code
                    }
                }
                val enqueued = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (!queue.hasQueuedThreads() && System.nanoTime() < enqueued) Thread.sleep(1)
                assertTrue(queue.hasQueuedThreads())
                wall.addAndGet(86_400_000)
                assertFalse(waiting.isDone)
                wall.addAndGet(-172_800_000)
                assertFalse(waiting.isDone)
                mono.addAndGet(60_000)
                queue.unlock() // May acquire the JVM lock immediately after simulated device suspend.
                assertEquals("QUEUE_TIMEOUT", waiting.get(2, TimeUnit.SECONDS))
            }
        } finally {
            if (queue.isHeldByCurrentThread) queue.unlock()
            worker.shutdownNow()
        }
    }

    @Test fun asyncRetentionAndDisplayedElapsedMsUseElapsedTime() {
        var mono = 50L
        var wall = 1_800_000_000_000L
        Clock.withSourcesForTest({ mono }, { wall }) {
            val c = Call("s")
            val run = RunBook.Run(c.tokenId, c.tokenId, c.session, "act", false)
            val t = Tasks.Task("t", c.session, c.tokenId, "act", c, run)
            mono += 250
            t.markEnded()
            t.result = NativeOffloadResult(0, "")
            val endedWall = t.endedAt
            wall += 86_400_000
            assertFalse(t.expired(mono))
            wall -= 172_800_000
            assertFalse(t.expired(mono))
            assertEquals(250L, t.elapsedMs())
            assertEquals(endedWall, t.endedAt)
            mono += 30 * 60_000L
            assertFalse(t.expired(mono))
            assertTrue(t.expired(mono + 1))
        }
    }
}
