package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricAlignment
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricSyllable
import com.music.bitchord.data.lyrics.LyricWord
import com.music.bitchord.data.lyrics.LyricsRepository.Result
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.VersionTimeMap
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The same cases as the PC app's retime.test.ts, so both move the same lines to the same places. */
class RetimeTest {

    private fun s(seconds: Number): Long = (seconds.toDouble() * 1000).roundToLong()

    /** Song time → video time: song start, video start, length, in seconds. */
    private fun songToVideo(vararg segments: Triple<Number, Number, Number>) =
        VersionTimeMap(segments.map { (from, to, length) -> VersionTimeMap.Segment(s(from), s(to), s(length)) })

    private fun line(at: Number, text: String) = LyricLine(s(at), text)
    private fun word(text: String, start: Number, end: Number) = LyricWord(s(start), s(end), text)
    private fun starts(lines: List<LyricLine>) = lines.map { it.timeMs / 1000.0 to it.text }
    private fun move(lines: List<LyricLine>, map: VersionTimeMap) = Retime.songLinesOnVideoTime(lines, map)

    @Test
    fun `song time to video time - 12 s of talk first puts the first line 12 s later, after a rest`() {
        val moved = move(listOf(line(1, "one"), line(5, "two")), songToVideo(Triple(0, 12, 200)))
        assertEquals(listOf(0.0 to "", 13.0 to "one", 17.0 to "two"), starts(moved))
    }

    @Test
    fun `song time to video time - YouTube's own map runs video to song, so it goes in inverted`() {
        val fromYouTube = VersionTimeMap(listOf(VersionTimeMap.Segment(fromStartMs = 12_000, toStartMs = 0, durationMs = 200_000)))
        val lines = listOf(line(20, "one"))
        assertEquals(32.0 to "one", starts(move(lines, fromYouTube.inverted())).last())
        // Put in as it came it would move the words the wrong way.
        assertEquals(8.0 to "one", starts(move(lines, fromYouTube)).last())
    }

    @Test
    fun `song time to video time - a scene in the middle rests the words and shifts what follows`() {
        val moved = move(listOf(line(10, "one"), line(50, "two"), line(70, "three")), songToVideo(Triple(0, 0, 60), Triple(60, 85, 100)))
        assertEquals(listOf(10.0 to "one", 50.0 to "two", 60.0 to "", 95.0 to "three"), starts(moved))
        // The line before the scene ends with it, or it would be drawn as sung through it.
        assertEquals(s(60), moved[1].sungUntilMs)
    }

    @Test
    fun `song time to video time - lines of a stretch the video leaves out are gone`() {
        val moved = move(
            listOf(line(10, "one"), line(45, "cut"), line(59.9, "cut too"), line(60, "two")),
            songToVideo(Triple(0, 0, 40), Triple(60, 40, 100)),
        )
        assertEquals(listOf(10.0 to "one", 40.0 to "two"), starts(moved))
    }

    @Test
    fun `song time to video time - talk, a scene and a cut together, words included`() {
        val moved = move(
            listOf(
                line(3, "a b").copy(words = listOf(word("a", 3, 3.5), word("b", 3.5, 4.25))),
                line(50, "c").copy(words = listOf(word("c", 50, 51))),
                line(90, "cut").copy(words = listOf(word("cut", 90, 91))),
                line(101, "d").copy(words = listOf(word("d", 101, 102))),
            ),
            songToVideo(Triple(0, 12, 48), Triple(48, 80, 32), Triple(100, 112, 80)),
        )
        assertEquals(listOf(0.0 to "", 15.0 to "a b", 60.0 to "", 82.0 to "c", 113.0 to "d"), starts(moved))
        assertEquals(listOf(word("a", 15, 15.5), word("b", 15.5, 16.25)), moved[1].words)
        assertEquals(listOf(word("d", 113, 114)), moved[4].words)
    }

