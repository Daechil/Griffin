package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord
import com.music.bitchord.data.lyrics.LyricsRepository.Result
import com.music.bitchord.data.lyrics.MIN_GAP_MS
import com.music.bitchord.data.lyrics.withoutDoubledGaps
import com.music.bitchord.data.model.VersionTimeMap
import com.music.bitchord.data.model.VersionTimeMap.Segment

/**
 * KO: words timed to a song, put on the clock of its music video.
 *
 * Every map here runs SONG TIME → VIDEO TIME. What YouTube says about a playing
 * video runs the other way, so it goes in as [VersionTimeMap.inverted].
 */
object Retime {

    private val Segment.fromEndMs get() = fromStartMs + durationMs
    private val Segment.toEndMs get() = toStartMs + durationMs

    /** A moment of the song within this stretch, held to its edges, as video time. */
    private fun Segment.at(songMs: Long): Long = toStartMs + (songMs - fromStartMs).coerceIn(0L, durationMs)

    private fun List<Segment>.holding(songMs: Long): Segment? = firstOrNull { songMs >= it.fromStartMs && songMs < it.fromEndMs }

    /**
     * The shared stretch [line] belongs to: the one it starts in, or, starting just
     * before one, the one most of it is sung in. Null when the video leaves it out.
     */
    private fun List<Segment>.homeOf(line: LyricLine): Segment? {
        holding(line.timeMs)?.let { return it }
        if (!line.hasKnownEnd) return null
        val end = line.endMs
        return firstOrNull {
            val inside = minOf(end, it.fromEndMs) - maxOf(line.timeMs, it.fromStartMs)
            inside > 0 && inside * 2 >= end - line.timeMs
        }
    }

    private fun List<Segment>.moved(line: LyricLine, home: Segment): LyricLine = line.copy(
        timeMs = home.at(line.timeMs),
        words = line.words.map { moved(it, home) },
        sungUntilMs = line.sungUntilMs?.let { home.at(it) },
        background = line.background?.let { moved(it, holding(it.timeMs) ?: home) },
    )

    /** A word is sung in one go: it stays in the stretch it starts in, and ends with it at the latest. */
    private fun List<Segment>.moved(word: LyricWord, home: Segment): LyricWord {
        val own = holding(word.startMs) ?: home
        return word.copy(
            startMs = own.at(word.startMs),
            endMs = own.at(word.endMs),
            syllables = word.syllables.map { it.copy(startMs = own.at(it.startMs), endMs = own.at(it.endMs)) },
        )
    }

    /** The stretches of the video before and between what it shares with the song, long enough to rest in. */
    private fun List<Segment>.videoOnly(): List<Pair<Long, Long>> {
        var reached = 0L
        return sortedBy { it.toStartMs }.mapNotNull { shared ->
            val alone = reached to shared.toStartMs
            reached = maxOf(reached, shared.toEndMs)
            alone.takeIf { it.second - it.first >= MIN_GAP_MS }
        }
    }

    /**
     * [lines] of the song on video time. Lines the video leaves out are gone, and a
     * stretch only the video has (talk, a scene) is a rest when it lasts [MIN_GAP_MS]
     * or more, as the instrumental breaks are.
     */
    fun songLinesOnVideoTime(lines: List<LyricLine>, songToVideo: VersionTimeMap): List<LyricLine> {
        val segments = songToVideo.segments
        val moved = lines.mapNotNull { line -> segments.homeOf(line)?.let { segments.moved(line, it) } }
            .sortedBy { it.timeMs }.toMutableList()
        for ((from, to) in segments.videoOnly()) {
            val at = moved.indexOfFirst { it.timeMs >= from }.takeIf { it >= 0 } ?: moved.size
            val before = moved.getOrNull(at - 1)?.takeUnless { it.isGap }
            // A line sung on both sides of the scene stays the current one through it.
            if (before != null && before.endMs > to) continue
            // Without an end of its own the line would be drawn as sung until the next one, scene and all.
            if (before != null && !before.hasKnownEnd) moved[at - 1] = before.copy(sungUntilMs = from)
            moved.add(at, LyricLine(from, ""))
        }
        return moved.filterIndexed { index, line ->
            val next = if (line.isGap) moved.drop(index + 1).firstOrNull { !it.isGap } else null
            next == null || next.timeMs - line.timeMs >= MIN_GAP_MS
        }.withoutDoubledGaps()
    }

    /** [result] with the song's lines on video time. Null when none are left, or they had no times to move. */
    fun songLyricsOnVideoTime(result: Result, songToVideo: VersionTimeMap): Result? {
        if (!isTimed(result.lines)) return null
        return result.copy(lines = songLinesOnVideoTime(result.lines, songToVideo)).takeIf { moved -> moved.lines.any { it.text.isNotBlank() } }
    }

    internal fun isTimed(lines: List<LyricLine>): Boolean = lines.any { it.timeMs > 0L || it.isWordSynced }
}
