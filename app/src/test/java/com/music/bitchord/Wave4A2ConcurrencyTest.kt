package com.music.bitchord

import com.music.bitchord.auth.SilentVerifyGate
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.addon.AddonAuth
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.data.sources.lossless.ZarzSession
import com.music.bitchord.playback.DirectSourceGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Concurrency and lifecycle regression tests for Wave 4 Track 4A-2:
 * - [DirectSourceGate.awaitOpen] releasing immediately when all addons are disabled
 * - [DirectSourceGate.awaitLookup] returning already-completed work even at <= 0 remaining budget
 * - [DirectSourceGate.ungated] cleaning up its ThreadLocal properly across nested calls
 * - [SilentVerifyGate] mutual exclusion between grant receipt and manual timeout fallback
 * - [ZarzSession.call] parsing HTTP 2xx JSON once and guarding in-flight refresh/grant against forget()
 * - [SourceRegistry] serializing concurrent config updates without losing entries
 */
class Wave4A2ConcurrencyTest {

    private val configsBefore = SourceRegistry.configs.value
    private val directBefore = AppSettings.directSourceStream.value
    private val wifiBefore = AppSettings.audioQualityWifi.value
    private val meteredBefore = AppSettings.meteredConnection.value
    private val clockBefore = DirectSourceGate.clockMs

    private val addedAddonIds = mutableListOf<String>()
    private val store = ConcurrentHashMap<String, String>()

    @Before
    fun setUp() {
        store.clear()
        LosslessStore.read = { store[it] }
        LosslessStore.write = { key, value ->
            if (value == null) store.remove(key) else store[key] = value
        }
        AddonAuth.refuseForTest(null)
        AppSettings.meteredConnection.value = false
        AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
        DirectSourceGate.clockMs = clockBefore
    }

    @After
    fun tearDown() {
        addedAddonIds.forEach(SourceRegistry::remove)
        addedAddonIds.clear()
        SourceRegistry.configs.value = configsBefore
        AppSettings.directSourceStream.value = directBefore
        AppSettings.audioQualityWifi.value = wifiBefore
        AppSettings.meteredConnection.value = meteredBefore
        DirectSourceGate.clockMs = clockBefore
        DirectSourceGate.onPlaying(emptySet())
        AddonAuth.refuseForTest(null)
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    // ── DirectSourceGate ──────────────────────────────────────────────────

    @Test
    fun `DirectSourceGate awaitOpen releases immediately when all addons are disabled`() = runBlocking {
        val youtube = SourceConfig(id = "wave4a2-yt", kind = SourceKind.YOUTUBE, enabled = true)
        val addon = SourceConfig(
            id = "wave4a2-addon-1",
            kind = SourceKind.ADDON,
            label = "Test Addon",
            baseUrl = "https://addon.example.com",
            enabled = true,
        )
        addedAddonIds += addon.id
        SourceRegistry.configs.value = emptyList()
        SourceRegistry.add(youtube)
        SourceRegistry.add(addon)

        AppSettings.directSourceStream.value = true
        DirectSourceGate.onPlaying(setOf("currently-playing"))
        assertTrue("DirectSourceGate should be active with an enabled addon", DirectSourceGate.isActive())

        val waiter = async(start = CoroutineStart.UNDISPATCHED) {
            DirectSourceGate.awaitOpen("queued-next")
        }
        yield()
        assertFalse("awaitOpen should hold queued track while addon is enabled", waiter.isCompleted)

        // Disabling the only addon must release parked awaitOpen callers immediately.
        SourceRegistry.setEnabled(addon.id, false)

        withTimeout(1_000L) { waiter.await() }
        assertTrue(waiter.isCompleted)
    }

    @Test
    fun `DirectSourceGate awaitLookup returns completed result even when remaining budget is non-positive`() = runBlocking {
        DirectSourceGate.clockMs = { 20_000L }
        val expected = SourceStream(
            url = "https://cdn.example.com/track.flac",
            format = StreamFormat(codec = "flac"),
        )
        val completed = CompletableDeferred(expected)

        val result = DirectSourceGate.awaitLookup(
            work = completed,
            startedAtMs = 0L,
            timeoutMs = DirectSourceGate.LOOKUP_TIMEOUT_MS,
        )
        assertEquals(expected, result)

        val stillRunning = CompletableDeferred<SourceStream?>()
        val timedOut = DirectSourceGate.awaitLookup(
            work = stillRunning,
            startedAtMs = 0L,
            timeoutMs = DirectSourceGate.LOOKUP_TIMEOUT_MS,
        )
        assertNull(timedOut)
        stillRunning.cancel()
    }

    @Test
    fun `DirectSourceGate ungated supports nesting and cleans up after throwing`() = runBlocking {
        val youtube = SourceConfig(id = "wave4a2-yt-ungated", kind = SourceKind.YOUTUBE, enabled = true)
        val addon = SourceConfig(
            id = "wave4a2-addon-ungated",
            kind = SourceKind.ADDON,
            label = "Test Addon",
            baseUrl = "https://addon.example.com",
            enabled = true,
        )
        addedAddonIds += addon.id
        SourceRegistry.configs.value = emptyList()
        SourceRegistry.add(youtube)
        SourceRegistry.add(addon)
        AppSettings.directSourceStream.value = true
        DirectSourceGate.onPlaying(setOf("playing-1"))

        val thrown = runCatching {
            DirectSourceGate.ungated {
                DirectSourceGate.ungated {
                    runBlocking { DirectSourceGate.awaitOpen("nested-bypass") }
                }
                // Outer ungated scope must still be active after inner exits.
                runBlocking { DirectSourceGate.awaitOpen("outer-bypass") }
                throw IllegalStateException("boom")
            }
        }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)

        // After the outermost ungated block exits, bypass must be removed so gating applies again.
        val waiter = async(start = CoroutineStart.UNDISPATCHED) {
            DirectSourceGate.awaitOpen("must-wait-again")
        }
        yield()
        assertFalse("bypass should be cleared after ungated exits", waiter.isCompleted)
        waiter.cancel()
    }

