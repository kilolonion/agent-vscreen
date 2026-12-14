package com.kilon.agentvscreen.core

/**
 * 2.0.4-beta6 (report: Galaxy S20, Android 13): the picture feed of the background screen can go dead while the
 * screen itself keeps working. Taps land and the accessibility tree lists the page, but every frame (preview, `look`,
 * screenshots) is one flat colour until `release` rebuilds the screen, which loses the page.
 *
 * The rule here is plain so it can be tested without a phone: the picture has been one flat colour for [STUCK_MS]
 * while accessibility still reads at least [MIN_TEXTS] texts on the same screen. Then the capture surface is handed
 * to the display again ([VScreenDisplay.reattachSurface]), at most [MAX_TRIES] times, [RETRY_MS] apart. The screen is
 * never rebuilt here, so the app keeps its page. A picture with content again ends the episode.
 *
 * 2.0.4-beta7: a page that forbids screenshots (FLAG_SECURE: banking, payment, password pages) shows the same thing,
 * black in every capture while accessibility reads it, and it is far more common than a dead feed. So:
 * - such a page is looked up ([secureWindowIn]) and is not a fault: nothing is reconnected or reported;
 * - only the soft step runs by itself, and only where the app does not notice it ([next]); detaching the surface
 *   turns the screen off and on, which pauses and resumes the app, so it is done only when asked
 *   (`fix picture_stuck`).
 */
object PictureFeed {
    const val STUCK_MS = 20_000L
    const val MIN_TEXTS = 3
    const val RETRY_MS = 30_000L
    const val MAX_TRIES = 3

    /** NONE: nothing now; SOFT: hand the same surface over again; GAVE_UP: no more tries by itself. */
    enum class Step { NONE, SOFT, GAVE_UP }

    /** One stretch of a flat picture over a screen that has content. */
    class Episode(val sinceMs: Long) {
        @Volatile var tries = 0
        @Volatile var lastTryAtMs = 0L
    }

    /** Is the picture feed stuck: flat for long enough while accessibility sees a page that does not forbid capture? */
    fun stuck(blankMs: Long?, a11yTexts: Int, secure: Boolean = false): Boolean =
        !secure && blankMs != null && blankMs >= STUCK_MS && a11yTexts >= MIN_TEXTS

    /**
     * The step to take by itself in an episode that already had [tries] tries, the last one [sinceLastTryMs] ago.
     * [silent]: the soft step goes unnoticed by the app. That holds on a screen the screen service owns (the same
     * surface is handed over again); on one the app owns, any reattach detaches the surface first, so nothing runs.
     */
    fun next(tries: Int, sinceLastTryMs: Long, silent: Boolean): Step = when {
        !silent -> Step.NONE
        tries >= MAX_TRIES -> Step.GAVE_UP
        tries > 0 && sinceLastTryMs < RETRY_MS -> Step.NONE
        else -> Step.SOFT
    }

    /**
     * Pure, for tests: in a `dumpsys window windows` dump, is a visible window on [displayId] marked SECURE (its app
     * forbids screenshots and recordings, so every capture shows it black)?
     */
    fun secureWindowIn(dump: String, displayId: Int): Boolean {
        val id = displayId.toString()
        var onDisplay = false
        var secure = false
        var visible = false
        for (raw in dump.lineSequence()) {
            val t = raw.trim()
            if (t.startsWith("Window #")) {
                if (onDisplay && secure && visible) return true
                onDisplay = false; secure = false; visible = false
                continue
            }
            when {
                t.startsWith("mDisplayId=") -> onDisplay = t.removePrefix("mDisplayId=").takeWhile { it.isDigit() } == id
                t.startsWith("mViewVisibility=") -> visible = t.removePrefix("mViewVisibility=").substringBefore(' ') == "0x0"
            }
            // The flags are on a line of their own ("fl=A B C") or, on older systems, inside the mAttrs line.
            val fl = when {
                t.startsWith("fl=") -> t.removePrefix("fl=")
                " fl=" in t -> t.substringAfter(" fl=")
                else -> null
            }
            if (fl != null && fl.split(' ').any { it.trimEnd('}') == "SECURE" }) secure = true
        }
        return onDisplay && secure && visible
    }

    /** Process-wide counts for diagnostics: reconnects tried, and how many brought the picture back. */
    @Volatile var reattaches = 0
    @Volatile var recoveries = 0
}
