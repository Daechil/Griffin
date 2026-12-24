package com.music.bitchord.data.sources.lossless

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
}
