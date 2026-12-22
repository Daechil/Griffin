package com.music.bitchord.data.sources.lossless

import android.content.Intent
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.LosslessBootReceiver
import com.music.bitchord.data.sources.MusicSource
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class LosslessCore5Test {

    private val store = mutableMapOf<String, String?>()

    @Before
    fun setUp() {
        store.clear()
        LosslessStore.read = { store[it] }
        LosslessStore.write = { key, value -> store[key] = value }
        ZarzSession.sharedThrottle.reset()
        LosslessProvider.httpForTest = null
        LosslessProvider.Tidal.session.clock = System::currentTimeMillis
        LosslessProvider.Qobuz.session.clock = System::currentTimeMillis
        LosslessProvider.Tidal.session.transportReplyForTest = null
        LosslessProvider.Qobuz.session.transportReplyForTest = null
        LosslessProvider.Tidal.session.forget()
        LosslessProvider.Qobuz.session.forget()
    }

    @After
    fun tearDown() {
        runBlocking { LosslessProvider.Tidal.tokenCache.clear() }
        LosslessProvider.httpForTest = null
        LosslessProvider.Tidal.session.clock = System::currentTimeMillis
        LosslessProvider.Qobuz.session.clock = System::currentTimeMillis
        LosslessProvider.Tidal.session.transportReplyForTest = null
        LosslessProvider.Qobuz.session.transportReplyForTest = null
        LosslessProvider.Tidal.session.forget()
        LosslessProvider.Qobuz.session.forget()
        ZarzSession.sharedThrottle.reset()
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    // ---- User-Agent separation (Broker vs Catalogue) ------------------------

    @Test
    fun catalogueUsesMornye551WhileBrokerUsesAppVersion() = runBlocking {
        assertEquals("Mornye/5.5.1", LosslessProvider.userAgent)

        val future = Instant.now().plus(Duration.ofHours(12)).toString()
        store["zarz_session_tidal-web"] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"s1","session_secret":"k1","expires_at":"$future"}"""
        store["zarz_session_qobuz-web"] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"s2","session_secret":"k2","expires_at":"$future"}"""
        LosslessProvider.Tidal.session.reload()
        LosslessProvider.Qobuz.session.reload()

        var tidalBrokerUa: String? = null
        var qobuzBrokerUa: String? = null
        LosslessProvider.Tidal.session.transportReplyForTest = { _, _, _, headers ->
            tidalBrokerUa = headers["User-Agent"]
            ZarzSession.TestReply(200, """{"ticket_id":"t1"}""")
        }
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, _, _, headers ->
            qobuzBrokerUa = headers["User-Agent"]
            ZarzSession.TestReply(200, """{"tracks":{"items":[]}}""")
        }

        val catalogueUas = mutableListOf<String?>()
        LosslessProvider.httpForTest = { url, _, headers, _ ->
            catalogueUas += headers["User-Agent"]
            if (url.contains("/oauth2/token")) {
                200 to """{"access_token":"tok_abc","expires_in":3600}"""
            } else {
                200 to """{"items":[]}"""
            }
        }

        LosslessProvider.Tidal.search("test", 5)
        LosslessProvider.Tidal.session.get("/tickets")
        LosslessProvider.Qobuz.search("test", 5)

        assertEquals("Mornye/tidal-web@1.2.5", tidalBrokerUa)
        assertEquals("Mornye/qobuz-web@1.2.21", qobuzBrokerUa)
        assertTrue(catalogueUas.isNotEmpty())
        assertTrue("catalogue requests must send Mornye/5.5.1, saw $catalogueUas", catalogueUas.all { it == "Mornye/5.5.1" })
    }

    // ---- Qobuz rate-limit fallback skip -------------------------------------

    @Test
    fun qobuzSearchSkipsPublicFallbackWhileBrokerIsRateLimited() = runBlocking {
        val future = Instant.now().plus(Duration.ofHours(12)).toString()
        store["zarz_session_qobuz-web"] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"s2","session_secret":"k2","expires_at":"$future"}"""
        LosslessProvider.Qobuz.session.reload()

        ZarzSession.sharedThrottle.recordRateLimit(60_000L)
        assertTrue(LosslessProvider.isRateLimited)

        var publicFallbackCalls = 0
        LosslessProvider.httpForTest = { _, _, _, _ ->
            publicFallbackCalls++
            200 to """{"tracks":{"items":[]}}"""
        }

        val err = runCatching { LosslessProvider.Qobuz.search("hello", 5) }.exceptionOrNull() as? ZarzException
        assertNotNull(err)
        assertTrue(err!!.rateLimited)
        assertEquals("must not hammer Qobuz public API while broker is rate-limited", 0, publicFallbackCalls)
    }

    // ---- TidalTokenCache.reject(used) race safety ---------------------------

    @Test
    fun tidalTokenCacheRejectOnlyClearsMatchingTokenInstance() = runBlocking {
        var now = Instant.parse("2026-12-18T12:00:00Z")
        val cache = TidalTokenCache(clock = { now })

        val fetchCount = AtomicInteger(0)
        val first = cache.get {
            fetchCount.incrementAndGet()
            String("token_value".toCharArray()) to 3600
        }
        assertEquals(1, fetchCount.get())

        // Stale token instance that was never cached does not clear the current token.
        cache.reject(String("token_value".toCharArray()))
        assertEquals(first, cache.peek())

        // Rejecting the exact cached instance clears it, and next get() fetches a fresh token.
        cache.reject(first)
        assertNull(cache.peek())

        val second = cache.get {
            fetchCount.incrementAndGet()
            String("token_value".toCharArray()) to 3600
        }
        assertEquals(2, fetchCount.get())
        assertTrue("fresh instance should be distinct", second !== first)

        // Late 401 from an older coroutine holding `first` must NOT wipe `second`.
        cache.reject(first)
        assertEquals("late 401 on stale token must not clear refreshed token", second, cache.peek())
    }

    // ---- Silent 6h/3h alarms & MY_PACKAGE_REPLACED --------------------------

    @Test
    fun silentEarlyLeadsNeverFireFailureNotificationsWhileFinalLeadsDo() = runBlocking {
        assertEquals(listOf(180), LosslessReminders.SILENT_LEADS_MINUTES)
        assertEquals(listOf(60, 30), LosslessReminders.NOTIFYING_LEADS_MINUTES)
        assertEquals(listOf(180, 60, 30), LosslessReminders.LEADS_MINUTES)

        // Unverified session guarantees renew() returns Outcome.Failed.
        LosslessProvider.Tidal.session.forget()

        var notifications = 0
        for (silentLead in listOf(360, 180)) {
            val outcome = LosslessReminders.handleAlarm(LosslessProvider.Tidal, silentLead) { notifications++ }
            assertTrue(outcome is LosslessReminders.Outcome.Failed)
        }
        assertEquals("silent 3h and retired 6h leads must never fire failure notifications", 0, notifications)

        for (notifyingLead in listOf(60, 30)) {
            val outcome = LosslessReminders.handleAlarm(LosslessProvider.Tidal, notifyingLead) { notifications++ }
            assertTrue(outcome is LosslessReminders.Outcome.Failed)
        }
        assertEquals("60m and 30m leads must notify on failure", 2, notifications)

        // Retired 360m alarm firing on a verified session must not trigger a broker renewal either.
        val future = Instant.now().plus(Duration.ofHours(6)).toString()
        store["zarz_session_tidal-web"] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"t1","session_secret":"tk1","expires_at":"$future"}"""
        LosslessProvider.Tidal.session.reload()
        var brokerCalls = 0
        LosslessProvider.Tidal.session.transportReplyForTest = { _, _, _, _ ->
            brokerCalls++
            ZarzSession.TestReply(200, """{"session_id":"t2","session_secret":"tk2","expires_at":"$future"}""")
        }
        val retiredOutcome = LosslessReminders.handleAlarm(LosslessProvider.Tidal, 360) { notifications++ }
        assertTrue(retiredOutcome is LosslessReminders.Outcome.Failed)
        assertEquals("retired 360m alarm must not call broker", 0, brokerCalls)
        assertEquals("retired 360m alarm must not notify", 2, notifications)
    }

    @Test
    fun alarmDrivenRenewalsNeverLoopAcrossSessionLengthsAndClockSkews() = runBlocking {
        val baseNow = Instant.parse("2026-12-23T00:00:00Z").toEpochMilli()
        val horizonMs = 24L * 60L * 60_000L
        val androidMinAlarmDelayMs = 5_000L
        val sessionLengthsMin = listOf(360L, 180L, 60L, 30L)
        val deviceClockSkewsMs = listOf(-2_000L, 0L, 2_000L) // negative = device behind server

        // Boundary check for the shared 15-minute scheduling guard.
        assertTrue(
            LosslessReminders.leadsToSchedule(
                endMs = baseNow + 180L * 60_000L + 15L * 60_000L - 1L,
                nowMs = baseNow,
            ).none { it.first == 180 },
        )
        assertTrue(
            LosslessReminders.leadsToSchedule(
                endMs = baseNow + 180L * 60_000L + 15L * 60_000L,
                nowMs = baseNow,
            ).any { it.first == 180 },
        )

        for (sessionLenMin in sessionLengthsMin) {
            val sessionLenMs = sessionLenMin * 60_000L
            for (skewMs in deviceClockSkewsMs) {
                LosslessProvider.Tidal.session.forget()
                LosslessProvider.Qobuz.session.forget()
                ZarzSession.sharedThrottle.reset()

                var deviceNow = baseNow
                LosslessProvider.Tidal.session.clock = { deviceNow }

                var seq = 0
                val initialExpiry = Instant.ofEpochMilli(deviceNow - skewMs + sessionLenMs).toString()
                store["zarz_session_tidal-web"] =
                    """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"s0","session_secret":"k0","expires_at":"$initialExpiry"}"""
                LosslessProvider.Tidal.session.reload()

                val renewalTimes = mutableListOf<Long>()
                LosslessProvider.Tidal.session.transportReplyForTest = { _, _, _, _ ->
                    seq++
                    renewalTimes += deviceNow
                    val nextExpiry = Instant.ofEpochMilli(deviceNow - skewMs + sessionLenMs).toString()
                    ZarzSession.TestReply(
                        200,
                        """{"session_id":"s$seq","session_secret":"k$seq","expires_at":"$nextExpiry"}""",
                    )
                }

                // Simulated AlarmManager per provider: lead -> clamped fireAtMs.
                val alarms = mutableMapOf<Int, Long>()
                val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
                try {
                    LosslessReminders.watch(
                        scope = watchScope,
                        cancel = { provider -> if (provider == LosslessProvider.Tidal) alarms.clear() },
                        schedule = { provider, lead, at ->
                            if (provider == LosslessProvider.Tidal) {
                                alarms[lead] = maxOf(at, deviceNow + androidMinAlarmDelayMs)
                            }
                        },
                        nowMs = { deviceNow },
                    )

                    var steps = 0
                    while (steps < 200) {
                        val next = alarms.entries.minByOrNull { it.value } ?: break
                        if (next.value > baseNow + horizonMs) break
                        alarms.remove(next.key)
                        deviceNow = next.value
                        steps++
                        val outcome = LosslessReminders.handleAlarm(LosslessProvider.Tidal, next.key) {}
                        assertTrue("session=${sessionLenMin}m skew=${skewMs}ms step=$steps", outcome is LosslessReminders.Outcome.Renewed)
                    }
                    assertTrue(
                        "alarm storm detected for session=${sessionLenMin}m skew=${skewMs}ms (steps=$steps)",
                        steps < 200,
                    )
                } finally {
                    watchScope.cancel()
                }

                val maxExpected = when (sessionLenMin) {
                    360L -> 10
                    180L -> 14
                    60L -> 52
                    30L -> 0
                    else -> error("unexpected length")
                }
                assertTrue(
                    "session=${sessionLenMin}m skew=${skewMs}ms had ${renewalTimes.size} renewals (> $maxExpected)",
                    renewalTimes.size <= maxExpected,
                )
                for (i in 1 until renewalTimes.size) {
                    val gap = renewalTimes[i] - renewalTimes[i - 1]
                    assertTrue(
                        "session=${sessionLenMin}m skew=${skewMs}ms renewal gap ${gap}ms < 15m",
                        gap >= LosslessReminders.MIN_ALARM_DELAY_MS,
                    )
                }
            }
        }
    }

    @Test
    fun shortSessionDueRefreshIsThrottledToFifteenMinutes() = runBlocking {
        var nowMs = Instant.parse("2026-12-23T00:00:00Z").toEpochMilli()
        val sessionLenMs = 30L * 60_000L
        LosslessProvider.Tidal.session.clock = { nowMs }
        val initialExpiry = Instant.ofEpochMilli(nowMs + sessionLenMs).toString()
        store["zarz_session_tidal-web"] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"s0","session_secret":"k0","expires_at":"$initialExpiry"}"""
        LosslessProvider.Tidal.session.reload()

        var seq = 0
        val refreshTimes = mutableListOf<Long>()
        LosslessProvider.Tidal.session.transportReplyForTest = { _, url, _, _ ->
            if ("/session/refresh" in url) {
                seq++
                refreshTimes += nowMs
                val nextExpiry = Instant.ofEpochMilli(nowMs + sessionLenMs).toString()
                ZarzSession.TestReply(200, """{"session_id":"s$seq","session_secret":"k$seq","expires_at":"$nextExpiry"}""")
            } else {
                ZarzSession.TestReply(200, """{"ok":true}""")
            }
        }

        // Simulate 5-minute watchExpiry ticks + API calls over 2 hours on a 30-minute session.
        repeat(24) {
            LosslessProvider.Tidal.session.renewOrCheck()
            LosslessProvider.Tidal.session.get("/qbz/track/search")
            nowMs += 5L * 60_000L
        }

        assertTrue("expected <= 8 due refreshes over 2h, got ${refreshTimes.size}", refreshTimes.size in 1..8)
        for (i in 1 until refreshTimes.size) {
            val gap = refreshTimes[i] - refreshTimes[i - 1]
            assertTrue("due refresh gap ${gap}ms < 15m", gap >= ZarzSession.MIN_DUE_REFRESH_INTERVAL_MS)
        }
    }

    @Test
    fun bootReceiverHandlesMyPackageReplacedAndRenewsNearExpirySessions() = runBlocking {
        assertTrue(LosslessBootReceiver.shouldHandleAction(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(LosslessBootReceiver.shouldHandleAction(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(LosslessBootReceiver.shouldHandleAction("android.intent.action.TIME_SET"))
        assertFalse(LosslessBootReceiver.shouldHandleAction(null))

        val now = Instant.now()
        val nearExpiry = now.plus(Duration.ofHours(2)).toString()
        val farExpiry = now.plus(Duration.ofHours(20)).toString()
        val extended = now.plus(Duration.ofHours(24)).toString()

        store["zarz_session_tidal-web"] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"t1","session_secret":"tk1","expires_at":"$nearExpiry"}"""
        store["zarz_session_qobuz-web"] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"q1","session_secret":"qk1","expires_at":"$farExpiry"}"""
        LosslessProvider.Tidal.session.reload()
        LosslessProvider.Qobuz.session.reload()

        var tidalRefreshed = 0
        var qobuzRefreshed = 0
        LosslessProvider.Tidal.session.transportReplyForTest = { _, _, _, _ ->
            tidalRefreshed++
            ZarzSession.TestReply(200, """{"session_id":"t2","session_secret":"tk2","expires_at":"$extended"}""")
        }
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, _, _, _ ->
            qobuzRefreshed++
            ZarzSession.TestReply(200, """{"session_id":"q2","session_secret":"qk2","expires_at":"$extended"}""")
        }

        var rearmCount = 0
        LosslessReminders.restoreAfterRestart(
            providers = listOf(LosslessProvider.Tidal, LosslessProvider.Qobuz),
            nowMs = { now.toEpochMilli() },
            rearm = { rearmCount++ },
        )

        assertEquals("near-expiry Tidal (<=6h) must renew on MY_PACKAGE_REPLACED", 1, tidalRefreshed)
        assertEquals("far-expiry Qobuz (>6h) should not renew unnecessarily", 0, qobuzRefreshed)
        assertEquals("rearm upfront + once more after renewal", 2, rearmCount)
    }

    // ---- Sequential Tidal/Qobuz resolution in SourceResolver ----------------

    private class RecordingLosslessSource(
        override val displayName: String,
        override val kind: SourceKind,
        private val delayMs: Long,
        private val hasTrack: Boolean,
        private val activeCounter: AtomicInteger,
        private val maxConcurrency: AtomicInteger,
        private val events: MutableList<String>,
    ) : MusicSource {
        override val configId = displayName
        var searchCount = 0
            private set

        override suspend fun health() = SourceHealth.Ok()

        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> {
            searchCount++
            val current = activeCounter.incrementAndGet()
            maxConcurrency.accumulateAndGet(current, ::maxOf)
            synchronized(events) { events += "$displayName:start" }
            try {
                delay(delayMs)
            } finally {
                synchronized(events) { events += "$displayName:end" }
                activeCounter.decrementAndGet()
            }
            if (!hasTrack) return emptyList()
            return listOf(
                Song(
                    videoId = "$displayName-track",
                    title = "Sequential Song",
                    artist = "Sequential Artist",
                    thumbnailUrl = null,
                    durationText = "3:20",
                    sourceQuality = "LOSSLESS",
                ),
            )
        }

        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream =
            SourceStream(url = "https://$displayName/$trackId", format = StreamFormat(codec = "flac", bitDepth = 16))
    }

    @Test
    fun sourceResolverEvaluatesTidalAndQobuzSequentiallyInBestAcrossAndForDownload() = runBlocking {
        val target = TrackMatcher.Target("Sequential Song", "Sequential Artist", durationSec = 200)

        // 1. bestAcross (waitForAll = true): Tidal finishes completely BEFORE Qobuz starts (maxConcurrency == 1).
        run {
            val active = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val events = mutableListOf<String>()
            val tidal = RecordingLosslessSource("Tidal", SourceKind.TIDAL, 40L, hasTrack = false, active, maxConcurrent, events)
            val qobuz = RecordingLosslessSource("Qobuz", SourceKind.QOBUZ, 20L, hasTrack = true, active, maxConcurrent, events)

            val winner = SourceResolver.bestAcross(
                listOf(tidal, qobuz),
                target,
                StreamRequest.Lossless,
                waitForAll = true,
            )
            assertEquals("Qobuz", winner?.first?.displayName)
            assertEquals("Tidal and Qobuz must never run concurrently", 1, maxConcurrent.get())
            assertTrue(events.indexOf("Tidal:end") < events.indexOf("Qobuz:start"))
        }

        // 2. bestAcross (waitForAll = false): Tidal hit stops immediately without asking Qobuz at all.
        run {
            val active = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val events = mutableListOf<String>()
            val tidal = RecordingLosslessSource("Tidal", SourceKind.TIDAL, 20L, hasTrack = true, active, maxConcurrent, events)
            val qobuz = RecordingLosslessSource("Qobuz", SourceKind.QOBUZ, 20L, hasTrack = true, active, maxConcurrent, events)

            val winner = SourceResolver.bestAcross(
                listOf(tidal, qobuz),
                target,
                StreamRequest.Lossless,
                waitForAll = false,
            )
            assertEquals("Tidal", winner?.first?.displayName)
            assertEquals(1, tidal.searchCount)
            assertEquals("Qobuz must not be called once Tidal answered", 0, qobuz.searchCount)
        }

        // 3. forDownload bitExact path: Tidal hit returns immediately without calling Qobuz; miss moves sequentially to Qobuz.
        run {
            val active = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val events = mutableListOf<String>()
            val tidal = RecordingLosslessSource("Tidal", SourceKind.TIDAL, 20L, hasTrack = true, active, maxConcurrent, events)
            val qobuz = RecordingLosslessSource("Qobuz", SourceKind.QOBUZ, 20L, hasTrack = true, active, maxConcurrent, events)

            val outcome = SourceResolver.resolveBitExactForDownload(
                bitExact = listOf(tidal, qobuz),
                target = target,
                request = StreamRequest.Lossless,
                strictLength = true,
            )
            assertEquals("Tidal", outcome.premium?.first?.displayName)
            assertEquals(1, tidal.searchCount)
            assertEquals("Qobuz must not be called on download when Tidal succeeded", 0, qobuz.searchCount)
        }

        run {
            val active = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val events = mutableListOf<String>()
            val tidal = RecordingLosslessSource("Tidal", SourceKind.TIDAL, 30L, hasTrack = false, active, maxConcurrent, events)
            val qobuz = RecordingLosslessSource("Qobuz", SourceKind.QOBUZ, 15L, hasTrack = true, active, maxConcurrent, events)

            val outcome = SourceResolver.resolveBitExactForDownload(
                bitExact = listOf(tidal, qobuz),
                target = target,
                request = StreamRequest.Lossless,
                strictLength = true,
            )
            assertEquals("Qobuz", outcome.premium?.first?.displayName)
            assertEquals(1, maxConcurrent.get())
            assertTrue(events.indexOf("Tidal:end") < events.indexOf("Qobuz:start"))
        }
    }
}
