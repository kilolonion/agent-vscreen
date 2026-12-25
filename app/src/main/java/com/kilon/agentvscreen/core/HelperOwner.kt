package com.kilon.agentvscreen.core

import java.io.File

/**
 * 2.0.4 (issue #124): one screen helper per Android user. The helper (Shizuku's `:vscreen` process or the root one)
 * outlives the app on purpose: its Gate keeps the public port and starts the app again. But a second helper could come
 * up beside an old one (Shizuku restarted and lost track of its daemon, an update, a switch between Shizuku and root).
 * The old one kept the port, and the new Gate moved to the next port, so clients with a fixed address reached the old
 * helper. Now the helper an app starts the Gate in claims its user here; an older helper of that user sees it was
 * replaced and ends itself (screens, sound and held apps given back), and the new Gate takes over the port. A helper
 * left over by a build without this record holds the port with no record: it is ended so the port can be taken.
 *
 * Record: `/data/local/tmp/agent-vscreen-helper-u<user>.pid`, the pid of the helper that owns that user now.
 */
internal class HelperOwner(
    private val dir: File = File(DIR),
    private val myPid: Int = android.os.Process.myPid(),
    private val alive: (Int) -> Boolean = { File("/proc/$it").exists() },
    private val asRoot: () -> Boolean = { android.os.Process.myUid() == 0 },
) {
    private fun file(user: Int) = File(dir, "$PREFIX$user$SUFFIX")

    private fun read(f: File): Int? = runCatching {
        if (!f.isFile || java.nio.file.Files.isSymbolicLink(f.toPath())) null else f.readText().trim().toIntOrNull()
    }.getOrNull()

    /** The live helper recorded for [user], or null. */
    fun owner(user: Int): Int? = read(file(user))?.takeIf { alive(it) }

    /** This helper owns [user] from now on. Written whole (temp file, then rename), so a reader never sees half. */
    fun claim(user: Int): Boolean = runCatching {
        val tmp = File(dir, "$PREFIX$user$SUFFIX.$myPid.tmp")
        tmp.writeText("$myPid\n")
        tmp.setReadable(true, false)
        // Written by a root helper, it must stay the shell's, or a later Shizuku helper could not replace it.
        if (asRoot()) runCatching { android.system.Os.chown(tmp.path, 2000, 2000) }
        if (!tmp.renameTo(file(user))) { tmp.delete(); false } else true
    }.getOrDefault(false)

    /** This helper ends: forget its record for [user] if the record is still its own. */
    fun drop(user: Int) {
        val f = file(user)
        if (read(f) == myPid) runCatching { f.delete() }
    }

    /** True when another live helper has claimed [user] since this one did. A missing or unreadable record is not. */
    fun replaced(user: Int): Boolean {
        val pid = read(file(user)) ?: return false
        return pid != myPid && alive(pid)
    }

    /** The user a live record names [pid] for, or null when no record does. */
    fun userOf(pid: Int): Int? = runCatching {
        dir.listFiles()?.firstNotNullOfOrNull { f ->
            val n = f.name
            if (!n.startsWith(PREFIX) || !n.endsWith(SUFFIX)) return@firstNotNullOfOrNull null
            val u = n.removePrefix(PREFIX).removeSuffix(SUFFIX).toIntOrNull() ?: return@firstNotNullOfOrNull null
            u.takeIf { read(f) == pid }
        }
    }.getOrNull()

    /** What to do about [holder], a helper process of this app listening on the port [user]'s Gate wants. */
    fun verdict(holder: Int, user: Int): Verdict = when {
        holder == myPid -> Verdict.MINE
        else -> when (userOf(holder)) {
            null -> Verdict.END_LEFTOVER
            user -> Verdict.WAIT_REPLACED
            else -> Verdict.OTHER_USER
        }
    }

    enum class Verdict { MINE, WAIT_REPLACED, END_LEFTOVER, OTHER_USER }

    companion object {
        const val DIR = "/data/local/tmp"
        private const val PREFIX = "agent-vscreen-helper-u"
        private const val SUFFIX = ".pid"

        /** True for the command line of one of this app's helper processes (Shizuku's or the root one). */
        fun isHelper(cmdline: String?, pkg: String = com.kilon.agentvscreen.BuildConfig.APPLICATION_ID): Boolean {
            val name = cmdline?.substringBefore('\u0000')?.trim().orEmpty()
            if (name == "$pkg:vscreen" || name == RootMain.NICE_NAME) return true
            val user = name.substringAfterLast('_').removePrefix("u").toUIntOrNull() ?: return false
            return name == "$pkg:vscreen_shell_u$user"
        }

        fun cmdline(pid: Int): String? = runCatching { File("/proc/$pid/cmdline").readText() }.getOrNull()

        /** The socket inode listening on 127.0.0.1:[port] (or any address) in a /proc/net/tcp text, or null. Pure. */
        fun listenInode(table: String, port: Int): Long? {
            val hex = ":%04X".format(port)
            return table.lineSequence().map { it.trim().split(Regex("\\s+")) }
                .firstOrNull { f -> f.size > 9 && f[1].uppercase().endsWith(hex) && f[3] == "0A" }
                ?.get(9)?.toLongOrNull()?.takeIf { it > 0L }
        }

        /** The pid of a process this one may inspect that holds socket [inode], or null. */
        fun pidOfSocket(inode: Long): Int? {
            val want = "socket:[$inode]"
            val procs = File("/proc").listFiles() ?: return null
            for (p in procs) {
                val pid = p.name.toIntOrNull() ?: continue
                val fds = File(p, "fd").listFiles() ?: continue
                for (fd in fds) {
                    val link = runCatching { java.nio.file.Files.readSymbolicLink(fd.toPath()).toString() }.getOrNull()
                    if (link == want) return pid
                }
            }
            return null
        }

        /** The helper process of this app listening on [port], or null (free, someone else, or not readable). */
        fun helperOnPort(port: Int): Int? {
            val table = listOf("/proc/net/tcp", "/proc/net/tcp6").joinToString("\n") { runCatching { File(it).readText() }.getOrDefault("") }
            val inode = listenInode(table, port) ?: return null
            val pid = pidOfSocket(inode) ?: return null
            return pid.takeIf { isHelper(cmdline(it)) }
        }
    }
}
