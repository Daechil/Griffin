package com.music.bitchord.data.spotify

import com.music.bitchord.data.Http
import com.music.bitchord.data.YouTubeRefusal
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.runCatchingCancellable
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resumeWithException

/** Single track metadata extracted from a Spotify playlist. */
data class SpotifyImportTrack(
    val title: String,
    val artist: String,
)

/** The result of fetching and resolving a Spotify playlist's tracks. */
data class SpotifyImportResult(
    val title: String,
    val description: String,
    val thumbnailUrl: String?,
    val totalTracks: Int,
    val resolvedVideoIds: List<String>,
    val unmatchedTracks: List<SpotifyImportTrack>,
)

/** KO: a playlist as read from Spotify; [partial] when its later tracks could not be read. */
data class SpotifyImportPlaylist(
    val title: String,
    val tracks: List<SpotifyImportTrack>,
    val partial: Boolean,
)

/**
 * KO: how a playlist's tracks came out, one [Row] per track in the playlist's order —
 * so a track listed twice stays twice, and a resumed search puts each answer back in its place.
 */
class SpotifyMatchReport(val rows: List<Row>, val stop: Stop) {
    /** [settled] is false when the search itself failed: not "there is no such song". */
    data class Row(val track: SpotifyImportTrack, val song: Song?, val settled: Boolean)

    /** Why some tracks are [unsettled]; the one the listener can act on, when there are several. */
    enum class Stop { NONE, BLOCKED, OFFLINE, OTHER }

    val found: List<Song> get() = rows.mapNotNull { it.song }
    val notFound: List<SpotifyImportTrack> get() = rows.filter { it.settled && it.song == null }.map { it.track }
    val unsettled: List<SpotifyImportTrack> get() = rows.filterNot { it.settled }.map { it.track }
}

object SpotifyImporter {

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** A Spotify playlist id is 22 base-62 characters. */
    private val PLAYLIST_ID = Regex("""[A-Za-z0-9]{22}""")

    private fun isSpotifyHost(host: String) =
        host == "spotify.com" || host.endsWith(".spotify.com")

    /** Parses a raw user string or link into a Spotify playlist ID if valid. */
    fun extractPlaylistId(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        if (trimmed.startsWith("spotify:playlist:")) {
            val id = trimmed.removePrefix("spotify:playlist:").substringBefore("?").substringBefore("/")
            return id.takeIf { PLAYLIST_ID.matches(it) }
        }

        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        if (!isSpotifyHost(uri.host?.lowercase().orEmpty())) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        val playlistIdx = segments.indexOf("playlist")
        if (playlistIdx == -1 || playlistIdx + 1 >= segments.size) return null
        return segments[playlistIdx + 1].takeIf { PLAYLIST_ID.matches(it) }
    }

    /**
     * Fetches public Spotify playlist details from Spotify's embed endpoint.
     */
    suspend fun fetchPlaylistTracks(playlistId: String): SpotifyImportPlaylist =
        withContext(Dispatchers.IO) {
            val url = "https://open.spotify.com/embed/playlist/$playlistId"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()

            val (code, html) = Http.client.newCall(request).await()
            if (code !in 200..299 || html.isBlank()) error("Failed to load Spotify playlist (HTTP $code)")
            readPlaylist(html) { token, offset -> fetchPage(playlistId, token, offset) }
        }

