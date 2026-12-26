@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.music.bitchord

import androidx.lifecycle.Lifecycle
import com.music.bitchord.data.sources.BackgroundVerifyOutcome
import com.music.bitchord.data.sources.ChallengeResult
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.data.sources.LosslessSource
import com.music.bitchord.data.sources.LosslessVerifyStage
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessReminders
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.data.sources.lossless.ZarzSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** Auto verify with music playing behind the app: a session ends and nobody opens the app. */
class LosslessBackgroundVerifyTest {
    private val store = ConcurrentHashMap<String, String>()
    private val tidal = LosslessProvider.Tidal
    private val configsBefore = SourceRegistry.configs.value
    private val on = SourceConfig(kind = SourceKind.TIDAL, enabled = true)

    /** (result, already alerted) in the order the app was told. */
    private val outcomes = mutableListOf<Pair<BackgroundVerifyOutcome, Boolean>>()
    private val stages = mutableListOf<LosslessVerifyStage>()
    private val opened = mutableListOf<String>()
    private var bootstraps = 0

    private var bootstrap: suspend () -> String = { "$CHECK${++bootstraps}" }
    private var page: suspend () -> ChallengeResult = { ChallengeResult.NeedsPerson }

    @Before
    fun wire() {
        LosslessAutoVerify.resetForTest()
        LosslessAutoVerify.clock = { 0L }
        LosslessStore.read = { store[it] }
        LosslessStore.write = { k, v -> if (v == null) store.remove(k) else store[k] = v }
        clean()
        SourceRegistry.configs.value = listOf(on)
        LosslessAutoVerify.setEnabled(true)
    }

