package com.kilon.agentvscreen.core

/**
 * 2.0.4-beta6 (report: Galaxy S20, Android 13): the picture feed of the background screen can go dead while the
 * screen itself keeps working. Taps land and the accessibility tree lists the page, but every frame (preview, `look`,
 * screenshots) is one flat colour until `release` rebuilds the screen, which loses the page.
 *
 * The rule here is plain so it can be tested without a phone: the picture has been one flat colour for [STUCK_MS]
 * while accessibility still reads at least [MIN_TEXTS] texts on the same screen. Then the capture surface is handed
 * to the display again ([VScreenDisplay.reattachSurface]): first as is ([Step.SOFT]), then detached and given back
 * ([Step.HARD], a short park), at most [MAX_TRIES] times, [RETRY_MS] apart. The screen is never rebuilt here, so
 * the app keeps its page. A picture with content again ends the episode.
 */
object PictureFeed {
    const val STUCK_MS = 20_000L
    const val MIN_TEXTS = 3
    const val RETRY_MS = 30_000L
    const val MAX_TRIES = 3

    enum class Step { NONE, SOFT, HARD, GAVE_UP }

    /** One stretch of a flat picture over a screen that has content. */
    class Episode(val sinceMs: Long) {
        @Volatile var tries = 0
        @Volatile var lastTryAtMs = 0L
    }

    /** Is the picture feed stuck: flat for long enough while accessibility sees a page? */
    fun stuck(blankMs: Long?, a11yTexts: Int): Boolean = blankMs != null && blankMs >= STUCK_MS && a11yTexts >= MIN_TEXTS

    /** What to do now in an episode that already had [tries] tries, the last one [sinceLastTryMs] ago. */
    fun next(tries: Int, sinceLastTryMs: Long): Step = when {
        tries >= MAX_TRIES -> Step.GAVE_UP
        tries > 0 && sinceLastTryMs < RETRY_MS -> Step.NONE
        tries == 0 -> Step.SOFT
        else -> Step.HARD
    }

    /** Process-wide counts for diagnostics: reconnects tried, and how many brought the picture back. */
    @Volatile var reattaches = 0
    @Volatile var recoveries = 0
}
