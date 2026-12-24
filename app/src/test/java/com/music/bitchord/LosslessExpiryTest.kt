package com.music.bitchord

import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.LosslessSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.data.sources.lossless.VerificationRequired
import com.music.bitchord.data.sources.lossless.ZarzSession
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A Tidal/Qobuz session that runs out or is refused switches its source off and is reported once, so an "on" switch
 * always means a source that works. Switching off by hand is not a loss. No network: an expired session is refused
 * before any request is made.
 */
class LosslessExpiryTest {

    private val store = mutableMapOf<String, String?>()
    private val configsBefore = SourceRegistry.configs.value
    private val wifiBefore = AppSettings.audioQualityWifi.value
    private val meteredBefore = AppSettings.meteredConnection.value

    private val rejectBootstrap: suspend (String, String, String?, Map<String, String>) -> ZarzSession.TestReply =
        { _, _, _, _ -> ZarzSession.TestReply(403, """{"code":"VERIFY_REQUIRED"}""") }

    @Before
    fun setUp() {
        LosslessStore.read = { store[it] }
        LosslessStore.write = { key, value -> store[key] = value }
        LosslessProvider.Qobuz.session.transportReplyForTest = rejectBootstrap
        LosslessProvider.Qobuz.session.forget() // the singleton's state outlives a test
        store.clear()
        AppSettings.meteredConnection.value = false
        quality(AudioQuality.LOSSLESS)
    }

    private fun quality(q: AudioQuality) { AppSettings.audioQualityWifi.value = q }

    /** Lets the watcher's chain (loss, then the owed notice, then the quality gate) run through. */
    private suspend fun settle() = repeat(10) { yield() }

    /** Waits for an async past-end reload re-grant to settle and drop the rejected session. */
    private suspend fun awaitLost(session: ZarzSession) {
        withTimeout(5_000) { session.verified.first { !it } }
        settle()
    }

