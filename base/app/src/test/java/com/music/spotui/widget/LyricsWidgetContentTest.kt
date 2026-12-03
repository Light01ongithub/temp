package com.music.spotui.widget

import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsWidgetContentTest {
    private val strings = LyricsWidgetStrings(
        emptyHint = "Play a song",
        loading = "Loading...",
        notFound = "No lyrics",
        adPlaying = "Advertisement",
        instrumental = "Instrumental",
        unsynced = "Unsynced",
    )

    @Test fun adStateTakesPriority() {
        val result = LyricsWidgetContent.resolve(
            title = "Song",
            isAd = true,
            lyrics = Lyrics(listOf(LyricLine(1_000, "Hello")), synced = true),
            lyricsFinished = true,
            positionMs = 1_500,
            strings = strings,
        )
        assertNull(result.previous)
        assertEquals("Advertisement", result.current)
        assertNull(result.next)
        assertNull(result.nextChangeDelayMs)
    }

    @Test fun emptyTitleShowsEmptyHint() {
        val result = LyricsWidgetContent.resolve(
            title = "",
            isAd = false,
            lyrics = null,
            lyricsFinished = false,
            positionMs = 0,
            strings = strings,
        )
        assertEquals("Play a song", result.current)
        assertNull(result.nextChangeDelayMs)
    }

    @Test fun nullLyricsShowsLoadingUntilFinished() {
        val loading = LyricsWidgetContent.resolve("Song", false, null, lyricsFinished = false, 0, strings)
        assertEquals("Loading...", loading.current)

        val missing = LyricsWidgetContent.resolve("Song", false, null, lyricsFinished = true, 0, strings)
        assertEquals("No lyrics", missing.current)
    }

    @Test fun unsyncedLyricsShowOpeningLinesWithoutTimer() {
        val lyrics = Lyrics(
            lines = listOf(LyricLine(0, "First line"), LyricLine(0, "Second line"), LyricLine(0, "Third line")),
            synced = false,
        )
        val result = LyricsWidgetContent.resolve("Song", false, lyrics, lyricsFinished = true, 12_000, strings)
        assertEquals("Unsynced", result.previous)
        assertEquals("First line", result.current)
        assertEquals("Second line", result.next)
        assertNull(result.nextChangeDelayMs)
    }

    @Test fun syncedLyricsTrackIntroMiddleGapAndOutro() {
        val lyrics = Lyrics(
            lines = listOf(
                LyricLine(2_000, "Line one"),
                LyricLine(5_000, "Line two"),
                LyricLine(7_000, ""),
                LyricLine(10_000, "Line three"),
            ),
            synced = true,
        )

        val intro = LyricsWidgetContent.resolve("Song", false, lyrics, true, 500, strings)
        assertNull(intro.previous)
        assertEquals("Instrumental", intro.current)
        assertEquals("Line one", intro.next)
        assertEquals(1_500L, intro.nextChangeDelayMs)

        val middle = LyricsWidgetContent.resolve("Song", false, lyrics, true, 5_500, strings)
        assertEquals("Line one", middle.previous)
        assertEquals("Line two", middle.current)
        assertEquals("Line three", middle.next)
        assertEquals(1_500L, middle.nextChangeDelayMs)

        val gap = LyricsWidgetContent.resolve("Song", false, lyrics, true, 8_000, strings)
        assertEquals("Line two", gap.previous)
        assertEquals("Instrumental", gap.current)
        assertEquals("Line three", gap.next)
        assertEquals(2_000L, gap.nextChangeDelayMs)

        val outro = LyricsWidgetContent.resolve("Song", false, lyrics, true, 12_000, strings)
        assertEquals("Line two", outro.previous)
        assertEquals("Line three", outro.current)
        assertNull(outro.next)
        assertNull(outro.nextChangeDelayMs)
    }

    @Test fun duplicateTimestampsSkipToNextFutureLine() {
        val lyrics = Lyrics(
            lines = listOf(
                LyricLine(1_000, "First"),
                LyricLine(1_000, "Duplicate"),
                LyricLine(3_000, "Next"),
            ),
            synced = true,
        )
        val result = LyricsWidgetContent.resolve("Song", false, lyrics, true, 1_000, strings)
        assertEquals("Duplicate", result.current)
        assertEquals("Next", result.next)
        assertEquals(2_000L, result.nextChangeDelayMs)
    }
}
