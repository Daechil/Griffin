package com.music.bitchord

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.LosslessSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.sources.lossless.LosslessPriority
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessSearchCache
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.data.sources.lossless.VerificationRequired
import com.music.bitchord.data.sources.lossless.ZarzException
import com.music.bitchord.data.sources.lossless.ZarzSession
import com.music.bitchord.playback.QualityUpgrade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/**
 * Tests for A2:
 *  - LosslessSearchCache (10-min TTL, empty-list cache, no error/429/timeout/cancel caching,
 *    cancelled caller sharing with a live caller, unsent request skipped when all callers leave,
 *    foreground joining a background 429 retries under foreground rules, clear on forget/off/manual upgrade,
 *    tickets and stream URLs never cached).
 *  - Repeat lookup skip in QualityUpgrade.lookAgain only for providers that finished cleanly.
 */
class LosslessSearchCacheAndUpgradeSkipTest {

    private val store = mutableMapOf<String, String?>()
    private val configsBefore = SourceRegistry.configs.value
    private val wifiBefore = AppSettings.audioQualityWifi.value
    private val cellBefore = AppSettings.audioQualityCellular.value
    private val meteredBefore = AppSettings.meteredConnection.value
    private val overrideBefore = AppSettings.streamCeilingOverride.value
    private val otherNamesBefore = SourceResolver.otherNames

    @Before
    fun setUp() {
        store.clear()
        LosslessStore.read = { store[it] }
        LosslessStore.write = { key, value -> store[key] = value }
        ZarzSession.sharedThrottle.reset()
        ZarzSession.sharedThrottle.clock = System::currentTimeMillis
        ZarzSession.sharedThrottle.sleeper = { delay(it) }
        LosslessProvider.httpForTest = null
        LosslessProvider.Tidal.session.transportReplyForTest = null
        LosslessProvider.Qobuz.session.transportReplyForTest = null
        LosslessProvider.Tidal.session.forget()
        LosslessProvider.Qobuz.session.forget()
        LosslessProvider.Tidal.searchCache.clock = System::currentTimeMillis
        LosslessProvider.Qobuz.searchCache.clock = System::currentTimeMillis
        QualityUpgrade.forgetLastSession()
        SourceResolver.clearPlaybackFailures()
        NerdStats.forgetLastSession()
        AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
        AppSettings.audioQualityCellular.value = AudioQuality.LOSSLESS
        AppSettings.meteredConnection.value = false
        AppSettings.streamCeilingOverride.value = null
        SourceResolver.otherNames = { _, _, _ -> }
    }

    @After
    fun tearDown() {
        runBlocking { LosslessProvider.Tidal.tokenCache.clear() }
        LosslessProvider.httpForTest = null
        LosslessProvider.Tidal.session.transportReplyForTest = null
        LosslessProvider.Qobuz.session.transportReplyForTest = null
        LosslessProvider.Tidal.session.forget()
        LosslessProvider.Qobuz.session.forget()
        LosslessProvider.Tidal.searchCache.clock = System::currentTimeMillis
        LosslessProvider.Qobuz.searchCache.clock = System::currentTimeMillis
        ZarzSession.sharedThrottle.reset()
        ZarzSession.sharedThrottle.clock = System::currentTimeMillis
        ZarzSession.sharedThrottle.sleeper = { delay(it) }
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
        SourceRegistry.configs.value = configsBefore
        AppSettings.audioQualityWifi.value = wifiBefore
        AppSettings.audioQualityCellular.value = cellBefore
        AppSettings.meteredConnection.value = meteredBefore
        AppSettings.streamCeilingOverride.value = overrideBefore
        SourceResolver.otherNames = otherNamesBefore
        QualityUpgrade.forgetLastSession()
        SourceResolver.clearPlaybackFailures()
        NerdStats.forgetLastSession()
    }

