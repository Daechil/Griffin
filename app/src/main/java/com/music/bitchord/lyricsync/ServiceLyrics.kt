package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.lockscreen.NowPlayingLyrics

/**
 * KO: which lyrics, and which of their lines, the playback service puts on the
 * notification, the lock screen's media card and the Bluetooth title. Kept out
 * of the service so it can be tested.
 */
object ServiceLyrics {

    /** What the service's own lookup settled on. [source] is null for words from inside the file. */
    data class Found(val lines: List<LyricLine>?, val source: LyricsSource?)

    /**
     * The file's words against a source's: whichever is synced, the file's
     * first, since a line that follows the song is all these surfaces show.
     */
    fun pick(embedded: List<LyricLine>?, found: LyricsRepository.Result?): Found {
        val sourceWins = embedded == null ||
            (!EmbeddedLyrics.isSynced(embedded) && found != null && EmbeddedLyrics.isSynced(found.lines))
        return if (sourceWins) Found(found?.lines, found?.source) else Found(embedded, null)
    }

    /**
     * The lines to follow for [videoId]: the ones the player is showing, so
     * every surface reads the same, and [serviceLines] while it shows none.
     * Plain lyrics on the player give way too: with no times to follow, they
     * would leave the notification stuck on one line.
     */
    fun linesFor(videoId: String?, serviceLines: List<LyricLine>?): List<LyricLine>? {
        val shown = NowPlayingLyrics.current.value?.takeIf { it.videoId == videoId }?.lines
        return shown?.takeIf(EmbeddedLyrics::isSynced) ?: serviceLines ?: shown
    }

    /**
     * The line being sung at [positionMs], by its place in [lines]; -1 before
     * the first. [videoId]'s sync value counts: positive shows the words later.
     */
    fun lineIndexAt(videoId: String?, lines: List<LyricLine>, positionMs: Long): Int {
        if ((lines as? com.music.bitchord.data.lyrics.sync.LyricsFit.DoubtedLines)?.timed == false) return -1 // no line is known to be sung now
        val lyricsMs = positionMs - LyricsSync.offsetMs(videoId, lines)
        return lines.indexOfLast { it.timeMs <= lyricsMs }
    }
}
