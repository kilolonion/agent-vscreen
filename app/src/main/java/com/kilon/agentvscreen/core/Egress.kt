package com.kilon.agentvscreen.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A way out to the internet as the privileged service's user (shell) instead of as this app (ADR-013). VPNs sort traffic
 * by app, and users take this app out of theirs because the built-in Tailscale breaks inside one; a realtime vendor may
 * be out of reach from there. What is sent through here leaves the way the shell's traffic does.
 *
 * It is no open door: [proxy] tunnels to the named hosts on port 443 only (TLS stays end to end, nothing is read here),
 * and [forward] leads to one public address each. Both listen on loopback only and close by themselves when nothing
 * uses them for [idleMs], so an app that was killed leaves nothing behind. Runs in the service's process.
 */
internal class Egress(
    private val idleMs: Long = 60_000L,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val mayReach: (InetAddress) -> Boolean = ::isPublic,
    private val tlsPort: Int = 443,
) {
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val open: MutableSet<Listener> = Collections.newSetFromMap(ConcurrentHashMap())

    /** The port of an HTTP proxy that only does CONNECT, only to [hosts]. The same one again while it is open. */
    @Synchronized fun proxy(hosts: Set<String>): Int {
        require(hosts.isNotEmpty() && hosts.size <= MAX_HOSTS && hosts.all { HOST.matches(it) }) { "bad hosts" }
        open.firstOrNull { it is Tcp && it.hosts == hosts && it.renew() }?.let { return it.port }
        return Tcp(hosts, null).begin()
    }

    /** A loopback port that stands for [address] (a literal public IP) and [port]. The same one again while it is open. */
    @Synchronized fun forward(udp: Boolean, address: String, port: Int): Int {
        require(LITERAL.matches(address) && port in 1..65535) { "bad address" }
        val to = InetAddress.getByName(address)
        require(mayReach(to)) { "not a public address" }
        val target = InetSocketAddress(to, port)
        open.firstOrNull { it.target == target && (it is Udp) == udp && it.renew() }?.let { return it.port }
        check(open.size < MAX_OPEN) { "too many" }
        return (if (udp) Udp(target) else Tcp(null, target)).begin()
    }

    fun closeAll() = open.toList().forEach { it.close() }

    private abstract inner class Listener(val target: InetSocketAddress?) : AutoCloseable {
        private val usedAt = AtomicLong(System.nanoTime())
        @Volatile protected var closed = false
        abstract val port: Int
        protected abstract fun run()

        fun begin(): Int {
            open += this
            Thread({
                try { run() } catch (e: IOException) { /* closed, or the network went away */ } catch (e: RuntimeException) {
                    System.err.println("vscreen-egress: ${e.javaClass.simpleName}: ${e.message}")
                } finally { close() }
            }, "vscreen-egress").apply { isDaemon = true }.start()
            return port
        }
        protected fun used() = usedAt.set(System.nanoTime())
        protected fun idle() = (System.nanoTime() - usedAt.get()) / 1_000_000 > idleMs
        /** Still open, and kept so for another while. */
        fun renew(): Boolean { used(); return !closed }
        override fun close() { closed = true; open -= this }
    }

    /** With [hosts]: a CONNECT proxy. With a [target]: every connection goes there. */
    private inner class Tcp(val hosts: Set<String>?, target: InetSocketAddress?) : Listener(target) {
        private val server = ServerSocket().apply { bind(InetSocketAddress(loopback, 0), 16) }
        private val sockets: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())
        private val busy = AtomicInteger()
        override val port: Int = server.localPort

        override fun run() {
            server.soTimeout = 2_000
            while (!closed) {
                val c = try { server.accept() } catch (e: SocketTimeoutException) { if (busy.get() == 0 && idle()) return else continue }
                used()
                if (busy.incrementAndGet() > MAX_CONNECTIONS) { busy.decrementAndGet(); shut(c); continue }
                sockets += c
                thread("in") {
                    try { serve(c) } finally { shut(c); sockets -= c; busy.decrementAndGet(); used() }
                }
            }
        }

        private fun serve(c: Socket) {
            c.tcpNoDelay = true
            c.soTimeout = 10_000
            val up = if (target != null) connect(listOf(target)) ?: return else {
                val host = asked(c.getInputStream())
                if (host == null || hosts?.contains(host) != true) { answer(c, "403 Forbidden"); return }
                val to = runCatching { resolve(host) }.getOrDefault(emptyList())
                    // A proxy app may answer names with addresses of its own (198.18.x.x), so any but this phone itself will do.
                    .filter { mayReach(it) || !it.isLoopbackAddress && !it.isAnyLocalAddress }
                connect(to.map { InetSocketAddress(it, tlsPort) }) ?: run { answer(c, "502 Bad Gateway"); return }
            }
            sockets += up
            try {
                if (target == null) answer(c, "200 Connection established")
                c.soTimeout = 0
                val back = thread("out") { pour(up.getInputStream(), c.getOutputStream()); runCatching { c.shutdownOutput() } }
                pour(c.getInputStream(), up.getOutputStream())
                runCatching { up.shutdownOutput() }
                back.join()
            } finally { shut(up); sockets -= up }
        }

        private fun answer(c: Socket, status: String) = c.getOutputStream().run { write("HTTP/1.1 $status\r\n\r\n".toByteArray()); flush() }

        private fun connect(to: List<InetSocketAddress>): Socket? {
            // IPv4 first: behind a proxy the other family is often named but leads nowhere.
            for (a in to.sortedBy { it.address is Inet6Address }.take(4)) {
                val s = Socket()
                try { s.tcpNoDelay = true; s.connect(a, 4_000); return s } catch (e: IOException) { shut(s) }
            }
            return null
        }

        private fun pour(from: InputStream, into: OutputStream) {
            val b = ByteArray(16_384)
            try { while (true) { val n = from.read(b); if (n < 0) return; into.write(b, 0, n); into.flush() } } catch (_: IOException) { /* one side is gone; the other is closed by the caller */ }
        }

        override fun close() {
            super.close()
            runCatching { server.close() }
            sockets.toList().forEach(::shut)
        }
    }

    /** One address over UDP. Each local sender gets its own socket outside, so an answer finds its way back to who asked. */
    private inner class Udp(target: InetSocketAddress) : Listener(target) {
        private val selector = Selector.open()
        private val here = channel().apply { bind(InetSocketAddress(loopback, 0)); register(selector, SelectionKey.OP_READ) }
        private val outside = HashMap<SocketAddress, DatagramChannel>()
        override val port: Int = (here.localAddress as InetSocketAddress).port

        private fun channel() = DatagramChannel.open().apply {
            configureBlocking(false)
            setOption(StandardSocketOptions.SO_RCVBUF, 1 shl 19); setOption(StandardSocketOptions.SO_SNDBUF, 1 shl 19)
        }

        override fun run() {
            val b = ByteBuffer.allocateDirect(1 shl 16)
            while (!closed) {
                selector.select(2_000)
                if (closed || idle()) return
                val keys = selector.selectedKeys().toList().also { selector.selectedKeys().clear() }
                for (k in keys) if (k.isValid && k.isReadable) { if (k.channel() === here) outward(b) else inward(k, b) }
            }
        }

        private fun outward(b: ByteBuffer) {
            while (true) {
                b.clear()
                val from = here.receive(b) ?: return
                b.flip()
                used()
                val up = outside[from] ?: run {
                    if (outside.size >= MAX_SENDERS) null
                    else runCatching { channel().apply { connect(target); register(selector, SelectionKey.OP_READ, from) } }.getOrNull()?.also { outside[from] = it }
                } ?: continue
                // A datagram that cannot go is lost, as on any network; the next one may.
                try { up.write(b) } catch (_: IOException) {}
            }
        }

        private fun inward(k: SelectionKey, b: ByteBuffer) {
            val up = k.channel() as DatagramChannel
            while (true) {
                b.clear()
                val n = try { up.read(b) } catch (_: IOException) { return }
                if (n <= 0) return
                b.flip()
                used()
                try { here.send(b, k.attachment() as SocketAddress) } catch (_: IOException) {}
            }
        }

        override fun close() {
            super.close()
            runCatching { selector.wakeup() }
            runCatching { here.close() }
            runCatching { selector.keys().toList().forEach { it.channel().close() } }
            runCatching { selector.close() }
        }
    }

    private fun thread(what: String, block: () -> Unit) = Thread({
        try { block() } catch (_: IOException) {} catch (e: RuntimeException) { System.err.println("vscreen-egress: ${e.javaClass.simpleName}: ${e.message}") }
    }, "vscreen-egress-$what").apply { isDaemon = true; start() }

    private fun shut(s: Socket) { runCatching { s.close() } }

    companion object {
        private const val MAX_HOSTS = 8
        private const val MAX_OPEN = 32
        private const val MAX_CONNECTIONS = 16
        private const val MAX_SENDERS = 32
        private val HOST = Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+")
        private val LITERAL = Regex("[0-9]+(\\.[0-9]+)+|[0-9a-fA-F:]+:[0-9a-fA-F:.]*")

        /** The host a CONNECT request on [i] asks for (port 443), its head read to the end; null for anything else. */
        internal fun asked(i: InputStream): String? {
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val c = i.read()
                if (c < 0 || head.length > 8_192) return null
                head.append(c.toChar())
            }
            val line = head.substring(0, head.indexOf("\r\n")).split(' ')
            if (line.size != 3 || line[0] != "CONNECT" || !line[1].endsWith(":443")) return null
            return line[1].removeSuffix(":443").lowercase()
        }

        /** An address on the internet: not this phone, its networks, a tailnet or a group. */
        internal fun isPublic(a: InetAddress): Boolean {
            if (a.isLoopbackAddress || a.isAnyLocalAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return false
            val b = a.address
            if (a is Inet6Address) return b[0].toInt() and 0xfe != 0xfc
            val x = b[0].toInt() and 255; val y = b[1].toInt() and 255
            return x != 0 && x < 224 && !(x == 100 && y in 64..127)
        }
    }
}
