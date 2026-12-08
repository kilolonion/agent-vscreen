package com.kilon.agentvscreen.host

/**
 * 2.0.4 (issue #100): what in the app log and the command record says something went wrong, short enough to read.
 *
 * The old report pasted the last 150 log lines and the last 40 commands as they were: mostly routine lines, and the
 * commands carried their arguments (app names, words on the screen, a person's name in `tap 张三`). Here:
 *  - log: only warnings and errors, the same message (numbers aside) merged into one line with a count and the time
 *    it was last seen, newest last;
 *  - commands: the verb, the outcome code and the time taken; never the arguments; failures listed, the rest counted;
 *  - free text (log messages) goes through [scrub]: words in any script other than Latin (screen text, names) and
 *    package names of other apps are masked.
 * Pure and JVM-testable.
 */
object LogDigest {
    private val LINE = Regex("""^(\S+ \S+) ([VDIWE])/([^:]+): (.*)$""")
    private val NUMBERS = Regex("""\d+""")
    /** Runs of letters outside ASCII (Chinese, Japanese, Cyrillic…): what an app or a person wrote. */
    private val NON_ASCII_WORDS = Regex("""(?:[\p{L}\p{M}\p{N}&&[^\p{ASCII}]])+""")
    /** Package-shaped names (a.b.c…); kept when they are ours, the platform's or a well-known bridge. */
    private val PACKAGE = Regex("""\b[a-z][a-z0-9_]*(?:\.[a-zA-Z0-9_]+){2,}\b""")
    private val KEEP_PACKAGE_PREFIXES = listOf("com.kilon.", "android.", "com.android.", "java.", "javax.", "kotlin.", "kotlinx.",
        "org.json.", "moe.shizuku.", "rikka.", "dalvik.", "libcore.", "sun.", "okhttp3.", "com.google.android.")

    fun scrub(text: String): String {
        var s = NON_ASCII_WORDS.replace(text) { m -> "<text ${m.value.length}>" }
        s = PACKAGE.replace(s) { m -> if (KEEP_PACKAGE_PREFIXES.any { m.value.startsWith(it) }) m.value else "<package>" }
        return s
    }

    data class Problem(val level: String, val tag: String, val message: String, val count: Int, val lastAt: String)

    /** Warnings and errors in [log] (the app log's text), merged by tag and message shape, in order of last seen. */
    fun problems(log: String): List<Problem> {
        val byKey = LinkedHashMap<String, Problem>()
        log.lineSequence().forEach { raw ->
            val m = LINE.matchEntire(raw.trimEnd()) ?: return@forEach
            val (at, level, tag, msg) = m.destructured
            if (level != "W" && level != "E") return@forEach
            val clean = scrub(msg).take(220)
            val key = level + tag + NUMBERS.replace(clean, "#")
            val prev = byKey.remove(key)
            byKey[key] = Problem(level, tag, clean, (prev?.count ?: 0) + 1, at)
        }
        return byKey.values.toList()
    }

    fun formatProblems(list: List<Problem>, max: Int): String = if (list.isEmpty()) "none" else
        list.takeLast(max).joinToString("\n") { p -> "${p.lastAt} ${p.level}/${p.tag}: ${p.message}" + if (p.count > 1) "  ×${p.count}" else "" }

    data class Cmd(val at: Long, val verb: String, val code: String, val ms: Long, val remote: Boolean)

    /** The first word of a recorded command line (quotes removed): `launch`, `act`, `look`… */
    fun verb(cmd: String): String = cmd.trim().trimStart('"').substringBefore(' ').substringBefore('"').take(24).ifEmpty { "?" }

    fun isOk(code: String) = code.isEmpty() || code == "OK" || code == "0"

    /** `46 commands in the last 30 min (act 30, look 12, launch 4); 3 failed:` and one line per failure (newest last). */
    fun commandSummary(cmds: List<Cmd>, now: Long, fmt: (Long) -> String, maxFailures: Int = 12): String {
        if (cmds.isEmpty()) return "no commands recorded"
        val recent = cmds.filter { now - it.at <= 30 * 60_000L }
        val byVerb = recent.groupingBy { it.verb }.eachCount().entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${it.value}" }
        val failed = cmds.filter { !isOk(it.code) }
        val slow = cmds.filter { isOk(it.code) && it.ms >= 20_000 }
        return buildString {
            append("${recent.size} commands in the last 30 min" + if (byVerb.isNotEmpty()) " ($byVerb)" else "")
            append("; last command ${fmt(cmds.maxOf { it.at })}")
            append("; ${failed.size} of the last ${cmds.size} failed")
            if (slow.isNotEmpty()) append(", ${slow.size} took 20 s or more")
            failed.takeLast(maxFailures).forEach { append("\n${fmt(it.at)} ${it.verb} → ${it.code} ${it.ms}ms" + if (it.remote) " (remote)" else "") }
        }
    }
}
