package com.music.bitchord.data.canvas

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Finds the looping video that belongs behind a track's or a release's cover
 * art — Spotify's Canvas, Apple's motion artwork.
 *
 * Four sources, asked in turn until one answers. They cover genuinely
 * different ground rather than being four routes to the same catalogue:
 * Apple has the most, Tidal has square covers on a lot of what Apple misses,
 * the community index is the only one that reaches back catalogue, and
 * Spotify has the original Canvas but needs the listener's own session
 * cookie to reach (see [SpotifyCanvas]) and is a free no-op without one.
 * Spotify goes last by default even once it's set up: it's the heaviest of the
 * four to reach (an offscreen WebView, not just a request) and the other three
 * between them already cover most of what it would have answered. The Spotify
 * integration setting can deliberately put it first when its original Canvas
 * is more important to the listener than that lookup cost.
 *
 * Every one of them is a public endpoint belonging to someone else, reached
 * without an account, and all of them will confidently answer a search with
 * the wrong record. So the shape of this is: ask, then re-check the answer
 * against what was asked for ([CanvasArtwork.matches]), and treat any failure
 * — network, parse, mismatch — as simply no canvas. The still art is always
 * underneath, so nothing here can break the player or the album page.
 *
 * Only hits are cached. A miss is asked again next time: it may have come
 * from a source that failed (no Spotify token yet, a dropped connection), and
 * caching that would hide a canvas that exists until the app restarts.
 */
object CanvasRepository {

    private const val TAG = "CanvasRepository"
    private const val CACHE_SIZE = 64

