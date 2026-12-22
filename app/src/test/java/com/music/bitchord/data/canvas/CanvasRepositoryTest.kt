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
 * Regression tests for [CanvasRepository]: misses / transient failures must never be
 * cached as "no canvas", while successful hits are cached and reused.
 */
class CanvasRepositoryTest {

    private val disableSpotifyBefore = AppSettings.disableSpotifyCanvas.value

    @Before
    fun setUp() {
        CanvasRepository.clearCacheForTest()
        AppSettings.disableSpotifyCanvas.value = false
    }

    @After
    fun tearDown() {
        CanvasRepository.clearCacheForTest()
        AppSettings.disableSpotifyCanvas.value = disableSpotifyBefore
    }

    @Test
    fun transientMissIsNotCachedAndNextLookupSucceeds() = runBlocking {
        val calls = AtomicInteger(0)
        val expected = CanvasArtwork(
            url = "https://cdn.example/canvas.mp4",
            title = "Test Song",
            artist = "Test Artist",
            source = CanvasSource.APPLE,
        )

        val first = CanvasRepository.resolve("song|vid1|spotifyFirst=false|spotifyDisabled=false") {
            calls.incrementAndGet()
            null
        }
        assertNull(first)
        assertEquals(1, calls.get())

        // Without the fix, the first miss would have been negatively cached and this second
        // resolve would return null without invoking lookUp again.
        val second = CanvasRepository.resolve("song|vid1|spotifyFirst=false|spotifyDisabled=false") {
            calls.incrementAndGet()
            expected
        }
        assertEquals(expected, second)
        assertEquals(2, calls.get())

        // Once a real hit lands, subsequent lookups reuse the cached artwork.
        val third = CanvasRepository.resolve("song|vid1|spotifyFirst=false|spotifyDisabled=false") {
            calls.incrementAndGet()
            null
        }
        assertEquals(expected, third)
        assertEquals("cached hit must not invoke lookup again", 2, calls.get())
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
            spotifyArt
        }
        assertNull(suppressed)
        assertEquals(1, calls.get())

        val recovered = CanvasRepository.resolve("song|vid2|spotifyFirst=true|spotifyDisabled=true") {
            calls.incrementAndGet()
            appleArt
        }
        assertEquals(appleArt, recovered)
        assertEquals(2, calls.get())
    }
}