    @After
    fun reset() {
        LosslessAutoVerify.setEnabled(false)
        LosslessAutoVerify.resetForTest()
        SourceRegistry.configs.value = configsBefore
        clean()
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    private fun clean() {
        ZarzSession.sharedThrottle.reset()
        LosslessProvider.all.forEach {
            it.session.transportReplyForTest = null
            it.session.forget()
        }
    }

    private fun TestScope.install() {
        LosslessAutoVerify.install(
            backgroundScope,
            onBackgroundOutcome = { _, outcome, alerted -> outcomes += outcome to alerted },
            onProgressNotificationOps = { ops -> stages += ops.show.map { it.stage } },
            verificationUrl = { bootstrap() },
            runChallenge = { _, url -> opened += url; page() },
        ) {}
        runCurrent()
    }

    /** The held session runs out and the broker asks for its check again. */
    private suspend fun loseSession() {
        store["zarz_session_tidal-web"] =
            """{"install_id":"i","session_id":"s1","session_secret":"k","expires_at":"${Instant.now().minusSeconds(60)}"}"""
        reply("""{"challenge_url":"${CHECK}lost"}""")
        tidal.session.reload()
        LosslessReminders.renew(tidal)
        assertTrue(tidal.session.expired.value)
    }

    private fun reply(body: String) {
        tidal.session.transportReplyForTest = { _, _, _, _ -> ZarzSession.TestReply(200, body) }
    }

    private fun replyWithSession() =
        reply("""{"session_id":"s2","session_secret":"k2","expires_at":"${Instant.now().plus(Duration.ofHours(24))}"}""")

    /** The session answers on real IO threads; the observers on the test's. */
    private fun TestScope.waitFor(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000L
        while (true) {
            runCurrent()
            if (condition()) return
            if (System.nanoTime() > until) throw AssertionError("timed out waiting for $what; outcomes=$outcomes opened=$opened")
            Thread.sleep(5)
        }
    }

    @Test
    fun `a check that passes by itself renews the session without the app being opened`() = runTest {
        loseSession()
        replyWithSession()
        page = { ChallengeResult.Passed("grant") }
        install()
        waitFor("the new session") { outcomes.isNotEmpty() }

        assertTrue(tidal.session.verified.value)
        assertEquals(listOf(BackgroundVerifyOutcome.Granted to false), outcomes)
        assertEquals(listOf(CHECK + 1), opened)
        assertEquals(listOf(LosslessVerifyStage.VERIFYING, LosslessVerifyStage.EXCHANGING), stages)
        assertNull(LosslessAutoVerify.activeProgress.value)
    }

    @Test
    fun `a check that needs a person says so once and is not opened unseen again`() = runTest {
        loseSession()
        install()
        assertEquals(listOf(BackgroundVerifyOutcome.NeedsPerson(CHECK + 1) to false), outcomes)

        advanceTimeBy(LosslessAutoVerify.RETRY_DELAYS_MS.sum() * 2)
        assertEquals("the person has been told; nothing repeats", 1, outcomes.size)

        // Opened and left again without answering: the same check, still theirs.
        LosslessAutoVerify.setForegroundForTest(true)
        runCurrent()
        LosslessAutoVerify.setForegroundForTest(false)
        runCurrent()
        assertEquals(listOf(CHECK + 1), opened)
        assertEquals(BackgroundVerifyOutcome.NeedsPerson(CHECK + 1) to true, outcomes.last())
    }

    @Test
    fun `a check that failed for now is tried again while the music plays on`() = runTest {
        loseSession()
        replyWithSession()
        bootstrap = { if (++bootstraps < 3) error("offline") else tidal.session.verificationUrl() }
        install()
        assertEquals(1, bootstraps)

        advanceTimeBy(LosslessAutoVerify.RETRY_DELAYS_MS[0] - 1)
        assertEquals(1, bootstraps)
        advanceTimeBy(2)
        assertEquals(2, bootstraps)
        assertEquals("only the first failure sounds", listOf(false, true), outcomes.map { it.second })

        advanceTimeBy(LosslessAutoVerify.RETRY_DELAYS_MS[1] + 1)
        waitFor("the third try") { outcomes.size == 3 }
        assertEquals(BackgroundVerifyOutcome.Granted to false, outcomes.last())
        assertTrue(tidal.session.verified.value)
    }

    @Test
    fun `retries end, and stop at once when the app opens or the source is switched off`() = runTest {
        loseSession()
        bootstrap = { bootstraps++; error("offline") }
        install()
        advanceTimeBy(LosslessAutoVerify.RETRY_DELAYS_MS.sum() * 3)
        assertEquals(1 + LosslessAutoVerify.RETRY_DELAYS_MS.size, bootstraps)

        listOf<() -> Unit>(
            { LosslessAutoVerify.setForegroundForTest(true) },
            { SourceRegistry.configs.value = listOf(on.copy(enabled = false)) },
        ).forEach { stop ->
            LosslessAutoVerify.setForegroundForTest(true)
            runCurrent()
            LosslessAutoVerify.setForegroundForTest(false)
            runCurrent()
            val before = bootstraps
            stop()
            runCurrent()
            advanceTimeBy(LosslessAutoVerify.RETRY_DELAYS_MS.sum() * 2)
            assertEquals(before, bootstraps)
        }
    }

    @Test
    fun `a page that would not load is asked for afresh`() = runTest {
        loseSession()
        page = { if (opened.size == 1) ChallengeResult.Unreachable("offline") else ChallengeResult.NeedsPerson }
        install()
        assertEquals(listOf(BackgroundVerifyOutcome.Failed("offline") to false), outcomes)
        advanceTimeBy(LosslessAutoVerify.RETRY_DELAYS_MS[0] + 1)
        assertEquals("a used address is not reused", listOf(CHECK + 1, CHECK + 2), opened)
        assertTrue(outcomes.last().first is BackgroundVerifyOutcome.NeedsPerson)
    }

    @Test
    fun `leaving the app mid-check carries on, with a new address if the page spent the old one`() = runTest {
        LosslessAutoVerify.setForegroundForTest(true)
        install()
        assertEquals("the open app runs the check itself", 0, opened.size)
        LosslessAutoVerify.recordChallengeUrl(tidal, "${CHECK}open")
        page = { if (opened.size == 1) ChallengeResult.Unreachable("HTTP 410") else ChallengeResult.NeedsPerson }
        LosslessAutoVerify.setForegroundForTest(false)
        runCurrent()
        assertEquals(listOf("${CHECK}open", CHECK + 1), opened)
        assertEquals(listOf(BackgroundVerifyOutcome.NeedsPerson(CHECK + 1) to false), outcomes)
    }

    @Test
    fun `switching the source off closes the page and queues nothing`() = runTest {
        loseSession()
        var closed = false
        page = { try { awaitCancellation() } finally { closed = true } }
        install()
        assertEquals(1, opened.size)

        SourceRegistry.configs.value = listOf(on.copy(enabled = false))
        tidal.session.forget()
        runCurrent()
        assertTrue(closed)
        advanceTimeBy(LosslessAutoVerify.RETRY_DELAYS_MS.sum() * 2)
        assertTrue(outcomes.isEmpty())
        assertEquals(1, bootstraps)
        assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)
        assertFalse(tidal.session.verified.value)

        // The background check still works once it is switched back on.
        SourceRegistry.configs.value = listOf(on)
        LosslessAutoVerify.request(tidal)
        runCurrent()
        assertEquals(2, opened.size)
    }

