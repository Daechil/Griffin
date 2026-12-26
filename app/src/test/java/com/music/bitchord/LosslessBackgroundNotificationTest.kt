@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.music.bitchord

import com.music.bitchord.data.sources.BackgroundVerifyOutcome
import com.music.bitchord.data.sources.InFlightKind
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.data.sources.LosslessReminderAlarms
import com.music.bitchord.data.sources.LosslessRenewLink
import com.music.bitchord.data.sources.LosslessSource
import com.music.bitchord.data.sources.LosslessVerifyProgress
import com.music.bitchord.data.sources.LosslessVerifyStage
import com.music.bitchord.data.sources.RenewTapFeedback
import com.music.bitchord.data.sources.ResultNotices
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.VerifyNotificationKind
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessReminders
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.data.sources.lossless.ZarzSession
import com.music.bitchord.data.sources.completionText
import com.music.bitchord.data.sources.minutesLeft
import com.music.bitchord.data.sources.progressReplacesResult
import com.music.bitchord.data.sources.renewTapFeedback
import com.music.bitchord.data.sources.resolveBackgroundProgress
import com.music.bitchord.data.sources.shouldNotifyRenewFailure
import com.music.bitchord.data.sources.verifyNotificationSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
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

/** What the shade shows while a session is verified or renewed behind the app: every path, start to end. */
class LosslessBackgroundNotificationTest {
    private val store = ConcurrentHashMap<String, String>()
    private val tidal = LosslessProvider.Tidal
    private val qobuz = LosslessProvider.Qobuz

    /** The progress IDs up right now, plus everything that was ever posted. */
    private val shade = mutableMapOf<LosslessProvider, LosslessVerifyStage>()
    private val posted = mutableListOf<Pair<LosslessProvider, LosslessVerifyStage>>()
    private val renewed = mutableListOf<Pair<LosslessProvider, Long>>()
    private val outcomes = mutableListOf<Pair<LosslessProvider, BackgroundVerifyOutcome>>()
    private val dismissed = mutableListOf<LosslessProvider>()

    /** What each source's result ID holds, kept the way the app keeps it. */
    private val notices = ResultNotices()
    private val results = mutableMapOf<LosslessProvider, String>()
    private val configsBefore = SourceRegistry.configs.value

