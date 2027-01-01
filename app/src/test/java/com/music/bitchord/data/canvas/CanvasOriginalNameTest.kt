package com.music.bitchord.data.canvas

import com.music.bitchord.data.Http
import com.music.bitchord.data.lyrics.OriginalNames
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * KO: whole lookups of a song written in Hangul, against made-up Apple, Tidal and Spotify servers
 * that file it under its English name. What the English name is, is [OriginalNames.forArtwork]'s test.
 */
class CanvasOriginalNameTest {

    private data class Row(val title: String, val artist: String, val album: String? = null)

    private val lemon = OriginalNames.Name("Lemon", "Kenshi Yonezu")
    private val song = Song("SX_ViT4Ra7k", "레몬", "요네즈 켄시", thumbnailUrl = null)

    /** Each catalogue's rows, all of them answered to a search with an English name alone. */
    private var apple = emptyList<Row>()
    private var tidal = emptyList<Row>()
    private var spotify = emptyList<Row>()
    private var answersHangul = false

    /** Rows of Spotify's web search with no track in them, ahead of [spotify]'s. */
    private var brokenRows = emptyList<String>()

    private val asked = CopyOnWriteArrayList<HttpUrl>()
    private var namesAsked = 0

    private val interceptors = Http.client.javaClass.getDeclaredField("interceptors").apply { isAccessible = true }
    private val interceptorsBefore = interceptors.get(Http.client)
    private val nameBefore = CanvasRepository.originalName
    private val harvesterBefore = SpotifyToken.harvester
    private val cookieBefore = AppSettings.spotifySpdcToken.value
    private val disabledBefore = AppSettings.disableSpotifyCanvas.value

