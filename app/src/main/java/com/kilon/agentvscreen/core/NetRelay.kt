package com.kilon.agentvscreen.core

import java.io.File
import java.net.InetAddress
import java.net.Socket

/**
 * EasyTier without a tunnel ("No TUN Mode") needs no VPN and so runs beside one. It hands a caller from its network on to
 * 127.0.0.1, where it looks like an agent on this phone. The kernel's socket table says whose socket it is; an app may
 * not read it, the Gate may.
 */
internal object NetRelay {
    const val EASYTIER_PACKAGE = "com.kkrainbow.easytier"
    /** Stands for the caller, whose own address the relay does not pass on. */
    val AT = Nets.At(Net.EASYTIER, InetAddress.getByName("127.0.0.1"), 0)

    /** The uid of the socket that connected from [clientPort] to [serverPort], both on 127.0.0.1, in the text of /proc/net/tcp or tcp6. */
    fun uidIn(table: String, clientPort: Int, serverPort: Int): Int? {
        fun here(f: String, port: Int) = f.endsWith("0100007F:%04X".format(port), ignoreCase = true)
        return table.lineSequence().map { it.trim().split(SPACE) }.firstOrNull { f -> f.size > 7 && here(f[1], clientPort) && here(f[2], serverPort) }?.get(7)?.toIntOrNull()
    }

    /** Whether EasyTier's app made [client]'s connection. False when it cannot be told: the server then still asks for a token. */
    fun made(client: Socket): Boolean = runCatching {
        // Nobody without EasyTier pays for the search.
        val app = appId() ?: return false
        TABLES.firstNotNullOfOrNull { t -> runCatching { File(t).readText() }.getOrNull()?.let { uidIn(it, client.port, client.localPort) } }?.let { it % USER == app } == true
    }.getOrDefault(false)

    /** EasyTier's uid without its user; null when it is not installed. Asked again after a minute. */
    private fun appId(): Int? {
        val now = System.nanoTime()
        asked?.takeIf { now - it.second < ASK_AGAIN_NS }?.let { return it.first }
        return runCatching(::askAppId).getOrNull().also { asked = it to now }
    }
    @Volatile private var asked: Pair<Int?, Long>? = null

    private fun askAppId(): Int? {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "package") as? android.os.IBinder ?: return null
        val pm = Class.forName("android.content.pm.IPackageManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder) ?: return null
        val int = Int::class.javaPrimitiveType; val long = Long::class.javaPrimitiveType
        // The flags are a long since Android 13.
        val uid = runCatching { pm.javaClass.getMethod("getPackageUid", String::class.java, long, int).invoke(pm, EASYTIER_PACKAGE, 0L, 0) }
            .recoverCatching { pm.javaClass.getMethod("getPackageUid", String::class.java, int, int).invoke(pm, EASYTIER_PACKAGE, 0, 0) }.getOrNull() as? Int
        return uid?.takeIf { it > 0 }?.rem(USER)
    }

    private val TABLES = listOf("/proc/net/tcp", "/proc/net/tcp6")
    private val SPACE = Regex("\\s+")
    private const val USER = 100_000
    private const val ASK_AGAIN_NS = 60_000_000_000L
}