    @Before
    fun wire() {
        LosslessAutoVerify.resetForTest()
        LosslessStore.read = { store[it] }
        LosslessStore.write = { k, v -> if (v == null) store.remove(k) else store[k] = v }
        clean()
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

    private fun session(provider: LosslessProvider, end: Instant, id: String = "s1") {
        store["zarz_session_${provider.id}-web"] =
            """{"install_id":"i","session_id":"$id","session_secret":"k","expires_at":"$end"}"""
        provider.session.reload()
        assertTrue("the seeded session must be held", provider.session.verified.value)
    }

    private fun TestScope.installObservers() {
        LosslessAutoVerify.install(
            backgroundScope,
            onBackgroundOutcome = { p, o, _ -> outcomes += p to o },
            onProgressNotificationOps = { ops ->
                ops.cancel.forEach(shade::remove)
                ops.show.forEach { shade[it.provider] = it.stage; posted += it.provider to it.stage }
            },
            onVerifiedDismissResult = { dismissed += it },
            onBackgroundRenewed = { p, until ->
                renewed += p to until
                notices.replace(p, completion = true) { results[p] = "renewed" }
            },
            onForegroundEntered = { notices.clearCompletions(results::remove) },
        ) {}
        runCurrent()
    }

    /** The session works on real IO threads; the observers on the test's. */
    private fun TestScope.waitFor(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000L
        while (true) {
            runCurrent()
            if (condition()) return
            if (System.nanoTime() > until) throw AssertionError("timed out waiting for $what; shade=$shade")
            Thread.sleep(5)
        }
    }

    /** Holds [provider]'s broker reply until completed. */
    private fun holdReply(provider: LosslessProvider): CompletableDeferred<ZarzSession.TestReply> {
        val reply = CompletableDeferred<ZarzSession.TestReply>()
        provider.session.transportReplyForTest = { _, _, _, _ -> reply.await() }
        return reply
    }

    private val now: Instant = Instant.ofEpochMilli(System.currentTimeMillis())
    private val later: Instant = now.plus(Duration.ofHours(24))
    private fun granted(id: String = "s2", end: Instant = later) =
        ZarzSession.TestReply(200, """{"session_id":"$id","session_secret":"k2","expires_at":"$end"}""")

    @Test
    fun `an alarm renewal shows progress while it runs, then clears it and says until when`() = runTest {
        installObservers()
        for (lead in LosslessReminders.LEADS_MINUTES) {
            tidal.session.transportReplyForTest = null
            tidal.session.forget()
            session(tidal, now.plus(Duration.ofMinutes(lead.toLong())))
            waitFor("a clean start") { shade.isEmpty() }
            renewed.clear()
            val reply = holdReply(tidal)
            var failures = 0
            val alarm = backgroundScope.async { LosslessReminders.handleAlarm(tidal, lead) { failures++ } }
            waitFor("progress at $lead min") { shade[tidal] == LosslessVerifyStage.RENEWING }
            assertTrue("nothing is announced before it ends", renewed.isEmpty())

            reply.complete(granted())
            waitFor("the end at $lead min") { alarm.isCompleted && shade.isEmpty() && renewed.isNotEmpty() }
            assertTrue(alarm.await() is LosslessReminders.Outcome.Renewed)
            assertEquals(0, failures)
            assertEquals(tidal to later.toEpochMilli(), renewed.single())
        }
    }

    @Test
    fun `a failed early slot clears its progress and stays silent, a final slot reports it`() = runTest {
        session(tidal, now.plus(Duration.ofHours(3)))
        installObservers()
        for ((lead, expected) in listOf(180 to 0, 60 to 1, 30 to 1)) {
            val reply = holdReply(tidal)
            var failures = 0
            val alarm = backgroundScope.async { LosslessReminders.handleAlarm(tidal, lead) { failures++ } }
            waitFor("progress at $lead min") { shade[tidal] == LosslessVerifyStage.RENEWING }
            reply.complete(ZarzSession.TestReply(503, "{}"))
            waitFor("the end at $lead min") { alarm.isCompleted && shade.isEmpty() }
            assertEquals("failure notices at $lead min", expected, failures)
        }
        assertTrue("a failed renewal must not announce success", renewed.isEmpty())
        assertTrue("a failed renewal must keep an earlier alert", dismissed.isEmpty())
    }

    @Test
    fun `a retired alarm sends nothing and shows nothing`() = runTest {
        session(tidal, now.plus(Duration.ofHours(5)))
        installObservers()
        var calls = 0
        tidal.session.transportReplyForTest = { _, _, _, _ -> calls++; granted() }
        LosslessReminders.handleAlarm(tidal, 360) {}
        runCurrent()
        assertEquals(0, calls)
        assertTrue(posted.isEmpty())
    }

    @Test
    fun `the reboot restore, the expiry watcher and a track request all show the renewal`() = runTest {
        installObservers()
        val soon = now.plus(Duration.ofMinutes(40))
        val paths: List<Pair<String, suspend () -> Unit>> = listOf(
            "reboot" to { LosslessReminders.restoreAfterRestart(listOf(tidal), rearm = {}) },
            "watcher" to { tidal.session.renewOrCheck() },
            "track" to { runCatching { tidal.session.post("/x", buildJsonObject {}) } },
        )
        for ((name, run) in paths) {
            tidal.session.transportReplyForTest = null
            tidal.session.forget()
            session(tidal, soon)
            waitFor("$name to start clean") { shade.isEmpty() }
            renewed.clear()
            val reply = holdReply(tidal)
            val job = backgroundScope.launch { run() }
            waitFor("$name progress") { shade[tidal] == LosslessVerifyStage.RENEWING }
            reply.complete(granted())
            waitFor("$name end") { job.isCompleted && shade.isEmpty() && renewed.isNotEmpty() }
            assertEquals(name, tidal to later.toEpochMilli(), renewed.single())
        }
    }

    @Test
    fun `a session past its end shows its silent re-grant too`() = runTest {
        val reply = holdReply(tidal)
        session(tidal, now.minus(Duration.ofMinutes(5))) // reload() starts the re-grant by itself
        installObservers()
        waitFor("re-grant progress") { shade[tidal] == LosslessVerifyStage.RENEWING }
        reply.complete(granted())
        waitFor("re-grant end") { shade.isEmpty() && renewed.isNotEmpty() }
    }

    @Test
    fun `a session that isn't due shows nothing, so an idle app has no notification`() = runTest {
        session(tidal, now.plus(Duration.ofHours(20)))
        installObservers()
        tidal.session.transportReplyForTest = { _, _, _, _ -> error("must not call the broker") }
        tidal.session.renewOrCheck()
        runCurrent()
        assertTrue(posted.isEmpty() && renewed.isEmpty() && shade.isEmpty())
    }

    @Test
    fun `renewals stay out of the shade in the foreground, and follow the app in and out of it`() = runTest {
        session(tidal, now.plus(Duration.ofMinutes(40)))
        LosslessAutoVerify.setForegroundForTest(true)
        installObservers()
        val reply = holdReply(tidal)
        val job = backgroundScope.launch { tidal.session.renewNow() }
        waitFor("the request") { tidal.session.renewing.value }
        runCurrent()
        assertTrue("foreground must not post", posted.isEmpty())

        LosslessAutoVerify.setForegroundForTest(false)
        waitFor("progress after leaving") { shade[tidal] == LosslessVerifyStage.RENEWING }
        LosslessAutoVerify.setForegroundForTest(true)
        waitFor("the clear on return") { shade.isEmpty() }

        reply.complete(granted())
        waitFor("the end") { job.isCompleted && dismissed.isNotEmpty() }
        assertTrue("a foreground renewal posts no completion", renewed.isEmpty())
        assertTrue(shade.isEmpty())
    }

    @Test
    fun `switching the source off clears the renewal at once and announces nothing`() = runTest {
        session(tidal, now.plus(Duration.ofMinutes(40)))
        installObservers()
        val reply = holdReply(tidal)
        val job = backgroundScope.async { tidal.session.renewNow() }
        waitFor("progress") { shade[tidal] == LosslessVerifyStage.RENEWING }

        tidal.session.forget()
        waitFor("the clear before the reply") { shade.isEmpty() }
        assertFalse(job.isCompleted)
        assertFalse("no failure notice for a source switched off", shouldNotifyRenewFailure(tidal))

        reply.complete(granted())
        waitFor("the end") { job.isCompleted }
        assertNull(job.await())
        assertTrue(renewed.isEmpty() && shade.isEmpty())
    }

    @Test
    fun `two sources renewing at once each keep their own progress`() = runTest {
        session(tidal, now.plus(Duration.ofMinutes(40)))
        session(qobuz, now.plus(Duration.ofMinutes(40)))
        installObservers()
        val tidalReply = holdReply(tidal)
        val qobuzReply = holdReply(qobuz)
        backgroundScope.launch { tidal.session.renewNow() }
        backgroundScope.launch { qobuz.session.renewNow() }
        waitFor("both") { shade.keys == setOf(tidal, qobuz) }
        tidalReply.complete(granted())
        waitFor("Tidal only to clear") { shade.keys == setOf(qobuz) }
        qobuzReply.complete(granted())
        waitFor("both to clear") { shade.isEmpty() && renewed.size == 2 }
        assertEquals("unchanged progress is not posted again", 2, posted.size)
    }

    @Test
    fun `a second source's check doesn't hide a grant exchange still running`() = runTest {
        installObservers()
        val exchange = CompletableDeferred<Unit>()
        LosslessAutoVerify.exchangeGrant(tidal, "g", complete = { _, _ -> exchange.await() })
        runCurrent()
        assertEquals(mapOf(tidal to LosslessVerifyStage.EXCHANGING), shade)

        val bootstrap = CompletableDeferred<String>()
        backgroundScope.launch { LosslessAutoVerify.tryInBackground(qobuz, verificationUrl = { bootstrap.await() }) }
        runCurrent()
        assertEquals(
            mapOf(tidal to LosslessVerifyStage.EXCHANGING, qobuz to LosslessVerifyStage.VERIFYING),
            shade,
        )

        bootstrap.complete("https://example.invalid/check")
        runCurrent()
        assertEquals(mapOf(tidal to LosslessVerifyStage.EXCHANGING), shade)
        assertTrue(outcomes.single().second is BackgroundVerifyOutcome.NeedsPerson)

        exchange.completeExceptionally(IllegalStateException("down"))
        runCurrent()
        assertTrue(shade.isEmpty())
        assertEquals(tidal to BackgroundVerifyOutcome.Failed("down"), outcomes.last())
    }

    @Test
    fun `returning mid-check with nothing queued leaves no progress behind`() = runTest {
        installObservers()
        val bootstrap = CompletableDeferred<String>()
        backgroundScope.launch { LosslessAutoVerify.tryInBackground(tidal, verificationUrl = { bootstrap.await() }) }
        runCurrent()
        assertEquals(LosslessVerifyStage.VERIFYING, shade[tidal])
        LosslessAutoVerify.setForegroundForTest(true)
        runCurrent()
        bootstrap.complete("")
        runCurrent()
        assertNull(LosslessAutoVerify.activeProgress.value)
        LosslessAutoVerify.setForegroundForTest(false)
        runCurrent()
        assertTrue("leaving again must not revive it", shade.isEmpty())
    }

    @Test
    fun `resolveBackgroundProgress keeps one entry per source and leaves an open captcha dialog alone`() {
        fun at(p: LosslessProvider, s: LosslessVerifyStage) = LosslessVerifyProgress(p, s)
        val queued = LosslessVerifyProgress(tidal, LosslessVerifyStage.VERIFYING, queueIndex = 1, queueTotal = 2)
        assertEquals(
            "the check's own entry (with its queue position) wins over the bare request",
            mapOf(tidal to queued, qobuz to at(qobuz, LosslessVerifyStage.RENEWING)),
            resolveBackgroundProgress(queued, mapOf(tidal to InFlightKind.BOOTSTRAP), emptySet(), null, setOf(tidal, qobuz)),
        )
        assertTrue(
            resolveBackgroundProgress(null, mapOf(tidal to InFlightKind.BOOTSTRAP), setOf(tidal), null, emptySet()).isEmpty(),
        )
        assertEquals(
            mapOf(tidal to at(tidal, LosslessVerifyStage.EXCHANGING)),
            resolveBackgroundProgress(null, mapOf(tidal to InFlightKind.EXCHANGING), setOf(tidal), null, emptySet()),
        )
        assertTrue(resolveBackgroundProgress(null, emptyMap(), emptySet(), null, emptySet()).isEmpty())
    }

    @Test
    fun `a session lost in the renewal leaves the notice to its own alert`() = runTest {
        session(tidal, now.minus(Duration.ofMinutes(5)))
        tidal.session.transportReplyForTest = { _, _, _, _ ->
            ZarzSession.TestReply(200, """{"challenge_url":"https://example.invalid/check"}""")
        }
        var asked = 0
        LosslessReminders.handleAlarm(tidal, 30) { asked++; assertFalse(shouldNotifyRenewFailure(tidal)) }
        assertEquals(1, asked)
        assertTrue(tidal.session.expired.value)

        session(tidal, now.plus(Duration.ofMinutes(30)))
        assertTrue("a session still held is reported", shouldNotifyRenewFailure(tidal))
    }

    @Test
    fun `result notices last long enough to be seen and only a new check replaces an old alert`() {
        val success = verifyNotificationSpec(VerifyNotificationKind.SUCCEEDED, foreground = false)
        assertEquals(10 * 60_000L, success.timeoutMs)
        assertTrue(success.silent)
        assertNull(verifyNotificationSpec(VerifyNotificationKind.NEEDS_PERSON, foreground = false).timeoutMs)
        assertNull(verifyNotificationSpec(VerifyNotificationKind.FAILED, foreground = false).timeoutMs)
        assertTrue(progressReplacesResult(LosslessVerifyStage.VERIFYING))
        assertTrue(progressReplacesResult(LosslessVerifyStage.EXCHANGING))
        assertFalse("a renewal can fail silently", progressReplacesResult(LosslessVerifyStage.RENEWING))
        val ids = LosslessProvider.all.flatMap {
            listOf(it.id.hashCode(), LosslessReminderAlarms.verifyProgressNotificationId(it.id))
        }
        assertEquals("every notice has its own ID", ids.size, ids.toSet().size)
    }

    @Test
    fun `a tapped renewal that ends behind the app is not left to a toast`() {
        val ok = LosslessReminders.Outcome.Renewed(1L)
        val failed = LosslessReminders.Outcome.Failed
        fun feedback(outcome: LosslessReminders.Outcome, foreground: Boolean = false) =
            renewTapFeedback(outcome, foreground, verified = true, expired = false)
        assertEquals(RenewTapFeedback.TOAST, feedback(ok, foreground = true))
        assertEquals(RenewTapFeedback.TOAST, feedback(failed, foreground = true))
        assertEquals(
            "the central notice is skipped when the app was still open as the new end landed",
            RenewTapFeedback.NOTIFY_RENEWED,
            feedback(ok),
        )
        assertEquals(RenewTapFeedback.NOTIFY_RENEW_FAILED, feedback(failed))
    }

    private suspend fun tapFeedbackBehindTheApp(): RenewTapFeedback = renewTapFeedback(
        outcome = LosslessReminders.renew(tidal),
        foreground = false,
        verified = tidal.session.verified.value,
        expired = tidal.session.expired.value,
    )

    @Test
    fun `a tapped renewal that fails for now past the end asks to retry, not that it expired`() = runTest {
        tidal.session.transportReplyForTest = { _, _, _, _ -> ZarzSession.TestReply(503, "{}") }
        session(tidal, now.minus(Duration.ofMinutes(5)))
        assertEquals(RenewTapFeedback.NOTIFY_RENEW_FAILED, tapFeedbackBehindTheApp())
        assertTrue(tidal.session.verified.value && tidal.session.pastEnd.value)
        assertNull("no time left to name", minutesLeft(tidal.session.expiresAtMs.value, now.toEpochMilli()))
        assertEquals(12, minutesLeft(now.toEpochMilli() + 12 * 60_000L, now.toEpochMilli()))
        assertEquals(1, minutesLeft(now.toEpochMilli() + 5_000L, now.toEpochMilli()))
    }

    @Test
    fun `a source switched off during a tapped renewal gets no notice`() = runTest {
        session(tidal, now.plus(Duration.ofMinutes(40)))
        val reply = holdReply(tidal)
        val feedback = backgroundScope.async { tapFeedbackBehindTheApp() }
        waitFor("the request") { tidal.session.renewing.value }
        tidal.session.forget()
        reply.complete(granted())
        waitFor("the end") { feedback.isCompleted }
        assertEquals(RenewTapFeedback.NONE, feedback.await())
        assertEquals(
            "switched off right after it was renewed",
            RenewTapFeedback.NONE,
            renewTapFeedback(LosslessReminders.Outcome.Renewed(1L), foreground = false, verified = false, expired = false),
        )
    }

    @Test
    fun `a tapped renewal that loses the session says it expired`() = runTest {
        session(tidal, now.minus(Duration.ofMinutes(5)))
        tidal.session.transportReplyForTest = { _, _, _, _ ->
            ZarzSession.TestReply(200, """{"challenge_url":"https://example.invalid/check"}""")
        }
        assertEquals(RenewTapFeedback.NOTIFY_EXPIRED, tapFeedbackBehindTheApp())
    }

    private fun switchTidal(on: Boolean) {
        SourceRegistry.configs.value = listOf(SourceConfig(kind = SourceKind.TIDAL, enabled = on))
    }

    /** What a tap runs up to its message; true when auto verify leaves nothing more to say. */
    private suspend fun failedTapIsHandled(): Boolean {
        assertEquals(LosslessReminders.Outcome.Failed, LosslessReminders.renew(tidal))
        return LosslessRenewLink.requestVerifyOnRenewFailure(tidal)
    }

    @Test
    fun `with auto verify on, a source switched off during a tapped renewal is not queued and says nothing`() = runTest {
        LosslessAutoVerify.setEnabled(true)
        switchTidal(on = true)
        session(tidal, now.plus(Duration.ofMinutes(40)))
        LosslessAutoVerify.setForegroundForTest(true)
        installObservers()
        val reply = holdReply(tidal)
        val handled = backgroundScope.async { failedTapIsHandled() }
        waitFor("the request") { tidal.session.renewing.value }

        // As the Sources screen's switch does it.
        switchTidal(on = false)
        LosslessSource.toggled(on = false, provider = tidal)
        reply.complete(ZarzSession.TestReply(503, "{}"))
        waitFor("the end") { handled.isCompleted }

        assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)
        assertTrue("no failure message for a source switched off", handled.await())
        assertTrue(posted.isEmpty() && results.isEmpty() && outcomes.isEmpty())
    }

