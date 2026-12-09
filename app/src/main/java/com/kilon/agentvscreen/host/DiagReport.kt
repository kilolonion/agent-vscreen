package com.kilon.agentvscreen.host

/**
 * 2.0.4 (issue #100, rainbow: 不要让用户反馈这么无意义的日志): the diagnostics as named sections.
 *
 * Before, the GitHub summary was "the lines up to the first blank line": the version, a raw liveness JSON and the
 * setup checklist, the same for every problem, with nothing about the problem itself. Now every section has
 *  - [DiagSection.brief]: what goes in the public summary: only what is unusual, one readable line where possible;
 *  - [DiagSection.full]: the whole section, for the copied report;
 *  - [DiagSection.topics]: the kinds of problem it helps with.
 * The summary for a [FeedbackTopic] is the sections of that topic, in order, briefs only, cut to fit an issue URL.
 */
enum class FeedbackTopic(val key: String) {
    /** Battery drain, heat, the phone slowing down. */
    POWER("power"),
    /** Taps, swipes, typing or reading the screen did not do what was asked. */
    ACTION("action"),
    /** The agent cannot connect, pairing, public channels, Shizuku / root. */
    CONNECT("connect"),
    /** The app closed, froze or stopped by itself. */
    CRASH("crash"),
    OTHER("other");

    companion object {
        val ALL: Set<FeedbackTopic> = values().toSet()
        fun of(key: String?): FeedbackTopic = values().firstOrNull { it.key == key } ?: OTHER
    }
}

/** A report is a passive snapshot unless the caller explicitly asks to rerun the OCR test. */
data class DiagRequest(val topic: FeedbackTopic? = null, val rerunOcr: Boolean = false) {
    init { require(topic == null || !rerunOcr) }

    fun includes(topics: Set<FeedbackTopic>): Boolean = topic == null || topic in topics

    fun <T> ocr(cached: () -> T, rerun: () -> T): T? =
        when {
            !includes(RECOGNITION) -> null
            rerunOcr -> rerun()
            else -> cached()
        }

    companion object {
        val RECOGNITION = setOf(FeedbackTopic.ACTION, FeedbackTopic.CRASH, FeedbackTopic.OTHER)
    }
}

data class DiagSection(
    val key: String,
    val title: String,
    val full: String,
    val brief: String? = full,
    val topics: Set<FeedbackTopic> = FeedbackTopic.ALL,
)

class DiagReport(val sections: List<DiagSection>) {
    /** The detailed sections collected for this request, for copy / share / `vscreen diag`. */
    val full: String get() = sections.joinToString("\n\n") { s -> if (s.title.isEmpty()) s.full.trimEnd() else "${s.title}:\n${s.full.trimEnd()}" } + "\n"

    /** The sections that help with [topic], briefs only, at most [max] characters (whole sections are dropped from the end first). */
    fun summary(topic: FeedbackTopic, max: Int = 5_000): String {
        val parts = sections.filter { topic in it.topics }.mapNotNull { s ->
            val b = s.brief?.trimEnd()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            if (s.title.isEmpty()) b else "${s.title}: " + (if ('\n' in b) "\n" + b.prependIndent("  ") else b)
        }
        val out = StringBuilder()
        for (p in parts) {
            if (out.length + p.length + 1 > max) {
                if (out.isEmpty()) out.append(p.take(max))
                break
            }
            if (out.isNotEmpty()) out.append('\n')
            out.append(p)
        }
        return out.toString()
    }

    operator fun plus(other: DiagReport) = DiagReport(sections + other.sections)
}
