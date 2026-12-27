package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord
import com.music.bitchord.data.lyrics.LyricsRepository.Result
import com.music.bitchord.data.lyrics.LyricsSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LyricsFitTest {

    private val song = 200_000L

    private fun result(lastMs: Long, source: LyricsSource = LyricsSource.LRCLIB) =
        Result(source, listOf(LyricLine(1_000L, "one"), LyricLine(lastMs, "last")))

    private fun suspect(lastMs: Long, durationMs: Long = song, source: LyricsSource = LyricsSource.LRCLIB) =
        LyricsFit.judged(result(lastMs, source), durationMs).timingSuspect

    @Test
    fun `a last line more than two seconds past the end is doubted, two seconds is not`() {
        assertFalse(suspect(202_000L))
        assertTrue(suspect(202_001L))
    }

    @Test
    fun `an unknown length says nothing against the words`() {
        assertFalse(suspect(900_000L, durationMs = 0L))
    }

    @Test
    fun `sources asked by the playing video's id are never doubted`() {
        assertFalse(suspect(900_000L, source = LyricsSource.YOUTUBE_TRANSCRIPT))
        assertFalse(suspect(900_000L, source = LyricsSource.YOUTUBE_MUSIC))
    }

    @Test
    fun `plain lyrics and a trailing rest are not doubted`() {
        assertFalse(LyricsFit.judged(Result(LyricsSource.GENIUS, listOf(LyricLine(0L, "a"), LyricLine(0L, "b"))), song).timingSuspect)
        assertFalse(LyricsFit.judged(Result(LyricsSource.LRCLIB, listOf(LyricLine(1_000L, "a"), LyricLine(300_000L, ""))), song).timingSuspect)
    }

    // ---- Words that break off as the song starts ----------------------------------

    private fun sung(startMs: Long, endMs: Long) = LyricLine(startMs, "word", listOf(LyricWord(startMs, endMs, "word")))

    private fun spread(count: Int, untilMs: Long) = List(count) { sung(it * untilMs / count, (it + 1) * untilMs / count) }

    private val broken = listOf(sung(0L, 280L), sung(280L, 371L))

    private fun doubted(lines: List<LyricLine>, durationMs: Long, source: LyricsSource = LyricsSource.BETTER_LYRICS_PORTATO) =
        LyricsFit.judged(Result(source, lines), durationMs).timingSuspect

    @Test
    fun `two lines over after 0,37 s of a 214 s song are doubted`() {
        assertTrue(doubted(broken, 214_000L))
        assertTrue(doubted(listOf(LyricLine(0L, "one"), LyricLine(280L, "two")), 214_000L)) // timed by the line
        assertTrue(doubted(broken + LyricLine(371L, ""), 214_000L)) // a break is no line
    }

    @Test
    fun `they are told apart by exactly 3 s, 3 lines and a 90 s song`() {
        assertTrue(doubted(listOf(sung(0L, 1_000L), sung(1_000L, 3_000L)), 90_000L))
        assertFalse(doubted(listOf(sung(0L, 1_000L), sung(1_000L, 3_001L)), 90_000L))
        assertFalse(doubted(listOf(sung(0L, 1_000L), sung(1_000L, 3_000L)), 89_999L))
        assertTrue(doubted(spread(3, 3_000L), 90_000L))
        assertFalse(doubted(spread(4, 3_000L), 90_000L))
    }

    @Test
    fun `a short interlude, a long ending and one word called out are not doubted`() {
        assertFalse(doubted(spread(4, 30_000L), 35_000L))
        assertFalse(doubted(listOf(sung(0L, 900L), sung(1_000L, 2_000L)), 35_000L))
        assertFalse(doubted(spread(15, 60_000L), 240_000L))
        assertFalse(doubted(spread(2, 12_000L), 240_000L))
        assertFalse(doubted(listOf(sung(200L, 800L)), 214_000L))
        assertFalse(doubted(emptyList(), 214_000L))
    }

    @Test
    fun `broken words are not judged without a length, nor when the playing video gave them`() {
        assertFalse(doubted(broken, 0L))
        assertFalse(doubted(broken, 214_000L, LyricsSource.YOUTUBE_TRANSCRIPT))
        assertFalse(doubted(broken, 214_000L, LyricsSource.YOUTUBE_MUSIC))
    }

    @Test
    fun `the mark is all a judgement changes`() {
        val found = result(300_000L)
        assertEquals(found.copy(timingSuspect = true), LyricsFit.judged(found, song))
        val right = result(100_000L)
        assertSame(right, LyricsFit.judged(right, song))
    }

    @Test
    fun `a screen gets doubtful words without a single time, and the original keeps them all`() {
        val word = LyricWord(1_000L, 2_000L, "one")
        val lines = listOf(
            LyricLine(0L, ""),
            LyricLine(1_000L, "one", listOf(word), sungUntilMs = 2_000L, background = LyricLine(1_500L, "(ooh)", listOf(word))),
            LyricLine(300_000L, "last"),
        )
        val found = Result(LyricsSource.LRCLIB, lines, timingSuspect = true)
        val shown = LyricsFit.forDisplay(found)
        assertEquals(listOf(LyricLine(0L, "one", background = LyricLine(0L, "(ooh)")), LyricLine(0L, "last")), shown.lines.toList())
        assertFalse((shown.lines as LyricsFit.DoubtedLines).timed)
        assertEquals(LyricsSource.LRCLIB, shown.source)
        // Untouched, down to the word.
        assertSame(lines, found.lines)
        assertEquals(1_000L, found.lines[1].words.single().startMs)
        assertEquals(300_000L, found.lines[2].timeMs)
    }

    @Test
    fun `a source picked by hand keeps its times and only gains the notice`() {
        val found = result(300_000L).copy(timingSuspect = true)
        val shown = LyricsFit.asPicked(found)
        assertEquals(found.lines, shown.lines.toList())
        assertTrue((shown.lines as LyricsFit.DoubtedLines).timed)
    }

    @Test
    fun `lyrics nobody doubts are shown as they are`() {
        val found = result(100_000L)
        assertSame(found, LyricsFit.forDisplay(found))
        assertSame(found, LyricsFit.asPicked(found))
    }

    @Test
    fun `a length in milliseconds is as near as the same one in seconds`() {
        assertEquals(1.0, LyricsFit.secondsApart(201, 200.0))
        assertEquals(1.0, LyricsFit.secondsApart(201_000, 200.0))
        assertEquals(0.0, LyricsFit.secondsApart(null, 200.0))
    }

    @Test
    fun `doubtful answers are settled for in the listener's order, the first name's first`() {
        val told = mutableListOf<Pair<LyricsSource, Result?>>()
        val doubted = LyricsFit.Doubted { source, result -> told += source to result }
        val kugou = result(300_000L, LyricsSource.KUGOU).copy(timingSuspect = true)
        val lrclib = result(300_000L, LyricsSource.LRCLIB).copy(timingSuspect = true)
        doubted(LyricsSource.LRCLIB, lrclib)
        doubted(LyricsSource.KUGOU, kugou)
        doubted(LyricsSource.UNISON, null)
        assertSame(kugou, doubted.best(LyricsSource.entries))
        assertSame(lrclib, doubted.best(listOf(LyricsSource.LRCLIB)))
        // Another name: a miss does not take back what the first one found, nor does doubt outrank it.
        val unison = result(300_000L, LyricsSource.UNISON).copy(timingSuspect = true)
        doubted(LyricsSource.KUGOU, null)
        doubted(LyricsSource.UNISON, unison)
        assertSame(kugou, doubted.best(LyricsSource.entries))
        assertEquals(listOf(LyricsSource.KUGOU to kugou, LyricsSource.UNISON to unison), told.takeLast(2))
    }

    @Test
    fun `nothing doubtful, nothing to settle for`() {
        val doubted = LyricsFit.Doubted(null)
        doubted(LyricsSource.LRCLIB, result(100_000L))
        doubted(LyricsSource.KUGOU, null)
        assertNull(doubted.best(LyricsSource.entries))
    }
}