    @Test
    fun `with auto verify on, a tapped renewal that loses the session queues its check`() = runTest {
        LosslessAutoVerify.setEnabled(true)
        switchTidal(on = true)
        session(tidal, now.minus(Duration.ofMinutes(5)))
        tidal.session.transportReplyForTest = { _, _, _, _ ->
            ZarzSession.TestReply(200, """{"challenge_url":"https://example.invalid/check"}""")
        }
        assertTrue(failedTapIsHandled())
        assertTrue(tidal.session.expired.value)
        assertEquals(listOf(tidal), LosslessAutoVerify.pending.value)
    }

    @Test
    fun `with auto verify on, a tapped renewal that fails for now keeps the session and queues nothing`() = runTest {
        LosslessAutoVerify.setEnabled(true)
        switchTidal(on = true)
        session(tidal, now.plus(Duration.ofMinutes(40)))
        tidal.session.transportReplyForTest = { _, _, _, _ -> ZarzSession.TestReply(503, "{}") }
        assertFalse("the failure is still reported", failedTapIsHandled())
        assertTrue(tidal.session.verified.value)
        assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)
    }

    private suspend fun loseSession() {
        session(tidal, now.minus(Duration.ofMinutes(5)))
        tidal.session.transportReplyForTest = { _, _, _, _ ->
            ZarzSession.TestReply(200, """{"challenge_url":"https://example.invalid/check"}""")
        }
        LosslessReminders.renew(tidal)
        assertTrue(tidal.session.expired.value)
    }

    @Test
    fun `an expiry behind the app is a notification, and a toast only when that is blocked`() = runTest {
        loseSession()
        val said = mutableListOf<String>()
        suspend fun announce(allowed: Boolean) = LosslessReminderAlarms.announceExpired(
            tidal,
            notify = { said += "notify"; allowed },
            toast = { said += "toast" },
        )
        announce(allowed = true)
        assertEquals(listOf("notify"), said)

        said.clear()
        announce(allowed = false)
        assertEquals(listOf("notify", "toast"), said)

        said.clear()
        LosslessAutoVerify.setForegroundForTest(true)
        announce(allowed = true)
        assertEquals("back in the app a toast is enough", listOf("toast"), said)

        said.clear()
        tidal.session.forget()
        announce(allowed = true)
        assertTrue("switched off meanwhile", said.isEmpty())
    }

    @Test
    fun `a renewal that lands during a cold start leaves no notice once the app is open`() = runTest {
        val reply = holdReply(tidal)
        session(tidal, now.minus(Duration.ofMinutes(5))) // reload() starts the re-grant before the first onStart
        installObservers()
        waitFor("the request") { tidal.session.renewing.value }
        reply.complete(granted())
        waitFor("the notice") { results[tidal] == "renewed" }
        runCurrent()
        assertEquals("it stays while the app is not open", "renewed", results[tidal])

        LosslessAutoVerify.setForegroundForTest(true)
        runCurrent()
        assertTrue(results.isEmpty())
    }

    @Test
    fun `opening the app keeps an alert that replaced a completion notice`() {
        notices.replace(tidal, completion = true) { results[tidal] = "renewed" }
        notices.replace(qobuz, completion = true) { results[qobuz] = "renewed" }
        notices.replace(tidal, completion = false) { results[tidal] = "failed" }
        notices.clearCompletions(results::remove)
        assertEquals(mapOf(tidal to "failed"), results)

        results[qobuz] = "posted by something else"
        notices.clearCompletions(results::remove)
        assertEquals("each completion is cleared once", 2, results.size)
    }

    @Test
    fun `a renewal's end goes in the notice body, where a long date can wrap`() {
        val string = { id: Int, arg: String -> "$id:$arg" }
        val (title, body) = completionText("Tidal", "December 27, 6:42 AM", string)
        assertEquals("${R.string.lossless_renewed_title}:Tidal", title)
        assertEquals("${R.string.lossless_renewed_body}:December 27, 6:42 AM", body)
        assertEquals("${R.string.lossless_verify_succeeded_title}:Tidal" to null, completionText("Tidal", null, string))
    }

    @Test
    fun `an ended session waits out a cold start before it counts as background`() = runTest {
        assertFalse(LosslessAutoVerify.settledForeground())
        val opening = async { LosslessAutoVerify.settledForeground() }
        runCurrent()
        LosslessAutoVerify.setForegroundForTest(true)
        assertTrue(opening.await())
    }
}
