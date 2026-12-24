package com.music.bitchord.data.sources.lossless

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class ZarzSessionTest {

    private val store = mutableMapOf<String, String?>()

    @Before
    fun setUp() {
        store.clear()
        LosslessStore.read = { store[it] }
        LosslessStore.write = { key, value -> store[key] = value }
        ZarzSession.sharedThrottle.reset()
    }

    @After
    fun tearDown() {
        ZarzSession.sharedThrottle.reset()
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    private fun seedRecord(
        appVersion: String,
        sessionId: String = "sess_1",
        sessionSecret: String = "secret_1",
        expiresAt: String = "2026-12-19T00:00:00Z",
    ) {
        val key = "zarz_session_" + appVersion.substringBefore('@')
        store[key] = """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"$sessionId","session_secret":"$sessionSecret","expires_at":"$expiresAt"}"""
    }

    /** Expected values computed independently from Mornye's `protocol::signed_headers` recipe. */
    @Test
    fun signsLikeMornye() {
        val headers = ZarzSession.signedHeaders(
            sessionId = "sess_abc",
            sessionSecret = "s3cret",
            appVersion = "tidal-web@1.2.5",
            method = "POST",
            path = "/v2/dl/tid",
            body = """{"id":"1"}""",
            nowMs = 1763600000123,
            nonce = "0123456789abcdef01234567",
        )
        assertEquals("2025-11-20T00:53:20.123Z", headers["X-Zarz-Timestamp"])
        assertEquals("5811967f540d300d249ab30ae681359a7815fdb5d3dc71a94be1d491006a6b27", headers["X-Zarz-Body-SHA256"])
        assertEquals("-Sc29Qr3jhQm3NKVc0iNBUBdh8cTtk6NkgQw9GLRd6I", headers["X-Zarz-Signature"])
        assertEquals("extension", headers["X-Zarz-Platform"])
    }

    @Test
    fun readsGrantFromCallbackOnly() {
        assertEquals("gr_4/56", ZarzSession.grantFrom("mornye://session-grant?cb_version=v2grant&state=n&grant=gr_4%2F56"))
        assertNull(ZarzSession.grantFrom("mornye://session-grant?state=n"))
        assertNull(ZarzSession.grantFrom("https://evil.example/?grant=x"))
    }

    // ---- 1. Retry-After parsing & BrokerThrottle ----------------------------

    @Test
    fun parsesRetryAfterIntegerHttpDatesAndJsonCappedAt900s() {
        val nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()

        // Integer seconds & 900s cap
        assertEquals(5_000L, ZarzSession.parseRetryAfterMs("5", null, nowMs))
        assertEquals(900_000L, ZarzSession.parseRetryAfterMs("3600", null, nowMs))

        // IMF-fixdate (RFC 1123)
        assertEquals(
            45_000L,
            ZarzSession.parseRetryAfterMs("Fri, 18 Dec 2026 12:00:45 GMT", null, nowMs),
        )

        // RFC 850 (obsolete 2-digit year)
        assertEquals(
            30_000L,
            ZarzSession.parseRetryAfterMs("Friday, 18-Dec-26 12:00:30 GMT", null, nowMs),
        )

        // ANSI C asctime() (including double space before single-digit day)
        val dec6NowMs = Instant.parse("2026-12-06T08:49:27Z").toEpochMilli()
        assertEquals(
            10_000L,
            ZarzSession.parseRetryAfterMs("Sun Dec  6 08:49:37 2026", null, dec6NowMs),
        )

        // JSON fallback: retry_after_seconds and retry_after
        assertEquals(
            7_000L,
            ZarzSession.parseRetryAfterMs(null, buildJsonObject { put("retry_after_seconds", 7) }, nowMs),
        )
        assertEquals(
            900_000L,
            ZarzSession.parseRetryAfterMs(null, buildJsonObject { put("retry_after", 2500) }, nowMs),
        )
    }

    @Test
    fun shortRateLimitRetriesUpToTwiceAndLongCooldownFailsFastAcrossProviders() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val slept = mutableListOf<Long>()
        val throttle = BrokerThrottle(
            clock = { nowMs },
            sleeper = { ms -> slept += ms; nowMs += ms },
        )

        seedRecord("tidal-web@1.2.5")
        seedRecord("qobuz-web@1.2.21")
        val tidal = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs }, sleeper = { nowMs += it })
        val qobuz = ZarzSession("qobuz-web@1.2.21", throttle = throttle, clock = { nowMs }, sleeper = { nowMs += it })

        // Short 429 (<=10s): retries twice (1200ms default + 4s header) and succeeds on 3rd attempt.
        var calls = 0
        tidal.transportReplyForTest = { _, _, _, _ ->
            calls++
            when (calls) {
                1 -> ZarzSession.TestReply(429, """{"code":"RATE_LIMITED"}""")
                2 -> ZarzSession.TestReply(429, """{"code":"RATE_LIMITED"}""", mapOf("Retry-After" to "4"))
                else -> ZarzSession.TestReply(200, """{"ok":true}""")
            }
        }
        val ok = tidal.get("/dl/tid")
        assertEquals("true", ok["ok"].toString())
        assertEquals(3, calls)
        assertEquals(listOf(1_200L, 4_000L), slept)

        // Long 429 (>10s): Fails-Fast immediately without sleeping, and blocks Qobuz too (shared throttle).
        slept.clear()
        var qobuzCalls = 0
        tidal.transportReplyForTest = { _, _, _, _ ->
            ZarzSession.TestReply(429, """{"code":"RATE_LIMITED","retry_after_seconds":60}""")
        }
        qobuz.transportReplyForTest = { _, _, _, _ ->
            qobuzCalls++
            ZarzSession.TestReply(200, """{"ok":true}""")
        }

        val tidalErr = runCatching { tidal.get("/dl/tid") }.exceptionOrNull() as? ZarzException
        assertNotNull(tidalErr)
        assertTrue(tidalErr!!.rateLimited)
        assertTrue("must not sleep on >10s cooldown", slept.isEmpty())

        val qobuzErr = runCatching { qobuz.get("/qbz/track/search?query=a") }.exceptionOrNull() as? ZarzException
        assertNotNull(qobuzErr)
        assertTrue(qobuzErr!!.rateLimited)
        assertEquals("shared throttle must block Qobuz before hitting network", 0, qobuzCalls)
    }

    @Test
    fun backgroundCallSkipsTailOfLongCooldownWhileForegroundWaits() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val slept = mutableListOf<Long>()
        val throttle = BrokerThrottle(
            clock = { nowMs },
            sleeper = { ms -> slept += ms; nowMs += ms },
        )
        throttle.recordRateLimit(60_000L, nowMs)
        // Advance to 3 seconds before cooldown ends (remaining <= 10s, still tail of a long window).
        nowMs += 57_000L

        seedRecord("tidal-web@1.2.5")
        val tidal = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs }, sleeper = { nowMs += it })
        var networkCalls = 0
        tidal.transportReplyForTest = { _, _, _, _ ->
            networkCalls++
            ZarzSession.TestReply(200, """{"ok":true}""")
        }

        // Background/prefetch call Fails-Fast without waiting out the tail.
        val bgErr = runCatching { tidal.get("/dl/tid", foreground = false) }.exceptionOrNull() as? ZarzException
        assertNotNull(bgErr)
        assertTrue(bgErr!!.rateLimited)
        assertEquals(0, networkCalls)
        assertTrue(slept.isEmpty())

        // Foreground call waits the remaining 3s and proceeds.
        val fgOk = tidal.get("/dl/tid", foreground = true)
        assertEquals("true", fgOk["ok"].toString())
        assertEquals(1, networkCalls)
        assertEquals(listOf(3_000L), slept)
    }

    // ---- 2. Broker User-Agent -----------------------------------------------

    @Test
    fun brokerRequestsSendMornyeAppVersionUserAgent() = runBlocking {
        val nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        seedRecord("tidal-web@1.2.5")
        val tidal = ZarzSession("tidal-web@1.2.5", clock = { nowMs })
        var seenUa: String? = null
        tidal.transportReplyForTest = { _, _, _, headers ->
            seenUa = headers["User-Agent"]
            ZarzSession.TestReply(200, """{"ok":true}""")
        }
        tidal.get("/tickets")
        assertEquals("Mornye/tidal-web@1.2.5", seenUa)
    }

    // ---- 3. Rejection recovery, transient preservation, 503 & sanitization --

    @Test
    fun originFilterDistinguishesGatewayFromProviderRejections() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("tidal-web@1.2.5")
        val session = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs })

        // Provider-origin 401/403/428 must NOT drop the broker session or trigger refresh.
        var calls = 0
        session.transportReplyForTest = { _, _, _, _ ->
            calls++
            ZarzSession.TestReply(403, """{"code":"REQUEST_AUTH_INVALID","origin":"provider"}""")
        }
        val err = runCatching { session.get("/dl/tid") }.exceptionOrNull()
        assertTrue("expected ZarzException, got $err", err is ZarzException)
        assertEquals(1, calls)
        assertTrue("session must remain verified on provider-origin 403", session.verified.value)
        assertFalse(session.expired.value)
    }

    @Test
    fun rejectionWithChallengeUrlLosesSessionImmediately() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("tidal-web@1.2.5")
        val session = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs })

        var calls = 0
        session.transportReplyForTest = { _, _, _, _ ->
            calls++
            ZarzSession.TestReply(
                428,
                """{"code":"VERIFY_REQUIRED","origin":"gateway","challenge_url":"https://api.zarz.moe/v2/challenge?id=c1"}""",
            )
        }
        val err = runCatching { session.get("/dl/tid") }.exceptionOrNull() as? VerificationRequired
        assertNotNull(err)
        assertEquals("https://api.zarz.moe/v2/challenge?id=c1", err!!.url)
        assertEquals(1, calls)
        assertFalse(session.verified.value)
        assertTrue(session.expired.value)
    }

    @Test
    fun firstRejectionRecoversViaForcedRefreshOn403RequestAuthInvalid() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("tidal-web@1.2.5", sessionId = "sess_old", sessionSecret = "sec_old")
        val session = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs })

        val seenUrls = mutableListOf<String>()
        val seenSessionHeaders = mutableListOf<String?>()
        session.transportReplyForTest = { _, url, _, headers ->
            seenUrls += url
            seenSessionHeaders += headers["X-Zarz-Session"]
            when {
                url.endsWith("/session/refresh") -> ZarzSession.TestReply(
                    200,
                    """{"session_id":"sess_new","session_secret":"sec_new","expires_at":"2026-12-20T00:00:00Z"}""",
                )
                headers["X-Zarz-Session"] == "sess_old" -> ZarzSession.TestReply(
                    403,
                    """{"code":"REQUEST_AUTH_INVALID","origin":"gateway"}""",
                )
                else -> ZarzSession.TestReply(200, """{"stream":"ok"}""")
            }
        }

        val reply = session.get("/dl/tid")
        assertEquals(""""ok"""", reply["stream"].toString())
        assertTrue(session.verified.value)
        assertFalse(session.expired.value)
        assertEquals(listOf("sess_old", "sess_old", "sess_new"), seenSessionHeaders)
        assertTrue(seenUrls[1].endsWith("/session/refresh"))
    }

    @Test
    fun secondConfirmedRejectionDropsSessionAndThrowsVerificationRequired() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("tidal-web@1.2.5", sessionId = "sess_old", sessionSecret = "sec_old")
        val session = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs })

        val losses = mutableListOf<Unit>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

        var refreshCalls = 0
        var dlCalls = 0
        session.transportReplyForTest = { _, url, _, _ ->
            if (url.endsWith("/session/refresh")) {
                refreshCalls++
                ZarzSession.TestReply(
                    200,
                    """{"session_id":"sess_refreshed","session_secret":"sec_refreshed","expires_at":"2026-12-20T00:00:00Z"}""",
                )
            } else {
                dlCalls++
                ZarzSession.TestReply(401, """{"code":"SESSION_INVALID","origin":"gateway"}""")
            }
        }

        val err = runCatching { session.get("/dl/tid") }.exceptionOrNull()
        yield()
        assertTrue("expected VerificationRequired, got $err", err is VerificationRequired)
        assertEquals(1, refreshCalls)
        assertEquals(2, dlCalls)
        assertFalse(session.verified.value)
        assertTrue(session.expired.value)
        assertEquals(1, losses.size)
        collector.cancel()
    }

    @Test
    fun concurrentCredentialRotationRetriesImmediatelyWithoutExtraRefresh() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("tidal-web@1.2.5", sessionId = "sess_1", sessionSecret = "sec_1")
        val session = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs })

        val firstInFlight = CompletableDeferred<Unit>()
        val allowFirstReply = CompletableDeferred<Unit>()
        val refreshCalls = AtomicInteger(0)
        val seenSessions = mutableListOf<String?>()

        session.transportReplyForTest = { _, url, _, headers ->
            when {
                url.endsWith("/session/refresh") -> {
                    refreshCalls.incrementAndGet()
                    ZarzSession.TestReply(
                        200,
                        """{"session_id":"sess_2","session_secret":"sec_2","expires_at":"2026-12-20T00:00:00Z"}""",
                    )
                }
                headers["X-Zarz-Session"] == "sess_1" -> {
                    seenSessions += "sess_1"
                    firstInFlight.complete(Unit)
                    allowFirstReply.await()
                    ZarzSession.TestReply(401, """{"code":"SESSION_INVALID","origin":"gateway"}""")
                }
                else -> {
                    seenSessions += headers["X-Zarz-Session"]
                    ZarzSession.TestReply(200, """{"ok":true}""")
                }
            }
        }

        val callJob = launch {
            val reply = session.get("/dl/tid")
            assertEquals("true", reply["ok"].toString())
        }
        firstInFlight.await()
        // Another coroutine rotates the session while the first call is still in flight.
        assertNotNull(session.renewNow())
        assertEquals(1, refreshCalls.get())

        allowFirstReply.complete(Unit)
        callJob.join()

        assertEquals("must not trigger a second refresh when credentials already rotated", 1, refreshCalls.get())
        assertEquals(listOf("sess_1", "sess_2"), seenSessions)
        assertTrue(session.verified.value)
    }

    @Test
    fun rejectedRefreshFallsBackToSilentBootstrapAndRecovers() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("tidal-web@1.2.5", sessionId = "sess_old", sessionSecret = "sec_old")
        val session = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs })

        var bootstrapCalls = 0
        session.transportReplyForTest = { _, url, _, headers ->
            when {
                url.endsWith("/session/refresh") -> ZarzSession.TestReply(
                    401,
                    """{"code":"SESSION_INVALID","origin":"gateway"}""",
                )
                url.contains("/bootstrap?") -> {
                    bootstrapCalls++
                    ZarzSession.TestReply(
                        200,
                        """{"session_id":"sess_boot","session_secret":"sec_boot","expires_at":"2026-12-20T00:00:00Z"}""",
                    )
                }
                headers["X-Zarz-Session"] == "sess_old" -> ZarzSession.TestReply(
                    401,
                    """{"code":"SESSION_INVALID","origin":"gateway"}""",
                )
                headers["X-Zarz-Session"] == "sess_boot" -> ZarzSession.TestReply(200, """{"recovered":true}""")
                else -> ZarzSession.TestReply(500, "{}")
            }
        }

        val reply = session.get("/dl/tid")
        assertEquals("true", reply["recovered"].toString())
        assertEquals(1, bootstrapCalls)
        assertTrue(session.verified.value)
        assertFalse(session.expired.value)
    }

    @Test
    fun transientRecoveryErrorPreservesSessionAndEnforces2sBootstrapCooldown() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("tidal-web@1.2.5", sessionId = "sess_1", sessionSecret = "sec_1")
        val session = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs })

        val losses = mutableListOf<Unit>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

        var bootstrapCalls = 0
        session.transportReplyForTest = { _, url, _, _ ->
            when {
                url.endsWith("/session/refresh") -> ZarzSession.TestReply(401, """{"code":"SESSION_INVALID"}""")
                url.contains("/bootstrap?") -> {
                    bootstrapCalls++
                    throw IOException("temporary network drop")
                }
                else -> ZarzSession.TestReply(401, """{"code":"SESSION_INVALID","origin":"gateway"}""")
            }
        }

        // First call: refresh rejected -> bootstrap throws IOException -> session preserved!
        val firstErr = runCatching { session.get("/dl/tid") }.exceptionOrNull()
        assertTrue("expected IOException, got $firstErr", firstErr is IOException)
        assertEquals(1, bootstrapCalls)
        assertTrue("stored session must be preserved on transient error", session.verified.value)
        assertFalse(session.expired.value)
        assertTrue(losses.isEmpty())

        // Second call within 2s: bootstrap cooldown suppresses rapid retry, still preserves session!
        nowMs += 500L
        val secondErr = runCatching { session.get("/dl/tid") }.exceptionOrNull()
        assertTrue(secondErr is ZarzException)
        assertEquals("2s bootstrap cooldown must skip rapid /bootstrap", 1, bootstrapCalls)
        assertTrue(session.verified.value)
        assertTrue(losses.isEmpty())

        // After 2s cooldown expires: /bootstrap is allowed again.
        nowMs += 2_000L
        runCatching { session.get("/dl/tid") }
        assertEquals(2, bootstrapCalls)
        assertTrue(session.verified.value)
        collector.cancel()
    }

    @Test
    fun forgetDuringInFlightRecoveryNeverGetsOverwritten() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        val refreshStarted = CompletableDeferred<Unit>()
        val finishRefresh = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            seedRecord("tidal-web@1.2.5", sessionId = "sess_1", sessionSecret = "sec_1")
            val session = ZarzSession("tidal-web@1.2.5", throttle = throttle, refreshScope = scope, clock = { nowMs })
            val losses = mutableListOf<Unit>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

            session.transportReplyForTest = { _, url, _, _ ->
                if (url.endsWith("/session/refresh")) {
                    refreshStarted.complete(Unit)
                    finishRefresh.await()
                    ZarzSession.TestReply(
                        200,
                        """{"session_id":"sess_ghost","session_secret":"sec_ghost","expires_at":"2026-12-20T00:00:00Z"}""",
                    )
                } else {
                    ZarzSession.TestReply(401, """{"code":"SESSION_INVALID","origin":"gateway"}""")
                }
            }

            val callJob = launch {
                runCatching { session.get("/dl/tid") }
            }
            refreshStarted.await()
            session.forget()
            finishRefresh.complete(Unit)
            callJob.join()
            yield()

            assertFalse("forget() must not be overwritten by in-flight refresh", session.verified.value)
            assertFalse("manual forget() must not mark session expired", session.expired.value)
            assertTrue("manual forget() must not emit lost", losses.isEmpty())
            assertTrue(store["zarz_session_tidal-web"]!!.contains("\"session_id\":\"\""))
            collector.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun strict503RetryChecksRetryableRetryModeAnd3sCap() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        val slept = mutableListOf<Long>()
        seedRecord("tidal-web@1.2.5")
        val session = ZarzSession(
            "tidal-web@1.2.5",
            throttle = throttle,
            clock = { nowMs },
            sleeper = { ms -> slept += ms; nowMs += ms },
        )

        // Retry-After > 3s -> Fail-Fast immediately (1 attempt, 0 sleeps).
        var attempts = 0
        session.transportReplyForTest = { _, _, _, _ ->
            attempts++
            ZarzSession.TestReply(
                503,
                """{"code":"PROVIDER_UNAVAILABLE","origin":"provider","retryable":true,"retry_mode":"same_operation"}""",
                mapOf("Retry-After" to "4"),
            )
        }
        assertTrue(runCatching { session.get("/dl/tid") }.exceptionOrNull() is ZarzException)
        assertEquals(1, attempts)
        assertTrue(slept.isEmpty())

        // retryable=false -> Fail-Fast immediately.
        attempts = 0
        session.transportReplyForTest = { _, _, _, _ ->
            attempts++
            ZarzSession.TestReply(
                503,
                """{"code":"PROVIDER_UNAVAILABLE","origin":"provider","retryable":false,"retry_mode":"same_operation"}""",
            )
        }
        assertTrue(runCatching { session.get("/dl/tid") }.exceptionOrNull() is ZarzException)
        assertEquals(1, attempts)

        // retry_mode != same_operation -> Fail-Fast immediately.
        attempts = 0
        session.transportReplyForTest = { _, _, _, _ ->
            attempts++
            ZarzSession.TestReply(
                503,
                """{"code":"PROVIDER_UNAVAILABLE","origin":"provider","retryable":true,"retry_mode":"reauthenticate"}""",
            )
        }
        assertTrue(runCatching { session.get("/dl/tid") }.exceptionOrNull() is ZarzException)
        assertEquals(1, attempts)

        // Valid 503 with Retry-After=2s -> retries and succeeds.
        attempts = 0
        session.transportReplyForTest = { _, _, _, _ ->
            attempts++
            if (attempts == 1) {
                ZarzSession.TestReply(
                    503,
                    """{"code":"PROVIDER_UNAVAILABLE","origin":"provider","retryable":true,"retry_mode":"same_operation"}""",
                    mapOf("Retry-After" to "2"),
                )
            } else {
                ZarzSession.TestReply(200, """{"ok":true}""")
            }
        }
        val ok = session.get("/dl/tid")
        assertEquals("true", ok["ok"].toString())
        assertEquals(2, attempts)
        assertEquals(listOf(2_000L), slept)
    }

    @Test
    fun sanitizesUnknownUpstreamFieldsToUnrecognized() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("tidal-web@1.2.5")
        val session = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs })

        session.transportReplyForTest = { _, _, _, _ ->
            ZarzSession.TestReply(
                400,
                """{"code":"EVIL_INJECTED_CODE","origin":"evil_origin","action":"evil_action","error":"secret upstream leak"}""",
            )
        }
        val err = runCatching { session.get("/dl/tid") }.exceptionOrNull() as? ZarzException
        assertNotNull(err)
        val msg = err!!.message.orEmpty()
        assertFalse("raw code leaked: $msg", msg.contains("EVIL_INJECTED_CODE"))
        assertFalse("raw origin leaked: $msg", msg.contains("evil_origin"))
        assertFalse("raw action leaked: $msg", msg.contains("evil_action"))
        assertFalse("raw error leaked: $msg", msg.contains("secret upstream leak"))
        assertTrue("expected <unrecognized> in $msg", msg.contains("code=<unrecognized>"))
        assertTrue("expected <unrecognized> in $msg", msg.contains("origin=<unrecognized>"))
        assertTrue("expected <unrecognized> in $msg", msg.contains("action=<unrecognized>"))
    }

    // ---- 4. Detached refreshScope & renewEarly 1h throttle ------------------

    @Test
    fun detachedRefreshScopeSurvivesCallerCancellation() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        val refreshStarted = CompletableDeferred<Unit>()
        val allowFinish = CompletableDeferred<Unit>()
        val persistDone = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            LosslessStore.write = { key, value ->
                store[key] = value
                if (value != null && value.contains("sess_rotated")) {
                    persistDone.complete(Unit)
                }
            }
            seedRecord("tidal-web@1.2.5", sessionId = "sess_1", sessionSecret = "sec_1", expiresAt = "2026-12-18T12:30:00Z")
            val session = ZarzSession("tidal-web@1.2.5", throttle = throttle, refreshScope = scope, clock = { nowMs })

            val refreshCount = AtomicInteger(0)
            session.transportReplyForTest = { _, url, _, _ ->
                if (url.endsWith("/session/refresh")) {
                    refreshCount.incrementAndGet()
                    refreshStarted.complete(Unit)
                    allowFinish.await()
                    ZarzSession.TestReply(
                        200,
                        """{"session_id":"sess_rotated","session_secret":"sec_rotated","expires_at":"2026-12-20T00:00:00Z"}""",
                    )
                } else {
                    ZarzSession.TestReply(200, "{}")
                }
            }

            val caller = launch { session.renewNow() }
            refreshStarted.await()
            // Simulate user skipping track (caller coroutine cancelled mid-refresh).
            caller.cancel()
            caller.join()

            allowFinish.complete(Unit)
            persistDone.await()

            assertEquals(1, refreshCount.get())
            assertTrue(session.verified.value)
            assertEquals(
                Instant.parse("2026-12-20T00:00:00Z").toEpochMilli(),
                session.expiresAtMs.value,
            )
            assertTrue(store["zarz_session_tidal-web"]!!.contains("sess_rotated"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun renewEarlyThrottlesPerProviderToOneHourAndSwallowsTransientErrors() = runBlocking {
        var nowMs = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("tidal-web@1.2.5", expiresAt = "2026-12-19T12:00:00Z")
        seedRecord("qobuz-web@1.2.21", expiresAt = "2026-12-19T12:00:00Z")
        val tidal = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs })
        val qobuz = ZarzSession("qobuz-web@1.2.21", throttle = throttle, clock = { nowMs })

        var tidalRefreshes = 0
        var qobuzRefreshes = 0
        tidal.transportReplyForTest = { _, _, _, _ ->
            tidalRefreshes++
            if (tidalRefreshes == 2) throw IOException("transient glitch")
            ZarzSession.TestReply(
                200,
                """{"session_id":"sess_1","session_secret":"secret_1","expires_at":"2026-12-20T12:00:00Z"}""",
            )
        }
        qobuz.transportReplyForTest = { _, _, _, _ ->
            qobuzRefreshes++
            ZarzSession.TestReply(
                200,
                """{"session_id":"sess_1","session_secret":"secret_1","expires_at":"2026-12-20T12:00:00Z"}""",
            )
        }

        // First call succeeds for Tidal; second call within 1h is throttled.
        assertTrue(tidal.renewEarly())
        assertFalse(tidal.renewEarly())
        assertEquals(1, tidalRefreshes)

        // Qobuz has its own independent 1h throttle.
        assertTrue(qobuz.renewEarly())
        assertEquals(1, qobuzRefreshes)

        // Advance 59m59s: still throttled.
        nowMs += 59L * 60_000L + 59_000L
        assertFalse(tidal.renewEarly())
        assertEquals(1, tidalRefreshes)

        // Advance past 1h: allowed again; transient IOException is swallowed and session stays valid.
        nowMs += 2_000L
        assertFalse(tidal.renewEarly())
        assertEquals(2, tidalRefreshes)
        assertTrue(tidal.verified.value)
        assertFalse(tidal.expired.value)
    }

    // ---- 5. Opaque 403 refusal rules & V2_BUSY 429 logging ------------------

    @Test
    fun opaque403RefusalCountsOnlyRefreshAndTicketsNotDlOrSessionRejections() = runBlocking {
        var nowMs = Instant.parse("2026-12-23T02:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("qobuz-web@1.2.21", expiresAt = "2026-12-23T08:00:00Z")
        val qobuz = ZarzSession("qobuz-web@1.2.21", throttle = throttle, clock = { nowMs })

        // /dl/qbz 403 and /qbz/track/search 403 must NOT count toward opaque refusal.
        qobuz.transportReplyForTest = { _, _, _, _ -> ZarzSession.TestReply(403, """{"error":"Forbidden"}""") }
        repeat(3) { runCatching { qobuz.post("/dl/qbz", buildJsonObject { put("id", "1") }) } }
        repeat(3) { runCatching { qobuz.get("/qbz/track/search?query=a") } }
        assertFalse("/dl/* and search 403 must not refuse provider", qobuz.isRefused())
        assertNull(qobuz.refusedUntilMs.value)

        // 403 REQUEST_AUTH_INVALID keeps today's gateway recovery path, not opaque refusal.
        qobuz.transportReplyForTest = { _, url, _, _ ->
            when {
                url.endsWith("/session/refresh") -> ZarzSession.TestReply(
                    200,
                    """{"session_id":"sess_2","session_secret":"sec_2","expires_at":"2026-12-23T10:00:00Z"}""",
                )
                else -> ZarzSession.TestReply(403, """{"code":"REQUEST_AUTH_INVALID","origin":"gateway"}""")
            }
        }
        val authErr = runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) }.exceptionOrNull()
        assertTrue("403 REQUEST_AUTH_INVALID must keep session-rejection path, got $authErr", authErr is VerificationRequired)
        assertFalse(qobuz.isRefused())

        // Re-seed: opaque 403 from /session/refresh + opaque 403 from /tickets triggers 30m refusal.
        seedRecord("qobuz-web@1.2.21", expiresAt = "2026-12-23T08:00:00Z")
        val fresh = ZarzSession("qobuz-web@1.2.21", throttle = throttle, clock = { nowMs })
        fresh.transportReplyForTest = { _, _, _, _ -> ZarzSession.TestReply(403, """{"error":"Forbidden"}""") }
        assertFalse(fresh.renewEarly())
        assertFalse("1 opaque 403 must not refuse yet", fresh.isRefused())
        runCatching { fresh.post("/tickets", buildJsonObject { put("provider", "qbz") }) }
        assertTrue("2 opaque 403s across refresh and tickets must refuse", fresh.isRefused())
        assertEquals(nowMs + ZarzSession.REFUSAL_COOLDOWN_MS, fresh.refusedUntilMs.value)
        assertTrue("session stays verified while refused", fresh.verified.value)
        assertFalse("session stays non-expired while refused", fresh.expired.value)
    }

    @Test
    fun opaqueRefusalRequiresTwoInARowAndResetsOnlyOnRefreshOrTicket2xx() = runBlocking {
        var nowMs = Instant.parse("2026-12-23T02:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("qobuz-web@1.2.21", expiresAt = "2026-12-23T08:00:00Z")
        val qobuz = ZarzSession("qobuz-web@1.2.21", throttle = throttle, clock = { nowMs })

        // 1st opaque 403 -> search 200 (must NOT reset) -> network/500/429 (neither count nor reset) -> 2nd opaque 403 -> refused.
        var step = 0
        qobuz.transportReplyForTest = { _, url, _, _ ->
            if ("/qbz/track/search" in url) {
                ZarzSession.TestReply(200, """{"tracks":{"items":[]}}""")
            } else {
                when (++step) {
                    1 -> ZarzSession.TestReply(403, """{"error":"Forbidden"}""")
                    2 -> throw IOException("temporary drop")
                    3 -> ZarzSession.TestReply(500, """{"error":"boom"}""")
                    4 -> ZarzSession.TestReply(429, """{"code":"RATE_LIMITED","retry_after_seconds":30}""")
                    else -> ZarzSession.TestReply(403, """{"error":"Forbidden"}""")
                }
            }
        }
        runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) }
        assertFalse(qobuz.isRefused())
        qobuz.get("/qbz/track/search?query=test")
        assertFalse(qobuz.isRefused())
        runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) } // IOException
        runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) } // 500
        runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) } // 429
        assertFalse("IOException, 500 and 429 must not count as opaque 403", qobuz.isRefused())
        nowMs += 31_000L // past 30s 429 cooldown
        runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) } // 2nd opaque 403
        assertTrue("2nd opaque 403 after non-resetting events must refuse", qobuz.isRefused())

        // In-memory only: store has no refusal state and a fresh ZarzSession is not refused.
        assertFalse(store["zarz_session_qobuz-web"]!!.contains("refused"))
        val reloaded = ZarzSession("qobuz-web@1.2.21", throttle = throttle, clock = { nowMs })
        assertFalse("refusal must be in-memory only", reloaded.isRefused())

        // 2xx from /tickets resets the count before hitting 2 in a row.
        var ticketStep = 0
        reloaded.transportReplyForTest = { _, _, _, _ ->
            when (++ticketStep) {
                1 -> ZarzSession.TestReply(403, """{"error":"Forbidden"}""")
                2 -> ZarzSession.TestReply(200, """{"ticket_id":"t1"}""")
                else -> ZarzSession.TestReply(403, """{"error":"Forbidden"}""")
            }
        }
        runCatching { reloaded.post("/tickets", buildJsonObject { put("provider", "qbz") }) }
        reloaded.post("/tickets", buildJsonObject { put("provider", "qbz") })
        runCatching { reloaded.post("/tickets", buildJsonObject { put("provider", "qbz") }) }
        assertFalse("2xx from /tickets must reset consecutive refusal count", reloaded.isRefused())
    }

    @Test
    fun refusalEndsOnTimeVerificationForgetExplicitRenewNowAndAllowsTrueExpiry() = runBlocking {
        var nowMs = Instant.parse("2026-12-23T02:00:00Z").toEpochMilli()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        seedRecord("qobuz-web@1.2.21", expiresAt = "2026-12-23T08:00:00Z")
        val qobuz = ZarzSession("qobuz-web@1.2.21", throttle = throttle, clock = { nowMs })

        val losses = mutableListOf<Unit>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { qobuz.lost.collect { losses += it } }

        var calls = 0
        qobuz.transportReplyForTest = { _, _, _, _ ->
            calls++
            ZarzSession.TestReply(403, """{"error":"Forbidden"}""")
        }
        repeat(2) { runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) } }
        assertTrue(qobuz.isRefused())
        assertEquals(2, calls)

        // While refused: scheduled renewEarly/renewOrCheck/broker calls make 0 network calls and emit no lost.
        assertFalse(qobuz.renewEarly())
        qobuz.renewOrCheck()
        runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) }
        assertEquals("no broker calls while refused", 2, calls)
        assertTrue(losses.isEmpty())

        // Explicit renewNow() makes 1 real call: opaque 403 starts a new 30m window.
        nowMs += 10L * 60_000L
        assertNull(qobuz.renewNow())
        assertEquals(3, calls)
        assertEquals(nowMs + ZarzSession.REFUSAL_COOLDOWN_MS, qobuz.refusedUntilMs.value)

        // Explicit renewNow() returning 2xx ends the refusal immediately.
        qobuz.transportReplyForTest = { _, _, _, _ ->
            calls++
            ZarzSession.TestReply(
                200,
                """{"session_id":"sess_ok","session_secret":"sec_ok","expires_at":"2026-12-23T09:00:00Z"}""",
            )
        }
        assertNotNull(qobuz.renewNow())
        assertEquals(4, calls)
        assertFalse(qobuz.isRefused())
        assertNull(qobuz.refusedUntilMs.value)

        // Re-enter refusal -> ends after 30 minutes.
        qobuz.transportReplyForTest = { _, _, _, _ -> ZarzSession.TestReply(403, """{"error":"Forbidden"}""") }
        repeat(2) { runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) } }
        assertTrue(qobuz.isRefused())
        nowMs += ZarzSession.REFUSAL_COOLDOWN_MS
        assertFalse("refusal must end after 30 minutes", qobuz.isRefused())
        assertNull(qobuz.refusedUntilMs.value)

        // Re-enter refusal -> ends on completeGrant() (new verification).
        repeat(2) { runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) } }
        assertTrue(qobuz.isRefused())
        qobuz.transportReplyForTest = { _, _, _, _ ->
            ZarzSession.TestReply(
                200,
                """{"session_id":"sess_v","session_secret":"sec_v","expires_at":"2026-12-23T03:00:00Z"}""",
            )
        }
        qobuz.completeGrant("gr_test")
        assertFalse("new verification must clear refusal", qobuz.isRefused())

        // Re-enter refusal -> ends on forget() (switch off).
        qobuz.transportReplyForTest = { _, _, _, _ -> ZarzSession.TestReply(403, """{"error":"Forbidden"}""") }
        repeat(2) { runCatching { qobuz.post("/tickets", buildJsonObject { put("provider", "qbz") }) } }
        assertTrue(qobuz.isRefused())
        qobuz.forget()
        assertFalse("switch off / forget must clear refusal", qobuz.isRefused())
        assertTrue(losses.isEmpty())

        // If the session expires while refused, the refusal window is respected (no /bootstrap
        // while refused, session stays held with null expiresAtMs); once the refusal window
        // elapses and silent /bootstrap is rejected, normal expired flow applies.
        seedRecord("qobuz-web@1.2.21", expiresAt = "2026-12-23T03:00:00Z")
        val expiring = ZarzSession("qobuz-web@1.2.21", throttle = throttle, clock = { nowMs })
        val expLosses = mutableListOf<Unit>()
        val expCollector = launch(start = CoroutineStart.UNDISPATCHED) { expiring.lost.collect { expLosses += it } }
        var expiringCalls = 0
        expiring.transportReplyForTest = { _, url, _, _ ->
            expiringCalls++
            if (url.contains("/bootstrap")) {
                ZarzSession.TestReply(403, """{"code":"VERIFY_REQUIRED"}""")
            } else {
                ZarzSession.TestReply(403, """{"error":"Forbidden"}""")
            }
        }
        repeat(2) { runCatching { expiring.post("/tickets", buildJsonObject { put("provider", "qbz") }) } }
        assertTrue(expiring.isRefused())
        val callsBeforeExpiry = expiringCalls
        nowMs = Instant.parse("2026-12-23T03:00:01Z").toEpochMilli()
        expiring.renewOrCheck()
        yield()
        assertEquals("refusal window must block background /bootstrap", callsBeforeExpiry, expiringCalls)
        assertTrue(expiring.verified.value)
        assertFalse(expiring.expired.value)
        assertNull(expiring.expiresAtMs.value)

        nowMs += ZarzSession.REFUSAL_COOLDOWN_MS
        expiring.renewOrCheck()
        yield()
        assertEquals(callsBeforeExpiry + 1, expiringCalls)
        assertFalse("rejected silent re-grant after refusal window must drop session", expiring.verified.value)
        assertTrue(expiring.expired.value)
        assertEquals(1, expLosses.size)
        assertNull(expiring.refusedUntilMs.value)

        collector.cancel()
        expCollector.cancel()
    }

    @Test
    fun recognizesV2BusyAndIncludesRetrySecondsIn429Message() = runBlocking {
        var nowMs = Instant.parse("2026-12-23T02:51:00Z").toEpochMilli()
        val slept = mutableListOf<Long>()
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { ms -> slept += ms; nowMs += ms })
        seedRecord("tidal-web@1.2.5", expiresAt = "2026-12-23T09:00:00Z")
        val tidal = ZarzSession("tidal-web@1.2.5", throttle = throttle, clock = { nowMs }, sleeper = { nowMs += it })

        var attempts = 0
        tidal.transportReplyForTest = { _, _, _, _ ->
            attempts++
            ZarzSession.TestReply(
                429,
                """{"error":"Server busy, retry shortly","code":"V2_BUSY","retry_after_seconds":7,"retry_after":7}""",
                mapOf("Retry-After" to "7"),
            )
        }
        val err = runCatching { tidal.post("/dl/tid", buildJsonObject { put("id", "1") }) }.exceptionOrNull() as? ZarzException
        assertNotNull(err)
        assertTrue(err!!.rateLimited)
        assertEquals(7L, err.retryAfterSeconds)
        val msg = err.message.orEmpty()
        assertTrue("expected code=V2_BUSY in $msg", msg.contains("code=V2_BUSY"))
        assertTrue("expected retryAfter=7s in $msg", msg.contains("retryAfter=7s"))
        assertFalse("V2_BUSY must not be <unrecognized>: $msg", msg.contains("<unrecognized>"))
        // Existing 429 retry count (2 retries = 3 attempts) remains unchanged.
        assertEquals(3, attempts)
        assertEquals(listOf(7_000L, 7_000L), slept)
    }
}
