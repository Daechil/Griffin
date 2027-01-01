package com.music.bitchord.data.canvas

import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression tests for [CanvasRepository]:
 * - dirty/transient misses (when any provider throws) are never cached
 * - clean "no canvas" misses are remembered in memory for 10 minutes ([CanvasRepository.MISS_TTL_MS])
 * - provisional clean misses without album info are retried once album info arrives
 * - hits are cached and reused, while disabled Spotify canvas results are never cached
 */
class CanvasRepositoryTest {

    private val disableSpotifyBefore = AppSettings.disableSpotifyCanvas.value
    private var nowMs = 1_000_000L

    @Before
    fun setUp() {
        CanvasRepository.clearCacheForTest()
        CanvasRepository.clock = { nowMs }
        AppSettings.disableSpotifyCanvas.value = false
    }

    @After
    fun tearDown() {
        CanvasRepository.clearCacheForTest()
        AppleMusicCanvas.resetForTest()
        AppSettings.disableSpotifyCanvas.value = disableSpotifyBefore
    }

    @Test
    fun transientDirtyMissIsNotCachedAndNextLookupSucceeds() = runBlocking {
        val calls = AtomicInteger(0)
        val expected = CanvasArtwork(
            url = "https://cdn.example/canvas.mp4",
            title = "Test Song",
            artist = "Test Artist",
            source = CanvasSource.APPLE,
        )

        val first = CanvasRepository.resolve("song|vid1|spotifyFirst=false|spotifyDisabled=false") {
            calls.incrementAndGet()
            CanvasRepository.firstHitOutcome(
                { throw RuntimeException("network dropped") },
                { null },
            ) { true }
        }
        assertNull(first)
        assertEquals(1, calls.get())

        // Dirty miss must not be negatively cached, so the next lookup retries and succeeds.
        val second = CanvasRepository.resolve("song|vid1|spotifyFirst=false|spotifyDisabled=false") {
            calls.incrementAndGet()
            CanvasRepository.firstHitOutcome({ expected }) { true }
        }
        assertEquals(expected, second)
        assertEquals(2, calls.get())

        // Once a real hit lands, subsequent lookups reuse the cached artwork even past MISS_TTL_MS.
        nowMs += CanvasRepository.MISS_TTL_MS * 2
        val third = CanvasRepository.resolve("song|vid1|spotifyFirst=false|spotifyDisabled=false") {
            calls.incrementAndGet()
            CanvasRepository.LookupResult.CleanMiss
        }
        assertEquals(expected, third)
        assertEquals("cached hit must not invoke lookup again", 2, calls.get())
    }

    @Test
    fun cleanMissIsCachedFor10MinutesAndExpiresAfterward() = runBlocking {
        val calls = AtomicInteger(0)
        val key = "song|vid_clean|spotifyFirst=false|spotifyDisabled=false"
        val foundLater = CanvasArtwork(
            url = "https://cdn.example/later.mp4",
            title = "Later Song",
            artist = "Later Artist",
            source = CanvasSource.APPLE,
        )

        val first = CanvasRepository.resolve(key, withAlbum = true) {
            calls.incrementAndGet()
            CanvasRepository.firstHitOutcome({ null }, { null }) { true }
        }
        assertNull(first)
        assertEquals(1, calls.get())

        // Within 10 minutes: clean miss is reused without hitting providers again.
        nowMs += CanvasRepository.MISS_TTL_MS - 1L
        val second = CanvasRepository.resolve(key, withAlbum = true) {
            calls.incrementAndGet()
            CanvasRepository.LookupResult.Hit(foundLater)
        }
        assertNull(second)
        assertEquals("clean miss must be served from memory within 10 minutes", 1, calls.get())

        // Past 10 minutes: clean miss expires and providers are queried again.
        nowMs += 1L
        val third = CanvasRepository.resolve(key, withAlbum = true) {
            calls.incrementAndGet()
            CanvasRepository.LookupResult.Hit(foundLater)
        }
        assertEquals(foundLater, third)
        assertEquals("expired clean miss must query again", 2, calls.get())
    }

