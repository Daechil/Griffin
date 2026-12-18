package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.download.Downloader
import com.music.bitchord.download.Downloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream

class DownloaderRetryFallbackTest {

    private val recordedDelays = mutableListOf<Long>()

    @Before
    fun setUp() {
        recordedDelays.clear()
        Downloader.delayMs = { ms -> recordedDelays += ms }
        Downloader.clockMs = { 1_767_268_800_000L }
    }

    @After
    fun tearDown() {
        Downloader.delayMs = { kotlinx.coroutines.delay(it) }
        Downloader.clockMs = System::currentTimeMillis
    }

    @Test
    fun `fetchDirect retries transient 429 and 5xx up to twice and succeeds on third attempt`() = runBlocking {
        for (code in listOf(429, 500, 502, 503, 504)) {
            recordedDelays.clear()
            val server = MockWebServer()
            server.enqueue(MockResponse().setResponseCode(code))
            server.enqueue(MockResponse().setResponseCode(code).addHeader("Retry-After", "3"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("flac-bytes"))
            server.start()
            try {
                val out = ByteArrayOutputStream()
                val written = Downloader.fetchDirect(server.url("/track.flac").toString(), emptyMap(), out) { _, _ -> }
                assertEquals(10L, written)
                assertArrayEquals("flac-bytes".toByteArray(), out.toByteArray())
                assertEquals(3, server.requestCount)
                assertEquals(listOf(2_000L, 3_000L), recordedDelays)
            } finally {
                server.shutdown()
            }
        }
    }

    @Test
    fun `fetchDirect fails after max two retries when server keeps returning 503`() = runBlocking {
        val server = MockWebServer()
        repeat(4) { server.enqueue(MockResponse().setResponseCode(503)) }
        server.start()
        try {
            try {
                Downloader.fetchDirect(server.url("/busy.flac").toString(), emptyMap(), ByteArrayOutputStream()) { _, _ -> }
                fail("expected failure after retries")
            } catch (e: IllegalStateException) {
                assertTrue(e.message.orEmpty().contains("HTTP 503"))
            }
            assertEquals(3, server.requestCount)
            assertEquals(listOf(2_000L, 4_000L), recordedDelays)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `retryDelayMs respects numeric and HTTP-date Retry-After with short cap`() {
        assertEquals(3_000L, Downloader.retryDelayMs("3", 1))
        assertEquals(Downloader.MAX_RETRY_AFTER_MS, Downloader.retryDelayMs("3600", 1))
        // 2026-01-01T12:00:05Z -> 5s ahead of fixed clock 12:00:00Z
        assertEquals(5_000L, Downloader.retryDelayMs("Thu, 01 Jan 2026 12:00:05 GMT", 1))
        assertEquals(2_000L, Downloader.retryDelayMs(null, 1))
        assertEquals(4_000L, Downloader.retryDelayMs(null, 2))
    }

    @Test
    fun `fetchDirect never swallows CancellationException during retry backoff`() = runBlocking {
        Downloader.delayMs = { throw CancellationException("cancelled mid-backoff") }
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(200).setBody("late"))
        server.start()
        try {
            try {
                Downloader.fetchDirect(server.url("/cancel.flac").toString(), emptyMap(), ByteArrayOutputStream()) { _, _ -> }
                fail("expected CancellationException to propagate")
            } catch (_: CancellationException) {
                // expected
            }
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `external source download failure automatically falls back to YouTube and records failed source`() = runBlocking {
        val song = Song(videoId = "yt123", title = "Song", artist = "Artist", thumbnailUrl = null)
        val sourceRoute = Downloads.Route(
            extension = "flac",
            mimeType = "audio/flac",
            describe = "FLAC",
            fromSource = true,
            sourceConfigId = "muzo-1",
            write = { _, _ -> },
        )
        val ytRoute = Downloads.Route(
            extension = "webm",
            mimeType = "audio/webm",
            describe = "160kbps Opus",
            fromSource = false,
            write = { _, _ -> },
        )
        val recordedFailures = mutableListOf<String>()
        val attemptedExtensions = mutableListOf<String>()

        Downloads.executeWithYouTubeFallback(
            plan = Downloads.Prepared("yt123", song, sourceRoute, alreadyAt = null),
            canFallbackToYouTube = true,
            onSourceFailed = { recordedFailures += it },
            runTransfer = { plan ->
                attemptedExtensions += plan.route!!.extension
                if (plan.route.fromSource) error("Download failed (HTTP 503)")
            },
            resolveYouTubeRoute = { ytRoute },
        )

        assertEquals(listOf("flac", "webm"), attemptedExtensions)
        assertEquals(listOf("muzo-1"), recordedFailures)
    }

    @Test
    fun `CancellationException in source download is rethrown without falling back to YouTube`() = runBlocking {
        val song = Song(videoId = "yt123", title = "Song", artist = "Artist", thumbnailUrl = null)
        val sourceRoute = Downloads.Route(
            extension = "flac",
            mimeType = "audio/flac",
            describe = "FLAC",
            fromSource = true,
            sourceConfigId = "muzo-1",
            write = { _, _ -> },
        )
        var fallbackCalled = false

        try {
            Downloads.executeWithYouTubeFallback(
                plan = Downloads.Prepared("yt123", song, sourceRoute, alreadyAt = null),
                canFallbackToYouTube = true,
                onSourceFailed = {},
                runTransfer = { throw CancellationException("user cancelled") },
                resolveYouTubeRoute = {
                    fallbackCalled = true
                    error("must not be called")
                },
            )
            fail("expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals(false, fallbackCalled)
    }
}
