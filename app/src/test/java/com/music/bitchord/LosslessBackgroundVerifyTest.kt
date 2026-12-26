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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
    fun `only the app's own screen counts as the app being open`() {
        val main = MainScreenLifecycle
        assertEquals(Lifecycle.Event.ON_START, main.eventFor(started = true, mainScreen = true))
        assertEquals(Lifecycle.Event.ON_STOP, main.eventFor(started = false, mainScreen = true))
        assertNull("the lock screen player", main.eventFor(started = true, mainScreen = false))
        assertNull("the lock screen player", main.eventFor(started = false, mainScreen = false))
        assertNull("a rotation", main.eventFor(started = false, mainScreen = true, changingConfigurations = true))
    }

    private companion object {
        const val CHECK = "https://example.invalid/check"
    }
}