    @Test
    fun `opening the app closes the page and hands it the check`() = runTest {
        loseSession()
        val passed = CompletableDeferred<ChallengeResult>()
        page = { passed.await() }
        install()
        LosslessAutoVerify.setForegroundForTest(true)
        runCurrent()
        passed.complete(ChallengeResult.Passed("late"))
        runCurrent()
        assertTrue("no notification over the open app", outcomes.isEmpty())
        assertFalse(tidal.session.verified.value)
        assertEquals(listOf(tidal), LosslessAutoVerify.pending.value)
    }

    @Test
    fun `a track wanting lossless asks for a check lost in an earlier run, once`() = runTest {
        // A new process: the session is gone from the store and nothing says it expired.
        install()
        assertFalse(tidal.session.expired.value)
        assertEquals(0, bootstraps)

        repeat(3) { track ->
            SourceResolver.bestAcross(
                listOf(LosslessSource(on)),
                TrackMatcher.Target(title = "Song $track", artist = "Artist", durationSec = 200),
                StreamRequest.Lossless,
            )
            runCurrent()
        }
        assertEquals(1, bootstraps)
        assertEquals(listOf(BackgroundVerifyOutcome.NeedsPerson(CHECK + 1) to false), outcomes)
    }

    @Test
    fun `a source switched off just before its page would open opens none and says nothing`() = runTest {
        loseSession()
        LosslessAutoVerify.recordChallengeUrl(tidal, CHECK)
        // Read as the kept address is looked up: the last step before the page.
        LosslessAutoVerify.clock = { SourceRegistry.configs.value = listOf(on.copy(enabled = false)); 0L }
        install()
        assertEquals(emptyList<String>(), opened)
        assertTrue(outcomes.isEmpty())
        assertNull(LosslessAutoVerify.activeProgress.value)
    }

    @Test
    fun `a source switched off as its bootstrap fails gets no alert`() = runTest {
        loseSession()
        bootstrap = { bootstraps++; SourceRegistry.configs.value = listOf(on.copy(enabled = false)); error("offline") }
        install()
        assertEquals(1, bootstraps)
        assertTrue(outcomes.isEmpty())
    }

    @Test
    fun `auto verify switched off as the page passes exchanges nothing`() = runTest {
        loseSession()
        replyWithSession()
        page = { LosslessAutoVerify.setEnabled(false); ChallengeResult.Passed("grant") }
        install()
        assertEquals(1, opened.size)
        assertTrue(LosslessAutoVerify.inFlight.value.isEmpty())
        assertFalse(tidal.session.verified.value)
        assertTrue(outcomes.isEmpty())
    }

    @Test
    fun `the app opened and left as the page closes still gets its check`() = runTest {
        loseSession()
        page = {
            if (opened.size > 1) {
                ChallengeResult.NeedsPerson
            } else {
                // Gone again before anything else has seen the app open.
                try { awaitCancellation() } finally { LosslessAutoVerify.setForegroundForTest(false) }
            }
        }
        install()
        LosslessAutoVerify.setForegroundForTest(true)
        runCurrent()
        assertEquals("the check starts over", 2, opened.size)
        assertEquals("only the check that ended says so", 1, outcomes.size)
        assertFalse("and it is the first to sound", outcomes.single().second)
    }

    @Test
    fun `the app opened and left unnoticed by an open page starts the check over once it fails`() = runTest {
        loseSession()
        val offline = CompletableDeferred<ChallengeResult>()
        page = { if (opened.size == 1) offline.await() else ChallengeResult.NeedsPerson }
        install()
        LosslessAutoVerify.setForegroundForTest(true)
        LosslessAutoVerify.setForegroundForTest(false)
        runCurrent()
        offline.complete(ChallengeResult.Unreachable("offline"))
        runCurrent()
        assertEquals("without the wait a check nobody touched gets", listOf(CHECK + 1, CHECK + 2), opened)
    }

    @Test
    fun `the app opened and left while a retry waits starts the check over`() = runTest {
        loseSession()
        bootstrap = { bootstraps++; error("offline") }
        install()
        assertEquals(1, bootstraps)
        LosslessAutoVerify.setForegroundForTest(true)
        LosslessAutoVerify.setForegroundForTest(false)
        runCurrent()
        assertEquals(2, bootstraps)
        advanceTimeBy(LosslessAutoVerify.RETRY_DELAYS_MS[0] + 1)
        assertEquals("with its waits from the start", 3, bootstraps)
    }

