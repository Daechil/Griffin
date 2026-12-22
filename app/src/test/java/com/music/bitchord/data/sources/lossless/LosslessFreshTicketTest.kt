package com.music.bitchord.data.sources.lossless

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression tests for per-attempt ticket minting in [LosslessProvider.Tidal] and
 * [LosslessProvider.Qobuz], plus 428 direct silent re-bootstrap and bounded 429 budgets.
 *
 * The fake broker rejects any ticket presented a second time (`INVALID_TICKET`), so every
 * retry path (401, 428, 429, 503, concurrent rotation) would fail without per-attempt headers.
 */
class LosslessFreshTicketTest {

    private val store = mutableMapOf<String, String?>()
    private var nowMs = Instant.parse("2026-12-22T12:00:00Z").toEpochMilli()

    @Before
    fun setUp() {
        store.clear()
        LosslessStore.read = { store[it] }
        LosslessStore.write = { key, value -> store[key] = value }
        ZarzSession.sharedThrottle.reset()
        ZarzSession.sharedThrottle.clock = { nowMs }
        ZarzSession.sharedThrottle.sleeper = { ms -> nowMs += ms }
        for (provider in LosslessProvider.all) {
            provider.session.transportReplyForTest = null
            provider.session.transportForTest = null
            provider.session.clock = { nowMs }
            provider.session.sleeper = { ms -> nowMs += ms }
            provider.session.forget()
        }
    }

