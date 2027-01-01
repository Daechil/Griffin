package com.music.bitchord.data

import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.spotify.SpotifyImportTrack
import com.music.bitchord.data.spotify.SpotifyImporter
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.client.request.get
import io.ktor.http.URLProtocol
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** KO: which refusals [YtMusicRepository.callWithSessionRetry] asks again after, against real HTTP answers. */
class SessionRetryTest {

    /** Requests made, and session refreshes, for a signed-in call answered with [code] and [body] throughout. */
    private fun attempts(code: Int, body: String): Pair<Int, Int> = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(4) { server.enqueue(MockResponse.Builder().code(code).body(body).build()) }
            val url = server.url("/youtubei/v1/search").toString()
            var refreshes = 0
            HttpClient(OkHttp) { expectSuccess = true }.use { client ->
                YtMusicRepository.callWithSessionRetry(
                    label = "search:test",
                    block = { client.get(url) },
                    hasCookie = { true },
                    refreshSession = { refreshes++ },
                )
            }
            server.requestCount to refreshes
        }
    }

    private val sorry = "<html><head><title>Sorry...</title></head><body>Our systems have detected unusual traffic " +
        "from your computer network. Error 403</body></html>"

    @Test
    fun `Google's block page is not asked again`() = assertEquals(1 to 0, attempts(403, sorry))

    @Test
    fun `too many requests is not asked again`() {
        assertEquals(1 to 0, attempts(429, sorry))
        assertEquals(1 to 0, attempts(429, """{"error":{"code":429,"message":"Request rejected"}}"""))
    }

    @Test
    fun `an expired sign-in is asked again once`() {
        assertEquals(2 to 1, attempts(401, """{"error":{"code":401,"status":"UNAUTHENTICATED"}}"""))
        assertEquals(2 to 1, attempts(403, """{"error":{"code":403,"status":"PERMISSION_DENIED"}}"""))
    }

    // ---- The repository's own searches, signed in, with every search refused in JSON ----

    /** What a signed-in [call] asked for, by path: "/" is the shell a session refresh reads. */
    private fun requestsOf(call: suspend () -> Result<*>): List<String> = runBlocking {
        val paths = CopyOnWriteArrayList<String>()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.url.encodedPath
                    paths += path
                    return when {
                        path == "/" -> MockResponse.Builder().code(200).body(""""INNERTUBE_CLIENT_VERSION":"1.2"""").build()
                        path.endsWith("/get_search_suggestions") ->
                            MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body("{}").build()
                        else -> MockResponse.Builder().code(403).setHeader("Content-Type", "application/json")
                            .body("""{"error":{"code":403,"status":"PERMISSION_DENIED"}}""").build()
                    }
                }
            }
            server.start()
            redirect = server
            Innertube.cookie = "SAPISID=test"
            try {
                assertEquals(403, YouTubeRefusal.status(call().exceptionOrNull()!!))
            } finally {
                Innertube.cookie = null
                redirect = null
            }
        }
        paths.toList()
    }

    private val search = "/youtubei/v1/search"
    private val suggestions = "/youtubei/v1/music/get_search_suggestions"

    @Test
    fun `an anonymous search is never asked again for the account's sake`() {
        assertEquals(listOf(search), requestsOf { YtMusicRepository.search("a song", SearchFilter.SONGS) })
        assertEquals(listOf(search), requestsOf { YtMusicRepository.searchPage("a song", SearchFilter.ALL) })
        assertEquals(listOf(search), requestsOf { YtMusicRepository.findArtistPageId("an artist") })
    }

    @Test
    fun `nor is the anonymous half of the typeahead`() {
        // The shell is read once for the suggestions, which are the account's.
        assertEquals(listOf("/", suggestions, search), requestsOf { YtMusicRepository.searchTypeahead("a so") })
    }

    @Test
    fun `a signed-in search is still asked again once`() {
        assertEquals(
            listOf("/", search, "/", search),
            requestsOf { YtMusicRepository.searchPage("a song", SearchFilter.SONGS, anonymous = false) },
        )
    }

    // ---- A Spotify import's searches, with nothing to be found signed out (as in Korea) ----

    /** Runs [block] signed in; true for each search that carried the account. Only those find a song. */
    private fun accountSearches(block: suspend () -> Unit): List<Boolean> = runBlocking {
        val withAccount = CopyOnWriteArrayList<Boolean>()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.url.encodedPath != search) {
                        return MockResponse.Builder().code(200).body(""""INNERTUBE_CLIENT_VERSION":"1.2"""").build()
                    }
                    val account = request.headers["Cookie"] != null || request.headers["Authorization"] != null
                    withAccount += account
                    return MockResponse.Builder().code(200).setHeader("Content-Type", "application/json")
                        .body(if (account) SONG_ROW else "{}").build()
                }
            }
            server.start()
            redirect = server
            Innertube.cookie = "SAPISID=test"
            try {
                block()
            } finally {
                Innertube.cookie = null
                redirect = null
            }
        }
        withAccount.toList()
    }

    @Test
    fun `a Spotify import turns to the account, once for all its tracks`() {
        val tracks = List(5) { SpotifyImportTrack("Creep", "Radiohead") }
        var found = emptyList<String>()
        val searches = accountSearches {
            found = SpotifyImporter.resolveToSongs(tracks, pause = {}) { _, _ -> }.found.map { it.videoId }
        }
        assertEquals(List(5) { "9RfVp-GhKfs" }, found)
        assertEquals(5, searches.count { it })
        assertTrue(searches.count { !it } in 1..2, "$searches")
    }

    @Test
    fun `every other search stays signed out though it finds nothing`() {
        assertEquals(listOf(false, false), accountSearches {
            assertEquals(emptyList(), YtMusicRepository.search("a song", SearchFilter.SONGS).getOrThrow())
            assertEquals(emptyList(), YtMusicRepository.searchPage("a song", SearchFilter.SONGS).getOrThrow().rows)
        })
    }

    private companion object {
        const val SONG_ROW = """{ "contents": [ { "musicResponsiveListItemRenderer": {
            "flexColumns": [
              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Creep" } ] } } },
              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [ { "text": "Song • Radiohead • 2.3B plays" } ] } } }
            ],
            "navigationEndpoint": { "watchEndpoint": { "videoId": "9RfVp-GhKfs" } },
            "playlistItemData": { "videoId": "9RfVp-GhKfs" }
        } } ] }"""

        /** Where [Innertube]'s requests go while a test runs; null leaves them alone. */
        @Volatile
        var redirect: MockWebServer? = null

        init {
            val client = Innertube::class.java.getDeclaredField("client").apply { isAccessible = true }.get(Innertube) as HttpClient
            client.plugin(HttpSend).intercept { request ->
                redirect?.let { server ->
                    request.url.protocol = URLProtocol.HTTP
                    request.url.host = server.hostName
                    request.url.port = server.port
                }
                execute(request)
            }
        }
    }
}