    @Test
    fun provisionalCleanMissWithoutAlbumIsRetriedOnceAlbumArrives() = runBlocking {
        val calls = AtomicInteger(0)
        val key = "song|vid_album|spotifyFirst=false|spotifyDisabled=false"
        val expected = CanvasArtwork(
            url = "https://cdn.example/album-hit.mp4",
            title = "Song",
            artist = "Artist",
            album = "Real Album",
            source = CanvasSource.APPLE,
        )

        assertNull(
            CanvasRepository.resolve(key, withAlbum = false) {
                calls.incrementAndGet()
                CanvasRepository.LookupResult.CleanMiss
            },
        )
        assertEquals(1, calls.get())

        // Still no album -> reuses provisional clean miss within 10 minutes.
        assertNull(
            CanvasRepository.resolve(key, withAlbum = false) {
                calls.incrementAndGet()
                CanvasRepository.LookupResult.Hit(expected)
            },
        )
        assertEquals(1, calls.get())

        // Album arrives -> retries and finds the canvas.
        val resolved = CanvasRepository.resolve(key, withAlbum = true) {
            calls.incrementAndGet()
            CanvasRepository.LookupResult.Hit(expected)
        }
        assertEquals(expected, resolved)
        assertEquals(2, calls.get())
    }

    // ---- Apple Music: a passing failure is not "no cover" ---------------------------