    @After
    fun tearDown() {
        for (provider in LosslessProvider.all) {
            provider.session.transportReplyForTest = null
            provider.session.transportForTest = null
            provider.session.clock = System::currentTimeMillis
            provider.session.sleeper = { delay(it) }
            provider.session.forget()
        }
        ZarzSession.sharedThrottle.reset()
        ZarzSession.sharedThrottle.clock = System::currentTimeMillis
        ZarzSession.sharedThrottle.sleeper = { delay(it) }
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    private fun seed(provider: LosslessProvider, sessionId: String = "s_initial", secret: String = "sec_initial") {
        val key = "zarz_session_" + provider.session.appVersion.substringBefore('@')
        store[key] = """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"$sessionId","session_secret":"$secret","expires_at":"2026-12-24T00:00:00Z"}"""
        provider.session.reload()
    }

    private fun successStreamBody(provider: LosslessProvider): String = when (provider) {
        LosslessProvider.Tidal -> {
            val bts = """{"mimeType":"audio/flac","urls":["https://cdn.example/tidal.flac"]}"""
            val encoded = Base64.getEncoder().encodeToString(bts.toByteArray(Charsets.UTF_8))
            """{"data":{"assetPresentation":"FULL","manifest":"$encoded","sampleRate":44100,"bitDepth":16}}"""
        }
        LosslessProvider.Qobuz -> {
            """{"download_url":"https://cdn.example/qobuz.flac","bit_depth":24,"sampling_rate":96}"""
        }
    }

    private fun dlPathOf(provider: LosslessProvider): String = when (provider) {
        LosslessProvider.Tidal -> "/dl/tid"
        LosslessProvider.Qobuz -> "/dl/qbz"
    }

    /**
     * Fake broker that issues sequential one-use tickets and rejects any reused ticket with 400.
     * [onFirstDownload] supplies the first response to `/dl/tid` or `/dl/qbz`.
     */
    private class SingleUseTicketBroker(
        private val provider: LosslessProvider,
        private val onFirstDownload: (attempt: Int, headers: Map<String, String>) -> ZarzSession.TestReply,
        private val onRefresh: () -> ZarzSession.TestReply = {
            ZarzSession.TestReply(
                200,
                """{"session_id":"s_refreshed","session_secret":"sec_refreshed","expires_at":"2026-12-25T00:00:00Z"}""",
            )
        },
        private val onBootstrap: () -> ZarzSession.TestReply = {
            ZarzSession.TestReply(
                200,
                """{"session_id":"s_bootstrapped","session_secret":"sec_bootstrapped","expires_at":"2026-12-25T00:00:00Z"}""",
            )
        },
    ) {
        private val ticketSeq = AtomicInteger(0)
        private val spentTickets = mutableSetOf<String>()
        val seenDownloadTickets = mutableListOf<String>()
        val seenDownloadSessions = mutableListOf<String>()
        val ticketCalls = AtomicInteger(0)
        val downloadCalls = AtomicInteger(0)
        val refreshCalls = AtomicInteger(0)
        val bootstrapCalls = AtomicInteger(0)

        fun handle(url: String, headers: Map<String, String>): ZarzSession.TestReply = when {
            url.endsWith("/tickets") -> {
                ticketCalls.incrementAndGet()
                val id = "tkt_${ticketSeq.incrementAndGet()}"
                ZarzSession.TestReply(200, """{"ticket_id":"$id"}""")
            }
            url.endsWith("/session/refresh") -> {
                refreshCalls.incrementAndGet()
                onRefresh()
            }
            url.contains("/bootstrap?") -> {
                bootstrapCalls.incrementAndGet()
                onBootstrap()
            }
            url.endsWith(
                when (provider) {
                    LosslessProvider.Tidal -> "/dl/tid"
                    LosslessProvider.Qobuz -> "/dl/qbz"
                },
            ) -> {
                val ticket = headers["X-Zarz-Ticket"].orEmpty()
                seenDownloadTickets += ticket
                seenDownloadSessions += headers["X-Zarz-Session"].orEmpty()
                if (ticket.isBlank() || !spentTickets.add(ticket)) {
                    ZarzSession.TestReply(400, """{"code":"INVALID_TICKET","origin":"gateway"}""")
                } else {
                    val attempt = downloadCalls.incrementAndGet()
                    if (attempt == 1) onFirstDownload(attempt, headers)
                    else {
                        val body = when (provider) {
                            LosslessProvider.Tidal -> {
                                val bts = """{"mimeType":"audio/flac","urls":["https://cdn.example/tidal.flac"]}"""
                                val encoded = Base64.getEncoder().encodeToString(bts.toByteArray(Charsets.UTF_8))
                                """{"data":{"assetPresentation":"FULL","manifest":"$encoded","sampleRate":44100,"bitDepth":16}}"""
                            }
                            LosslessProvider.Qobuz -> {
                                """{"download_url":"https://cdn.example/qobuz.flac","bit_depth":24,"sampling_rate":96}"""
                            }
                        }
                        ZarzSession.TestReply(200, body)
                    }
                }
            }
            else -> ZarzSession.TestReply(404, """{"code":"NOT_FOUND"}""")
        }
    }

    // ---- 401, 428, 429, 503 with single-use ticket enforcement (both providers) ----

    @Test
    fun bothProvidersMintFreshTicketAfter401Refresh() = runBlocking {
        for (provider in LosslessProvider.all) {
            seed(provider)
            val broker = SingleUseTicketBroker(
                provider = provider,
                onFirstDownload = { _, _ ->
                    ZarzSession.TestReply(401, """{"code":"SESSION_INVALID","origin":"gateway"}""")
                },
            )
            provider.session.transportReplyForTest = { _, url, _, headers -> broker.handle(url, headers) }

            val stream = provider.stream("12345")
            assertNotNull("${provider.label}: stream should succeed after 401 refresh", stream)
            assertEquals(1, broker.refreshCalls.get())
            assertEquals(0, broker.bootstrapCalls.get())
            assertEquals(2, broker.ticketCalls.get())
            assertEquals(listOf("tkt_1", "tkt_2"), broker.seenDownloadTickets)
            assertEquals(listOf("s_initial", "s_refreshed"), broker.seenDownloadSessions)
            assertTrue(provider.session.verified.value)
            assertFalse(provider.session.expired.value)
        }
    }

    @Test
    fun bothProvidersMintFreshTicketAfter428DirectBootstrapWithoutCallingRefresh() = runBlocking {
        for (provider in LosslessProvider.all) {
            seed(provider)
            // Even when /session/refresh would answer 200, 428 must go straight to /bootstrap.
            val broker = SingleUseTicketBroker(
                provider = provider,
                onFirstDownload = { _, _ ->
                    ZarzSession.TestReply(428, """{"code":"VERIFY_REQUIRED","origin":"gateway"}""")
                },
            )
            provider.session.transportReplyForTest = { _, url, _, headers -> broker.handle(url, headers) }

            val stream = provider.stream("12345")
            assertNotNull("${provider.label}: stream should succeed after 428 silent bootstrap", stream)
            assertEquals("${provider.label}: 428 must skip /session/refresh", 0, broker.refreshCalls.get())
            assertEquals("${provider.label}: 428 must call /bootstrap directly", 1, broker.bootstrapCalls.get())
            assertEquals(2, broker.ticketCalls.get())
            assertEquals(listOf("tkt_1", "tkt_2"), broker.seenDownloadTickets)
            assertEquals(listOf("s_initial", "s_bootstrapped"), broker.seenDownloadSessions)
            assertTrue(provider.session.verified.value)
            assertFalse(provider.session.expired.value)
        }
    }

    @Test
    fun bothProvidersMintFreshTicketAfter429Retry() = runBlocking {
        for (provider in LosslessProvider.all) {
            ZarzSession.sharedThrottle.reset()
            seed(provider)
            val broker = SingleUseTicketBroker(
                provider = provider,
                onFirstDownload = { _, _ ->
                    ZarzSession.TestReply(
                        429,
                        """{"code":"RATE_LIMITED"}""",
                        mapOf("Retry-After" to "2"),
                    )
                },
            )
            provider.session.transportReplyForTest = { _, url, _, headers -> broker.handle(url, headers) }

            val stream = provider.stream("12345")
            assertNotNull("${provider.label}: stream should succeed after 429 retry", stream)
            assertEquals(2, broker.ticketCalls.get())
            assertEquals(listOf("tkt_1", "tkt_2"), broker.seenDownloadTickets)
            assertTrue(provider.session.verified.value)
        }
    }

    @Test
    fun bothProvidersMintFreshTicketAfter503ProviderRetry() = runBlocking {
        for (provider in LosslessProvider.all) {
            seed(provider)
            val broker = SingleUseTicketBroker(
                provider = provider,
                onFirstDownload = { _, _ ->
                    ZarzSession.TestReply(
                        503,
                        """{"code":"PROVIDER_UNAVAILABLE","origin":"provider","retryable":true,"retry_mode":"same_operation"}""",
                        mapOf("Retry-After" to "1"),
                    )
                },
            )
            provider.session.transportReplyForTest = { _, url, _, headers -> broker.handle(url, headers) }

            val stream = provider.stream("12345")
            assertNotNull("${provider.label}: stream should succeed after 503 retry", stream)
            assertEquals(2, broker.ticketCalls.get())
            assertEquals(listOf("tkt_1", "tkt_2"), broker.seenDownloadTickets)
            assertTrue(provider.session.verified.value)
        }
    }

    // ---- 428 network error vs real challenge --------------------------------

    @Test
    fun verifyRequired428KeepsSessionOnBootstrapNetworkError() = runBlocking {
        seed(LosslessProvider.Tidal)
        val broker = SingleUseTicketBroker(
            provider = LosslessProvider.Tidal,
            onFirstDownload = { _, _ ->
                ZarzSession.TestReply(428, """{"code":"VERIFY_REQUIRED","origin":"gateway"}""")
            },
            onBootstrap = { throw IOException("connection reset") },
        )
        LosslessProvider.Tidal.session.transportReplyForTest = { _, url, _, headers -> broker.handle(url, headers) }

        val err = runCatching { LosslessProvider.Tidal.stream("99") }.exceptionOrNull()
        assertTrue("expected IOException, got $err", err is IOException)
        assertEquals(1, broker.bootstrapCalls.get())
        assertEquals(0, broker.refreshCalls.get())
        assertTrue("network error during 428 re-bootstrap must keep session", LosslessProvider.Tidal.session.verified.value)
        assertFalse(LosslessProvider.Tidal.session.expired.value)
    }

    @Test
    fun verifyRequired428DropsSessionOnRealChallenge() = runBlocking {
        seed(LosslessProvider.Qobuz)
        val broker = SingleUseTicketBroker(
            provider = LosslessProvider.Qobuz,
            onFirstDownload = { _, _ ->
                ZarzSession.TestReply(428, """{"code":"VERIFY_REQUIRED","origin":"gateway"}""")
            },
            onBootstrap = {
                ZarzSession.TestReply(200, """{"challenge_url":"https://api.zarz.moe/v2/challenge?id=c428"}""")
            },
        )
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, url, _, headers -> broker.handle(url, headers) }

        val err = runCatching { LosslessProvider.Qobuz.stream("99") }.exceptionOrNull() as? VerificationRequired
        assertNotNull("expected VerificationRequired", err)
        assertEquals("https://api.zarz.moe/v2/challenge?id=c428", err!!.url)
        assertEquals(1, broker.bootstrapCalls.get())
        assertFalse("challenge must drop session", LosslessProvider.Qobuz.session.verified.value)
        assertTrue(LosslessProvider.Qobuz.session.expired.value)
    }