    /** The playlist on Spotify's embed page [html], and what [fetchPage] brings of its later tracks. */
    internal suspend fun readPlaylist(
        html: String,
        fetchPage: suspend (token: String, offset: Int) -> String,
    ): SpotifyImportPlaylist {
        // Extract <script id="__NEXT_DATA__" type="application/json">...</script>
        val scriptRegex = Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
        val match = scriptRegex.find(html)
            ?: error("Could not parse Spotify playlist metadata. Make sure the playlist is public.")

        val jsonString = match.groupValues[1]
        val root = json.parseToJsonElement(jsonString).jsonObject

        val props = root["props"]?.jsonObject
            ?.get("pageProps")?.jsonObject
        val stateData = props?.get("state")?.jsonObject
            ?.get("data")?.jsonObject
            ?.get("entity")?.jsonObject
            ?: props?.get("entity")?.jsonObject
            ?: error("Spotify playlist entity missing or private")

        val playlistTitle = stateData["name"]?.jsonPrimitive?.content
            ?: stateData["title"]?.jsonPrimitive?.content
            ?: "Imported Spotify Playlist"

        val trackListJson = stateData["trackList"]?.jsonArray
            ?: stateData["tracks"]?.jsonArray
            ?: JsonArray(emptyList())

        val tracks = mutableListOf<SpotifyImportTrack>()
        for (element in trackListJson) {
            val obj = element.jsonObject
            if (isEpisodeUri(obj["uri"]?.jsonPrimitive?.content)) continue
            val title = obj["title"]?.jsonPrimitive?.content
                ?: obj["name"]?.jsonPrimitive?.content
                ?: continue
            val subtitle = obj["subtitle"]?.jsonPrimitive?.content
                ?: obj["artists"]?.jsonArray?.joinToString(", ") {
                    it.jsonObject["name"]?.jsonPrimitive?.content.orEmpty()
                }
                ?: ""
            if (title.isNotBlank()) {
                tracks.add(SpotifyImportTrack(title = title.trim(), artist = subtitle.trim()))
            }
        }

        if (tracks.isEmpty()) {
            error("No tracks found in public Spotify playlist.")
        }

        // The embed page stops at its first 100 tracks. The web player's
        // own query, with the anonymous token the embed hands out, pages
        // through the rest; if it refuses, those already read stand, and
        // the list is said to be [SpotifyImportPlaylist.partial].
        // Counted in rows, not tracks: an episode left out above is still a row Spotify counts.
        var partial = false
        if (trackListJson.size >= EMBED_TRACK_LIMIT) {
            val token = props?.get("state")?.jsonObject
                ?.get("settings")?.jsonObject
                ?.get("session")?.jsonObject
                ?.get("accessToken")?.jsonPrimitive?.content
            partial = token == null || !runCatchingCancellable {
                fetchRemainingTracks(trackListJson.size, tracks) { fetchPage(token, it) }
            }.getOrDefault(false)
        }

        return SpotifyImportPlaylist(playlistTitle, tracks, partial)
    }

