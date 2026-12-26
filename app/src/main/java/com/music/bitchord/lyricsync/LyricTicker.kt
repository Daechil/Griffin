package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.sync.LyricTick
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.lockscreen.NowPlayingLyrics
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * KO: the playback service's lyric tick, for the notification line, the
 * Bluetooth title and the floating bar. Sleeps until the next line starts on
 * any of them (see [LyricTick]), and is woken to look again when that moment
 * moves: a seek, playback starting, another offset, other lyrics.
 */
class LyricTicker {

    private val wakes = Channel<Unit>(Channel.CONFLATED)

    /** Ends the sleep under way, so the tick runs now and plans the next one afresh. */
    fun wake() {
        wakes.trySend(Unit)
    }

    /** Runs [tick] until cancelled, asking [waitMs] after each one how long to sleep. */
    suspend fun run(waitMs: () -> Long, tick: () -> Unit): Unit = coroutineScope {
        launch(start = CoroutineStart.UNDISPATCHED) {
            merge(
                LyricsSync.applied.drop(1),
                AppSettings.floatingLyricsOffsetMs.drop(1),
                AppSettings.floatingLyrics.drop(1),
                NowPlayingLyrics.current.drop(1),
            ).collect { wake() }
        }
        while (true) {
            tick()
            withTimeoutOrNull(waitMs()) { wakes.receive() }
        }
    }

    companion object {
        /**
         * The sleep for the service's surfaces, from what each of them is showing.
         * [videoId] is the song playing and [serviceLines] the service's lyrics for
         * it, never the last song's: right after a track change nothing else says so.
         */
        fun serviceWaitMs(videoId: String?, positionMs: Long, speed: Float, serviceLines: List<LyricLine>?): Long {
            val lines = ServiceLyrics.linesFor(videoId, serviceLines)
            // The bar follows the player's lyrics, with its own offset on top; see [com.music.bitchord.lockscreen.FloatingLyrics.tick].
            val floating = NowPlayingLyrics.current.value?.takeIf { AppSettings.floatingLyrics.value }
            return LyricTick.waitMs(
                positionMs,
                speed,
                LyricTick.Track(lines, LyricsSync.offsetMs(videoId, lines)),
                LyricTick.Track(floating?.lines, LyricsSync.offsetMs(floating?.videoId, floating?.lines) + AppSettings.floatingLyricsOffsetMs.value),
            )
        }
    }
}
