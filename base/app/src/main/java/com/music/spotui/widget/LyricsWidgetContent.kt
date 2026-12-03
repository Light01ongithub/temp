package com.music.spotui.widget

import com.music.spotui.data.entity.Lyrics

/** Localized fallback labels rendered by [LyricsWidgetContent] when no synced line is shown. */
data class LyricsWidgetStrings(
    val emptyHint: String,
    val loading: String,
    val notFound: String,
    val adPlaying: String,
    val instrumental: String,
    val unsynced: String,
)

/** Three-line window rendered inside the lyrics home-screen widget. */
data class LyricsWidgetLines(
    val previous: String?,
    val current: String,
    val next: String?,
    /** Milliseconds until the next synced line starts, or null when no timer tick is needed. */
    val nextChangeDelayMs: Long?,
)

/**
 * Pure resolution of the visible lyric window for [LyricsWidget].
 * Kept free of Android framework types so timing and fallback cases run in JVM unit tests.
 */
object LyricsWidgetContent {
    private const val MIN_DELAY_MS = 50L

    fun resolve(
        title: String,
        isAd: Boolean,
        lyrics: Lyrics?,
        lyricsFinished: Boolean,
        positionMs: Long,
        strings: LyricsWidgetStrings,
    ): LyricsWidgetLines {
        if (isAd) {
            return LyricsWidgetLines(previous = null, current = strings.adPlaying, next = null, nextChangeDelayMs = null)
        }
        if (title.isBlank()) {
            return LyricsWidgetLines(previous = null, current = strings.emptyHint, next = null, nextChangeDelayMs = null)
        }
        if (lyrics == null) {
            val text = if (lyricsFinished) strings.notFound else strings.loading
            return LyricsWidgetLines(previous = null, current = text, next = null, nextChangeDelayMs = null)
        }
        val lines = lyrics.lines
        if (lines.none { it.text.isNotBlank() }) {
            return LyricsWidgetLines(previous = null, current = strings.notFound, next = null, nextChangeDelayMs = null)
        }

        val isSynced = lyrics.synced && lines.any { it.timeMs > 0L }
        if (!isSynced) {
            val nonBlank = lines.mapNotNull { line -> line.text.trim().takeIf { it.isNotEmpty() } }
            return LyricsWidgetLines(
                previous = strings.unsynced,
                current = nonBlank.first(),
                next = nonBlank.getOrNull(1),
                nextChangeDelayMs = null,
            )
        }

        val pos = positionMs.coerceAtLeast(0L)
        val idx = lines.indexOfLast { it.timeMs <= pos }
        val prevText: String?
        val currText: String
        val nextText: String?

        if (idx < 0) {
            prevText = null
            currText = strings.instrumental
            nextText = lines.firstOrNull { it.text.isNotBlank() }?.text?.trim()
        } else {
            val active = lines[idx].text.trim()
            prevText = lines.subList(0, idx).lastOrNull { it.text.isNotBlank() }?.text?.trim()
            currText = active.ifEmpty { strings.instrumental }
            nextText = lines.drop(idx + 1).firstOrNull { it.text.isNotBlank() }?.text?.trim()
        }

        val nextTimeMs = lines.drop((idx + 1).coerceAtLeast(0)).firstOrNull { it.timeMs > pos }?.timeMs
        val delayMs = nextTimeMs?.let { (it - pos).coerceAtLeast(MIN_DELAY_MS) }
        return LyricsWidgetLines(
            previous = prevText,
            current = currText,
            next = nextText,
            nextChangeDelayMs = delayMs,
        )
    }
}