    private val asked = mutableListOf<String>()
    private val jwt = listOf("""{"kid":"WebPlayKid"}""", """{"iss":"AMPWebPlay","exp":9999999999}""", "sig")
        .joinToString(".") { java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray()) }
    private val webPlayer = 200 to """<script src="/assets/index-abc.js"></script>"""
    private val cover = 200 to """{"results":{"songs":{"data":[{"attributes":{"name":"Song","artistName":"Artist","albumName":"Album",
        "editorialVideo":{"motionDetailSquare":{"video":"https://cdn.example/cover.m3u8"}}}}]}}}"""

    /** Answers as Apple does; a null answer is a dropped connection. Nothing leaves the machine. */
    private fun apple(page: Pair<Int, String>? = webPlayer, script: Pair<Int, String>? = 200 to "x=\"$jwt\"", catalog: () -> Pair<Int, String>?) {
        AppleMusicCanvas.client = {
            OkHttpClient.Builder().addInterceptor { chain ->
                val url = chain.request().url
                val kind = if (url.host.startsWith("amp-api")) "catalog" else if ("assets" in url.encodedPath) "script" else "page"
                asked += kind
                val (code, body) = when (kind) { "catalog" -> catalog(); "script" -> script; else -> page } ?: throw IOException("dropped")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()
            }.build()
        }
    }

    private fun look(key: String): CanvasArtwork? = runBlocking {
        CanvasRepository.resolve(key) {
            CanvasRepository.firstHitOutcome({ AppleMusicCanvas.search("Song", "Artist", "Album") }) { true }
        }
    }

    @Test
    fun applesPassingFailuresAreNotRemembered() {
        for (failure in listOf(429 to "", 503 to "", 500 to "", 401 to "", null)) {
            AppleMusicCanvas.resetForTest()
            var answer: Pair<Int, String>? = failure
            apple { answer }
            assertNull(look("key $failure"))
            answer = cover
            nowMs += 60_000L
            // A 401 struck the token off; the web player has a new one by then.
            if (failure?.first == 401) AppleMusicCanvas.resetForTest().also { apple { answer } }
            assertEquals("$failure", "https://cdn.example/cover.m3u8", look("key $failure")?.url)
        }
    }

    @Test
    fun aMissingAppleTokenIsNotRemembered() {
        for ((name, page) in listOf("down" to (503 to ""), "dropped" to null, "busy" to (429 to ""))) {
            AppleMusicCanvas.resetForTest()
            apple(page = page) { cover }
            assertNull(look(name))
            apple { cover }
            nowMs += 60_000L
            assertEquals(name, "https://cdn.example/cover.m3u8", look(name)?.url)
        }
        AppleMusicCanvas.resetForTest()
        apple(script = 503 to "") { cover }
        assertNull(look("script"))
        apple { cover }
        nowMs += 60_000L
        assertEquals("https://cdn.example/cover.m3u8", look("script")?.url)
    }

    @Test
    fun aWebPlayerWithoutATokenIsLeftAloneButItsMissIsNotRemembered() {
        apple(page = 200 to "<html/>") { cover }
        assertNull(look("shape"))
        assertEquals(listOf("page"), asked)
        // Not scraped again for every track, and the song is asked of the other sources each time.
        var others = 0
        repeat(2) {
            runBlocking {
                CanvasRepository.resolve("shape") {
                    CanvasRepository.firstHitOutcome({ AppleMusicCanvas.search("Song", "Artist", "Album") }, { others++; null }) { true }
                }
            }
        }
        assertEquals(listOf("page"), asked)
        assertEquals(2, others)
    }

    @Test
    fun anAlbumOutOfReachLeavesTheMissUnsettled() {
        fun hit(id: Int) = """{"attributes":{"name":"Song","artistName":"Artist","albumName":"Album","url":"https://music.apple.com/us/album/song/$id?i=1"}}"""
        val search = 200 to """{"results":{"songs":{"data":[${hit(11)},${hit(22)}]}}}"""
        fun album(id: Int, video: String) = 200 to """{"data":[{"id":"$id","attributes":{"name":"Album"$video}}]}"""
        val video = ""","editorialVideo":{"motionDetailSquare":{"video":"https://cdn.example/album.m3u8"}}"""
        // The second hit still gets its turn.
        var answers = ArrayDeque(listOf(search, 503 to "", album(22, video)))
        apple { answers.removeFirst() }
        assertEquals("https://cdn.example/album.m3u8", look("next hit")?.url)
        // Without a cover there either, the first album may still have had one.
        answers = ArrayDeque(listOf(search, 503 to "", album(22, ""), cover))
        assertNull(look("unsettled"))
        assertEquals("https://cdn.example/cover.m3u8", look("unsettled")?.url)
    }

    @Test
    fun applesPlainNoIsRememberedFor10Minutes() {
        for (no in listOf(404 to "", 200 to """{"results":{}}""", 200 to """{"results":{"songs":{"data":[]}}}""")) {
            var answer: Pair<Int, String> = no
            apple { answer }
            assertNull(look("key $no"))
            answer = cover
            val before = asked.size
            nowMs += CanvasRepository.MISS_TTL_MS - 1
            assertNull("$no", look("key $no"))
            assertEquals(before, asked.size)
            nowMs += 1
            assertEquals("$no", "https://cdn.example/cover.m3u8", look("key $no")?.url)
        }
    }

    @Test
    fun appleIsLeftAloneForAMinuteAfter429() {
        var answer = 429 to ""
        apple { answer }
        assertNull(look("first"))
        answer = cover
        val before = asked.size
        nowMs += 59_999L
        assertNull(look("first"))
        assertNull(look("second"))
        assertEquals("nothing is asked within the minute", before, asked.size)
        nowMs += 1L
        // Neither song was taken for one without a cover meanwhile.
        assertEquals("https://cdn.example/cover.m3u8", look("first")?.url)
        assertEquals("https://cdn.example/cover.m3u8", look("second")?.url)
    }

    @Test
    fun disabledSpotifyCanvasIsNeitherReturnedNorCached() = runBlocking {
        AppSettings.disableSpotifyCanvas.value = true
        val spotifyArt = CanvasArtwork(
            url = "https://cdn.example/spotify-canvas.mp4",
            source = CanvasSource.SPOTIFY,
        )
        val appleArt = CanvasArtwork(
            url = "https://cdn.example/apple-canvas.mp4",
            source = CanvasSource.APPLE,
        )
        val calls = AtomicInteger(0)

        val suppressed = CanvasRepository.resolve("song|vid2|spotifyFirst=true|spotifyDisabled=true") {
            calls.incrementAndGet()
            CanvasRepository.LookupResult.Hit(spotifyArt)
        }
        assertNull(suppressed)
        assertEquals(1, calls.get())

        val recovered = CanvasRepository.resolve("song|vid2|spotifyFirst=true|spotifyDisabled=true") {
            calls.incrementAndGet()
            CanvasRepository.LookupResult.Hit(appleArt)
        }
        assertEquals(appleArt, recovered)
        assertEquals(2, calls.get())
    }
}
