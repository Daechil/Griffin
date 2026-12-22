package com.music.bitchord.data.canvas

import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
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