    private fun verifySession(provider: LosslessProvider, key: String) {
        val future = Instant.now().plus(Duration.ofHours(12)).toString()
        store[key] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"s1","session_secret":"k1","expires_at":"$future"}"""
        provider.session.reload()
    }

    // ---- Search cache TTL, empty results, and never caching errors ----------

    @Test
    fun `clean answers including empty list are cached for 10 minutes and expire after`() = runBlocking {
        verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
        var now = 1_000L
        LosslessProvider.Qobuz.searchCache.clock = { now }
        val brokerCalls = AtomicInteger()
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, _, _, _ ->
            brokerCalls.incrementAndGet()
            ZarzSession.TestReply(200, """{"tracks":{"items":[]}}""")
        }

        assertEquals(emptyList<Any>(), LosslessProvider.Qobuz.search("No Such Track", 15))
        now += 9 * 60_000L
        assertEquals(emptyList<Any>(), LosslessProvider.Qobuz.search("  no such track  ", 15))
        assertEquals("clean empty result must be cached for 10 min", 1, brokerCalls.get())

        now += 2 * 60_000L // past 10 minutes
        assertEquals(emptyList<Any>(), LosslessProvider.Qobuz.search("no such track", 15))
        assertEquals("expired answer must query again", 2, brokerCalls.get())
    }

    @Test
    fun `errors including 401 428 429 and IOException are never cached`() = runBlocking {
        val cache = LosslessSearchCache<List<String>>()
        val calls = AtomicInteger()

        val errors = listOf(
            ZarzException("HTTP 500"),
            ZarzException("HTTP 429", rateLimited = true, retryAfterSeconds = 30),
            VerificationRequired("https://challenge.example"),
            IOException("socket timeout"),
        )
        for (err in errors) {
            val thrown = runCatching {
                cache.get("k", foreground = true) {
                    calls.incrementAndGet()
                    throw err
                }
            }.exceptionOrNull()
            assertEquals(err.javaClass, thrown?.javaClass)
        }
        assertEquals(errors.size, calls.get())
        assertEquals("failed calls must leave cache empty", 0, cache.size())

        val ok = cache.get("k", foreground = true) {
            calls.incrementAndGet()
            listOf("ok")
        }
        assertEquals(listOf("ok"), ok)
        assertEquals(errors.size + 1, calls.get())
    }

    // ---- Cancelled caller sharing with live caller & unsent cancellation ----

    @Test
    fun `cancelling one caller does not fail a live caller sharing the same search or poison cache`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val cache = LosslessSearchCache<List<String>>()

        val first = launch(Dispatchers.Default) {
            cache.get("shared", foreground = true) {
                calls.incrementAndGet()
                started.complete(Unit)
                release.await()
                listOf("track-1")
            }
        }
        started.await()

        val second = async(Dispatchers.Default) {
            cache.get("shared", foreground = true) {
                calls.incrementAndGet()
                listOf("duplicate")
            }
        }
        // Let second join the in-flight entry before cancelling first.
        delay(30)
        first.cancelAndJoin()
        release.complete(Unit)

        assertEquals(listOf("track-1"), second.await())
        assertEquals("only one network search must run", 1, calls.get())

        // Subsequent call hits the clean cached result.
        assertEquals(listOf("track-1"), cache.get("shared", foreground = true) {
            calls.incrementAndGet()
            listOf("unexpected")
        })
        assertEquals(1, calls.get())
    }

    @Test
    fun `when every caller is gone before dispatch the unsent request is never sent`() = runBlocking {
        val queued = mutableListOf<Runnable>()
        val manualDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                synchronized(queued) { queued += block }
            }
        }
        val manualScope = CoroutineScope(SupervisorJob() + manualDispatcher)
        val calls = AtomicInteger()
        val cache = LosslessSearchCache<List<String>>(scope = manualScope)

        val caller = launch(Dispatchers.Default) {
            cache.get("unsent", foreground = true) {
                calls.incrementAndGet()
                listOf("sent")
            }
        }
        while (synchronized(queued) { queued.isEmpty() }) yield()
        // Cancel the only caller BEFORE the queued producer ever runs.
        caller.cancelAndJoin()
        // Now drain the dispatcher queue.
        synchronized(queued) { queued.toList() }.forEach { it.run() }

        assertEquals("unsent request must not be dispatched when every caller is gone", 0, calls.get())
        assertEquals("cancelled entry must not be cached", 0, cache.size())
        manualScope.cancel()
    }

    // ---- Foreground joining background 429 fail-fast ------------------------

    @Test
    fun `foreground caller joining a background request that hits fail-fast 429 retries under foreground rules`() =
        runBlocking {
            verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
            var now = 10_000L
            ZarzSession.sharedThrottle.clock = { now }
            ZarzSession.sharedThrottle.sleeper = { ms -> now += ms }
            // Simulate tail of a long cooldown (2s remaining): background Fails-Fast immediately,
            // while foreground waits the 2s tail and succeeds.
            ZarzSession.sharedThrottle.recordRateLimit(30_000L, nowMs = now)
            now += 28_000L // 2s left on a long window

            val bgEntered = CompletableDeferred<Unit>()
            val releaseBg = CompletableDeferred<Unit>()
            val brokerCalls = AtomicInteger()
            val cache = LosslessSearchCache<List<String>>()

            val bg = async(Dispatchers.Default + LosslessPriority(foreground = false)) {
                runCatching {
                    cache.get("q:song", foreground = false) {
                        bgEntered.complete(Unit)
                        releaseBg.await()
                        ZarzSession.sharedThrottle.beforeRequest(foreground = false)
                        brokerCalls.incrementAndGet()
                        listOf("from-bg")
                    }
                }
            }
            bgEntered.await()

            val fg = async(Dispatchers.Default + LosslessPriority(foreground = true)) {
                cache.get("q:song", foreground = true) {
                    ZarzSession.sharedThrottle.beforeRequest(foreground = true)
                    brokerCalls.incrementAndGet()
                    listOf("from-fg-retry")
                }
            }
            delay(30)
            releaseBg.complete(Unit)

            val bgOutcome = bg.await()
            val bgErr = bgOutcome.exceptionOrNull() as? ZarzException
            assertNotNull("background caller should fail-fast on 429", bgErr)
            assertTrue(bgErr!!.rateLimited)

            assertEquals("foreground caller must retry under foreground rules and succeed", listOf("from-fg-retry"), fg.await())
            assertEquals(1, brokerCalls.get())
        }

    // ---- Cache invalidation & stream/ticket never cached --------------------

    @Test
    fun `search cache clears on session forget, provider off, and manual quality upgrade`() = runBlocking {
        verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
        val brokerCalls = AtomicInteger()
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, _, _, _ ->
            brokerCalls.incrementAndGet()
            ZarzSession.TestReply(200, """{"tracks":{"items":[]}}""")
        }

        // 1. Populated cache -> cleared on session forget.
        LosslessProvider.Qobuz.search("alpha", 15)
        LosslessProvider.Qobuz.search("alpha", 15)
        assertEquals(1, brokerCalls.get())
        LosslessProvider.Qobuz.session.forget()
        verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
        LosslessProvider.Qobuz.search("alpha", 15)
        assertEquals("session forget must clear search cache", 2, brokerCalls.get())

        // 2. Provider turned off -> clears search cache.
        val qobuzCfg = SourceConfig(id = "qobuz-cfg", kind = SourceKind.QOBUZ, enabled = true)
        SourceRegistry.configs.value = listOf(qobuzCfg, SourceConfig(id = "yt", kind = SourceKind.YOUTUBE, enabled = true))
        SourceRegistry.setEnabled("qobuz-cfg", false)
        LosslessProvider.Qobuz.search("alpha", 15)
        assertEquals("disabling provider must clear search cache", 3, brokerCalls.get())

        // 3. Manual quality upgrade -> clears completed search cache.
        SourceRegistry.clearCompletedAddonTrackCalls()
        LosslessProvider.Qobuz.search("alpha", 15)
        assertEquals("manual quality upgrade must clear completed search cache", 4, brokerCalls.get())
    }

    @Test
    fun `tickets and stream calls are never cached by searchCache`() = runBlocking {
        verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
        val ticketCalls = AtomicInteger()
        val dlCalls = AtomicInteger()
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, url, _, _ ->
            when {
                "/tickets" in url -> {
                    val n = ticketCalls.incrementAndGet()
                    ZarzSession.TestReply(200, """{"ticket_id":"t-$n"}""")
                }
                "/dl/qbz" in url -> {
                    val n = dlCalls.incrementAndGet()
                    ZarzSession.TestReply(
                        200,
                        """{"url":"https://cdn.qobuz/track-$n.flac","bit_depth":24,"sampling_rate":96}""",
                    )
                }
                else -> ZarzSession.TestReply(404, "{}")
            }
        }

        val first = LosslessProvider.Qobuz.stream("track-42")
        val second = LosslessProvider.Qobuz.stream("track-42")
        assertEquals("https://cdn.qobuz/track-1.flac", first?.url)
        assertEquals("https://cdn.qobuz/track-2.flac", second?.url)
        assertEquals("every stream must mint a fresh ticket", 2, ticketCalls.get())
        assertEquals("every stream must hit /dl/qbz directly", 2, dlCalls.get())
    }

    // ---- Repeat lookup skip only for cleanly finished providers -------------

    @Test
    fun `repeat lookup skips only providers that finished cleanly in the live lookup`() = runBlocking {
        verifySession(LosslessProvider.Tidal, "zarz_session_tidal-web")
        verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")

        val tidalCfg = SourceConfig(id = "tidal-1", kind = SourceKind.TIDAL, enabled = true)
        val qobuzCfg = SourceConfig(id = "qobuz-1", kind = SourceKind.QOBUZ, enabled = true)
        val ytCfg = SourceConfig(id = "yt-1", kind = SourceKind.YOUTUBE, enabled = true)
        SourceRegistry.setEnabled(ytCfg.id, true)
        // Populate registry instances via add/update path by setting configs and triggering publish via setEnabled.
        SourceRegistry.configs.value = listOf(tidalCfg, qobuzCfg, ytCfg)
        SourceRegistry.setEnabled(tidalCfg.id, true)
        SourceRegistry.setEnabled(qobuzCfg.id, true)

        val tidalHttpCalls = AtomicInteger()
        val qobuzBrokerCalls = AtomicInteger()
        var failQobuzOnce = true

        LosslessProvider.httpForTest = { url, _, _, _ ->
            if ("/oauth2/token" in url) {
                200 to """{"access_token":"tok","expires_in":3600}"""
            } else {
                tidalHttpCalls.incrementAndGet()
                200 to """{"items":[]}"""
            }
        }
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, _, _, _ ->
            qobuzBrokerCalls.incrementAndGet()
            if (failQobuzOnce) {
                failQobuzOnce = false
                ZarzSession.TestReply(429, """{"error":"rate_limited"}""", mapOf("Retry-After" to "60"))
            } else {
                ZarzSession.TestReply(200, """{"tracks":{"items":[]}}""")
            }
        }

        val target = TrackMatcher.Target("Missing Track", "Indie Artist", durationSec = 210, videoId = "vid_miss_01")

        // 1. Live lookup: Tidal misses cleanly, Qobuz fails with 429 -> only Tidal is in checkedLosslessIds.
        val liveOutcome = SourceResolver.substituteForYouTubeWithOutcome(target)
        assertNull(liveOutcome.stream)
        assertEquals(setOf("tidal-1"), liveOutcome.checkedLosslessIds)
        val tidalAfterLive = tidalHttpCalls.get()
        val qobuzAfterLive = qobuzBrokerCalls.get()
        assertTrue(tidalAfterLive >= 1)
        assertEquals(1, qobuzAfterLive)

        // Reset throttle and clear caches so any repeat search would hit the fake network.
        ZarzSession.sharedThrottle.reset()
        LosslessProvider.Tidal.clearSearchCache()
        LosslessProvider.Qobuz.clearSearchCache()

        // 2. QualityUpgrade.lookAgain with that outcome: skips Tidal (0 new calls), asks Qobuz again!
        assertTrue(
            QualityUpgrade.settledForLess(
                mediaId = "vid_miss_01",
                target = target,
                inFlight = null,
                playing = StreamFormat(codec = "opus", kbps = 160),
                liveOutcome = CompletableDeferred(liveOutcome),
            ),
        )
        assertNull(QualityUpgrade.lookAgain("vid_miss_01", playingDurationSec = 210))
        assertEquals("cleanly missed Tidal must be skipped in upgradeFor", tidalAfterLive, tidalHttpCalls.get())
        assertTrue("Qobuz failed with 429 in live lookup so it must be asked again", qobuzBrokerCalls.get() > qobuzAfterLive)

        // 3. Now both Tidal and Qobuz miss cleanly -> QualityUpgrade.lookAgain skips BOTH (0 new calls).
        LosslessProvider.Tidal.clearSearchCache()
        LosslessProvider.Qobuz.clearSearchCache()
        val cleanBoth = SourceResolver.substituteForYouTubeWithOutcome(target)
        assertEquals(setOf("tidal-1", "qobuz-1"), cleanBoth.checkedLosslessIds)

        LosslessProvider.Tidal.clearSearchCache()
        LosslessProvider.Qobuz.clearSearchCache()
        val tidalBeforeSecond = tidalHttpCalls.get()
        val qobuzBeforeSecond = qobuzBrokerCalls.get()

        QualityUpgrade.forgetLastSession()
        assertTrue(
            QualityUpgrade.settledForLess(
                mediaId = "vid_miss_01",
                target = target,
                inFlight = null,
                playing = StreamFormat(codec = "opus", kbps = 160),
                liveOutcome = CompletableDeferred(cleanBoth),
            ),
        )
        assertNull(QualityUpgrade.lookAgain("vid_miss_01", playingDurationSec = 210))
        assertEquals("cleanly missed Tidal skipped", tidalBeforeSecond, tidalHttpCalls.get())
        assertEquals("cleanly missed Qobuz skipped (0 repeat broker calls)", qobuzBeforeSecond, qobuzBrokerCalls.get())
    }

    @Test
    fun `unverified provider at live lookup time is not recorded as a clean miss`() = runBlocking {
        verifySession(LosslessProvider.Tidal, "zarz_session_tidal-web")
        LosslessProvider.Qobuz.session.forget() // Qobuz unverified

        val tidalCfg = SourceConfig(id = "tidal-u", kind = SourceKind.TIDAL, enabled = true)
        val qobuzCfg = SourceConfig(id = "qobuz-u", kind = SourceKind.QOBUZ, enabled = true)
        val ytCfg = SourceConfig(id = "yt-u", kind = SourceKind.YOUTUBE, enabled = true)
        SourceRegistry.configs.value = listOf(tidalCfg, qobuzCfg, ytCfg)
        SourceRegistry.setEnabled(tidalCfg.id, true)
        SourceRegistry.setEnabled(qobuzCfg.id, true)

        LosslessProvider.httpForTest = { url, _, _, _ ->
            if ("/oauth2/token" in url) {
                200 to """{"access_token":"tok","expires_in":3600}"""
            } else {
                200 to """{"items":[]}"""
            }
        }

        val target = TrackMatcher.Target("Missing Track", "Indie Artist", durationSec = 210, videoId = "vid_unver")
        val outcome = SourceResolver.substituteForYouTubeWithOutcome(target)
        assertEquals("unverified Qobuz must NOT be in checkedLosslessIds", setOf("tidal-u"), outcome.checkedLosslessIds)
    }

    @Test
    fun `skipIdsAfterCleanLiveMiss enforces all four safety conditions`() {
        val clean = SourceResolver.LiveLookupResult(
            stream = null,
            timedOut = false,
            checkedLosslessIds = setOf("tidal-1", "qobuz-1"),
            targetDurationSec = 210,
        )
        val englishTarget = TrackMatcher.Target("Missing", "Artist", durationSec = 210)
        val hangulTarget = TrackMatcher.Target("밤편지", "아이유", durationSec = 210)

        // All 4 conditions satisfied -> skips checked providers.
        assertEquals(
            setOf("tidal-1", "qobuz-1"),
            QualityUpgrade.skipIdsAfterCleanLiveMiss(clean, englishTarget, 210, byHand = false, claudeAvailable = false),
        )
        // 1. Timed out -> skip nothing.
        assertEquals(
            emptySet<String>(),
            QualityUpgrade.skipIdsAfterCleanLiveMiss(clean.copy(timedOut = true), englishTarget, 210, byHand = false, claudeAvailable = false),
        )
        // 2. Duration changed or originally null -> skip nothing.
        assertEquals(
            emptySet<String>(),
            QualityUpgrade.skipIdsAfterCleanLiveMiss(clean, englishTarget, 215, byHand = false, claudeAvailable = false),
        )
        assertEquals(
            emptySet<String>(),
            QualityUpgrade.skipIdsAfterCleanLiveMiss(clean.copy(targetDurationSec = null), englishTarget, 210, byHand = false, claudeAvailable = false),
        )
        // 3. Manual quality upgrade -> skip nothing.
        assertEquals(
            emptySet<String>(),
            QualityUpgrade.skipIdsAfterCleanLiveMiss(clean, englishTarget, 210, byHand = true, claudeAvailable = false),
        )
        // 4. Hangul track with Claude enabled -> skip nothing; English track with Claude enabled -> still skips.
        assertEquals(
            emptySet<String>(),
            QualityUpgrade.skipIdsAfterCleanLiveMiss(clean, hangulTarget, 210, byHand = false, claudeAvailable = true),
        )
        assertEquals(
            setOf("tidal-1", "qobuz-1"),
            QualityUpgrade.skipIdsAfterCleanLiveMiss(clean, englishTarget, 210, byHand = false, claudeAvailable = true),
        )
    }
}