    @Before
    fun setUp() {
        interceptors.set(Http.client, listOf(Interceptor { chain ->
            val url = chain.request().url
            asked += url
            val body = answer(url)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (body == null) 404 else 200).message("fake")
                .body(body.orEmpty().toResponseBody("text/plain".toMediaType())).build()
        }))
        CanvasRepository.clearCacheForTest()
        CanvasRepository.clock = { 1_000L }
        AppSettings.disableSpotifyCanvas.value = true
        named { lemon }
    }

    @After
    fun tearDown() {
        interceptors.set(Http.client, interceptorsBefore)
        CanvasRepository.originalName = nameBefore
        CanvasRepository.nameTimeoutMs = 5_000
        CanvasRepository.clearCacheForTest()
        AppSettings.spotifySpdcToken.value = cookieBefore
        AppSettings.disableSpotifyCanvas.value = disabledBefore
        SpotifyToken.harvester = harvesterBefore
    }

    private fun named(answer: suspend (Song) -> OriginalNames.Name?) {
        namesAsked = 0
        CanvasRepository.originalName = { namesAsked++; answer(it) }
    }

    private fun searches(host: String) = asked.filter { it.host == host && it.encodedPath.endsWith("/search") }
    private val appleSearches get() = searches("amp-api.music.apple.com").map { it.queryParameter("term") }
    private val tidalSearches get() = searches("api.tidal.com").map { it.queryParameter("query") }
    private val spotifySearches get() = searches("api.spotify.com").map { it.queryParameter("q") }

    private fun answer(url: HttpUrl): String? {
        fun rows(rows: List<Row>, query: String?) = if (answersHangul || "Kenshi Yonezu" in query.orEmpty()) rows else emptyList()
        return when {
            url.host == "music.apple.com" && url.encodedPath == "/us/browse" -> "/assets/index-fake.js"
            url.host == "music.apple.com" -> {
                fun part(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
                "\"${part("""{"kid":"WebPlayKid"}""")}.${part("""{"exp":4102444800}""")}.c2ln\""
            }
            url.host == "amp-api.music.apple.com" && url.queryParameter("types") == "albums" -> apple.joinToString(
                ",", """{"results":{"albums":{"data":[""", "]}}}",
            ) {
                """{"attributes":{"name":"${it.album}","artistName":"${it.artist}",""" +
                    """"editorialVideo":{"motionDetailSquare":{"video":"https://clips.test/apple.m3u8"}}}}"""
            }
            url.host == "amp-api.music.apple.com" -> rows(apple, url.queryParameter("term")).joinToString(
                ",", """{"results":{"songs":{"data":[""", "]}}}",
            ) {
                """{"attributes":{"name":"${it.title}","artistName":"${it.artist}","albumName":"${it.album.orEmpty()}",""" +
                    """"editorialVideo":{"motionDetailSquare":{"video":"https://clips.test/apple.m3u8"}}}}"""
            }
            url.host == "api.tidal.com" && url.queryParameter("types") == "ALBUMS" -> tidal.joinToString(
                ",", """{"albums":{"items":[""", "]}}",
            ) {
                """{"title":"${it.album}","artists":[{"name":"${it.artist}"}],"videoCover":"a-b-c-d-e"}"""
            }
            url.host == "api.tidal.com" -> rows(tidal, url.queryParameter("query")).joinToString(
                ",", """{"tracks":{"items":[""", "]}}",
            ) {
                """{"title":"${it.title}","artists":[{"name":"${it.artist}"}],"album":{"title":"${it.album.orEmpty()}","videoCover":"a-b-c-d-e"}}"""
            }
            url.host == "api.spotify.com" -> rows(spotify, url.queryParameter("q")).joinToString(
                ",", """{"tracks":{"items":[""", "]}}",
            ) {
                """{"name":"${it.title}","artists":[{"name":"${it.artist}"}],"uri":"spotify:track:1","album":{"name":"${it.album.orEmpty()}"}}"""
            }
            url.queryParameter("operationName") == "searchTracks" -> (brokenRows + rows(spotify, url.queryParameter("variables")).map {
                """{"item":{"data":{"uri":"spotify:track:${it.title}","name":"${it.title}",""" +
                    """"albumOfTrack":{"name":"${it.album.orEmpty()}"},""" +
                    """"artists":{"items":[{"profile":{"name":"${it.artist}"}}]}}}}"""
            }).joinToString(",", """{"data":{"searchV2":{"tracksV2":{"items":[""", "]}}}}")
            url.host == "spclient.wg.spotify.com" -> "https://canvaz.scdn.co/lemon.cnvs.mp4"
            else -> null
        }
    }

    private fun signInToSpotify(clientId: String?) {
        AppSettings.disableSpotifyCanvas.value = false
        AppSettings.spotifySpdcToken.value = "canvas-name-test-$clientId"
        SpotifyToken.harvester = { SpotifyToken.Harvested("fake", Long.MAX_VALUE, clientId) }
        // The web player's search is made with a client token alone, and not at all without one.
        if (clientId != null) runBlocking {
            SpotifyToken.accessToken()
            assertNotNull(SpotifyToken.clientToken { SpotifyToken.ClientGrant("fake", 3_600) })
        }
    }

    private fun canvas(of: Song = song) = runBlocking { CanvasRepository.canvasFor(of) }

    @Test
    fun `Apple is found under the English name, and the clip is kept`() {
        apple = listOf(Row("Lemon", "Kenshi Yonezu"))
        assertEquals("https://clips.test/apple.m3u8", canvas()?.url)
        assertEquals(listOf("요네즈 켄시 레몬", "Kenshi Yonezu Lemon"), appleSearches)
        canvas()
        assertEquals(2, appleSearches.size)
        assertEquals(1, namesAsked)
        assertNotNull(CanvasRepository.cached(song))
    }

    @Test
    fun `Tidal is found under the English name`() {
        tidal = listOf(Row("Lemon", "Kenshi Yonezu"))
        assertEquals("https://resources.tidal.com/videos/a/b/c/d/e/1280x1280.mp4", canvas()?.url)
        assertEquals(listOf("요네즈 켄시 레몬", "Kenshi Yonezu Lemon"), tidalSearches)
    }

    @Test
    fun `Spotify is found under the English name`() {
        signInToSpotify(clientId = null)
        spotify = listOf(Row("Lemon", "Kenshi Yonezu"))
        assertEquals(CanvasSource.SPOTIFY, canvas()?.source)
        assertEquals(listOf("레몬 요네즈 켄시", "Lemon Kenshi Yonezu"), spotifySearches)
    }

    /** The web player's own search names no track it found, so there a row has to prove itself. */
    @Test
    fun `Spotify's web search is held to the English name`() {
        signInToSpotify(clientId = "fake-client")
        spotify = listOf(Row("Flamingo", "Kenshi Yonezu"), Row("Lemon", "Somebody Else"), Row("Lemon (Live)", "Kenshi Yonezu"))
        assertNull(canvas())
        assertEquals(2, asked.count { it.queryParameter("operationName") == "searchTracks" })
        spotify += Row("Lemon", "Kenshi Yonezu")
        assertEquals("https://canvaz.scdn.co/lemon.cnvs.mp4", canvas(song.copy(videoId = "ddddddddddd"))?.url)
    }

    @Test
    fun `Spotify's web search answers with the track it found, not the one asked for`() {
        signInToSpotify(clientId = "fake-client")
        spotify = listOf(Row("LEMON", "KENSHI YONEZU", "STRAY SHEEP"))
        val found = canvas()
        assertEquals(listOf("LEMON", "KENSHI YONEZU", "STRAY SHEEP"), listOf(found?.title, found?.artist, found?.album))
        assertNotNull(canvas(song.copy(videoId = "eeeeeeeeee1", albumName = "STRAY SHEEP")))
        assertNull(canvas(song.copy(videoId = "eeeeeeeeee2", albumName = "BOOTLEG")))
    }

    @Test
    fun `a row without a track in Spotify's web search is passed over`() {
        signInToSpotify(clientId = "fake-client")
        spotify = listOf(Row("Lemon", "Kenshi Yonezu"))
        brokenRows = listOf("null", "\"row\"", """{"item":null}""", """{"item":{"data":null}}""")
        assertEquals(CanvasSource.SPOTIFY, canvas()?.source)
        assertEquals(emptyList<String?>(), spotifySearches.filter { "Kenshi" in it.orEmpty() })
    }

    @Test
    fun `the lyrics share finds its Apple clip under the English name`() = runBlocking {
        apple = listOf(Row("Lemon", "Kenshi Yonezu"))
        assertEquals(setOf(CanvasSource.APPLE), CanvasRepository.shareClipsFor(song).keys)
    }

    @Test
    fun `an album in Hangul is not held against the English one, and a Latin one still is`() {
        apple = listOf(Row("Lemon", "Kenshi Yonezu", "STRAY SHEEP"))
        assertNotNull(canvas(song.copy(videoId = "aaaaaaaaaa1", albumName = "스트레이 쉽")))
        assertEquals("Kenshi Yonezu Lemon", appleSearches.last())
        assertNotNull(canvas(song.copy(videoId = "aaaaaaaaaa2", albumName = "STRAY SHEEP")))
        assertNull(canvas(song.copy(videoId = "aaaaaaaaaa3", albumName = "BOOTLEG")))
    }

    @Test
    fun `an album page finds the single of its name, whichever side names the kind`() {
        fun page(album: String) = runBlocking { CanvasRepository.canvasForAlbum(album, "Kenshi Yonezu") }
        apple = listOf(Row("Lemon", "Kenshi Yonezu", "Lemon - Single"))
        assertNotNull(page("Lemon"))
        assertNull(page("STRAY SHEEP"))
        assertNull(page("Lemon - EP"))
        apple = emptyList()
        tidal = listOf(Row("Lemon", "Kenshi Yonezu", "Lemon"))
        assertNotNull(page("Lemon - Single"))
        assertNull(page("Flamingo - Single"))
        tidal = listOf(Row("Lemon", "Somebody Else", "Lemon"))
        assertNull(page("LEMON - Single"))
    }

    @Test
    fun `another artist, song or take is refused under the English name too`() {
        listOf(
            Row("Lemon", "Somebody Else"),
            Row("Flamingo", "Kenshi Yonezu"),
            Row("Lemon (Live)", "Kenshi Yonezu"),
            Row("Lemon (Instrumental)", "Kenshi Yonezu"),
            Row("Lemon (Remix)", "Kenshi Yonezu"),
        ).forEachIndexed { index, row ->
            apple = listOf(row)
            tidal = listOf(row)
            assertNull(row.toString(), canvas(song.copy(videoId = "bbbbbbbbbb$index")))
            assertEquals(2 * (index + 1), tidalSearches.size)
        }
    }

    @Test
    fun `a clip found at once asks for no name`() {
        answersHangul = true
        apple = listOf(Row("레몬", "요네즈 켄시"))
        assertNotNull(canvas())
        assertEquals(1, appleSearches.size)
        assertEquals(0, namesAsked)
    }

    @Test
    fun `no name and the same name search once, and the miss is kept as before`() {
        val answers = listOf<suspend (Song) -> OriginalNames.Name?>(
            { null },
            { OriginalNames.Name("레몬", "요네즈 켄시!") },
            { OriginalNames.Name("", "") },
        )
        answers.forEachIndexed { index, answer ->
            asked.clear()
            named(answer)
            val other = song.copy(videoId = "cccccccccc$index")
            assertNull(canvas(other))
            assertNull(canvas(other))
            assertEquals("answer $index", 1, tidalSearches.size)
            assertEquals("answer $index", 1, namesAsked)
        }
    }

    @Test
    fun `a name lookup that failed or never ends is given up on, and the next play asks again`() {
        CanvasRepository.nameTimeoutMs = 50
        apple = listOf(Row("Lemon", "Kenshi Yonezu"))
        listOf<suspend (Song) -> OriginalNames.Name?>({ error("offline") }, { awaitCancellation() }).forEachIndexed { index, answer ->
            val other = song.copy(videoId = "fffffffffff$index".takeLast(11))
            asked.clear()
            named(answer)
            assertNull(canvas(other))
            assertEquals("answer $index", 1, tidalSearches.size)
            assertEquals("answer $index", emptySet<CanvasSource>(), runBlocking { CanvasRepository.shareClipsFor(other) }.keys)
            CanvasRepository.nameTimeoutMs = 5_000
            named { lemon }
            assertNotNull("answer $index", canvas(other))
            CanvasRepository.nameTimeoutMs = 50
        }
    }

    @Test
    fun `leaving the song while its name is looked up cancels the lookup and frees the next`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        named {
            started.complete(Unit)
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        val leaving = launch(Dispatchers.Default) { CanvasRepository.canvasFor(song) }
        withTimeout(10_000) { started.await() }
        leaving.cancelAndJoin()
        assertTrue(cancelled)
        // Nothing was settled for it, so coming back to it asks again.
        named { lemon }
        apple = listOf(Row("Lemon", "Kenshi Yonezu"))
        assertNotNull(canvas())
    }
}