    private val cache = object : LinkedHashMap<String, CanvasArtwork>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CanvasArtwork>) =
            size > CACHE_SIZE
    }

    // Skipping through a queue fires a lookup per track. Serialising them
    // keeps three providers' worth of requests off the wire at once, and means
    // a track that was already resolved by the time its turn comes up is
    // answered from the cache instead of fetched again.
    private val lock = Mutex()

    /**
     * The canvas for [song], or null when there isn't one. Never throws.
     *
     * A local file with no catalogue identity (no [Song.videoId]) is answered
     * as a miss without a request — there is nothing to search on.  Downloaded
     * tracks carry a videoId and full metadata, so they get the same canvas
     * lookup as streaming ones; network guards live in the caller
     * ([NowPlayingScreen], which checks [AppSettings.canvasOverCellular]).
     */
    suspend fun canvasFor(song: Song): CanvasArtwork? {
        // Only skip when there is no catalogue identity to search on.
        if (song.videoId.isBlank() && (song.localUri != null || song.localPath != null)) return null

        val title = song.title.cleaned()
        val artist = song.artist.cleaned()
        if (title.isBlank() || artist.isBlank()) return null

        // Keyed on the track alone. The album is deliberately not part of
        // this: it arrives after the player opens, and keying on it made the
        // late arrival look like a different question and run the whole chain
        // a second time.
        val album = song.albumName
        val spotifyFirst = AppSettings.effectivePrioritizeSpotifyCanvas.value
        val spotifyDisabled = AppSettings.disableSpotifyCanvas.value
        val key = cacheKey("song|${song.videoId}", spotifyFirst, spotifyDisabled)

        return resolve(key) {
            if (spotifyFirst) {
                firstHit(
                    { if (AppSettings.disableSpotifyCanvas.value) null else SpotifyCanvas.search(title, artist, album) },
                    { AppleMusicCanvas.search(title, artist, album) },
                    { TidalCanvas.search(title, artist, album) },
                    { CommunityCanvas.search(title, artist, album) },
                ) { it.matches(title, artist, album) }
            } else {
                firstHit(
                    { AppleMusicCanvas.search(title, artist, album) },
                    { TidalCanvas.search(title, artist, album) },
                    { CommunityCanvas.search(title, artist, album) },
                    { if (AppSettings.disableSpotifyCanvas.value) null else SpotifyCanvas.search(title, artist, album) },
                ) { it.matches(title, artist, album) }
            }
        }
    }

    /**
     * The animated covers the lyrics share can offer for [song], by source.
     *
     * Starts from the clip the player is already showing ([cached]) — that is
     * the one the listener has seen, and it was found with the album in hand,
     * which is what lets Apple's search land. Searching again here without it
     * was turning the player's own clip down. Whatever source the player's
     * clip didn't come from is then looked up on its own, Apple and Spotify
     * each, rather than first-hit-wins. A clip from Tidal or the community
     * index comes back under [CanvasSource.OTHER]. Each search is held to
     * [CanvasArtwork.matches].
     */
    suspend fun shareClipsFor(song: Song): Map<CanvasSource, CanvasArtwork> = coroutineScope {
        val playing = cached(song)
        val title = song.title.cleaned()
        val artist = song.artist.cleaned()
        if (title.isBlank() || artist.isBlank()) {
            return@coroutineScope playing?.let { mapOf(it.source to it) }.orEmpty()
        }
        val album = song.albumName ?: playing?.album
        fun CanvasArtwork?.ok() = this?.takeIf { it.matches(title, artist, album) }
        val apple = async(Dispatchers.IO) {
            if (playing?.source == CanvasSource.APPLE) playing
            else runCatching { AppleMusicCanvas.search(title, artist, album) }.getOrNull().ok()
        }
        val spotify = async(Dispatchers.IO) {
            when {
                AppSettings.disableSpotifyCanvas.value -> null
                playing?.source == CanvasSource.SPOTIFY -> playing
                else -> runCatching { SpotifyCanvas.search(title, artist, album) }.getOrNull().ok()
            }
        }
        buildMap {
            if (playing?.source == CanvasSource.OTHER) put(CanvasSource.OTHER, playing)
            apple.await()?.let { put(CanvasSource.APPLE, it) }
            spotify.await()?.let { put(CanvasSource.SPOTIFY, it) }
        }
    }

    /**
     * A canvas already worked out for [song], without going near the network.
     *
     * Lets a caller paint what it knows before it starts waiting on anything —
     * reopening the player on a track resolved a minute ago should not go
     * through the settling delay again to arrive back at the same clip.
     */
    fun cached(song: Song): CanvasArtwork? {
        val key = cacheKey(
            base = "song|${song.videoId}",
            spotifyFirst = AppSettings.effectivePrioritizeSpotifyCanvas.value,
            spotifyDisabled = AppSettings.disableSpotifyCanvas.value,
        )
        return synchronized(cache) { cache[key] }
            ?.takeUnless { AppSettings.disableSpotifyCanvas.value && it.source == CanvasSource.SPOTIFY }
    }

    /**
     * The canvas for a release, for the album page's header artwork.
     *
     * A separate lookup rather than the first track's: the services hang
     * motion artwork off the album, so asking for it directly is both fewer
     * requests and a better match than picking a song and hoping it sits on
     * the right edition.
     */
    suspend fun canvasForAlbum(album: String, artist: String): CanvasArtwork? {
        val name = album.cleaned()
        val credit = artist.cleaned()
        if (name.isBlank() || credit.isBlank()) return null

        val spotifyFirst = AppSettings.effectivePrioritizeSpotifyCanvas.value
        val spotifyDisabled = AppSettings.disableSpotifyCanvas.value
        return resolve(cacheKey("album|$name|$credit", spotifyFirst, spotifyDisabled)) {
            if (spotifyFirst) {
                firstHit(
                    { if (AppSettings.disableSpotifyCanvas.value) null else SpotifyCanvas.searchAlbum(name, credit) },
                    { AppleMusicCanvas.searchAlbum(name, credit) },
                    { TidalCanvas.searchAlbum(name, credit) },
                    { CommunityCanvas.searchAlbum(name, credit) },
                ) { it.matches(name, credit, name) }
            } else {
                firstHit(
                    { AppleMusicCanvas.searchAlbum(name, credit) },
                    { TidalCanvas.searchAlbum(name, credit) },
                    { CommunityCanvas.searchAlbum(name, credit) },
                    { if (AppSettings.disableSpotifyCanvas.value) null else SpotifyCanvas.searchAlbum(name, credit) },
                ) { it.matches(name, credit, name) }
            }
        }
    }

    /** Provider settings are part of the question, not just the search order. */
    private fun cacheKey(base: String, spotifyFirst: Boolean, spotifyDisabled: Boolean): String =
        "$base|spotifyFirst=$spotifyFirst|spotifyDisabled=$spotifyDisabled"

    internal suspend fun resolve(
        key: String,
        lookUp: suspend () -> CanvasArtwork?,
    ): CanvasArtwork? = lock.withLock {
        synchronized(cache) {
            cache[key]?.let {
                if (!(AppSettings.disableSpotifyCanvas.value && it.source == CanvasSource.SPOTIFY)) {
                    return@withLock it
                }
            }
        }
        val found = withContext(Dispatchers.IO) { lookUp() }
        if (AppSettings.disableSpotifyCanvas.value && found?.source == CanvasSource.SPOTIFY) return@withLock null
        if (found != null) {
            synchronized(cache) { cache[key] = found }
        }
        found
    }

    internal fun clearCacheForTest() {
        synchronized(cache) { cache.clear() }
    }

    /**
     * The first source that answers with something that survives [accept].
     *
     * Sources are passed unevaluated so each is only reached — and only paid
     * for — if the ones before it came up empty. One that throws is treated as
     * one that found nothing: none of these hosts are ours, and a missing
     * canvas is not worth surfacing as an error.
     */
    private suspend fun firstHit(
        vararg sources: suspend () -> CanvasArtwork?,
        accept: (CanvasArtwork) -> Boolean,
    ): CanvasArtwork? {
        for (source in sources) {
            val found = runCatching { source() }
                .onFailure { Log.d(TAG, "source failed: ${it.message}") }
                .getOrNull()
                ?: continue
            if (!accept(found)) {
                Log.d(TAG, "rejected '${found.title}' by '${found.artist}'")
                continue
            }
            return found
        }
        return null
    }

    /**
     * YouTube Music titles carry packaging the catalogue services never see —
     * "| Official Video", bracketed tags, "(Lyrical)". Searching with it finds
     * nothing and matching against it rejects everything, so it comes off
     * before either. Same treatment as the lyrics lookup gives it.
     */
    private fun String.cleaned(): String = replace(NOISE, " ")
        .substringBefore(" | ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .ifBlank { this }

    private val NOISE = Regex(
        """\((?:from|official|lyrical|video|audio)[^)]*\)|\[[^]]*]|""" +
            """\b(?:official (?:video|audio|music video)|lyrical|full song|4k video)\b""",
        RegexOption.IGNORE_CASE,
    )
}
