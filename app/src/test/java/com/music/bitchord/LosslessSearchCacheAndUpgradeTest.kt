package com.music.bitchord

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.lyrics.OriginalNames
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
import kotlinx.coroutines.job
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
import kotlinx.coroutines.withTimeout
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
 *  - QualityUpgrade.lookAgain re-evaluates cached rows and alternative names.
 */
class LosslessSearchCacheAndUpgradeTest {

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
        LosslessProvider.Tidal.session.sleeper = { delay(it) }
        LosslessProvider.Qobuz.session.sleeper = { delay(it) }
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
        LosslessProvider.Tidal.session.sleeper = { delay(it) }
        LosslessProvider.Qobuz.session.sleeper = { delay(it) }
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
    fun `last caller leaves during initial cooldown`() = exerciseCancellation("cooldown")

    @Test
    fun `last caller leaves during 429 retry delay`() = exerciseCancellation("retry")

    @Test
    fun `last caller leaves on the wire and a clean answer is cached`() = exerciseCancellation("sent")

    @Test
    fun `late 429 sets the shared cooldown without another send`() = exerciseCancellation("late429")

    @Test
    fun `last caller leaves during 503 provider retry delay`() = runBlocking {
        verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
        val cache = LosslessSearchCache<String>(scope = this)
        val paused = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        LosslessProvider.Qobuz.session.sleeper = {
            paused.complete(Unit)
            resume.await()
        }
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, _, _, _ ->
            if (calls.incrementAndGet() == 1) {
                ZarzSession.TestReply(503, """{"code":"PROVIDER_UNAVAILABLE","origin":"provider","retryable":true}""")
            } else {
                ZarzSession.TestReply(200, "{}")
            }
        }
        val caller = launch {
            cache.get("track-503", true) {
                LosslessProvider.Qobuz.session.get("/qbz/track/search")
                "clean"
            }
        }
        withTimeout(5_000) { paused.await() }
        caller.cancelAndJoin()
        resume.complete(Unit)
        coroutineContext.job.children.toList().forEach { it.join() }
        assertEquals("no retry send after last caller leaves during 503 wait", 1, calls.get())
        assertEquals(0, cache.size())
    }

    @Test
    fun `last caller leaves before qobuz public fallback address`() = runBlocking {
        for (throwIo in listOf(false, true)) {
            LosslessProvider.Qobuz.clearSearchCache()
            verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
            val brokerEntered = CompletableDeferred<Unit>()
            val releaseBroker = CompletableDeferred<Unit>()
            val brokerCalls = AtomicInteger()
            val fallbackCalls = AtomicInteger()
            LosslessProvider.Qobuz.session.transportReplyForTest = { _, _, _, _ ->
                brokerCalls.incrementAndGet()
                brokerEntered.complete(Unit)
                releaseBroker.await()
                if (throwIo) throw IOException("broker down")
                ZarzSession.TestReply(500, "{}")
            }
            LosslessProvider.httpForTest = { _, _, _, _ ->
                fallbackCalls.incrementAndGet()
                200 to """{"tracks":{"items":[]}}"""
            }

            val caller = launch {
                LosslessProvider.Qobuz.search("fallback-$throwIo", 15)
            }
            withTimeout(5_000) { brokerEntered.await() }
            caller.cancelAndJoin()
            releaseBroker.complete(Unit)
            withTimeout(5_000) {
                while (LosslessProvider.Qobuz.searchCache.size() > 0 && fallbackCalls.get() == 0) {
                    delay(10)
                }
            }
            assertEquals("throwIo=$throwIo", 1, brokerCalls.get())
            assertEquals("throwIo=$throwIo must not hit qobuz fallback after all callers left", 0, fallbackCalls.get())
            assertEquals("throwIo=$throwIo", 0, LosslessProvider.Qobuz.searchCache.size())
        }
    }

    @Test
    fun `late answer after disabling provider or forgetting session is not cached`() = runBlocking {
        for (clearByForget in listOf(false, true)) {
            LosslessProvider.Qobuz.clearSearchCache()
            verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
            val qobuzCfg = SourceConfig(id = "qobuz-late", kind = SourceKind.QOBUZ, enabled = true)
            SourceRegistry.configs.value = listOf(qobuzCfg, SourceConfig(id = "yt-late", kind = SourceKind.YOUTUBE, enabled = true))

            val brokerEntered = CompletableDeferred<Unit>()
            val releaseBroker = CompletableDeferred<Unit>()
            val brokerCalls = AtomicInteger()
            LosslessProvider.Qobuz.session.transportReplyForTest = { _, _, _, _ ->
                val n = brokerCalls.incrementAndGet()
                if (n == 1) {
                    brokerEntered.complete(Unit)
                    releaseBroker.await()
                }
                val id = if (n == 1) 101 else 202
                ZarzSession.TestReply(
                    200,
                    """{"tracks":{"items":[{"id":$id,"title":"Late Song","performer":{"name":"Artist"},"duration":200,"streamable":true}]}}""",
                )
            }

            val first = async { LosslessProvider.Qobuz.search("late-$clearByForget", 15) }
            withTimeout(5_000) { brokerEntered.await() }
            if (clearByForget) {
                LosslessProvider.Qobuz.session.forget()
            } else {
                SourceRegistry.setEnabled(qobuzCfg.id, false)
            }
            releaseBroker.complete(Unit)

            assertEquals("101", first.await().single().id)
            assertEquals(
                "clearByForget=$clearByForget late answer must not repopulate search cache",
                0,
                LosslessProvider.Qobuz.searchCache.size(),
            )

            if (clearByForget) {
                verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
            } else {
                SourceRegistry.setEnabled(qobuzCfg.id, true)
            }
            val second = LosslessProvider.Qobuz.search("late-$clearByForget", 15)
            assertEquals("202", second.single().id)
            assertEquals("clearByForget=$clearByForget", 2, brokerCalls.get())
        }
    }

    private fun exerciseCancellation(stage: String) = runBlocking {
        verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
        val throttle = ZarzSession.sharedThrottle
        throttle.clock = { 10_000L }
        val cache = LosslessSearchCache<String>(scope = this)
        val paused = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        throttle.sleeper = {
            paused.complete(Unit)
            resume.await()
            throttle.reset()
        }
        if (stage == "cooldown") throttle.recordRateLimit(8000)
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, _, _, _ ->
            val n = calls.incrementAndGet()
            if (stage == "sent" || stage == "late429") {
                paused.complete(Unit)
                resume.await()
            }
            if ((stage == "retry" || stage == "late429") && n == 1) ZarzSession.TestReply(429, "{}", mapOf("Retry-After" to "1"))
            else ZarzSession.TestReply(200, "{}")
        }
        val caller = launch {
            cache.get("track", true) {
                LosslessProvider.Qobuz.session.get("/qbz/track/search")
                "clean"
            }
        }
        withTimeout(5000) { paused.await() }
        caller.cancelAndJoin()
        resume.complete(Unit)
        coroutineContext.job.children.toList().forEach { it.join() }
        assertEquals(if (stage == "cooldown") 0 else 1, calls.get())
        if (stage == "late429") assertTrue(throttle.isRateLimited)
        if (stage == "sent") assertEquals("clean", cache.get("track", true) { "duplicate" })
        else assertEquals(0, cache.size())
    }

    @Test
    fun `second lookup rechecks cached alternative at five seconds after live three second miss`() =
        exerciseUpgrade(214, false)

    @Test
    fun `second lookup retries a missing name answer`() = exerciseUpgrade(210, true)

    private fun exerciseUpgrade(seconds: Int, missingName: Boolean) = runBlocking {
        verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
        val q = SourceConfig(id = "q-up", kind = SourceKind.QOBUZ, enabled = true)
        SourceRegistry.configs.value = listOf(q, SourceConfig(id = "yt-up", kind = SourceKind.YOUTUBE, enabled = true))
        SourceRegistry.setEnabled(q.id, true)
        val searches = mutableSetOf<String>()
        var brokerCalls = 0
        var attempts = 0
        SourceResolver.otherNames = { _, _, accept ->
            if (++attempts > 1 || !missingName) accept(OriginalNames.Name("Alternate", "Artist"))
        }
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, url, _, _ ->
            brokerCalls++
            when {
                "/tickets" in url -> ZarzSession.TestReply(200, """{"ticket_id":"test"}""")
                "/dl/qbz" in url -> ZarzSession.TestReply(200, """{"url":"https://cdn.example/song.flac","bit_depth":24,"sampling_rate":96}""")
                else -> {
                    assertTrue("duplicate broker search", searches.add(url))
                    val items = if (url.contains("Alternate", ignoreCase = true)) {
                        """{"id":201,"title":"Alternate","performer":{"name":"Artist"},"duration":$seconds,"streamable":true}"""
                    } else ""
                    ZarzSession.TestReply(200, """{"tracks":{"items":[$items]}}""")
                }
            }
        }
        val slack = AppSettings.upgradeLengthSlackSeconds.value
        try {
            AppSettings.upgradeLengthSlackSeconds.value = 5
            val target = TrackMatcher.Target("Local", "Artist", durationSec = 210, videoId = "upgrade")
            assertNull(SourceResolver.substituteForYouTube(target))
            val liveCalls = brokerCalls
            assertTrue(QualityUpgrade.settledForLess("upgrade", target, playing = StreamFormat(codec = "opus", kbps = 160)))
            assertEquals(seconds, QualityUpgrade.lookAgain("upgrade", 210)?.durationSec)
            assertEquals(2, attempts)
            assertEquals(if (missingName) 3 else 2, brokerCalls - liveCalls)
        } finally {
            AppSettings.upgradeLengthSlackSeconds.value = slack
        }
    }
}
