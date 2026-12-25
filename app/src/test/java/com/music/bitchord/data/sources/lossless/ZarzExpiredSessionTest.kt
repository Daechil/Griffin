package com.music.bitchord.data.sources.lossless

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonPrimitive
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

class ZarzExpiredSessionTest {

    private val store = mutableMapOf<String, String?>()
    private val start = Instant.parse("2030-01-01T00:00:00Z")
    private val end = start.plusSeconds(2 * 3600)
    private val newEnd = end.plusSeconds(24 * 3600)
    private var nowMs = start.toEpochMilli()
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        store.clear()
        nowMs = start.toEpochMilli()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        LosslessStore.read = { store[it] }
        LosslessStore.write = { key, value -> store[key] = value }
        ZarzSession.sharedThrottle.reset()
    }

    @After
    fun tearDown() {
        scope.cancel()
        ZarzSession.sharedThrottle.reset()
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    private fun grant(expiry: Instant, id: String = "fixture", secret: String = "fixture-secret") =
        """{"session_id":"$id","session_secret":"$secret","expires_at":"$expiry"}"""

    private fun recordJson(expiry: Instant, id: String = "fixture", secret: String = "fixture-secret") =
        """{"install_id":"inst-1","session_id":"$id","session_secret":"$secret","expires_at":"$expiry"}"""

    private fun session(
        id: String,
        throttle: BrokerThrottle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it }),
        handler: suspend (method: String, url: String, body: String?, headers: Map<String, String>) -> ZarzSession.TestReply,
    ): ZarzSession = ZarzSession(
        appVersion = "past-end-$id@1",
        throttle = throttle,
        refreshScope = scope,
        clock = { nowMs },
        sleeper = { nowMs += it },
        userAgent = { "test" },
    ).apply {
        transportReplyForTest = handler
    }

    @Test
    fun reloadStartsSilentRegrantWithoutBlockingAndAcceptsSameCredentialsExtended() = runBlocking {
        nowMs = end.toEpochMilli()
        val bootstrapStarted = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<Unit>()
        val session = session("launch") { _, url, _, _ ->
            assertTrue("expected /bootstrap, got $url", url.contains("/bootstrap"))
            bootstrapStarted.complete(Unit)
            reply.await()
            ZarzSession.TestReply(200, grant(newEnd))
        }
        val losses = mutableListOf<Unit>()
        val verifiedValues = mutableListOf<Boolean>()
        val lossJob = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }
        val verifiedJob = launch(start = CoroutineStart.UNDISPATCHED) { session.verified.collect { verifiedValues += it } }

        store["zarz_session_past-end-launch"] = recordJson(end)
        session.reload()
        // reload() returns immediately without blocking on the network
        assertFalse(reply.isCompleted)

        withTimeout(5_000) {
            try {
                bootstrapStarted.await()
                assertTrue(session.verified.value)
                assertFalse(session.expired.value)
                assertNull(session.expiresAtMs.value)
            } finally {
                reply.complete(Unit)
            }
            session.expiresAtMs.first { it == newEnd.toEpochMilli() }
        }
        yield()
        assertTrue(session.verified.value)
        assertFalse(session.expired.value)
        assertTrue(losses.isEmpty())
        assertFalse("verified must not flicker to false during re-grant", verifiedValues.drop(1).any { !it })
        lossJob.cancel()
        verifiedJob.cancel()
    }

    @Test
    fun pastEndRequestRegrantsSilentlyWithNoLostEventAndNoVerifiedFlicker() = runBlocking {
        val calls = mutableListOf<String>()
        var bootstraps = 0
        val session = session("silent") { _, url, _, headers ->
            when {
                url.contains("/bootstrap") -> {
                    calls += "bootstrap"
                    ZarzSession.TestReply(200, if (++bootstraps == 1) grant(end) else grant(newEnd, "regranted", "new-sec"))
                }
                url.contains("/stream") -> {
                    calls += headers["X-Zarz-Session"].orEmpty()
                    ZarzSession.TestReply(200, """{"ok":true}""")
                }
                else -> error("Unexpected URL: $url")
            }
        }
        session.verificationUrl()
        val losses = mutableListOf<Unit>()
        val verifiedValues = mutableListOf<Boolean>()
        val lossJob = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }
        val verifiedJob = launch(start = CoroutineStart.UNDISPATCHED) { session.verified.collect { verifiedValues += it } }

        nowMs = end.toEpochMilli()
        val res = session.get("/stream")
        assertEquals(JsonPrimitive(true), res["ok"])
        assertEquals(listOf("bootstrap", "bootstrap", "regranted"), calls)
        assertTrue(session.verified.value)
        assertFalse(session.expired.value)
        assertEquals(newEnd.toEpochMilli(), session.expiresAtMs.value)
        assertTrue(losses.isEmpty())
        assertTrue(verifiedValues.all { it })
        lossJob.cancel()
        verifiedJob.cancel()
    }

    @Test
    fun challengeOnPastEndDropsSessionPreservesChallengeUrlAndSkipsSignedRequest() = runBlocking {
        var bootstraps = 0
        val session = session("challenge") { _, url, _, _ ->
            assertTrue(url.contains("/bootstrap"))
            when (++bootstraps) {
                1 -> ZarzSession.TestReply(200, grant(end))
                2 -> ZarzSession.TestReply(200, """{"challenge_id":"past-end-ch"}""")
                else -> error("Re-grant should not repeat")
            }
        }
        session.verificationUrl()
        val losses = mutableListOf<Unit>()
        val lossJob = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

        nowMs = end.toEpochMilli()
        val err = runCatching { session.get("/stream") }.exceptionOrNull() as? VerificationRequired
        yield()
        assertNotNull(err)
        assertTrue("challenge URL must be preserved: ${err!!.url}", err.url.contains("id=past-end-ch"))
        assertFalse(session.verified.value)
        assertTrue(session.expired.value)
        assertNull(session.expiresAtMs.value)
        assertEquals(1, losses.size)
        lossJob.cancel()
    }

    @Test
    fun rejectionOnPastEndDropsSessionWithoutRepeatingBootstrap() = runBlocking {
        var bootstraps = 0
        val session = session("refusal") { _, url, _, _ ->
            assertTrue(url.contains("/bootstrap"))
            when (++bootstraps) {
                1 -> ZarzSession.TestReply(200, grant(end))
                2 -> ZarzSession.TestReply(403, """{"code":"VERIFY_REQUIRED"}""")
                else -> error("Re-grant should not repeat")
            }
        }
        session.verificationUrl()
        val losses = mutableListOf<Unit>()
        val lossJob = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

        nowMs = end.toEpochMilli()
        repeat(2) {
            val err = runCatching { session.get("/stream") }.exceptionOrNull() as? VerificationRequired
            assertNotNull(err)
            assertEquals("", err!!.url)
        }
        yield()
        assertEquals(2, bootstraps)
        assertFalse(session.verified.value)
        assertTrue(session.expired.value)
        assertEquals(1, losses.size)
        lossJob.cancel()
    }

    @Test
    fun rejectionAfterPastEndRegrantDoesNotStartSecondBootstrap() = runBlocking {
        var bootstraps = 0
        val session = session("no-loop") { _, url, _, headers ->
            when {
                url.contains("/bootstrap") -> when (++bootstraps) {
                    1 -> ZarzSession.TestReply(200, grant(end))
                    2 -> ZarzSession.TestReply(200, grant(newEnd, "regranted", "sec2"))
                    else -> error("At most one re-grant per request")
                }
                url.contains("/stream") -> {
                    assertEquals("regranted", headers["X-Zarz-Session"])
                    ZarzSession.TestReply(401, """{"origin":"gateway","code":"SESSION_INVALID"}""")
                }
                else -> error("Unexpected URL: $url")
            }
        }
        session.verificationUrl()
        nowMs = end.toEpochMilli()
        val err = runCatching { session.get("/stream") }.exceptionOrNull()
        assertTrue(err is VerificationRequired)
        assertEquals(2, bootstraps)
        assertFalse(session.verified.value)
        assertTrue(session.expired.value)
    }

    @Test
    fun concurrentCallersShareOneBootstrapOnGrantAndOnNetworkFailure() = runBlocking {
        val bootstraps = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<Unit>()
        val session = session("concurrent-net") { _, url, _, _ ->
            when {
                url.contains("/bootstrap") -> when (bootstraps.incrementAndGet()) {
                    1 -> ZarzSession.TestReply(200, grant(end))
                    2 -> {
                        started.complete(Unit)
                        reply.await()
                        throw IOException("offline")
                    }
                    3 -> ZarzSession.TestReply(200, grant(newEnd, "regranted", "sec2"))
                    else -> error("Unexpected bootstrap")
                }
                url.contains("/stream") -> ZarzSession.TestReply(200, """{"ok":true}""")
                else -> error("Unexpected URL: $url")
            }
        }
        session.verificationUrl()
        val losses = mutableListOf<Unit>()
        val lossJob = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

        nowMs = end.toEpochMilli()
        withTimeout(5_000) {
            val first = async { runCatching { session.get("/stream") }.exceptionOrNull() }
            started.await()
            val second = async { runCatching { session.get("/stream") }.exceptionOrNull() }
            val watcher = async { session.renewOrCheck() }
            yield()
            assertFalse(second.isCompleted)
            reply.complete(Unit)
            assertTrue(first.await() is IOException)
            assertTrue(second.await() is IOException)
            watcher.await()
        }
        assertEquals(2, bootstraps.get())
        assertTrue(session.verified.value)
        assertFalse(session.expired.value)
        assertNull(session.expiresAtMs.value)
        assertTrue(losses.isEmpty())

        // After bootstrap cooldown passes, next request succeeds
        nowMs += ZarzSession.BOOTSTRAP_COOLDOWN_MS + 1_000L
        assertEquals(JsonPrimitive(true), session.get("/stream")["ok"])
        assertEquals(3, bootstraps.get())
        assertEquals(newEnd.toEpochMilli(), session.expiresAtMs.value)
        lossJob.cancel()
    }

    @Test
    fun transientStatuses408_425_500_409KeepSessionAndRetryAfterCooldown() = runBlocking {
        for ((status, payload) in listOf(
            408 to "{}",
            425 to "{}",
            500 to """{"error":"boom"}""",
            409 to """{"action":"retry_later"}""",
        )) {
            nowMs = start.toEpochMilli()
            var bootstraps = 0
            val session = session("temp-$status") { _, url, _, _ ->
                when {
                    url.contains("/bootstrap") -> when (++bootstraps) {
                        1 -> ZarzSession.TestReply(200, grant(end))
                        2 -> ZarzSession.TestReply(status, payload)
                        3 -> ZarzSession.TestReply(200, grant(newEnd, "regranted", "sec2"))
                        else -> error("Unexpected bootstrap for $status")
                    }
                    url.contains("/stream") -> ZarzSession.TestReply(200, """{"ok":true}""")
                    else -> error("Unexpected URL: $url")
                }
            }
            session.verificationUrl()
            nowMs = end.toEpochMilli()
            // 1st fails with HTTP status, 2nd hits bootstrap cooldown without calling broker again
            repeat(2) {
                val err = runCatching { session.get("/stream") }.exceptionOrNull()
                assertTrue("expected ZarzException for $status, got $err", err is ZarzException)
            }
            assertEquals("cooldown should prevent second bootstrap for $status", 2, bootstraps)
            assertTrue(session.verified.value)
            assertFalse(session.expired.value)
            assertNull(session.expiresAtMs.value)

            nowMs += ZarzSession.BOOTSTRAP_COOLDOWN_MS + 1_000L
            assertEquals(JsonPrimitive(true), session.get("/stream")["ok"])
            assertEquals(3, bootstraps)
        }
    }

    @Test
    fun bootstrap429KeepsSessionAndSharesThrottleAcrossProviders() = runBlocking {
        val throttle = BrokerThrottle(clock = { nowMs }, sleeper = { nowMs += it })
        var bootstraps = 0
        val session = session("rl-1", throttle) { _, url, _, _ ->
            when {
                url.contains("/bootstrap") -> when (++bootstraps) {
                    1 -> ZarzSession.TestReply(200, grant(end))
                    2 -> ZarzSession.TestReply(429, """{"retry_after":30}""")
                    3 -> ZarzSession.TestReply(200, grant(newEnd, "regranted", "sec2"))
                    else -> error("Unexpected bootstrap")
                }
                url.contains("/stream") -> ZarzSession.TestReply(200, """{"ok":true}""")
                else -> error("Unexpected URL: $url")
            }
        }
        val other = session("rl-2", throttle) { _, url, _, _ ->
            when {
                url.contains("/bootstrap") -> ZarzSession.TestReply(200, grant(newEnd, "other", "other-sec"))
                url.contains("/stream") -> ZarzSession.TestReply(200, """{"ok":true}""")
                else -> error("Unexpected URL: $url")
            }
        }
        session.verificationUrl()
        other.verificationUrl()

        nowMs = end.toEpochMilli()
        val e1 = runCatching { session.get("/stream") }.exceptionOrNull() as? ZarzException
        assertNotNull(e1)
        assertTrue(e1!!.rateLimited)
        val e2 = runCatching { other.get("/stream") }.exceptionOrNull() as? ZarzException
        assertNotNull(e2)
        assertTrue(e2!!.rateLimited)
        assertEquals(2, bootstraps)
        assertTrue(session.verified.value)
        assertFalse(session.expired.value)

        nowMs += 31_000L
        assertEquals(JsonPrimitive(true), session.get("/stream")["ok"])
        assertEquals(3, bootstraps)
    }

    @Test
    fun forgetDuringRegrantDiscardsGrantWithNoLostEvent() = runBlocking {
        var bootstraps = 0
        lateinit var session: ZarzSession
        session = session("forget") { _, url, _, _ ->
            assertTrue(url.contains("/bootstrap"))
            when (++bootstraps) {
                1 -> ZarzSession.TestReply(200, grant(end))
                2 -> {
                    session.forget()
                    ZarzSession.TestReply(200, grant(newEnd, "discarded", "sec-discard"))
                }
                else -> error("Forgotten session must not re-grant")
            }
        }
        session.verificationUrl()
        val losses = mutableListOf<Unit>()
        val lossJob = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

        nowMs = end.toEpochMilli()
        repeat(2) {
            assertTrue(runCatching { session.get("/stream") }.exceptionOrNull() is VerificationRequired)
        }
        yield()
        assertEquals(2, bootstraps)
        assertFalse(session.verified.value)
        assertFalse(session.expired.value)
        assertNull(session.expiresAtMs.value)
        assertTrue(losses.isEmpty())
        assertTrue(store["zarz_session_past-end-forget"]!!.contains("\"session_id\":\"\""))
        lossJob.cancel()
    }

    @Test
    fun mintsNewTicketAfterPastEndRegrantEvenWhenSessionExpiresMidRequest() = runBlocking {
        var bootstraps = 0
        var ticketSeq = 0
        val events = mutableListOf<String>()
        val session = session("ticket") { _, url, _, headers ->
            when {
                url.contains("/bootstrap") -> {
                    events += "bootstrap"
                    ZarzSession.TestReply(200, if (++bootstraps == 1) grant(end, "s1", "k1") else grant(newEnd, "s2", "k2"))
                }
                url.contains("/tickets") -> {
                    val sess = headers["X-Zarz-Session"].orEmpty()
                    val ticketId = "tkt_${++ticketSeq}_$sess"
                    events += "ticket:$sess->$ticketId"
                    if (ticketSeq == 1) {
                        // Session expires right after minting the first ticket, before outer /dl signs
                        nowMs = end.toEpochMilli()
                    }
                    ZarzSession.TestReply(200, """{"ticket_id":"$ticketId"}""")
                }
                url.contains("/dl/qbz") -> {
                    val sess = headers["X-Zarz-Session"].orEmpty()
                    val tkt = headers["X-Zarz-Ticket"].orEmpty()
                    events += "dl:$sess:$tkt"
                    assertEquals("s2", sess)
                    assertEquals("tkt_2_s2", tkt)
                    ZarzSession.TestReply(200, """{"url":"https://cdn.example/flac"}""")
                }
                else -> error("Unexpected URL: $url")
            }
        }
        session.verificationUrl()
        val result = session.post(
            path = "/dl/qbz",
            body = buildJsonObject { put("id", "123") },
        ) {
            val minted = session.post("/tickets", buildJsonObject { put("resource", "123") })
            val ticket = minted["ticket_id"]!!.toString().trim('"')
            mapOf("X-Zarz-Ticket" to ticket)
        }
        assertEquals(JsonPrimitive("https://cdn.example/flac"), result["url"])
        assertEquals(
            listOf("bootstrap", "ticket:s1->tkt_1_s1", "bootstrap", "ticket:s2->tkt_2_s2", "dl:s2:tkt_2_s2"),
            events,
        )
    }

    @Test
    fun renewNowSilentlyRegrantsPastEndSessionAndReturnsNewExpiry() = runBlocking {
        var bootstraps = 0
        val session = session("renew-now") { _, url, _, _ ->
            assertTrue(url.contains("/bootstrap"))
            ZarzSession.TestReply(200, if (++bootstraps == 1) grant(end) else grant(newEnd, "regranted", "sec2"))
        }
        session.verificationUrl()
        nowMs = end.toEpochMilli()
        val renewedUntil = session.renewNow()
        assertEquals(newEnd.toEpochMilli(), renewedUntil)
        assertTrue(session.verified.value)
        assertFalse(session.expired.value)
    }

    @Test
    fun p2_1_threeAmbiguousBootstrapRepliesDropSessionWhileResettingOnSuccessAndForget() = runBlocking {
        // 1. Ambiguous JSON 4xx (no rejection code), malformed 2xx, and empty 2xx {} each drop on strike 3.
        val ambiguousCases = listOf(
            "json-403" to ZarzSession.TestReply(403, """{"error":"unknown"}"""),
            "malformed-200" to ZarzSession.TestReply(200, "not-json"),
            "empty-200" to ZarzSession.TestReply(200, "{}"),
        )
        for ((name, reply) in ambiguousCases) {
            nowMs = start.toEpochMilli()
            var bootstraps = 0
            val session = session("strikes-$name") { _, url, _, _ ->
                assertTrue(url.contains("/bootstrap"))
                if (++bootstraps == 1) ZarzSession.TestReply(200, grant(end)) else reply
            }
            session.verificationUrl()
            val losses = mutableListOf<Unit>()
            val lossJob = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

            nowMs = end.toEpochMilli()
            // Strikes 1 and 2 stay transient and keep the session held
            repeat(2) { strike ->
                val err = runCatching { session.get("/stream") }.exceptionOrNull()
                assertTrue("$name strike ${strike + 1} must be transient, got $err", err is ZarzException)
                assertTrue("$name strike ${strike + 1} must keep verified", session.verified.value)
                assertFalse(session.expired.value)
                nowMs += ZarzSession.BOOTSTRAP_COOLDOWN_MS + 1_000L
            }
            // Strike 3 drops the session and emits lost once
            val third = runCatching { session.get("/stream") }.exceptionOrNull()
            yield()
            assertTrue("$name strike 3 must throw VerificationRequired, got $third", third is VerificationRequired)
            assertFalse(session.verified.value)
            assertTrue(session.expired.value)
            assertEquals(1, losses.size)
            lossJob.cancel()
        }

        // 2. Strike count resets on successful re-grant and on forget().
        nowMs = start.toEpochMilli()
        var seq = 0
        val resetSession = session("strikes-reset") { _, url, _, _ ->
            when {
                url.contains("/bootstrap") -> when (++seq) {
                    1 -> ZarzSession.TestReply(200, grant(end))
                    2, 3 -> ZarzSession.TestReply(403, """{"error":"ambiguous"}""")
                    4 -> ZarzSession.TestReply(200, grant(newEnd, "s2", "k2"))
                    5, 6 -> ZarzSession.TestReply(403, """{"error":"ambiguous"}""")
                    else -> ZarzSession.TestReply(200, grant(newEnd.plusSeconds(3600), "s3", "k3"))
                }
                else -> ZarzSession.TestReply(200, """{"ok":true}""")
            }
        }
        resetSession.verificationUrl()
        nowMs = end.toEpochMilli()
        repeat(2) {
            assertTrue(runCatching { resetSession.get("/stream") }.exceptionOrNull() is ZarzException)
            nowMs += ZarzSession.BOOTSTRAP_COOLDOWN_MS + 1_000L
        }
        // Success resets strike counter to 0
        assertEquals(JsonPrimitive(true), resetSession.get("/stream")["ok"])
        // Expire again -> 2 more ambiguous replies still stay transient (would have dropped if counter wasn't reset)
        nowMs = newEnd.toEpochMilli()
        repeat(2) {
            assertTrue(runCatching { resetSession.get("/stream") }.exceptionOrNull() is ZarzException)
            assertTrue(resetSession.verified.value)
            nowMs += ZarzSession.BOOTSTRAP_COOLDOWN_MS + 1_000L
        }
        resetSession.forget()
        assertFalse(resetSession.verified.value)
        assertFalse(resetSession.expired.value)
    }

    @Test
    fun p2_1_and_p3_5_html403And3xxNeverCountAsStrikesAndSetPastEndTrue() = runBlocking {
        val nonStrikeReplies = listOf(
            "html-403" to ZarzSession.TestReply(403, "<html><body>Cloudflare</body></html>", mapOf("Content-Type" to "text/html")),
            "redirect-302" to ZarzSession.TestReply(302, ""),
        )
        for ((name, reply) in nonStrikeReplies) {
            nowMs = start.toEpochMilli()
            var bootstraps = 0
            val session = session("nonstrike-$name") { _, _, _, _ ->
                if (++bootstraps == 1) ZarzSession.TestReply(200, grant(end)) else reply
            }
            session.verificationUrl()
            val losses = mutableListOf<Unit>()
            val lossJob = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

            nowMs = end.toEpochMilli()
            repeat(4) {
                val err = runCatching { session.get("/stream") }.exceptionOrNull()
                assertTrue("$name attempt must stay transient, got $err", err is ZarzException)
                nowMs += ZarzSession.BOOTSTRAP_COOLDOWN_MS + 1_000L
            }
            assertEquals(5, bootstraps)
            assertTrue(session.verified.value)
            assertTrue(session.pastEnd.value)
            assertFalse(session.expired.value)
            assertTrue(losses.isEmpty())
            lossJob.cancel()
        }
    }

    @Test
    fun p3_1_refusesToStoreAlreadyExpiredGrantInVerificationUrlAndCompleteGrant() = runBlocking {
        nowMs = end.toEpochMilli()
        val s1 = session("skew-boot") { _, _, _, _ ->
            ZarzSession.TestReply(200, grant(start, "exp-s1", "exp-k1"))
        }
        assertTrue(runCatching { s1.verificationUrl() }.exceptionOrNull() is ZarzException)
        assertFalse(s1.verified.value)
        assertNull(s1.expiresAtMs.value)
        assertNull(store["zarz_session_past-end-skew-boot"])

        val s2 = session("skew-exchange") { _, _, _, _ ->
            ZarzSession.TestReply(200, grant(start, "exp-s2", "exp-k2"))
        }
        assertTrue(runCatching { s2.completeGrant("gr_skew") }.exceptionOrNull() is ZarzException)
        assertFalse(s2.verified.value)
        assertNull(s2.expiresAtMs.value)
        assertNull(store["zarz_session_past-end-skew-exchange"])
    }

    @Test
    fun p3_2_concurrentLazyRegrantCallsIssueExactlyOneBootstrap() = runBlocking {
        val bootstraps = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val session = session("lazy-sf") { _, url, _, _ ->
            when {
                url.contains("/bootstrap") -> when (bootstraps.incrementAndGet()) {
                    1 -> ZarzSession.TestReply(200, grant(end))
                    2 -> {
                        gate.await()
                        ZarzSession.TestReply(200, grant(newEnd, "s2", "k2"))
                    }
                    else -> error("Single-flight violated: bootstrap #${bootstraps.get()}")
                }
                else -> ZarzSession.TestReply(200, """{"ok":true}""")
            }
        }
        session.verificationUrl()
        nowMs = end.toEpochMilli()

        withTimeout(5_000) {
            val jobs = List(8) { async(Dispatchers.Default) { session.get("/stream") } }
            gate.complete(Unit)
            jobs.forEach { assertEquals(JsonPrimitive(true), it.await()["ok"]) }
        }
        assertEquals(2, bootstraps.get())
    }

    @Test
    fun p3_4_renewEarlyRegrantsPastEndSessionWithinThrottle() = runBlocking {
        var bootstraps = 0
        var allowGrant = false
        val session = session("early-past-end") { _, url, _, _ ->
            assertTrue(url.contains("/bootstrap"))
            when (++bootstraps) {
                1 -> ZarzSession.TestReply(200, grant(end))
                else -> if (!allowGrant) ZarzSession.TestReply(503, "{}") else ZarzSession.TestReply(200, grant(newEnd, "s2", "k2"))
            }
        }
        session.verificationUrl()
        nowMs = end.toEpochMilli()

        // 1st foreground return hits past-end re-grant (503 -> transient, keeps session)
        assertFalse(session.renewEarly())
        assertEquals(2, bootstraps)
        assertTrue(session.verified.value)
        assertTrue(session.pastEnd.value)

        // Within 1-hour throttle -> skipped (0 broker calls)
        allowGrant = true
        nowMs += 10 * 60_000L
        assertFalse(session.renewEarly())
        assertEquals(2, bootstraps)

        // After 1 hour -> silently re-grants and clears pastEnd
        nowMs += ZarzSession.EARLY_RENEW_INTERVAL_MS
        assertTrue(session.renewEarly())
        assertEquals(3, bootstraps)
        assertTrue(session.verified.value)
        assertFalse(session.pastEnd.value)
        assertEquals(newEnd.toEpochMilli(), session.expiresAtMs.value)
    }

    /** [ZarzSession.renewing] as seen at each new end, on the thread that publishes it, and at each store write. */
    private suspend fun assertRenewingEndsBeforeTheNewEnd(session: ZarzSession, renew: suspend () -> Unit) {
        val atNewEnd = mutableListOf<Boolean>()
        val atWrite = mutableListOf<Boolean>()
        val watcher = scope.launch(Dispatchers.Unconfined) {
            session.expiresAtMs.collect { if (it == newEnd.toEpochMilli()) atNewEnd += session.renewing.value }
        }
        LosslessStore.write = { key, value -> store[key] = value; atWrite += session.renewing.value }
        withTimeout(5_000) { renew() }
        watcher.cancel()
        assertEquals("still renewing when the new end was published", listOf(false), atNewEnd)
        assertEquals("still renewing while saving", listOf(false), atWrite)
    }

    @Test
    fun renewingEndsBeforeARefreshPublishesItsNewEnd() = runBlocking {
        var onTheWire = false
        lateinit var session: ZarzSession
        session = session("order-refresh") { _, url, _, _ ->
            if (url.contains("/session/refresh")) onTheWire = session.renewing.value
            ZarzSession.TestReply(200, grant(if (url.contains("/bootstrap")) end else newEnd))
        }
        session.verificationUrl()
        assertRenewingEndsBeforeTheNewEnd(session) { assertEquals(newEnd.toEpochMilli(), session.renewNow()) }
        assertTrue("renewing must be true while the request is out", onTheWire)
    }

    @Test
    fun renewingEndsBeforeASilentRegrantPublishesItsNewEnd() = runBlocking {
        var bootstraps = 0
        val session = session("order-regrant") { _, _, _, _ ->
            ZarzSession.TestReply(200, grant(if (++bootstraps == 1) end else newEnd))
        }
        session.verificationUrl()
        nowMs = end.toEpochMilli()
        assertRenewingEndsBeforeTheNewEnd(session) { assertTrue(session.check()) }
    }

    @Test
    fun renewingEndsWhenTheRequestThrows() = runBlocking {
        val failures = listOf(IOException("offline"), CancellationException("cancelled"), IllegalStateException("odd"))
        for (failure in failures) {
            for (pastEnd in listOf(false, true)) {
                nowMs = start.toEpochMilli()
                val name = "${failure::class.java.simpleName}-$pastEnd"
                val seen = mutableListOf<Boolean>()
                var fail = false
                lateinit var session: ZarzSession
                session = session("throw-$name") { _, _, _, _ ->
                    if (fail) { seen += session.renewing.value; throw failure }
                    ZarzSession.TestReply(200, grant(end))
                }
                session.verificationUrl()
                fail = true
                if (pastEnd) nowMs = end.toEpochMilli()
                withTimeout(5_000) { runCatching { session.renewNow() } }
                assertEquals("$name: true while the request is out", listOf(true), seen)
                assertFalse("$name: false after it", session.renewing.value)
                assertTrue("$name: the session is kept", session.verified.value)
            }
        }
    }

    @Test
    fun renewingEndsAfterARejectedRequestRecoversOrLosesTheSession() = runBlocking {
        val rejections = mapOf(401 to "SESSION_INVALID", 403 to "REQUEST_AUTH_INVALID", 428 to "VERIFY_REQUIRED")
        for ((status, code) in rejections) {
            for (recovers in listOf(true, false)) {
                val name = "$status-$recovers"
                val rejection = ZarzSession.TestReply(status, """{"code":"$code","origin":"gateway"}""")
                val renewals = mutableListOf<Pair<String, Boolean>>()
                var bootstraps = 0
                lateinit var session: ZarzSession
                session = session("reject-$name") { _, url, _, headers ->
                    when {
                        url.contains("/session/refresh") -> {
                            renewals += "refresh" to session.renewing.value
                            rejection
                        }
                        url.contains("/bootstrap") -> if (++bootstraps == 1) {
                            ZarzSession.TestReply(200, grant(end))
                        } else {
                            renewals += "bootstrap" to session.renewing.value
                            if (recovers) ZarzSession.TestReply(200, grant(newEnd, "s2", "k2")) else rejection
                        }
                        headers["X-Zarz-Session"] == "s2" -> {
                            assertFalse("$name: the retry is not a renewal", session.renewing.value)
                            ZarzSession.TestReply(200, """{"ok":true}""")
                        }
                        else -> rejection
                    }
                }
                session.verificationUrl()
                val result = withTimeout(5_000) { runCatching { session.get("/stream") } }
                assertEquals(name, recovers, result.isSuccess)
                // 428 goes straight to the silent bootstrap.
                val expected = if (status == 428) listOf("bootstrap") else listOf("refresh", "bootstrap")
                assertEquals(name, expected.map { it to true }, renewals)
                assertFalse("$name: false after it", session.renewing.value)
                assertEquals(name, recovers, session.verified.value)
            }
        }
    }
}
