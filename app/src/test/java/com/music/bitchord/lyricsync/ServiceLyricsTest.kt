package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.settings.AppSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceLyricsTest {

    private val lines = listOf(LyricLine(1_000L, "a"), LyricLine(5_000L, "b"), LyricLine(9_000L, "c"))

    @After
    fun resetOffset() {
        AppSettings.lyricsOffsetMs.value = 0
    }

    @Test
    fun `a positive offset turns the notification line that much later`() {
        AppSettings.lyricsOffsetMs.value = 1_000
        assertEquals(0, ServiceLyrics.lineIndexAt("song", lines, 5_000L))
        assertEquals(0, ServiceLyrics.lineIndexAt("song", lines, 5_999L))
        assertEquals(1, ServiceLyrics.lineIndexAt("song", lines, 6_000L))
    }

    @Test
    fun `a negative offset turns it that much earlier`() {
        AppSettings.lyricsOffsetMs.value = -1_000
        assertEquals(0, ServiceLyrics.lineIndexAt("song", lines, 3_999L))
        assertEquals(1, ServiceLyrics.lineIndexAt("song", lines, 4_000L))
    }

    @Test
    fun `plain lyrics have no line being sung, not their last one`() {
        val plain = listOf(LyricLine(0L, "a"), LyricLine(0L, "b"))
        for (position in listOf(0L, 5_000L, 400_000L)) assertEquals(-1, ServiceLyrics.lineIndexAt("song", plain, position))
        // One line at the very start does not make a synced sheet plain.
        assertEquals(0, ServiceLyrics.lineIndexAt("song", listOf(LyricLine(0L, "a"), LyricLine(5_000L, "b")), 1_000L))
    }

    @Test
    fun `without an offset the line turns at its own time, as before`() {
        for (position in 0L..10_000L step 250L) {
            assertEquals(lines.indexOfLast { it.timeMs <= position }, ServiceLyrics.lineIndexAt("song", lines, position))
        }
    }
}