    /**
     * The YouTube Music song that is [track], or null if there is none: the
     * best candidate by title, artist, length and album. KO: never the search's
     * first hit in its place, which is another song.
     */
    suspend fun matchTrack(track: SpotifyTrack): Song? {
        val query = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" ")
        val candidates = YtMusicRepository.search(query, SearchFilter.SONGS).getOrNull()
            ?.filterIsInstance<SearchResult.Track>()
            ?.map { it.song }
            .orEmpty()
        return TrackMatcher.best(
            candidates,
            TrackMatcher.Target(
                title = track.title,
                artist = track.artist,
                durationSec = track.durationMs.takeIf { it > 0 }?.div(1000),
                album = track.album,
            ),
        )
    }

    /** Tracks the embed page lists before it cuts off. */
    private const val EMBED_TRACK_LIMIT = 100
    private const val PAGE_SIZE = 100
    private const val PATHFINDER_URL = "https://api-partner.spotify.com/pathfinder/v1/query"
    private const val FETCH_PLAYLIST_HASH = "19ff1327c29e99c208c86d7a9d8f1929cfdf3d3202a0ff4253c821f1901aa94d"

    private suspend fun fetchPage(playlistId: String, token: String, offset: Int): String {
        val variables = """{"uri":"spotify:playlist:$playlistId","offset":$offset,"limit":$PAGE_SIZE,"enableWatchFeedEntrypoint":false}"""
        val extensions = """{"persistedQuery":{"version":1,"sha256Hash":"$FETCH_PLAYLIST_HASH"}}"""
        val url = PATHFINDER_URL.toHttpUrl().newBuilder()
            .addQueryParameter("operationName", "fetchPlaylist")
            .addQueryParameter("variables", variables)
            .addQueryParameter("extensions", extensions)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Authorization", "Bearer $token")
            .header("App-platform", "WebPlayer")
            .header("Accept", "application/json")
            .build()
        val (code, body) = Http.client.newCall(request).await()
        if (code !in 200..299) error("HTTP $code")
        return body
    }

    /** The status and text, the request dropped when the import is cancelled. */
    private suspend fun Call.await(): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) =
                continuation.resumeWith(runCatching { response.use { it.code to it.body.string() } })
        })
    }

    /** Adds to [out] the tracks from [start] on, a page at a time; true when it got to the playlist's end. */
    private suspend fun fetchRemainingTracks(
        start: Int,
        out: MutableList<SpotifyImportTrack>,
        fetchPage: suspend (offset: Int) -> String,
    ): Boolean {
        var offset = start
        while (true) {
            val body = fetchPage(offset)
            val content = json.parseToJsonElement(body).jsonObject["data"]?.jsonObject
                ?.get("playlistV2")?.jsonObject?.get("content")?.jsonObject
                ?: return false
            val items = content["items"]?.jsonArray ?: return false
            for (item in items) {
                val data = item.jsonObject["itemV2"]?.jsonObject?.get("data")?.jsonObject ?: continue
                // KO: a podcast episode is no song to look for (see [isEpisodeUri]).
                if (isEpisodeUri(data["uri"]?.jsonPrimitive?.content)) continue
                val title = data["name"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (title.isEmpty()) continue
                val artist = data["artists"]?.jsonObject?.get("items")?.jsonArray
                    ?.mapNotNull { it.jsonObject["profile"]?.jsonObject?.get("name")?.jsonPrimitive?.content }
                    ?.joinToString(", ")
                    .orEmpty()
                out.add(SpotifyImportTrack(title = title, artist = artist))
            }
            val total = content["totalCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: return false
            offset += items.size
            if (offset >= total) return true
            if (items.isEmpty()) return false
        }
    }

    /** KO: searches under way at once, and the least time between two starting: gentle enough not to be turned away. */
    private const val SEARCHES_AT_ONCE = 2
    private const val SEARCH_SPACING_MS = 500L

    /** KO: searches dropped in a row that mean the connection is down, not one bad moment. */
    private const val DROPPED_IN_A_ROW = 3

    private val KNOWN_LANGUAGES = listOf(
        "Tamil", "Telugu", "Kannada", "Malayalam", "Hindi",
        "English", "Punjabi", "Marathi", "Bengali", "Bhojpuri", "Gujarati"
    )

    /**
     * Resolves a list of Spotify tracks to full Song objects using Innertube search.
     * Optionally filters or prioritizes matches by specified [language].
     * Reports real-time progress via [onProgress], counting the tracks that have an answer:
     * once before the first search, then upwards only, one call at a time.
     *
     * KO: the first search YouTube turns away (403, 429) ends the searching; what was found
     * stays in the report, and passing it back as [previous] looks only for the rest.
     */
    suspend fun resolveToSongs(
        tracks: List<SpotifyImportTrack>,
        language: String? = null,
        /** KO: with no language asked for, a track the rules cannot place goes to [SpotifyClaudeMatch]. */
        useClaude: Boolean = false,
        previous: SpotifyMatchReport? = null,
        /** The lookups and the clock (tests stand in for them). [search] throws when it fails. */
        search: suspend (String) -> List<Song> = ::searchSongs,
        /** KO: the same lookup with the listener's account, for when [search] finds nothing and they are signed in. */
        searchSignedIn: suspend (String) -> List<Song> = ::searchSongsSignedIn,
        isSignedIn: () -> Boolean = { Innertube.cookie != null },
        claudeMatch: suspend (SpotifyTrack, suspend (String) -> List<Song>) -> SpotifyClaudeMatch.Outcome =
            { track, lookUp -> SpotifyClaudeMatch.match(track, useClaude = true, search = lookUp) },
        nanoTime: () -> Long = System::nanoTime,
        pause: suspend (ms: Long) -> Unit = { delay(it) },
        onProgress: (completed: Int, total: Int) -> Unit,
    ): SpotifyMatchReport = coroutineScope {
        val cleanLang = language?.trim()?.takeIf {
            !it.equals("No Preference", ignoreCase = true) &&
            !it.equals("Multilingual", ignoreCase = true) &&
            it.isNotBlank()
        }

        // By position, not by track: the same track twice in a playlist is two rows.
        val rows = previous?.rows?.takeIf { rows -> rows.map { it.track } == tracks }.orEmpty()
            .ifEmpty { tracks.map { SpotifyMatchReport.Row(it, song = null, settled = false) } }
            .toTypedArray()
        val waiting = rows.indices.filterNot { rows[it].settled }
        val next = AtomicInteger(0)
        var answered = rows.size - waiting.size
        val telling = Any()
        val searches = PacedSearches(search, searchSignedIn, isSignedIn, nanoTime, pause)

        suspend fun answerFor(track: SpotifyImportTrack): SpotifyMatchReport.Row {
            if (useClaude && cleanLang == null) {
                var failed = false
                val outcome = claudeMatch(
                    SpotifyTrack(id = "", title = track.title, artist = track.artist, album = null, durationMs = 0, imageUrl = null),
                ) { query ->
                    runCatchingCancellable { searches.run(query) }.onFailure { failed = true }.getOrThrow()
                }
                // "None of these" says nothing about the searches that never answered.
                return SpotifyMatchReport.Row(track, outcome.song, settled = outcome.song != null || (outcome.settled && !failed))
            }
            val candidates = searches.run(listOfNotNull(track.title, track.artist, cleanLang).joinToString(" ").trim())
            return SpotifyMatchReport.Row(track, pick(track, candidates, cleanLang), settled = true)
        }

        onProgress(answered, rows.size)
        List(SEARCHES_AT_ONCE) {
            launch {
                while (!searches.ended) {
                    val index = waiting.getOrNull(next.getAndIncrement()) ?: break
                    val row = runCatchingCancellable { answerFor(rows[index].track) }.getOrNull() ?: continue
                    rows[index] = row
                    // Counted and told as one, or the two searches could tell their counts out of order.
                    if (row.settled) synchronized(telling) { onProgress(++answered, rows.size) }
                }
            }
        }.joinAll()

        SpotifyMatchReport(
            rows.toList(),
            stop = when {
                rows.all { it.settled } -> SpotifyMatchReport.Stop.NONE
                searches.failure == SpotifyMatchReport.Stop.NONE -> SpotifyMatchReport.Stop.OTHER
                else -> searches.failure
            },
        )
    }

    /**
     * The candidate that is [track]: the rules' best, one not plainly in another language when [language] is
     * asked for. KO: null when the rules take none of them, so the track is told as not found.
     */
    private fun pick(track: SpotifyImportTrack, candidates: List<Song>, language: String?): Song? {
        val target = TrackMatcher.Target(title = track.title, artist = track.artist)
        val bestMatch = TrackMatcher.best(candidates, target)
        if (language == null) return bestMatch
        val conflictingLangs = KNOWN_LANGUAGES.filter { !it.equals(language, ignoreCase = true) }
        val nonConflictingCandidates = candidates.filter { candidate ->
            val meta = "${candidate.title} ${candidate.artist} ${candidate.albumName.orEmpty()}".lowercase()
            !conflictingLangs.any {
                meta.contains("(${it.lowercase()})") ||
                meta.contains("${it.lowercase()} version") ||
                meta.contains("${it.lowercase()} song")
            }
        }
        return TrackMatcher.best(nonConflictingCandidates, target) ?: bestMatch
    }

    private suspend fun searchSongs(query: String): List<Song> =
        YtMusicRepository.search(query, SearchFilter.SONGS).getOrThrow()
            .filterIsInstance<SearchResult.Track>()
            .map { it.song }

    /** KO: may stay in the account's search history, so only for an import the listener asked for. */
    private suspend fun searchSongsSignedIn(query: String): List<Song> =
        YtMusicRepository.searchPage(query, SearchFilter.SONGS, anonymous = false).getOrThrow().rows
            .filterIsInstance<SearchResult.Track>()
            .map { it.song }

    /**
     * KO: an import's searches: started [SEARCH_SPACING_MS] apart, and none after YouTube turns one away.
     *
     * Signed out first, which leaves nothing in the listener's search history. Where that finds
     * nothing at all (Korea), the account is asked — and once it has found a song, it alone is asked
     * for the rest of the import, or every track would take two searches.
     */
    private class PacedSearches(
        private val search: suspend (String) -> List<Song>,
        private val searchSignedIn: suspend (String) -> List<Song>,
        private val isSignedIn: () -> Boolean,
        private val nanoTime: () -> Long,
        private val pause: suspend (ms: Long) -> Unit,
    ) {
        private val gate = Mutex()
        private var lastStart: Long? = null
        private val dropped = AtomicInteger(0)

        /** The account found what a signed-out search did not. */
        @Volatile
        private var accountFinds = false

        /** YouTube no longer takes the sign-in (401): asking with it again changes nothing. */
        @Volatile
        private var accountExpired = false

        /** What failed so far: being turned away over a lost connection over anything else. */
        @Volatile
        var failure = SpotifyMatchReport.Stop.NONE
            private set

        val ended: Boolean
            get() = failure == SpotifyMatchReport.Stop.BLOCKED || dropped.get() >= DROPPED_IN_A_ROW

        suspend fun run(query: String): List<Song> {
            val (found, askedAccount) = ask(query) { accountFinds && !accountExpired }
            if (found.isNotEmpty() || askedAccount || !isSignedIn()) return found
            // Nothing signed out says little here, so the track is not called missing.
            check(!accountExpired) { "sign-in expired" }
            return ask(query) { true }.first.also { if (it.isNotEmpty()) accountFinds = true }
        }

        /** One search, and whether it was made with the account: [withAccount] is read as it starts. */
        private suspend fun ask(query: String, withAccount: () -> Boolean): Pair<List<Song>, Boolean> {
            val account = gate.withLock {
                lastStart?.let { last ->
                    val left = last + SEARCH_SPACING_MS * 1_000_000 - nanoTime()
                    if (left > 0 && !ended) pause((left + 999_999) / 1_000_000)
                }
                check(!ended) { "searches ended" }
                lastStart = nanoTime()
                withAccount() && isSignedIn()
            }
            return runCatchingCancellable { if (account) searchSignedIn(query) else search(query) }
                .onSuccess { dropped.set(0) }
                .onFailure {
                    if (account && YouTubeRefusal.status(it) == 401) accountExpired = true
                    note(it)
                }
                .getOrThrow() to account
        }

        @Synchronized
        private fun note(error: Throwable) {
            val status = YouTubeRefusal.status(error)
            when {
                status == 403 || status == 429 -> failure = SpotifyMatchReport.Stop.BLOCKED
                failure == SpotifyMatchReport.Stop.BLOCKED -> Unit
                generateSequence(error) { it.cause }.take(6).any { it is IOException } -> {
                    dropped.incrementAndGet()
                    failure = SpotifyMatchReport.Stop.OFFLINE
                }
                failure == SpotifyMatchReport.Stop.NONE -> failure = SpotifyMatchReport.Stop.OTHER
            }
        }
    }
}

/**
 * KO: a podcast episode in a playlist: searched for as a song it brings back whatever song
 * shares a word of its title, so an import leaves it out.
 */
internal fun isEpisodeUri(uri: String?): Boolean = uri?.startsWith("spotify:episode:") == true
