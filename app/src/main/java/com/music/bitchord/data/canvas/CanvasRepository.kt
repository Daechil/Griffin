package com.music.bitchord.data.canvas

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.lyrics.OriginalNames
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.runCatchingCancellable
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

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
 * Hits are cached in memory by LRU; clean "no canvas" misses (where every
 * provider answered without failing) are remembered for [MISS_TTL_MS] (10
 * minutes) so reopening a track does not re-query every provider, while
 * transient failures are never cached.
 */
object CanvasRepository {

    private const val TAG = "CanvasRepository"
    private const val CACHE_SIZE = 64

    /** How long a clean "no canvas" miss is remembered in memory. */
    internal const val MISS_TTL_MS = 10 * 60_000L

    /** Monotonic deep-sleep-aware clock seam in milliseconds for deterministic JVM unit tests. */
    internal var clock: () -> Long = SystemClock::elapsedRealtime

    /** KO: what a catalogue is asked for, and what its answer is held to. */
    private data class Asked(val title: String, val artist: String, val album: String?)

    /** KO: the song's English name, out of the free lookup and its disk cache; throws when that failed. A seam for JVM unit tests. */
    internal var originalName: suspend (Song) -> OriginalNames.Name? =
        { OriginalNames.forArtwork(it.videoId, it.title, it.artist) }

    /** KO: how long [originalName] may hold up the lookups waiting behind [lock]. */
    internal var nameTimeoutMs = 5_000L

    internal sealed interface LookupResult {
        data class Hit(val artwork: CanvasArtwork) : LookupResult
        data object CleanMiss : LookupResult
        data object DirtyMiss : LookupResult
    }

    private class Entry(
        val artwork: CanvasArtwork?,
        val recordedAtMs: Long,
        val withAlbum: Boolean,
    ) {
        fun isReusable(withAlbumNow: Boolean, nowMs: Long): Boolean {
            if (artwork != null) return true
            if (!withAlbum && withAlbumNow) return false
            val ageMs = nowMs - recordedAtMs
            return ageMs in 0 until MISS_TTL_MS
        }
    }

