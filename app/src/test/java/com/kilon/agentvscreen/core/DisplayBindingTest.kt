package com.kilon.agentvscreen.core

import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import com.kilon.agentvscreen.core.VScreenRemoteDisplay.Binding
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DisplayBindingTest {
    private val workers = Executors.newFixedThreadPool(4)
    private val callbacks = LinkedBlockingQueue<ServiceConnection>()
    private val binds = AtomicInteger()
    private val pings = AtomicInteger()
    private val losses = AtomicInteger()
    private fun binding(timeout: Long = 10_000) = Binding(
        bind = { conn, _ -> binds.incrementAndGet(); callbacks.add(conn) },
        ping = { _, _ -> pings.incrementAndGet() }, lost = { losses.incrementAndGet() }, timeoutMs = timeout,
        destroy = { fail("no verified service to destroy") },
    )
    private fun callback() = checkNotNull(callbacks.poll(3, SECONDS))
    @After fun close() { workers.shutdownNow() }

    @Test fun concurrentCallsShareOneRegistrationAndOneVerifiedResult() {
        val binding = binding()
        val ready = CountDownLatch(4)
        val calls = List(4) { i -> workers.submit<IBinder> {
            ready.countDown(); ready.await()
            binding.service("caller$i").getOrThrow()
        } }
        val b = Binder()
        callback().onServiceConnected(null, b)
        calls.forEach { assertSame(b, it.get(3, SECONDS)) }
        assertEquals(1, binds.get())
        assertEquals(1, pings.get())
    }

    @Test fun timeoutIsSharedUntilForceAndStaleDisconnectCannotClearReplacement() {
        val b = Binder()
        val binding = Binding(bind = { conn, _ ->
            if (binds.incrementAndGet() == 1) callbacks.add(conn) else conn.onServiceConnected(null, b)
        }, ping = { _, _ -> }, lost = { losses.incrementAndGet() }, timeoutMs = 10)
        val failure = binding.service("list").exceptionOrNull()!!
        val old = callback()
        assertTrue(failure.techMessage().contains("Timed out"))
        repeat(4) { assertSame(failure, binding.service("passive").exceptionOrNull()) }
        assertEquals(1, binds.get())
        assertSame(b, binding.service("fix", force = true).getOrThrow())
        old.onServiceConnected(null, Binder())
        old.onServiceDisconnected(null)
        assertSame(b, binding.live)
        assertEquals(0, losses.get())
        assertEquals(2, binds.get())
    }

    @Test fun lateBinderIsNotPublishedUntilVerifiedAndNeedsNoRebind() {
        val binding = binding(10)
        assertTrue(binding.service("gate").isFailure)
        val b = Binder()
        callback().onServiceConnected(null, b)
        assertNull(binding.live)
        assertEquals(0, pings.get())
        assertSame(b, binding.service("list").getOrThrow())
        assertNull(binding.error)
        assertEquals(1, binds.get())
    }

    @Test fun failedRecheckInvalidatesLiveBinderAndSharesTheFailure() {
        val b = Binder()
        val binding = Binding(bind = { conn, _ -> binds.incrementAndGet(); conn.onServiceConnected(null, b) },
            ping = { _, _ -> if (pings.incrementAndGet() == 2) error("PING failed") }, lost = {})
        assertSame(b, binding.service("gate").getOrThrow())
        val failure = binding.service("fix", force = true, verify = true).exceptionOrNull()!!
        assertNull(binding.live)
        assertSame(failure, binding.service("list").exceptionOrNull())
        assertEquals(1, binds.get())
        assertSame(b, binding.service("gate").getOrThrow())
        assertSame(b, binding.service("fix", force = true, verify = true).getOrThrow())
        assertEquals(2, binds.get())
    }

    @Test fun disconnectAndShutdownWakePendingWaitsAndInvalidateCallbacks() {
        val binding = binding()
        val pending = workers.submit<Boolean> { binding.service("list").isFailure }
        callback().onServiceDisconnected(null)
        assertTrue(pending.get(2, SECONDS))
        val retry = workers.submit<Boolean> { binding.service("fix", force = true).isFailure }
        val old = callback()
        binding.shutdown()
        assertTrue(retry.get(2, SECONDS))
        old.onServiceConnected(null, Binder())
        assertNull(binding.live)
    }

    @Test fun gateVerifyAndListShareTimeoutRecovery() {
        val server = Binder()
        val launches = LinkedBlockingQueue<String>()
        val removed = AtomicInteger()
        val binding = Binding(
            bind = { conn, _ -> binds.incrementAndGet(); callbacks.add(conn) },
            ping = { _, shell -> check(shell); pings.incrementAndGet() }, lost = {}, timeoutMs = 500,
            server = { server }, authorized = { it === server }, remove = { removed.incrementAndGet() },
            launchShell = { launches.add(it) },
        )
        val ready = CountDownLatch(3)
        val calls = listOf("gate", "verify", "list").map { source -> workers.submit<IBinder> {
            ready.countDown(); ready.await()
            binding.service(source, verify = source == "verify").getOrThrow()
        } }
        val primary = callback()
        val request = checkNotNull(launches.poll(3, SECONDS))
        assertEquals(0, removed.get()) // no verified replacement yet
        primary.onServiceConnected(null, Binder())
        val b = Binder()
        assertSame(server, binding.acceptShell(2000, request, b))
        calls.forEach { assertSame(b, it.get(3, SECONDS)) }
        primary.onServiceDisconnected(null)
        assertSame(b, binding.live)
        assertEquals(1, binds.get())
        assertEquals(1, removed.get())
        assertEquals(1, pings.get())
        assertTrue(launches.isEmpty())
    }

    @Test fun onlyCurrentAuthorizedShellDeliveryAndDeathCount() {
        val server = Binder()
        val launches = LinkedBlockingQueue<String>()
        var granted = true
        val old = object : IBinder by Binder() {
            lateinit var death: IBinder.DeathRecipient
            override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) { death = recipient }
        }
        val binding = Binding(
            bind = { _, _ -> error("unexpected UserService") }, ping = { _, _ -> }, lost = { losses.incrementAndGet() },
            server = { server }, authorized = { granted }, preferShell = { true }, launchShell = { launches.add(it) },
        )
        fun start() = workers.submit<Result<IBinder>> { binding.service("gate") }
        fun request() = checkNotNull(launches.poll(3, SECONDS))
        val first = start()
        val id = request()
        assertNull(binding.acceptShell(0, id, old))
        granted = false
        assertNull(binding.acceptShell(2000, id, old))
        granted = true
        assertSame(server, binding.acceptShell(2000, id, old))
        assertSame(old, first.get(3, SECONDS).getOrThrow())
        old.death.binderDied()
        val second = start()
        val next = request()
        val b = Binder()
        assertNull(binding.acceptShell(2000, id, old))
        assertSame(server, binding.acceptShell(2000, next, b))
        assertSame(b, second.get(3, SECONDS).getOrThrow())
        old.death.binderDied()
        assertSame(b, binding.live)
        assertEquals(1, losses.get())
        binding.shutdown()
        val pending = start()
        val cancelled = request()
        binding.shutdown()
        assertNull(binding.acceptShell(2000, cancelled, b))
        assertTrue(pending.get(3, SECONDS).isFailure)
    }

    @Test fun onlyMatchingUserApkAndCompositeVersionGetRedelivery() {
        val launcher = ShellLauncher(10123, "/base.apk")
        val version = com.kilon.agentvscreen.BuildConfig.VERSION_CODE * 100 + VScreenDisplayService.PROTOCOL
        assertEquals("id", launcher.requestFor("id", 10123, version, "/base.apk"))
        assertEquals(ShellLauncher.STOP, launcher.requestFor("id", 10123, version - 1, "/base.apk"))
        assertEquals(ShellLauncher.STOP, launcher.requestFor("id", 10123, version, "/old.apk"))
        assertThrows(IllegalArgumentException::class.java) { launcher.requestFor("id", 110123, version, "/base.apk") }
    }

    @Test fun failedPreferenceIsClearedAndRetriesSdkOnce() {
        val b = Binder()
        var preferred = true
        val binding = Binding(
            bind = { conn, _ -> binds.incrementAndGet(); conn.onServiceConnected(null, b) },
            ping = { _, shell -> check(!shell) }, lost = {}, server = { Binder() }, authorized = { true },
            preferShell = { preferred }, rememberShell = { preferred = it }, launchShell = { error("REQ failed") },
        )
        assertSame(b, binding.service("gate").getOrThrow())
        assertFalse(preferred)
        assertEquals(1, binds.get())
    }

    @Test fun failedShellRecheckReportsOneLossEvenIfDestroyStallsAndDeathArrivesLate() {
        val server = Binder()
        val shell = object : IBinder by Binder() {
            lateinit var death: IBinder.DeathRecipient
            override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) { death = recipient }
        }
        val destroying = CountDownLatch(1)
        val finish = CountDownLatch(1)
        lateinit var binding: Binding
        binding = Binding(
            bind = { _, _ -> error("unexpected UserService") },
            ping = { _, _ -> if (pings.incrementAndGet() == 2) error("PING failed") },
            server = { server }, authorized = { true }, preferShell = { true },
            launchShell = { check(binding.acceptShell(2000, it, shell) === server) },
            destroy = { destroying.countDown(); finish.await(5, SECONDS) },
            lost = { losses.incrementAndGet() },
        )
        assertSame(shell, binding.service("gate").getOrThrow())
        val verify = workers.submit<Boolean> { binding.service("verify", verify = true).isFailure }
        try {
            assertTrue(destroying.await(3, SECONDS))
            assertNull(binding.live)
            shell.death.binderDied()
            workers.submit { binding.shutdown() }.get(2, SECONDS)
            assertTrue(verify.get(2, SECONDS))
            assertEquals(1, losses.get())
        } finally { finish.countDown() }
    }

    @Test fun rememberedShellFailsInitialPingAndSameCallerGetsVerifiedUserService() {
        val server = Binder()
        val sdk = Binder()
        var preferred = true
        lateinit var binding: Binding
        binding = Binding(
            bind = { conn, _ -> binds.incrementAndGet(); conn.onServiceConnected(null, sdk) },
            ping = { _, shell -> pings.incrementAndGet(); if (shell) error("PING failed") },
            server = { server }, authorized = { it === server },
            preferShell = { preferred }, rememberShell = { preferred = it },
            launchShell = { check(binding.acceptShell(2000, it, Binder()) === server) },
            lost = { losses.incrementAndGet() },
        )
        assertSame(sdk, binding.service("gate").getOrThrow())
        assertFalse(preferred)
        assertEquals(1, binds.get())
        assertEquals(2, pings.get())
        assertEquals(0, losses.get())
    }

    @Test fun unrelatedSdkErrorOrIneligibleTimeoutNeverRemovesTheDaemonOrStartsShell() {
        val server = Binder()
        val removals = AtomicInteger()
        val launches = AtomicInteger()
        for (eligible in listOf(true, false)) {
            val binding = Binding(
                bind = { _, _ -> if (eligible) error("bad SDK configuration") },
                ping = { _, _ -> }, lost = {}, timeoutMs = 10,
                server = { server }, authorized = { eligible },
                remove = { removals.incrementAndGet() }, launchShell = { launches.incrementAndGet() },
            )
            assertTrue(binding.service("gate").isFailure)
            binding.shutdown()
        }
        assertEquals(0, removals.get())
        assertEquals(0, launches.get())
    }

    @Test fun failedFallbackRetainsBothCausesInTheSharedDiagnostic() {
        val server = Binder()
        val binding = Binding(
            bind = { _, _ -> }, ping = { _, _ -> }, lost = {}, timeoutMs = 10,
            server = { server }, authorized = { true }, launchShell = { error("launcher refused") },
        )
        val failure = binding.service("gate").exceptionOrNull()!!
        assertSame(failure, binding.error)
        assertTrue(failure.techMessage().contains("Timed out waiting for Shizuku"))
        assertTrue(failure.techMessage().contains("launcher refused"))
    }
}
