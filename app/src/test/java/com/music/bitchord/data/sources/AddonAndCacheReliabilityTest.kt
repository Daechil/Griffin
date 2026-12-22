package com.music.bitchord.data.sources

import com.music.bitchord.data.sources.addon.AddonClient
import com.music.bitchord.data.sources.addon.AddonUnavailable
import com.music.bitchord.data.sources.module.SharedCalls
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.StreamContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression tests for BitChord PR #2562 leftovers:
 * - [AddonClient] 429 cooldown (HTTP-date parsing, final-retry cooldown recording,
 *   re-checking extended cooldowns, Fail-Fast on long Retry-After).
 * - [SharedCalls] uncaught exception and cancelled-caller cleanup.
 * - [AudioCache] skipping byte-range preload for DASH/HLS manifests.
 */
class AddonAndCacheReliabilityTest {

    private var server: MockWebServer? = null

    @After
    fun tearDown() {
        server?.shutdown()
        server = null
    }

    private fun startServer(
        handler: (path: String) -> Triple<Int, Map<String, String>, String>,
    ): String {
        val mock = MockWebServer()
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val (code, headers, body) = handler(request.requestUrl?.encodedPath.orEmpty())
                return MockResponse().setResponseCode(code).setBody(body).apply {
                    headers.forEach { (k, v) -> addHeader(k, v) }
                }
            }
        }
        mock.start()
        server = mock
        return mock.url("/").toString().trimEnd('/')
    }

    // ---- AddonClient 429 cooldown -------------------------------------------

    @Test
    fun addonClientParsesDeltaSecondsAndHttpDateRetryAfter() {
        val nowMs = Instant.parse("2026-12-22T12:00:00Z").toEpochMilli()
        val client = AddonClient("https://addon.example")
        client.clockMs = { nowMs }

        assertEquals(3_000L, client.retryAfterMs("3", 0))
        assertEquals(45_000L, client.retryAfterMs("Tue, 22 Dec 2026 12:00:45 GMT", 0))
        assertEquals(60_000L, client.retryAfterMs("120", 0))
        assertEquals(500L, client.retryAfterMs(null, 0))
        assertEquals(1_000L, client.retryAfterMs("not-a-date", 1))
        assertEquals(2_000L, client.retryAfterMs("Tue, 22 Dec 2026 11:59:00 GMT", 2))
    }

    @Test
    fun addonClientRecordsCooldownOnFinal429AndFailsFastOnLongRetryAfter() = runBlocking {
        var nowMs = Instant.parse("2026-12-22T12:00:00Z").toEpochMilli()
        val hits = AtomicInteger(0)
        val baseUrl = startServer {
            val n = hits.incrementAndGet()
            // First 3 hits (attempt 0, 1, 2): short 429s; final attempt sends Retry-After: 5.
            val retryAfter = if (n >= 3) "5" else "1"
            Triple(429, mapOf("Retry-After" to retryAfter), "{}")
        }
        val client = AddonClient(baseUrl)
        val slept = mutableListOf<Long>()
        client.clockMs = { nowMs }
        client.sleeper = { ms -> slept += ms; nowMs += ms }

        val result = client.probeSearch()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is AddonUnavailable)
        assertEquals(3, hits.get())
        assertEquals(listOf(1_000L, 1_000L), slept)
        assertEquals(
            "final 429 retry must still record Retry-After cooldown",
            nowMs + 5_000L,
            client.cooldownUntilMs,
        )
    }

    @Test
    fun addonClientLongRetryAfterFailsFastAndBlocksSubsequentCallsDuringCooldown() = runBlocking {
        val nowMs = Instant.parse("2026-12-22T12:00:00Z").toEpochMilli()
        val hits = AtomicInteger(0)
        val baseUrl = startServer {
            hits.incrementAndGet()
            Triple(429, mapOf("Retry-After" to "30"), "{}")
        }
        val client = AddonClient(baseUrl)
        val slept = mutableListOf<Long>()
        client.clockMs = { nowMs }
        client.sleeper = { ms -> slept += ms }

        val first = client.probeSearch()
        assertTrue(first.exceptionOrNull() is AddonUnavailable)
        assertEquals(1, hits.get())
        assertTrue("must not sleep 30s on long 429", slept.isEmpty())
        assertEquals(nowMs + 30_000L, client.cooldownUntilMs)

        // Second call during the 30s cooldown fails fast without hitting the server.
        val second = client.probeSearch()
        assertTrue(second.exceptionOrNull() is AddonUnavailable)
        assertEquals("cooldown must prevent hammering the server", 1, hits.get())
        assertTrue(slept.isEmpty())
    }

    @Test
    fun addonClientWaitLoopRechecksExtendedCooldown() = runBlocking {
        var nowMs = Instant.parse("2026-12-22T12:00:00Z").toEpochMilli()
        val hits = AtomicInteger(0)
        val baseUrl = startServer {
            val n = hits.incrementAndGet()
            if (n == 1) Triple(429, mapOf("Retry-After" to "1"), "{}")
            else Triple(200, emptyMap(), """{"tracks":[]}""")
        }
        val client = AddonClient(baseUrl)
        val slept = mutableListOf<Long>()
        var extendedOnce = false
        client.clockMs = { nowMs }
        client.sleeper = { ms ->
            slept += ms
            nowMs += ms
            // Simulate a sibling coroutine extending quietUntilMs while we were sleeping
            // by not advancing clock past an extended deadline? Instead, advance clock by
            // half the wait on first sleep so waitMs stays positive and requires re-check.
            if (!extendedOnce) {
                extendedOnce = true
                nowMs -= 400L
            }
        }

        val ok = client.probeSearch()
        assertTrue(ok.isSuccess)
        assertEquals(listOf(1_000L, 400L), slept)
    }

    // ---- SharedCalls exception & cancellation cleanup -----------------------

    @Test
    fun sharedCallsEvictsUncaughtExceptionSoNextCallerRetries() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val calls = SharedCalls<String>(ttlMs = 60_000L, scope = scope)
            val attempts = AtomicInteger(0)

            val first = calls.get("k1", { "k1" }) {
                attempts.incrementAndGet()
                throw IOException("boom")
            }
            assertTrue("uncaught exception must become Result.failure", first.isFailure)
            assertTrue(first.exceptionOrNull() is IOException)
            assertEquals("failed entry must be removed from cache", 0, calls.size())

            val second = calls.get("k1", { "k1" }) {
                attempts.incrementAndGet()
                Result.success("ok")
            }
            assertEquals("ok", second.getOrNull())
            assertEquals(2, attempts.get())
            assertEquals(1, calls.size())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sharedCallsEvictsFailureEvenWhenOnlyCallerCancelledBeforeCompletion() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val calls = SharedCalls<String>(ttlMs = 60_000L, scope = scope)
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()

            val caller = launch {
                calls.get("k2", { "k2" }) {
                    started.complete(Unit)
                    finish.await()
                    throw IOException("late failure")
                }
            }
            started.await()
            caller.cancel()
            caller.join()
            finish.complete(Unit)

            // invokeOnCompletion must evict the failed entry even with no active awaiter.
            withTimeout(2_000L) {
                while (calls.size() > 0) delay(10L)
            }
            assertEquals(0, calls.size())

            // Retry must invoke produce() afresh rather than seeing a stale failed entry.
            val recovered = calls.get("k2", { "k2" }) { Result.success("fresh") }
            assertEquals("fresh", recovered.getOrNull())
            assertEquals(1, calls.size())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sharedCallsKeepsSuccessfulEntryWhenInitialCallerCancelled() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val calls = SharedCalls<String>(ttlMs = 60_000L, scope = scope)
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val completed = CompletableDeferred<Unit>()

            val caller = launch {
                calls.get("k3", { "k3" }) {
                    started.complete(Unit)
                    finish.await()
                    Result.success("cached").also { completed.complete(Unit) }
                }
            }
            started.await()
            caller.cancel()
            caller.join()
            finish.complete(Unit)
            completed.await()

            val secondCalls = AtomicInteger(0)
            val reused = calls.get("k3", { "k3" }) {
                secondCalls.incrementAndGet()
                Result.success("should-not-run")
            }
            assertEquals("cached", reused.getOrNull())
            assertEquals("completed success must remain cached", 0, secondCalls.get())
        } finally {
            scope.cancel()
        }
    }

    // ---- AudioCache manifest preload skip -----------------------------------

    @Test
    fun audioCacheSkipsPreloadForDashAndHlsManifests() {
        val mpd = SourceStream("https://cdn.example/track/index.mpd?sig=1")
        val m3u8 = SourceStream("https://cdn.example/track/master.m3u8")
        val extensionlessDash = SourceStream("https://cdn.example/dash/track-99")
        StreamContainer.declare(extensionlessDash.url, "dash")
        val progressiveFlac = SourceStream("https://cdn.example/track/audio.flac")

        assertFalse(AudioCache.shouldPreloadChosenStream(mpd))
        assertFalse(AudioCache.shouldPreloadChosenStream(m3u8))
        assertFalse(AudioCache.shouldPreloadChosenStream(extensionlessDash))
        assertTrue(AudioCache.shouldPreloadChosenStream(progressiveFlac))
        assertTrue(AudioCache.shouldPreloadChosenStream(null))
    }
}
