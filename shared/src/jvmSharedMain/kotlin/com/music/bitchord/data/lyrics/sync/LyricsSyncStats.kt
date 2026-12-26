package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsSource
import java.util.Locale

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
) {
    val tailText: String get() = tailMs?.let(::signedSeconds) ?: NONE
    val offsetText: String get() = signedSeconds(offsetMs.toLong())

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
            )
        }

        /** "+1.5s", to a tenth; what rounds to nothing is "+0.0s", never "-0.0s". */
        fun signedSeconds(ms: Long): String {
            val tenths = Math.round(ms / 100.0)
            return String.format(Locale.ROOT, "%+.1fs", tenths / 10.0)
        }
    }
}
