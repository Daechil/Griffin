package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import kotlin.math.ceil

/**
 * KO: how long the playback service's lyric tick may sleep. It used to be half
 * a second flat, which showed a line up to half a second late; now it wakes as
 * the next line starts, on whichever of its surfaces turns first.
 */
object LyricTick {
    /** Never sooner than this, however close lines sit, so the tick cannot spin. */
    const val MIN_WAIT_MS = 40L

    /** Never later than this: what the tick does besides turning lines keeps its old pace. */
    const val MAX_WAIT_MS = 500L

    /** One surface's lines, and the offset it shows them with (positive: later). */
    class Track(val lines: List<LyricLine>?, val offsetMs: Int)

    /** The wait from [positionMs], in real time: a line comes sooner at a higher [speed]. */
    fun waitMs(positionMs: Long, speed: Float, vararg tracks: Track): Long {
        var next = Long.MAX_VALUE
        for (track in tracks) {
            val lyricsMs = positionMs - track.offsetMs
            for (line in track.lines.orEmpty()) {
                if (line.timeMs > lyricsMs) next = minOf(next, line.timeMs - lyricsMs)
            }
        }
        if (next == Long.MAX_VALUE || speed <= 0f) return MAX_WAIT_MS
        // Rounded up, or the tick would wake a hair before the line and find the old one.
        return ceil(next / speed.toDouble()).toLong().coerceIn(MIN_WAIT_MS, MAX_WAIT_MS)
    }
}