    // ── LosslessAutoVerifyHost SilentVerifyGate ───────────────────────────

    @Test
    fun `SilentVerifyGate mutually excludes grant and manual timeout fallback`() {
        val grantFirst = SilentVerifyGate()
        assertTrue(grantFirst.tryClaimGrant())
        assertFalse(grantFirst.tryClaimManualFallback())
        assertFalse(grantFirst.tryClaimGrant())

        val timeoutFirst = SilentVerifyGate()
        assertTrue(timeoutFirst.tryClaimManualFallback())
        assertFalse(timeoutFirst.tryClaimGrant())
        assertFalse(timeoutFirst.tryClaimManualFallback())
    }

    @Test
    fun `SilentVerifyGate allows at most one winner under concurrent races`() {
        val threads = 12
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(50) {
                val gate = SilentVerifyGate()
                val start = CountDownLatch(1)
                val done = CountDownLatch(threads)
                val grantWins = AtomicInteger(0)
                val fallbackWins = AtomicInteger(0)

                for (i in 0 until threads) {
                    pool.execute {
                        start.await()
                        if (i % 2 == 0) {
                            if (gate.tryClaimGrant()) grantWins.incrementAndGet()
                        } else {
                            if (gate.tryClaimManualFallback()) fallbackWins.incrementAndGet()
                        }
                        done.countDown()
                    }
                }
                start.countDown()
                assertTrue(done.await(5, TimeUnit.SECONDS))
                assertEquals(1, grantWins.get() + fallbackWins.get())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    // ── ZarzSession ───────────────────────────────────────────────────────

    @Test
    fun `ZarzSession call parses HTTP 2xx JSON response exactly once`() = runBlocking {
        val future = Instant.now().plusSeconds(7_200).toString()
        store["zarz_session_parse-once"] =
            """{"install_id":"inst1","session_id":"sid1","session_secret":"sec1","expires_at":"$future"}"""

        val session = ZarzSession("parse-once@1") { "test-ua" }
        val parseCount = AtomicInteger(0)
        session.parseObserverForTest = { parseCount.incrementAndGet() }
        session.transportForTest = { _, _, _, _ ->
            200 to """{"tracks":{"items":[{"id":"t1"}]}}"""
        }

        val payload = session.get("/qbz/track/search?query=test")

        assertNotNull(payload["tracks"])
        assertEquals("HTTP 2xx response must be JSON-parsed exactly once", 1, parseCount.get())
    }

    @Test
    fun `ZarzSession forget during in-flight refresh does not resurrect forgotten session`() = runBlocking {
        val soonExpiring = Instant.now().plusSeconds(1_800).toString()
        val renewedExpiry = Instant.now().plusSeconds(86_400).toString()
        store["zarz_session_race-refresh"] =
            """{"install_id":"inst1","session_id":"sid1","session_secret":"sec1","expires_at":"$soonExpiring"}"""

        val session = ZarzSession("race-refresh@1") { "test-ua" }
        assertTrue(session.verified.value)

        val inFlight = CompletableDeferred<Unit>()
        val allowReply = CompletableDeferred<Unit>()
        session.transportForTest = { _, _, _, _ ->
            inFlight.complete(Unit)
            allowReply.await()
            200 to """{"session_id":"sid2","session_secret":"sec2","expires_at":"$renewedExpiry"}"""
        }

        val renewJob = async(Dispatchers.Default) { session.renewNow() }
        withTimeout(2_000L) { inFlight.await() }

        // User switches the source off while refresh HTTP is still in flight.
        session.forget()
        allowReply.complete(Unit)

        val renewedUntil = withTimeout(2_000L) { renewJob.await() }
        assertNull("Stale refresh must not report a renewed expiry after forget()", renewedUntil)
        assertFalse("Forgotten session must stay unverified", session.verified.value)
        assertNull(session.expiresAtMs.value)
    }

    @Test
    fun `ZarzSession forget during in-flight completeGrant does not resurrect forgotten session`() = runBlocking {
        val renewedExpiry = Instant.now().plusSeconds(86_400).toString()
        val session = ZarzSession("race-grant@1") { "test-ua" }

        val inFlight = CompletableDeferred<Unit>()
        val allowReply = CompletableDeferred<Unit>()
        session.transportForTest = { _, _, _, _ ->
            inFlight.complete(Unit)
            allowReply.await()
            200 to """{"session_id":"sid-new","session_secret":"sec-new","expires_at":"$renewedExpiry"}"""
        }

        val grantJob = launch(Dispatchers.Default) { session.completeGrant("gr_abc") }
        withTimeout(2_000L) { inFlight.await() }

        session.forget()
        allowReply.complete(Unit)
        withTimeout(2_000L) { grantJob.join() }

        assertFalse("Session forgotten mid-grant must not become verified", session.verified.value)
        assertNull(session.expiresAtMs.value)
    }

    // ── SourceRegistry ────────────────────────────────────────────────────

    @Test
    fun `SourceRegistry serializes concurrent add and setEnabled mutations without lost updates`() {
        SourceRegistry.configs.value = emptyList()
        val count = 16
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val done = CountDownLatch(count)
        val ids = (0 until count).map { "wave4a2-concurrent-$it" }
        addedAddonIds += ids
        try {
            for ((index, id) in ids.withIndex()) {
                pool.execute {
                    start.await()
                    SourceRegistry.add(
                        SourceConfig(
                            id = id,
                            kind = SourceKind.ADDON,
                            label = "Addon $index",
                            baseUrl = "https://addon-$index.example.com",
                            enabled = true,
                        ),
                    )
                    if (index % 2 == 0) {
                        SourceRegistry.setEnabled(id, false)
                    }
                    done.countDown()
                }
            }
            start.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))

            val finalConfigs = SourceRegistry.configs.value.associateBy { it.id }
            assertEquals(count, finalConfigs.size)
            for ((index, id) in ids.withIndex()) {
                val cfg = finalConfigs[id]
                assertNotNull("Missing config $id after concurrent adds", cfg)
                assertEquals(index % 2 != 0, cfg!!.enabled)
                assertNotNull("Instance should be built for $id", SourceRegistry.instance(id))
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