    private val cache = object : LinkedHashMap<String, Entry>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) =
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

        return resolve(key, withAlbum = !album.isNullOrBlank()) {
            val asked = Asked(title, artist, album)
            val outcome = searchSong(asked, spotifyFirst)
            if (outcome is LookupResult.Hit) return@resolve outcome
            // A name that couldn't be looked up leaves the miss unsettled too.
            val english = runCatchingCancellable { englishOf(song, asked) }
                .getOrElse { return@resolve LookupResult.DirtyMiss } ?: return@resolve outcome
            val second = searchSong(english, spotifyFirst, checked = true)
            // A source that failed under either name leaves the miss unsettled.
            if (second is LookupResult.Hit || outcome is LookupResult.CleanMiss) second else outcome
        }
    }

    /** KO: every source in turn for one way of writing a song; [checked] as in [SpotifyCanvas.search]. */
    private suspend fun searchSong(asked: Asked, spotifyFirst: Boolean, checked: Boolean = false): LookupResult {
        val (title, artist, album) = asked
        return if (spotifyFirst) {
            firstHitOutcome(
                { if (AppSettings.disableSpotifyCanvas.value) null else SpotifyCanvas.search(title, artist, album, checked) },
                { AppleMusicCanvas.search(title, artist, album) },
                { TidalCanvas.search(title, artist, album) },
                { CommunityCanvas.search(title, artist, album) },
            ) { it.matches(title, artist, album) }
        } else {
            firstHitOutcome(
                { AppleMusicCanvas.search(title, artist, album) },
                { TidalCanvas.search(title, artist, album) },
                { CommunityCanvas.search(title, artist, album) },
                { if (AppSettings.disableSpotifyCanvas.value) null else SpotifyCanvas.search(title, artist, album, checked) },
            ) { it.matches(title, artist, album) }
        }
    }

    /**
     * KO: [asked] as the catalogues file it, for a song written in another script ("레몬 · 요네즈 켄시"
     * is "Lemon · Kenshi Yonezu"). Null when there is no other name to try. An album in that script
     * can't be compared with the English one, so it is left out, as one not known yet is.
     * Throws when the lookup failed or ran out of time, which says nothing about the song.
     */
    private suspend fun englishOf(song: Song, asked: Asked): Asked? {
        val answer = withTimeoutOrNull(nameTimeoutMs) { runCatchingCancellable { originalName(song) } }
            ?: throw IOException("no English name within $nameTimeoutMs ms")
        val name = answer.getOrThrow() ?: return null
        val title = name.title.cleaned()
        val artist = name.artist.cleaned()
        if (title.isBlank() || artist.isBlank()) return null
        if (title.normalizeForMatch() == asked.title.normalizeForMatch() &&
            artist.normalizeForMatch() == asked.artist.normalizeForMatch()
        ) {
            return null
        }
        return Asked(title, artist, asked.album?.takeUnless(OriginalNames::beyondLatin))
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
        val asked = Asked(title, artist, album)
        suspend fun find(search: suspend (Asked, checked: Boolean) -> CanvasArtwork?): CanvasArtwork? {
            suspend fun ask(what: Asked, checked: Boolean) = runCatchingCancellable { search(what, checked) }.getOrNull()
                ?.takeIf { it.matches(what.title, what.artist, what.album) }
            return ask(asked, false)
                ?: runCatchingCancellable { englishOf(song, asked) }.getOrNull()?.let { ask(it, true) }
        }
        val apple = async(Dispatchers.IO) {
            if (playing?.source == CanvasSource.APPLE) playing
            else find { it, _ -> AppleMusicCanvas.search(it.title, it.artist, it.album) }
        }
        val spotify = async(Dispatchers.IO) {
            when {
                AppSettings.disableSpotifyCanvas.value -> null
                playing?.source == CanvasSource.SPOTIFY -> playing
                else -> find { it, checked -> SpotifyCanvas.search(it.title, it.artist, it.album, checked) }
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
        return synchronized(cache) { cache[key]?.artwork }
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
        return resolve(cacheKey("album|$name|$credit", spotifyFirst, spotifyDisabled), withAlbum = true) {
            if (spotifyFirst) {
                firstHitOutcome(
                    { if (AppSettings.disableSpotifyCanvas.value) null else SpotifyCanvas.searchAlbum(name, credit) },
                    { AppleMusicCanvas.searchAlbum(name, credit) },
                    { TidalCanvas.searchAlbum(name, credit) },
                    { CommunityCanvas.searchAlbum(name, credit) },
                ) { it.matches(name, credit, name) }
            } else {
                firstHitOutcome(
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
        withAlbum: Boolean = true,
        lookUp: suspend () -> LookupResult,
    ): CanvasArtwork? = lock.withLock {
        val now = clock()
        synchronized(cache) {
            cache[key]?.let { entry ->
                if (!entry.isReusable(withAlbum, now)) {
                    if (entry.artwork == null) cache.remove(key)
                } else {
                    val artwork = entry.artwork
                    if (artwork == null) return@withLock null
                    if (!(AppSettings.disableSpotifyCanvas.value && artwork.source == CanvasSource.SPOTIFY)) {
                        return@withLock artwork
                    }
                }
            }
        }
        val outcome = withContext(Dispatchers.IO) { lookUp() }
        when (outcome) {
            is LookupResult.Hit -> {
                val found = outcome.artwork
                if (AppSettings.disableSpotifyCanvas.value && found.source == CanvasSource.SPOTIFY) {
                    return@withLock null
                }
                synchronized(cache) {
                    cache[key] = Entry(artwork = found, recordedAtMs = clock(), withAlbum = withAlbum)
                }
                found
            }
            LookupResult.CleanMiss -> {
                synchronized(cache) {
                    cache[key] = Entry(artwork = null, recordedAtMs = clock(), withAlbum = withAlbum)
                }
                null
            }
            LookupResult.DirtyMiss -> null
        }
    }

    internal fun clearCacheForTest() {
        synchronized(cache) { cache.clear() }
        clock = SystemClock::elapsedRealtime
    }

    /**
     * The first source that answers with something that survives [accept].
     *
     * Sources are passed unevaluated so each is only reached — and only paid
     * for — if the ones before it came up empty. Any throwing source marks the
     * miss as dirty so transient failures are never negatively cached; only an
     * all-clean empty pass produces [LookupResult.CleanMiss].
     */
    internal suspend fun firstHitOutcome(
        vararg sources: suspend () -> CanvasArtwork?,
        accept: (CanvasArtwork) -> Boolean,
    ): LookupResult {
        var hadFailure = false
        for (source in sources) {
            val found = try {
                source()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                hadFailure = true
                Log.d(TAG, "source failed: ${e.message}")
                continue
            } ?: continue
            if (!accept(found)) {
                Log.d(TAG, "rejected '${found.title}' by '${found.artist}'")
                continue
            }
            return LookupResult.Hit(found)
        }
        return if (hadFailure) LookupResult.DirtyMiss else LookupResult.CleanMiss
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