    // ---- Ticket failure preservation & bounded 429 budget -------------------

    @Test
    fun failedTicketRequestSurfacesErrorWithoutDroppingGoodSession() = runBlocking {
        seed(LosslessProvider.Tidal)
        var dlCalls = 0
        LosslessProvider.Tidal.session.transportReplyForTest = { _, url, _, _ ->
            if (url.endsWith("/tickets")) {
                ZarzSession.TestReply(500, """{"code":"INTERNAL_ERROR"}""")
            } else {
                dlCalls++
                ZarzSession.TestReply(200, successStreamBody(LosslessProvider.Tidal))
            }
        }

        val err = runCatching { LosslessProvider.Tidal.stream("555") }.exceptionOrNull() as? ZarzException
        assertNotNull("expected ZarzException from failed /tickets", err)
        assertTrue(err!!.message.orEmpty().contains("500"))
        assertEquals(0, dlCalls)
        assertTrue("failed ticket must not drop good session", LosslessProvider.Tidal.session.verified.value)
        assertFalse(LosslessProvider.Tidal.session.expired.value)
    }

    @Test
    fun rateLimitRetriesStayBoundedAcrossNestedTicketsAndDownload() = runBlocking {
        seed(LosslessProvider.Tidal)
        var totalCalls = 0
        var ticket429s = 0
        var dl429s = 0
        LosslessProvider.Tidal.session.transportReplyForTest = { _, url, _, _ ->
            totalCalls++
            when {
                url.endsWith("/tickets") && ticket429s == 0 -> {
                    ticket429s++
                    ZarzSession.TestReply(429, """{"code":"RATE_LIMITED"}""", mapOf("Retry-After" to "1"))
                }
                url.endsWith("/tickets") -> {
                    ZarzSession.TestReply(200, """{"ticket_id":"tkt_$totalCalls"}""")
                }
                url.endsWith(dlPathOf(LosslessProvider.Tidal)) -> {
                    dl429s++
                    ZarzSession.TestReply(429, """{"code":"RATE_LIMITED"}""", mapOf("Retry-After" to "1"))
                }
                else -> ZarzSession.TestReply(500, "{}")
            }
        }

        val err = runCatching { LosslessProvider.Tidal.stream("777") }.exceptionOrNull() as? ZarzException
        assertNotNull(err)
        assertTrue(err!!.rateLimited)
        // Shared budget = MAX_RATE_LIMIT_RETRIES (2):
        // attempt 0 -> /tickets 429 (retry #1) -> /tickets 200 -> /dl/tid 429 (retry #2)
        // -> /tickets 200 -> /dl/tid 429 (budget exhausted -> fail fast).
        assertEquals(1, ticket429s)
        assertEquals(2, dl429s)
        assertEquals(5, totalCalls)
        assertTrue(LosslessProvider.Tidal.session.verified.value)
    }

