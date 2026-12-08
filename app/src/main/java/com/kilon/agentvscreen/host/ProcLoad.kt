package com.kilon.agentvscreen.host

/**
 * 2.0.4 (issue #100, rainbow: 反馈要真的能帮助定位): which processes are using the CPU, and who started them.
 *
 * A power report used to carry only our own state, so "two screencap processes keep burning CPU" could not be
 * placed: were they ours, an agent's, the system's? This reads one `ps` table (through the privileged service, which
 * sees every process) and keeps the processes worth naming:
 *  - ours: the app, its privileged service, the root helper, and anything they started;
 *  - programs run by shell or root that something launched (not a boot-time daemon of init) once they used CPU;
 *  - every other process only when it is hot, and then without its name when it belongs to another app.
 * For each one: CPU time, average load over its life, age, and the chain of parents up to the first one that
 * tells where it came from (ours, Shizuku, adb, su, another app).
 *
 * Privacy: another app's process name says which apps the user has, so it is never written; such a process is
 * "app process (uid N)". System programs (`screencap`, `sh`, `app_process`) and our own names are kept.
 *
 * Pure and JVM-testable: [parse] takes the text of `ps -A -o PID,PPID,USER,ETIME,TIME,NAME`.
 */
object ProcLoad {
    /** The exact `ps` call (also in [com.kilon.agentvscreen.core.ExecAllowlist]). */
    val PS_ARGV = arrayOf("ps", "-A", "-o", "PID,PPID,USER,ETIME,TIME,NAME")

    data class Proc(val pid: Int, val ppid: Int, val user: String, val ageS: Long, val cpuS: Long, val name: String) {
        /** Average share of one core over the process's life, 0..n. */
        val load: Double get() = if (ageS <= 0) 0.0 else cpuS.toDouble() / ageS
    }

    data class Row(val proc: Proc, val label: String, val chain: List<String>, val ours: Boolean)

    /** Hot = at least this much of one core on average, and at least [HOT_CPU_S] of CPU in all. */
    const val HOT_LOAD = 0.10
    const val HOT_CPU_S = 30L
    /** A program that shell or root launched is listed once it has used this much CPU. */
    const val SPAWNED_CPU_S = 5L
    const val MAX_ROWS = 12

    private val APP_USER = Regex("^u\\d+_a\\d+$|^u\\d+_i\\d+$")

    /** `[[dd-]hh:]mm:ss` (ETIME) or `[dd-]hh:mm:ss` (TIME) → seconds; null when unreadable. */
    fun seconds(s: String): Long? {
        val dayParts = s.split('-')
        if (dayParts.size > 2) return null
        val days = if (dayParts.size == 2) dayParts[0].toLongOrNull() ?: return null else 0L
        val hms = dayParts.last().split(':').map { it.substringBefore('.').toLongOrNull() ?: return null }
        if (hms.isEmpty() || hms.size > 3) return null
        val sec = hms.fold(0L) { acc, v -> acc * 60 + v }
        return days * 86_400 + sec
    }

    fun parse(text: String): List<Proc> = text.lineSequence().mapNotNull { line ->
        val t = line.trim()
        if (t.isEmpty() || t.startsWith("PID")) return@mapNotNull null
        val c = t.split(Regex("\\s+"), limit = 6)
        if (c.size < 6) return@mapNotNull null
        Proc(c[0].toIntOrNull() ?: return@mapNotNull null, c[1].toIntOrNull() ?: return@mapNotNull null, c[2],
            seconds(c[3]) ?: return@mapNotNull null, seconds(c[4]) ?: return@mapNotNull null, c[5].trim())
    }.toList()

    private fun isOwnName(name: String, ownPkg: String) = name == ownPkg || name.startsWith("$ownPkg:") || name.startsWith("agent-vscreen")

    /** Kernel threads (children of kthreadd, pid 2) and pid 0/1/2 are not programs anyone started. */
    private fun isKernel(p: Proc) = p.pid <= 2 || p.ppid == 2 || p.ppid == 0

    /** The name we may print for [p]: another app's process is masked. */
    fun label(p: Proc, ownPkg: String, ownUser: String?): String = when {
        isOwnName(p.name, ownPkg) -> p.name
        APP_USER.matches(p.user) && p.user != ownUser -> "app process (${p.user})"
        else -> p.name
    }

    fun rows(procs: List<Proc>, ownPkg: String, ownUser: String?): List<Row> {
        val byPid = procs.associateBy { it.pid }
        fun ancestors(p: Proc): List<Proc> {
            val out = ArrayList<Proc>()
            var cur = byPid[p.ppid]
            while (cur != null && cur.pid > 1 && out.size < 8 && out.none { it.pid == cur!!.pid }) { out += cur; cur = byPid[cur.ppid] }
            return out
        }
        fun isOurs(p: Proc) = isOwnName(p.name, ownPkg) || (ownUser != null && p.user == ownUser) || ancestors(p).any { isOwnName(it.name, ownPkg) }
        val picked = procs.filter { p ->
            if (isKernel(p)) return@filter false
            val hot = p.load >= HOT_LOAD && p.cpuS >= HOT_CPU_S
            val spawned = (p.user == "shell" || p.user == "root") && p.ppid > 1 && p.cpuS >= SPAWNED_CPU_S
            isOurs(p) || hot || spawned
        }
        return picked.sortedWith(compareByDescending<Proc> { it.load }.thenByDescending { it.cpuS }).take(MAX_ROWS).map { p ->
            val chain = ancestors(p).take(4).map { label(it, ownPkg, ownUser) }
            Row(p, label(p, ownPkg, ownUser), chain, isOurs(p))
        }
    }

    private fun age(s: Long) = when { s >= 86_400 -> "${s / 86_400}d${(s % 86_400) / 3600}h"; s >= 3600 -> "${s / 3600}h${(s % 3600) / 60}m"; s >= 60 -> "${s / 60}m"; else -> "${s}s" }

    /** One line per row: `screencap pid 812 shell: 97% of a core for 3h12m (cpu 3h06m) ← sh ← shizuku_server [not ours]`. */
    fun format(rows: List<Row>): String = if (rows.isEmpty()) "no busy or spawned processes" else rows.joinToString("\n") { r ->
        val p = r.proc
        val parents = if (r.chain.isEmpty()) "" else " ← " + r.chain.joinToString(" ← ")
        "${r.label} pid ${p.pid} ${p.user}: ${(p.load * 100).toInt()}% of a core for ${age(p.ageS)} (cpu ${age(p.cpuS)})$parents" +
            if (r.ours) " [ours]" else " [not ours]"
    }

    /** Our own app process from /proc/self/stat when `ps` is not available: CPU seconds, or null. */
    fun selfCpuSeconds(stat: String, ticksPerSecond: Long): Long? {
        val rest = stat.substringAfterLast(')').trim().split(' ')
        // After "(comm)": state is field 3, utime field 14, stime field 15 → indexes 11 and 12 here.
        val ut = rest.getOrNull(11)?.toLongOrNull() ?: return null
        val st = rest.getOrNull(12)?.toLongOrNull() ?: return null
        return if (ticksPerSecond > 0) (ut + st) / ticksPerSecond else null
    }
}
