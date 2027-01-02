package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.lyrics.lookAgainOnline
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.lockscreen.NowPlayingLyrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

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
     * [look]s [song]'s lyrics up by its length, and again once there is internet: see [lookAgainOnline].
     *
     * The length arrives a beat after the track does. Sources match a
     * recording by it, and without it this lookup could land on another
     * version than the player's — or on lyrics with no timing at all,
     * which left the floating bar stuck on one line. So it is waited for,
     * a few seconds at most, as the player waits for it; the catalogue's
     * stands in after that. Read at each look: a song started with no
     * internet has none until there is some.
     */
    suspend fun lookUp(online: StateFlow<Boolean>, song: Song, playerMs: () -> Long?, look: suspend (Long) -> Boolean) =
        lookAgainOnline(online) {
            var lengthMs = playerMs()?.takeIf { it > 0 } ?: 0L
            var waited = 0L
            while (song.localUri == null && lengthMs <= 0L && waited < LENGTH_WAIT_MS) {
                delay(250L)
                waited += 250L
                lengthMs = playerMs()?.takeIf { it > 0 } ?: 0L
            }
            look(if (lengthMs > 0L) lengthMs else song.durationMillis())
        }

    /** How long [lookUp] waits for the track's length. */
    private const val LENGTH_WAIT_MS = 5_000L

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
     * the first, and in plain or doubtful lyrics, where no line is known to be
     * sung now. [videoId]'s sync value counts: positive shows the words later.
     */
    fun lineIndexAt(videoId: String?, lines: List<LyricLine>, positionMs: Long): Int {
        if (!EmbeddedLyrics.isSynced(lines)) return -1
        val lyricsMs = positionMs - LyricsSync.offsetMs(videoId, lines)
        return lines.indexOfLast { it.timeMs <= lyricsMs }
    }
}