    @Test
    fun `a captcha window opened while a retry waits takes the check over`() = runTest {
        loseSession()
        bootstrap = { bootstraps++; error("offline") }
        install()
        LosslessAutoVerify.setManualDialogOpen(tidal, true)
        runCurrent()
        assertEquals(1, bootstraps)
        LosslessAutoVerify.setManualDialogOpen(tidal, false)
        runCurrent()
        assertEquals("closed again unanswered: the check goes on", 2, bootstraps)
    }

    @Test
    fun `a page closed by opening the app has no result`() = runTest {
        page = { awaitCancellation() }
        var ended: Result<BackgroundVerifyOutcome?>? = null
        backgroundScope.launch {
            ended = runCatching {
                LosslessAutoVerify.tryInBackground(
                    provider = tidal,
                    verificationUrl = { CHECK },
                    runChallenge = { _, _ -> page() },
                    onOutcome = { _, outcome, alerted -> outcomes += outcome to alerted },
                )
            }
        }
        runCurrent()
        LosslessAutoVerify.setForegroundForTest(true)
        runCurrent()
        assertEquals(Result.success(null), ended)
        assertTrue(outcomes.isEmpty())
    }

    @Test
    fun `a tapped alert opens a fresh check, not the page already tried unseen`() = runTest {
        loseSession()
        install()
        assertEquals(listOf(CHECK + 1), opened)
        LosslessAutoVerify.requestManualVerify(tidal)
        assertEquals(true to null, LosslessAutoVerify.consumeManualVerify(tidal))

        // Left unanswered: that page is still not opened unseen again.
        LosslessAutoVerify.finished(tidal)
        LosslessAutoVerify.request(tidal)
        runCurrent()
        assertEquals(listOf(CHECK + 1), opened)
    }

    @Test
    fun `a track looked up while the page is open queues nothing more`() = runTest {
        loseSession()
        page = { awaitCancellation() }
        install()
        assertEquals(1, opened.size)
        LosslessAutoVerify.onTrackWithoutSession(tidal)
        assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)
    }

    @Test
    fun `a track looked up on a source refused for now, or switched off, asks for no check`() = runTest {
        install()
        store["zarz_session_tidal-web"] =
            """{"install_id":"i","session_id":"s1","session_secret":"k","expires_at":"${Instant.now().plus(Duration.ofHours(5))}"}"""
        tidal.session.reload()
        tidal.session.transportReplyForTest = { _, _, _, _ -> ZarzSession.TestReply(403, """{"error":"Forbidden"}""") }
        repeat(2) { runCatching { tidal.session.post("/tickets", buildJsonObject { put("provider", "tidal") }) } }
        assertTrue(tidal.session.isRefused())
        LosslessAutoVerify.onTrackWithoutSession(tidal)
        assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)

        tidal.session.forget()
        SourceRegistry.configs.value = listOf(on.copy(enabled = false))
        LosslessAutoVerify.onTrackWithoutSession(tidal)
        assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)

        SourceRegistry.configs.value = listOf(on)
        LosslessAutoVerify.onTrackWithoutSession(tidal)
        assertEquals("on and with no session, it does ask", listOf(tidal), LosslessAutoVerify.pending.value)
    }

    @Test
    fun `only the app's own screen counts as the app being open`() {
        val screens = StartedMainScreens()
        assertNull("the lock screen player", screens.eventFor("lock", started = true, mainScreen = false))
        assertEquals(Lifecycle.Event.ON_START, screens.eventFor("main", started = true, mainScreen = true))
        assertNull("the lock screen player", screens.eventFor("lock", started = false, mainScreen = false))
        assertEquals(Lifecycle.Event.ON_STOP, screens.eventFor("main", started = false, mainScreen = true))
    }

    @Test
    fun `the app stays open until its last screen stops`() {
        val screens = StartedMainScreens()
        screens.eventFor("old", started = true, mainScreen = true)
        screens.eventFor("new", started = true, mainScreen = true)
        assertNull("the new one is up", screens.eventFor("old", started = false, mainScreen = true))
        assertNull("a rotation", screens.eventFor("new", started = false, mainScreen = true, changingConfigurations = true))
        screens.eventFor("rotated", started = true, mainScreen = true)
        assertEquals(Lifecycle.Event.ON_STOP, screens.eventFor("rotated", started = false, mainScreen = true))
    }

    private companion object {
        const val CHECK = "https://example.invalid/check"
    }
}
