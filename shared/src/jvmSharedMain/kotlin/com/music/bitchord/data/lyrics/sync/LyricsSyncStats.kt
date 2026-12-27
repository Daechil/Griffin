package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsSource

/**
 * KO: what Stats for nerds says about the lyrics on screen, to tell why they
 * run early or late. Names and times only: never a word of the lyrics.
 */
data class LyricsSyncStats(
    /** Null with [hasLyrics] set: the words came inside the file, which names no source. */
    val source: LyricsSource?,
    val hasLyrics: Boolean,
    /** How long the song goes on after its last line starts; negative when the lyrics run past its end. */
    val tailMs: Long?,
    val offsetMs: Int,
    /** How long the source says the cut it timed them to is, in seconds. */
    val statedSeconds: Double? = null,
) {
    companion object {
        const val NONE = "—"

        fun of(source: LyricsSource?, lines: List<LyricLine>?, durationMs: Long, offsetMs: Int): LyricsSyncStats {
            // Plain lyrics carry 0 on every line: they have no last time to measure from.
            val lastMs = lines.orEmpty().filter { it.text.isNotBlank() }.maxOfOrNull { it.timeMs }?.takeIf { it > 0L }
            return LyricsSyncStats(
                source = source,
                hasLyrics = !lines.isNullOrEmpty(),
                tailMs = if (lastMs != null && durationMs > 0L) durationMs - lastMs else null,
                offsetMs = offsetMs,
                statedSeconds = LyricsFit.statedSeconds(lines),
            )
        }
    }
}
