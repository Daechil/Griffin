package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class LyricsSyncStatsTest {

    private val lines = listOf(LyricLine(0L, ""), LyricLine(10_000L, "zxqv one"), LyricLine(187_700L, "zxqv two"))

    @Test
    fun `the tail runs from the last line's start to the song's end`() {
        val stats = LyricsSyncStats.of(LyricsSource.LRCLIB, lines, durationMs = 200_000L, offsetMs = 500)
        assertEquals(LyricsSource.LRCLIB, stats.source)
        assertEquals(12_300L, stats.tailMs)
        assertEquals(500, stats.offsetMs)
    }

    @Test
    fun `lyrics running past the song's end read negative`() {
        assertEquals(-7_700L, LyricsSyncStats.of(null, lines, 180_000L, -1_200).tailMs)
    }

    @Test
    fun `a closing break is not the last line`() {
        val closed = lines + LyricLine(195_000L, "")
        assertEquals(12_300L, LyricsSyncStats.of(null, closed, 200_000L, 0).tailMs)
    }

    @Test
    fun `without a length, times or lyrics there is no tail`() {
        assertNull(LyricsSyncStats.of(null, lines, 0L, 0).tailMs)
        assertNull(LyricsSyncStats.of(null, listOf(LyricLine(0L, "a"), LyricLine(0L, "b")), 200_000L, 0).tailMs)
        val none = LyricsSyncStats.of(null, null, 200_000L, 0)
        assertFalse(none.hasLyrics)
        assertNull(none.tailMs)
    }

    @Test
    fun `no word of the lyrics is kept or shown`() {
        val stats = LyricsSyncStats.of(LyricsSource.LRCLIB, lines, 200_000L, 0)
        assertFalse("zxqv" in stats.toString())
    }
}