    @Test
    fun `song time to video time - rests only for a video-only stretch of 4 s or more`() {
        fun scene(length: Number) = move(
            listOf(line(1, "one"), line(60, "two")),
            songToVideo(Triple(0, 0, 30), Triple(30, 30 + length.toDouble(), 100)),
        ).count { it.isGap }
        assertEquals(0, scene(3.999))
        assertEquals(1, scene(4))
        fun intro(length: Number) = move(listOf(line(0, "one")), songToVideo(Triple(0, length, 100))).count { it.isGap }
        assertEquals(0, intro(3.999))
        assertEquals(1, intro(4))
    }

    @Test
    fun `song time to video time - syllables and the answering vocal move with their words`() {
        val moved = move(
            listOf(
                LyricLine(
                    s(5), "enough",
                    words = listOf(LyricWord(s(5), s(6), "enough", listOf(LyricSyllable(s(5), s(5.4), 0, 1), LyricSyllable(s(5.4), s(6), 1, 6)))),
                    background = line(6, "(ooh)").copy(words = listOf(word("(ooh)", 6, 7))),
                    alignment = LyricAlignment.End,
                ),
            ),
            songToVideo(Triple(0, 2, 100)),
        ).single()
        assertEquals(listOf(7_000L to 7_400L, 7_400L to 8_000L), moved.words.single().syllables.map { it.startMs to it.endMs })
        assertEquals(line(8, "(ooh)").copy(words = listOf(word("(ooh)", 8, 9))), moved.background)
        assertEquals(LyricAlignment.End, moved.alignment)
    }

    @Test
    fun `song time to video time - a scene in mid-line is sung around, with no rest inside the line`() {
        val moved = move(
            listOf(line(58, "a b").copy(words = listOf(word("a", 58, 61), word("b", 61, 62)))),
            songToVideo(Triple(0, 0, 60), Triple(60, 80, 100)),
        )
        assertEquals(listOf(58.0 to "a b"), starts(moved))
        assertEquals(listOf(word("a", 58, 60), word("b", 81, 82)), moved.single().words)
    }

    @Test
    fun `song time to video time - a line started just before a stretch stays when most of it is sung inside`() {
        fun at(start: Number, end: Number) =
            move(listOf(line(start, "x").copy(sungUntilMs = s(end))), songToVideo(Triple(60, 10, 100))).filterNot { it.isGap }
        assertEquals(listOf(line(10, "x").copy(sungUntilMs = s(13))), at(59, 63))
        assertEquals(emptyList(), at(57, 61))
    }

    @Test
    fun `song time to video time - the song's own rests move too, short ones go, and none doubles`() {
        val lines = listOf(line(0, ""), line(6, "one").copy(sungUntilMs = s(8)), line(8, ""), line(20, "two"))
        assertEquals(listOf(0.0 to "", 18.0 to "one", 20.0 to "", 32.0 to "two"), starts(move(lines, songToVideo(Triple(0, 12, 100)))))
        assertEquals(listOf(0.0 to "", 6.0 to "one", 11.0 to "two"), starts(move(lines, songToVideo(Triple(0, 0, 10), Triple(19, 10, 100)))))
    }

    @Test
    fun `song time to video time - the lines given are left alone`() {
        fun lines() = listOf(line(1, "one").copy(words = listOf(word("one", 1, 2))), line(30, "two"))
        val given = lines()
        move(given, songToVideo(Triple(0, 12, 20), Triple(20, 60, 100)))
        assertEquals(lines(), given)
    }

    @Test
    fun `song time to video time - a result keeps its source, and is null without words or times to move`() {
        val found = Result(LyricsSource.LRC_RED, listOf(line(1, "one")))
        val moved = Retime.songLyricsOnVideoTime(found, songToVideo(Triple(0, 12, 200)))
        assertEquals(LyricsSource.LRC_RED, moved?.source)
        assertEquals(13_000L, moved?.lines?.last()?.timeMs)
        assertNull(Retime.songLyricsOnVideoTime(found, songToVideo(Triple(100, 0, 50))))
        assertNull(Retime.songLyricsOnVideoTime(Result(LyricsSource.GENIUS, listOf(line(0, "plain"))), songToVideo(Triple(0, 12, 200))))
    }
}