    @After
    fun tearDown() {
        LosslessProvider.Qobuz.session.forget()
        LosslessProvider.Qobuz.session.transportReplyForTest = null
        SourceRegistry.configs.value = configsBefore
        AppSettings.audioQualityWifi.value = wifiBefore
        AppSettings.meteredConnection.value = meteredBefore
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    private fun record(expiresAt: String) =
        """{"install_id":"i","session_id":"s","session_secret":"k","expires_at":"$expiresAt"}"""

    private val past = "2000-01-01T00:00:00Z"
    private val future = "2999-01-01T00:00:00Z"

    private fun qobuzOn(enabled: Boolean): SourceConfig {
        val qobuz = SourceConfig(kind = SourceKind.QOBUZ, enabled = enabled)
        SourceRegistry.configs.value = listOf(qobuz, SourceConfig(kind = SourceKind.YOUTUBE))
        return qobuz
    }

    private fun enabled(config: SourceConfig) = SourceRegistry.configs.value.first { it.id == config.id }.enabled

    /**
     * Qobuz verified, as a source switched on always is: with no session behind it the watcher turns the
     * switch off at once and silently (LosslessSource.watchExpiry), and there is no loss left to report.
     */
    private fun qobuzVerified() {
        store["zarz_session_qobuz-web"] = record(future)
        LosslessProvider.Qobuz.session.reload()
    }

    // --- The session ---

    @Test
    fun `a session found expired at launch is lost once and cleared`() = runBlocking {
        store["zarz_session_launch-test"] = record(past)
        val session = ZarzSession("launch-test@1") { "test" }.apply { transportReplyForTest = rejectBootstrap }
        val losses = mutableListOf<Unit>()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

        session.reload()
        awaitLost(session)
        session.reload() // nothing left to lose the second time
        yield()

        assertEquals(1, losses.size)
        assertFalse(session.verified.value)
        assertTrue(session.expired.value)
        assertTrue("stored secret cleared", store["zarz_session_launch-test"]!!.contains("\"session_id\":\"\""))
        watcher.cancel()
    }

    @Test
    fun `a session that ran out is lost on its next call, before any request`() = runBlocking {
        store["zarz_session_call-test"] = record(past)
        val urls = mutableListOf<String>()
        val session = ZarzSession("call-test@1") { "test" }.apply {
            transportReplyForTest = { _, url, _, _ ->
                urls += url
                ZarzSession.TestReply(403, """{"code":"VERIFY_REQUIRED"}""")
            }
        }
        val losses = mutableListOf<Unit>()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

        val refused = runCatching { session.get("/qbz/track/search?query=x") }.exceptionOrNull()
        assertTrue("refused as unverified, got $refused", refused is VerificationRequired)
        assertTrue("must not sign or send the search with an expired session", urls.all { it.contains("/bootstrap") })
        yield()

        assertEquals(1, losses.size)
        assertTrue(session.expired.value)
        watcher.cancel()
    }

    @Test
    fun `switching off by hand is not a loss`() = runBlocking {
        store["zarz_session_hand-test"] = record(future)
        val session = ZarzSession("hand-test@1") { "test" }
        assertTrue(session.verified.value)
        val losses = mutableListOf<Unit>()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

        session.forget()
        yield()

        assertTrue(losses.isEmpty())
        assertFalse(session.verified.value)
        assertFalse(session.expired.value)
        watcher.cancel()
    }

    @Test
    fun `a held session states when it ends, and nothing once dropped`() {
        store["zarz_session_until-test"] = record(future)
        val session = ZarzSession("until-test@1") { "test" }
        assertEquals(java.time.Instant.parse(future).toEpochMilli(), session.expiresAtMs.value)
        assertTrue("shown as a local date", LosslessSource.shortDateTime(session.expiresAtMs.value!!).contains("99"))

        session.forget()
        assertEquals(null, session.expiresAtMs.value)
    }

    @Test
    fun `an expired session states no end time`() {
        store["zarz_session_gone-test"] = record(past)
        val session = ZarzSession("gone-test@1") { "test" }.apply { transportReplyForTest = rejectBootstrap }
        session.reload()
        assertEquals(null, session.expiresAtMs.value)
    }

    @Test
    fun `a session still valid at launch is kept`() {
        store["zarz_session_valid-test"] = record(future)
        val session = ZarzSession("valid-test@1") { "test" }
        session.reload()
        assertTrue(session.verified.value)
        assertFalse(session.expired.value)
    }

    // --- The switch ---

    @Test
    fun `a lost session switches its source off and is reported once`() = runBlocking {
        qobuzVerified()
        val qobuz = qobuzOn(enabled = true)
        val notified = mutableListOf<LosslessProvider>()
        LosslessSource.watchExpiry(this) { notified += it }
        settle()

        store["zarz_session_qobuz-web"] = record(past)
        LosslessProvider.Qobuz.session.reload()
        awaitLost(LosslessProvider.Qobuz.session)

        assertFalse(enabled(qobuz))
        assertEquals(listOf<LosslessProvider>(LosslessProvider.Qobuz), notified)
        coroutineContext.cancelChildren()
    }

    @Test
    fun `an expiry already standing when the app starts is handled`() = runBlocking {
        val qobuz = qobuzOn(enabled = true)
        store["zarz_session_qobuz-web"] = record(past)
        LosslessProvider.Qobuz.session.reload() // at launch, before anything listens
        awaitLost(LosslessProvider.Qobuz.session)

        val notified = mutableListOf<LosslessProvider>()
        LosslessSource.watchExpiry(this) { notified += it }
        settle()

        assertFalse(enabled(qobuz))
        assertEquals(listOf<LosslessProvider>(LosslessProvider.Qobuz), notified)
        coroutineContext.cancelChildren()
    }

    @Test
    fun `a source already off is not announced when its session is lost`() = runBlocking {
        val qobuz = qobuzOn(enabled = false)
        val notified = mutableListOf<LosslessProvider>()
        LosslessSource.watchExpiry(this) { notified += it }
        settle()

        store["zarz_session_qobuz-web"] = record(past)
        LosslessProvider.Qobuz.session.reload()
        awaitLost(LosslessProvider.Qobuz.session)

        assertFalse(enabled(qobuz))
        assertTrue(notified.isEmpty())
        coroutineContext.cancelChildren()
    }

    @Test
    fun `on a capped quality the source goes off at once but the notice waits for Lossless`() = runBlocking {
        quality(AudioQuality.HIGH)
        qobuzVerified()
        val qobuz = qobuzOn(enabled = true)
        val notified = mutableListOf<LosslessProvider>()
        LosslessSource.watchExpiry(this) { notified += it }
        settle()

        store["zarz_session_qobuz-web"] = record(past)
        LosslessProvider.Qobuz.session.reload()
        awaitLost(LosslessProvider.Qobuz.session)
        assertFalse("switched off straight away", enabled(qobuz))
        assertTrue("no notice while not listening in lossless", notified.isEmpty())

        quality(AudioQuality.LOSSLESS)
        settle()
        assertEquals(listOf<LosslessProvider>(LosslessProvider.Qobuz), notified)

        quality(AudioQuality.HIGH)
        settle()
        quality(AudioQuality.LOSSLESS)
        settle()
        assertEquals("told once, not every time Lossless comes back", 1, notified.size)
        coroutineContext.cancelChildren()
    }

    @Test
    fun `a notice owed is dropped once the user verifies again`() = runBlocking {
        quality(AudioQuality.HIGH)
        qobuzOn(enabled = true)
        val notified = mutableListOf<LosslessProvider>()
        LosslessSource.watchExpiry(this) { notified += it }
        settle()
        store["zarz_session_qobuz-web"] = record(past)
        LosslessProvider.Qobuz.session.reload()
        awaitLost(LosslessProvider.Qobuz.session)

        LosslessSource.toggled(on = true, LosslessProvider.Qobuz) // turned on again to verify
        quality(AudioQuality.LOSSLESS)
        settle()

        assertTrue(notified.isEmpty())
        coroutineContext.cancelChildren()
    }

    @Test
    fun `a session that runs out with no request at all is found by the clock`() = runBlocking {
        quality(AudioQuality.HIGH) // capped: nothing asks the broker
        store["zarz_session_clock-test"] = record(past)
        val session = ZarzSession("clock-test@1") { "test" }.apply { transportReplyForTest = rejectBootstrap }
        val losses = mutableListOf<Unit>()
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) { session.lost.collect { losses += it } }

        session.check()
        settle()

        assertEquals(1, losses.size)
        assertTrue(session.expired.value)
        watcher.cancel()
    }

    @Test
    fun `turning a source on drops the old session so it verifies again`() {
        store["zarz_session_qobuz-web"] = record(future)
        LosslessProvider.Qobuz.session.reload()
        assertTrue(LosslessProvider.Qobuz.session.verified.value)

        val toVerify = LosslessSource.toggled(on = true, LosslessProvider.Qobuz)

        assertEquals(LosslessProvider.Qobuz, toVerify)
        assertFalse(LosslessProvider.Qobuz.session.verified.value)
        assertFalse(LosslessProvider.Qobuz.session.expired.value)
    }

    @Test
    fun `turning a source off drops its session and asks for nothing`() {
        store["zarz_session_qobuz-web"] = record(future)
        LosslessProvider.Qobuz.session.reload()

        assertEquals(null, LosslessSource.toggled(on = false, LosslessProvider.Qobuz))
        assertFalse(LosslessProvider.Qobuz.session.verified.value)
    }
}
