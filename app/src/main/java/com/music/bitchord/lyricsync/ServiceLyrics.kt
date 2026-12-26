package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.settings.AppSettings

/**
 * KO: which lyric line the playback service puts on the notification and the
 * lock screen's media card. Kept out of the service so it can be tested.
 */
object ServiceLyrics {

    /**
     * The line being sung at [positionMs], by its place in [lines]; -1 before
     * the first. The player's offset counts: positive shows the words later.
     */
    fun lineIndexAt(lines: List<LyricLine>, positionMs: Long): Int {
        val lyricsMs = positionMs - AppSettings.lyricsOffsetMs.value
        return lines.indexOfLast { it.timeMs <= lyricsMs }
    }
}