    @Test
    fun concurrentCredentialRotationRetriesDownloadWithFreshTicket() = runBlocking {
        seed(LosslessProvider.Tidal, sessionId = "s_1", secret = "sec_1")
        val dlInFlight = CompletableDeferred<Unit>()
        val allowDlReply = CompletableDeferred<Unit>()
        val ticketSeq = AtomicInteger(0)
        val spent = mutableSetOf<String>()
        val seenTickets = mutableListOf<String>()
        val seenSessions = mutableListOf<String>()

        LosslessProvider.Tidal.session.transportReplyForTest = { _, url, _, headers ->
            when {
                url.endsWith("/tickets") -> {
                    ZarzSession.TestReply(200, """{"ticket_id":"tkt_${ticketSeq.incrementAndGet()}"}""")
                }
                url.endsWith("/session/refresh") -> {
                    ZarzSession.TestReply(
                        200,
                        """{"session_id":"s_2","session_secret":"sec_2","expires_at":"2026-12-25T00:00:00Z"}""",
                    )
                }
                url.endsWith("/dl/tid") -> {
                    val ticket = headers["X-Zarz-Ticket"].orEmpty()
                    seenTickets += ticket
                    seenSessions += headers["X-Zarz-Session"].orEmpty()
                    if (!spent.add(ticket)) {
                        ZarzSession.TestReply(400, """{"code":"INVALID_TICKET","origin":"gateway"}""")
                    } else if (headers["X-Zarz-Session"] == "s_1") {
                        dlInFlight.complete(Unit)
                        allowDlReply.await()
                        ZarzSession.TestReply(401, """{"code":"SESSION_INVALID","origin":"gateway"}""")
                    } else {
                        ZarzSession.TestReply(200, successStreamBody(LosslessProvider.Tidal))
                    }
                }
                else -> ZarzSession.TestReply(404, "{}")
            }
        }

        val streamJob = launch {
            val stream = LosslessProvider.Tidal.stream("888")
            assertNotNull(stream)
        }
        dlInFlight.await()
        assertNotNull(LosslessProvider.Tidal.session.renewNow())
        allowDlReply.complete(Unit)
        streamJob.join()

        assertEquals(listOf("tkt_1", "tkt_2"), seenTickets)
        assertEquals(listOf("s_1", "s_2"), seenSessions)
    }
}
