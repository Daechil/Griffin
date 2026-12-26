package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsRepository.Result
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.lyrics.MIN_GAP_MS
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.VersionPair
import com.music.bitchord.data.model.VersionTimeMap
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement

/**
 * KO: a music video's words, found through the song YouTube pairs it with. The
 * lyrics databases time the song; YouTube's own map says where each stretch of it
 * falls in the video, so the song's words are moved there. Everything else is
 * looked up as [LyricsRepository] always did, and costs no request here.
 */
object VideoPair : VideoPairLookup(
    signedIn = { Innertube.cookie != null },
    next = { Innertube.next(it) },
    lookup = { ask ->
        LyricsRepository.lyrics(
            ask.videoId, ask.title, ask.artist, ask.durationMs, ask.album, ask.sources, ask.order, ask.prioritizeSyllableSync,
            onSourceStarted = ask.onSourceStarted, onSourceResult = ask.onSourceResult, onSourceCancelled = ask.onSourceCancelled,
        )
    },
)

open class VideoPairLookup internal constructor(
    /** YouTube pairs the two only for an account. */
    private val signedIn: () -> Boolean,
    private val next: suspend (String) -> JsonElement,
    private val lookup: suspend (Ask) -> Result?,
) {
    /** One lookup, as [LyricsRepository.lyrics] is asked it. */
    internal data class Ask(
        val videoId: String,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val album: String?,
        val sources: Set<LyricsSource>,
        val order: List<LyricsSource>,
        val prioritizeSyllableSync: Boolean,
        val onSourceStarted: ((LyricsSource) -> Unit)?,
        val onSourceResult: ((LyricsSource, Result?) -> Unit)?,
        val onSourceCancelled: ((LyricsSource) -> Unit)?,
    )

    private class Playing(val song: Song, val songAudio: () -> Boolean)

    private val playing = MutableStateFlow<Playing?>(null)

    /**
     * The service moved to [song]. [songAudio] says whether what is heard is another
     * source's copy of the song, on the song's own time, though the row is the video's.
     */
    fun playing(song: Song, songAudio: () -> Boolean) {
        playing.value = Playing(song, songAudio)
    }

    /** [LyricsRepository.lyrics], on the video's own time where a music video plays. */
    suspend fun lyrics(
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
        album: String?,
        sources: Set<LyricsSource>,
        order: List<LyricsSource>,
        prioritizeSyllableSync: Boolean,
        onSourceStarted: ((LyricsSource) -> Unit)? = null,
        onSourceResult: ((LyricsSource, Result?) -> Unit)? = null,
        onSourceCancelled: ((LyricsSource) -> Unit)? = null,
    ): Result? {
        val ask = Ask(videoId, title, artist, durationMs, album, sources, order, prioritizeSyllableSync, onSourceStarted, onSourceResult, onSourceCancelled)
        return runCatchingCancellable { throughSong(ask) }.getOrNull() ?: lookup(ask)
    }

    private suspend fun throughSong(ask: Ask): Result? {
        // Words asked for by the playing video's id are on its time already.
        val byName = ask.sources - BY_VIDEO
        if (byName.isEmpty() || !signedIn()) return null
        // The service and the player's screen hear of a new track moments apart, in either order.
        val row = withTimeoutOrNull(ROW_TIMEOUT_MS) { playing.first { it?.song?.videoId == ask.videoId } } ?: return null
        if (!row.song.isVideo || row.songAudio()) return null

        val pair = pairOf(ask.videoId) ?: return null
        val videoToSong = pair.timeMap ?: return null
        // Without the song's length nothing can be found to fit it.
        val songMs = pair.song.durationMillis()
        if (songMs <= 0 || isUnchanged(videoToSong, songMs, ask.durationMs)) return null
        val songToVideo = videoToSong.inverted()

        val found = lookup(
            ask.copy(
                videoId = pair.song.videoId, title = pair.song.title, artist = pair.song.artist, durationMs = songMs, album = pair.song.albumName, sources = byName,
                // The provider list keeps what a tap would show, so those go on the video's time too.
                onSourceResult = ask.onSourceResult?.let { report -> { source, result -> report(source, result?.let { listed(it, songToVideo, ask.durationMs) }) } },
            ),
        )
        val moved = found?.let { onVideoTime(it, songToVideo, ask.durationMs) } ?: return null
        // The sound can settle on another source's copy while the words were being found.
        if (row.songAudio()) return null
        return aheadOf(moved, ask) ?: moved
    }

    /** Right words moved, or null: doubtful ones are not, nor any that would then start after the video has ended. */
    private fun onVideoTime(found: Result, songToVideo: VersionTimeMap, videoMs: Long): Result? {
        if (found.timingSuspect) return null
        val moved = Retime.songLyricsOnVideoTime(found, songToVideo) ?: return null
        return moved.takeUnless { videoMs > 0 && moved.lines.any { it.text.isNotBlank() && it.timeMs > videoMs } }
    }

    /** What could not be moved is still the song's words, timed to something else. */
    private fun listed(found: Result, songToVideo: VersionTimeMap, videoMs: Long): Result =
        onVideoTime(found, songToVideo, videoMs) ?: if (Retime.isTimed(found.lines)) found.copy(timingSuspect = true) else found

    /** Timed words from a source the listener put above [moved]'s, asked by the video's own id; those were left out above. */
    private suspend fun aheadOf(moved: Result, ask: Ask): Result? {
        if (ask.prioritizeSyllableSync && moved.lines.any { it.isWordSynced }) return null
        val ahead = (ask.order + LyricsSource.offered).distinct().takeWhile { it != moved.source }.filter { it in BY_VIDEO && it in ask.sources }
        if (ahead.isEmpty()) return null
        return lookup(ask.copy(sources = ahead.toSet()))?.takeIf { Retime.isTimed(it.lines) }
    }

    // ---- YouTube's pairing -------------------------------------------------------

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** By video id, asked once however many surfaces want it; a video YouTube pairs with nothing included. */
    private val pairs = object : LinkedHashMap<String, Deferred<VersionPair?>>(REMEMBERED, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Deferred<VersionPair?>>) = size > REMEMBERED
    }

    private suspend fun pairOf(videoId: String): VersionPair? {
        val asked = synchronized(pairs) {
            pairs.getOrPut(videoId) { scope.async { InnertubeParser.parseVersionPair(next(videoId), videoId, wantAudio = true) } }
        }
        return runCatchingCancellable { withTimeoutOrNull(PAIR_TIMEOUT_MS) { asked.await() } }
            // A request that failed is no answer: the next lookup asks again.
            .onFailure { synchronized(pairs) { pairs.remove(videoId, asked) } }
            .getOrNull()
    }

    internal companion object {
        /** Asked by the playing video's id, whatever it is called. */
        private val BY_VIDEO = setOf(LyricsSource.YOUTUBE_TRANSCRIPT, LyricsSource.YOUTUBE_MUSIC, LyricsSource.SIMP_MUSIC)

        /** How long the pairing may hold up the words. */
        private const val PAIR_TIMEOUT_MS = 5_000L
        private const val ROW_TIMEOUT_MS = 500L
        private const val REMEMBERED = 100

        /**
         * The same from start to end of both: the video plays the song as it is, with
         * nothing after it. Held to the longer of the two, so a long outro on the video
         * and an ending it cuts off both count as a difference.
         */
        fun isUnchanged(videoToSong: VersionTimeMap, songMs: Long, videoMs: Long): Boolean {
            var reached = 0L
            for (shared in videoToSong.segments) {
                if (shared.fromStartMs != shared.toStartMs || shared.fromStartMs > reached) return false
                reached = maxOf(reached, shared.fromStartMs + shared.durationMs)
            }
            return reached + MIN_GAP_MS > maxOf(songMs, videoMs)
        }
    }
}
