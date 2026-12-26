@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.music.bitchord

import android.app.NotificationManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.music.bitchord.auth.VerifyBannerUiState
import com.music.bitchord.auth.resolveBannerProgress
import com.music.bitchord.auth.resolveVerifyBannerUiState
import com.music.bitchord.ui.screens.LosslessRowStatus
import com.music.bitchord.ui.screens.resolveLosslessRowStatus
import com.music.bitchord.auth.shouldStopSilentVerifyOnStop
import com.music.bitchord.auth.silentVerifyStage
import com.music.bitchord.data.sources.BackgroundVerifyOutcome
import com.music.bitchord.data.sources.BootstrapResult
import com.music.bitchord.data.sources.ForegroundReturnAction
import com.music.bitchord.data.sources.InFlightKind
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.data.sources.LosslessQueuePosition
import com.music.bitchord.data.sources.LosslessReminderAlarms
import com.music.bitchord.data.sources.LosslessRenewLink
import com.music.bitchord.data.sources.LosslessVerifyProgress
import com.music.bitchord.data.sources.LosslessVerifyStage
import com.music.bitchord.data.sources.NotificationBlockReason
import com.music.bitchord.data.sources.NotificationIntentAction
import com.music.bitchord.data.sources.ProgressNotificationOps
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.VerifyNotificationKind
import com.music.bitchord.data.sources.classifyNotificationTap
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessReminders
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.data.sources.lossless.ZarzSession
import com.music.bitchord.data.sources.notificationBlockReason
import com.music.bitchord.data.sources.resolveForegroundReturn
import com.music.bitchord.data.sources.resolveProgressNotificationOps
import com.music.bitchord.data.sources.shouldDismissResultNotificationOnVerified
import com.music.bitchord.data.sources.shouldRunBackgroundVerify
import com.music.bitchord.data.sources.verifyNotificationSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class LosslessAutoVerifyTest {
    private val store = mutableMapOf<String, String>()

    @Before
    fun wire() {
        LosslessAutoVerify.resetForTest()
        LosslessStore.read = { store[it] }
        LosslessStore.write = { k, v -> if (v == null) store.remove(k) else store[k] = v }
    }

    @After
    fun reset() {
        LosslessAutoVerify.setEnabled(false)
        LosslessAutoVerify.resetForTest()
        LosslessProvider.all.forEach { it.session.forget() }
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    @Test
    fun `the choice is kept and read back`() {
        LosslessAutoVerify.setEnabled(true)
        LosslessAutoVerify.load()
        assertTrue(LosslessAutoVerify.enabled.value)
        LosslessAutoVerify.setEnabled(false)
        assertFalse("off leaves nothing stored", store.isNotEmpty())
        LosslessAutoVerify.load()
        assertFalse(LosslessAutoVerify.enabled.value)
    }

    @Test
    fun `each provider is queued once, and turning off clears the queue`() {
        LosslessAutoVerify.setEnabled(true)
        LosslessAutoVerify.request(LosslessProvider.Tidal)
        LosslessAutoVerify.request(LosslessProvider.Qobuz)
        LosslessAutoVerify.request(LosslessProvider.Tidal)
        assertEquals(listOf(LosslessProvider.Tidal, LosslessProvider.Qobuz), LosslessAutoVerify.pending.value)
        LosslessAutoVerify.setEnabled(false)
        assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)
    }

    private val owner = object : LifecycleOwner {
        override val lifecycle: Lifecycle get() = error("not used")
    }

    @Test
    fun `the foreground observer is added on the scope's thread, not the caller's`() {
        val mainThread = CompletableFuture<Thread>()
        val main = Executors.newSingleThreadExecutor { Thread(it, "fake-main").also(mainThread::complete) }
        val scope = CoroutineScope(main.asCoroutineDispatcher())
        val addedOn = CompletableFuture<Thread>()
        try {
            // As BitChordApplication calls it: from the startup thread. The process
            // lifecycle only takes observers on the main thread, which the scope is.
            thread(name = "startup-init") {
                LosslessAutoVerify.install(scope) { addedOn.complete(Thread.currentThread()) }
            }.join()
            assertSame(mainThread.get(5, TimeUnit.SECONDS), addedOn.get(5, TimeUnit.SECONDS))
        } finally {
            scope.cancel()
            main.shutdown()
        }
    }

    @Test
    fun `opening the app asks for a source switched on but not verified`() = runTest {
        val configsBefore = SourceRegistry.configs.value
        LosslessProvider.Tidal.session.forget() // the singleton's state outlives a test
        SourceRegistry.configs.value = listOf(SourceConfig(kind = SourceKind.TIDAL, enabled = true))
        try {
            var app: DefaultLifecycleObserver? = null
            LosslessAutoVerify.setEnabled(true)
            LosslessAutoVerify.install(backgroundScope) { app = it }
            runCurrent()
            val observer = checkNotNull(app) { "no foreground observer was added" }
            assertEquals("nothing while the app is in the background", emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)

            observer.onStart(owner)
            runCurrent()
            assertEquals(listOf(LosslessProvider.Tidal), LosslessAutoVerify.pending.value)

            // Closed without passing: not again while open, but the next time the app opens.
            LosslessAutoVerify.finished(LosslessProvider.Tidal)
            runCurrent()
            assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)
            observer.onStop(owner)
            runCurrent()
            observer.onStart(owner)
            runCurrent()
            assertEquals(listOf(LosslessProvider.Tidal), LosslessAutoVerify.pending.value)

            // The source switched off while its check is open: the check goes.
            SourceRegistry.configs.value = listOf(SourceConfig(kind = SourceKind.TIDAL, enabled = false))
            runCurrent()
            assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)
            observer.onStop(owner)
            runCurrent()
        } finally {
            SourceRegistry.configs.value = configsBefore
            LosslessProvider.Tidal.session.forget()
        }
    }

    @Test
    fun `a failed renew only requests verification when the session is no longer verified`() {
        val configsBefore = SourceRegistry.configs.value
        SourceRegistry.configs.value = listOf(SourceConfig(kind = SourceKind.TIDAL, enabled = true))
        LosslessAutoVerify.setEnabled(true)
        try {
            store["zarz_session_tidal-web"] =
                """{"install_id":"i","session_id":"s","session_secret":"k","expires_at":"2999-01-01T00:00:00Z"}"""
            LosslessProvider.Tidal.session.reload()
            assertTrue(LosslessProvider.Tidal.session.verified.value)

            assertFalse(LosslessRenewLink.requestVerifyOnRenewFailure(LosslessProvider.Tidal))
            assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)

            LosslessProvider.Tidal.session.forget()
            assertFalse(LosslessProvider.Tidal.session.verified.value)

            assertTrue(LosslessRenewLink.requestVerifyOnRenewFailure(LosslessProvider.Tidal))
            assertEquals(listOf(LosslessProvider.Tidal), LosslessAutoVerify.pending.value)

            LosslessAutoVerify.setEnabled(false)
            assertFalse(LosslessRenewLink.requestVerifyOnRenewFailure(LosslessProvider.Tidal))
            assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)
        } finally {
            SourceRegistry.configs.value = configsBefore
            LosslessProvider.Tidal.session.forget()
        }
    }

    @Test
    fun `batch queue progress advances 1 of 2 to 2 of 2, updates on dynamic enqueue, and resets when empty`() {
        LosslessAutoVerify.setEnabled(true)

        // Start with a single provider (1/1) and active progress.
        LosslessAutoVerify.request(LosslessProvider.Tidal)
        assertEquals(LosslessQueuePosition(1, 1), LosslessAutoVerify.queuePosition(LosslessProvider.Tidal))
        LosslessAutoVerify.reportStage(LosslessProvider.Tidal, LosslessVerifyStage.VERIFYING)
        assertEquals(
            LosslessVerifyProgress(LosslessProvider.Tidal, LosslessVerifyStage.VERIFYING, 1, 1),
            LosslessAutoVerify.activeProgress.value,
        )

        // Adding Qobuz while Tidal is in progress updates total from 1 to 2 immediately.
        LosslessAutoVerify.request(LosslessProvider.Qobuz)
        LosslessAutoVerify.request(LosslessProvider.Qobuz) // duplicate ignored
        assertEquals(LosslessQueuePosition(1, 2), LosslessAutoVerify.queuePosition(LosslessProvider.Tidal))
        assertEquals(LosslessQueuePosition(2, 2), LosslessAutoVerify.queuePosition(LosslessProvider.Qobuz))
        assertEquals(
            LosslessVerifyProgress(LosslessProvider.Tidal, LosslessVerifyStage.VERIFYING, 1, 2),
            LosslessAutoVerify.activeProgress.value,
        )

        // Finishing Tidal advances Qobuz to 2/2 and clears Tidal's active progress.
        LosslessAutoVerify.finished(LosslessProvider.Tidal)
        assertNull(LosslessAutoVerify.activeProgress.value)
        assertEquals(LosslessQueuePosition(2, 2), LosslessAutoVerify.queuePosition(LosslessProvider.Qobuz))

        // Finishing Qobuz empties the queue and resets the batch counter for the next batch.
        LosslessAutoVerify.finished(LosslessProvider.Qobuz)
        assertEquals(emptyList<LosslessProvider>(), LosslessAutoVerify.pending.value)

        // Next batch starts back at 1/1; dropping a queued tail shrinks the total cleanly.
        LosslessAutoVerify.request(LosslessProvider.Qobuz)
        assertEquals(LosslessQueuePosition(1, 1), LosslessAutoVerify.queuePosition(LosslessProvider.Qobuz))
        LosslessAutoVerify.request(LosslessProvider.Tidal)
        assertEquals(LosslessQueuePosition(1, 2), LosslessAutoVerify.queuePosition(LosslessProvider.Qobuz))
        LosslessAutoVerify.finished(LosslessProvider.Tidal)
        assertEquals(LosslessQueuePosition(1, 1), LosslessAutoVerify.queuePosition(LosslessProvider.Qobuz))
    }

    @Test
    fun `silent verify stage transitions VERIFYING to EXCHANGING and clears on stopped, needsPerson, or settled`() {
        assertEquals(
            LosslessVerifyStage.VERIFYING,
            silentVerifyStage(exchanging = false, stopped = false, needsPerson = false),
        )
        assertEquals(
            LosslessVerifyStage.EXCHANGING,
            silentVerifyStage(exchanging = true, stopped = false, needsPerson = false),
        )
        assertNull(silentVerifyStage(exchanging = false, stopped = true, needsPerson = false))
        assertNull(silentVerifyStage(exchanging = false, stopped = false, needsPerson = true))
        assertNull(silentVerifyStage(exchanging = true, stopped = false, needsPerson = true))
        assertNull(silentVerifyStage(exchanging = true, stopped = false, needsPerson = false, settled = true))

        LosslessAutoVerify.setEnabled(true)
        LosslessAutoVerify.request(LosslessProvider.Tidal)
        LosslessAutoVerify.reportStage(LosslessProvider.Tidal, LosslessVerifyStage.VERIFYING)
        assertEquals(LosslessVerifyStage.VERIFYING, LosslessAutoVerify.activeProgress.value?.stage)

        LosslessAutoVerify.reportStage(LosslessProvider.Tidal, LosslessVerifyStage.EXCHANGING)
        assertEquals(LosslessVerifyStage.EXCHANGING, LosslessAutoVerify.activeProgress.value?.stage)

        // Clearing another provider leaves Tidal's progress intact.
        LosslessAutoVerify.clearProgress(LosslessProvider.Qobuz)
        assertEquals(LosslessProvider.Tidal, LosslessAutoVerify.activeProgress.value?.provider)

        LosslessAutoVerify.clearProgress(LosslessProvider.Tidal)
        assertNull(LosslessAutoVerify.activeProgress.value)

        // Banner priority: auto-verify progress takes precedence, else renewal progress, else null.
        val auto = LosslessVerifyProgress(LosslessProvider.Tidal, LosslessVerifyStage.VERIFYING)
        val renew = LosslessVerifyProgress(LosslessProvider.Qobuz, LosslessVerifyStage.RENEWING)
        assertEquals(auto, resolveBannerProgress(auto, renew))
        assertEquals(renew, resolveBannerProgress(null, renew))
        assertNull(resolveBannerProgress(null, null))
    }

    // ---- Plan 5.2 #1-#4: verifyNotificationSpec -----------------------------

    @Test
    fun `verifyNotificationSpec suppresses all kinds while app is in foreground`() {
        for (kind in VerifyNotificationKind.entries) {
            val spec = verifyNotificationSpec(kind = kind, foreground = true)
            assertFalse("$kind must not post in foreground", spec.shouldPost)
        }
    }

    @Test
    fun `verifyNotificationSpec builds background single and multi-provider progress specs`() {
        val single = verifyNotificationSpec(
            kind = VerifyNotificationKind.PROGRESS,
            foreground = false,
            queueIndex = 1,
            queueTotal = 1,
        )
        assertTrue(single.shouldPost)
        assertEquals(LosslessReminderAlarms.CHANNEL_PROGRESS_ID, single.channelId)
        assertTrue(single.ongoing)
        assertTrue(single.silent)
        assertTrue(single.indeterminate)
        assertEquals(LosslessReminderAlarms.PROGRESS_TIMEOUT_MS, single.timeoutMs)
        assertFalse(single.cancelProgressBeforePost)

        val multi = verifyNotificationSpec(
            kind = VerifyNotificationKind.PROGRESS,
            foreground = false,
            queueIndex = 2,
            queueTotal = 3,
        )
        assertTrue(multi.shouldPost)
        assertFalse(multi.indeterminate)
        assertEquals(3, multi.progressMax)
        assertEquals(1, multi.progressCurrent)
        assertEquals(LosslessReminderAlarms.PROGRESS_TIMEOUT_MS, multi.timeoutMs)
    }

    @Test
    fun `verifyNotificationSpec configures succeeded, needs-person, and failed alerts with repeat muting`() {
        val succeeded = verifyNotificationSpec(VerifyNotificationKind.SUCCEEDED, foreground = false)
        assertTrue(succeeded.shouldPost)
        assertEquals(LosslessReminderAlarms.CHANNEL_ID, succeeded.channelId)
        assertFalse(succeeded.ongoing)
        assertTrue(succeeded.silent)
        assertEquals(LosslessReminderAlarms.SUCCESS_TIMEOUT_MS, succeeded.timeoutMs)
        assertTrue(succeeded.cancelProgressBeforePost)

        val needsFirst = verifyNotificationSpec(VerifyNotificationKind.NEEDS_PERSON, foreground = false, alreadyAlerted = false)
        val needsSecond = verifyNotificationSpec(VerifyNotificationKind.NEEDS_PERSON, foreground = false, alreadyAlerted = true)
        assertEquals(LosslessReminderAlarms.CHANNEL_ID, needsFirst.channelId)
        assertFalse(needsFirst.ongoing)
        assertFalse(needsFirst.silent)
        assertTrue(needsFirst.cancelProgressBeforePost)
        assertTrue(needsSecond.silent)

        val failFirst = verifyNotificationSpec(VerifyNotificationKind.FAILED, foreground = false, alreadyAlerted = false)
        val failSecond = verifyNotificationSpec(VerifyNotificationKind.FAILED, foreground = false, alreadyAlerted = true)
        assertEquals(LosslessReminderAlarms.CHANNEL_ID, failFirst.channelId)
        assertFalse(failFirst.ongoing)
        assertFalse(failFirst.silent)
        assertTrue(failFirst.cancelProgressBeforePost)
        assertTrue(failSecond.silent)
    }

    // ---- Plan 5.2 #5: resolveProgressNotificationOps ------------------------

    @Test
    fun `resolveProgressNotificationOps ignores initial null and only cancels previously shown progress`() {
        val tidal = LosslessVerifyProgress(LosslessProvider.Tidal, LosslessVerifyStage.VERIFYING)
        val qobuz = LosslessVerifyProgress(LosslessProvider.Qobuz, LosslessVerifyStage.VERIFYING)

        // 1. Initial startup null in background -> complete no-op (never wipes existing alerts).
        assertEquals(
            ProgressNotificationOps(show = emptyList(), cancel = emptySet(), nextShown = emptyMap()),
            resolveProgressNotificationOps(prevShown = emptyMap(), active = emptyMap(), foreground = false),
        )
        // 2. Tidal starts in background -> show Tidal, cancel none.
        assertEquals(
            ProgressNotificationOps(show = listOf(tidal), cancel = emptySet(), nextShown = shown(tidal)),
            resolveProgressNotificationOps(prevShown = emptyMap(), active = shown(tidal), foreground = false),
        )
        // 3. Tidal finishes in background -> cancel only Tidal's progress ID.
        assertEquals(
            ProgressNotificationOps(show = emptyList(), cancel = setOf(LosslessProvider.Tidal), nextShown = emptyMap()),
            resolveProgressNotificationOps(prevShown = shown(tidal), active = emptyMap(), foreground = false),
        )
        // 4. App returns to foreground while Tidal active -> cancel Tidal progress notification.
        assertEquals(
            ProgressNotificationOps(show = emptyList(), cancel = setOf(LosslessProvider.Tidal), nextShown = emptyMap()),
            resolveProgressNotificationOps(prevShown = shown(tidal), active = shown(tidal), foreground = true),
        )
        // 5. Queue advances Tidal -> Qobuz in background -> cancel Tidal, show Qobuz.
        assertEquals(
            ProgressNotificationOps(show = listOf(qobuz), cancel = setOf(LosslessProvider.Tidal), nextShown = shown(qobuz)),
            resolveProgressNotificationOps(prevShown = shown(tidal), active = shown(qobuz), foreground = false),
        )
        // 6. Qobuz joins while Tidal is unchanged -> only Qobuz is posted, nothing is cancelled.
        assertEquals(
            ProgressNotificationOps(show = listOf(qobuz), cancel = emptySet(), nextShown = shown(tidal, qobuz)),
            resolveProgressNotificationOps(prevShown = shown(tidal), active = shown(tidal, qobuz), foreground = false),
        )
        // 7. Tidal moves to its next stage -> posted again on the same ID, not cancelled.
        val exchanging = tidal.copy(stage = LosslessVerifyStage.EXCHANGING)
        assertEquals(
            ProgressNotificationOps(show = listOf(exchanging), cancel = emptySet(), nextShown = shown(exchanging)),
            resolveProgressNotificationOps(prevShown = shown(tidal), active = shown(exchanging), foreground = false),
        )
    }

    private fun shown(vararg progress: LosslessVerifyProgress) = progress.associateBy { it.provider }

    // ---- Plan 5.2 #6: notificationBlockReason -------------------------------

    @Test
    fun `notificationBlockReason distinguishes disabled notifications, disabled channel, and allowed`() {
        assertEquals(
            NotificationBlockReason.NOTIFICATIONS_DISABLED,
            notificationBlockReason(notificationsEnabled = false, channelImportance = NotificationManager.IMPORTANCE_DEFAULT),
        )
        assertEquals(
            NotificationBlockReason.CHANNEL_DISABLED,
            notificationBlockReason(notificationsEnabled = true, channelImportance = NotificationManager.IMPORTANCE_NONE),
        )
        assertEquals(
            NotificationBlockReason.ALLOWED,
            notificationBlockReason(notificationsEnabled = true, channelImportance = NotificationManager.IMPORTANCE_LOW),
        )
        assertEquals(
            NotificationBlockReason.ALLOWED,
            notificationBlockReason(notificationsEnabled = true, channelImportance = null),
        )
    }

    // ---- Plan 5.2 #7 & #8: shouldRunBackgroundVerify & manual dialog guard --

    @Test
    fun `shouldRunBackgroundVerify handles expiry and inPending while blocking when manual dialog is open`() {
        assertTrue(
            shouldRunBackgroundVerify(
                wanted = true,
                foreground = false,
                verified = false,
                expired = false,
                inPending = true,
                manualDialogOpen = false,
            ),
        )
        assertTrue(
            shouldRunBackgroundVerify(
                wanted = true,
                foreground = false,
                verified = false,
                expired = true,
                inPending = false,
                manualDialogOpen = false,
            ),
        )
        assertFalse(
            "manual dialog open must block background verify even when expired and inPending",
            shouldRunBackgroundVerify(
                wanted = true,
                foreground = false,
                verified = false,
                expired = true,
                inPending = true,
                manualDialogOpen = true,
            ),
        )
        assertFalse(
            shouldRunBackgroundVerify(
                wanted = true,
                foreground = true,
                verified = false,
                expired = true,
                inPending = true,
                manualDialogOpen = false,
            ),
        )
        assertFalse(
            shouldRunBackgroundVerify(
                wanted = true,
                foreground = false,
                verified = true,
                expired = true,
                inPending = true,
                manualDialogOpen = false,
            ),
        )
        assertFalse(
            shouldRunBackgroundVerify(
                wanted = false,
                foreground = false,
                verified = false,
                expired = true,
                inPending = true,
                manualDialogOpen = false,
            ),
        )
    }

    @Test
    fun `leaving while manual dialog is open skips that provider, keeps it in pending, and still verifies other queued sources`() = runTest {
        LosslessAutoVerify.setEnabled(true)
        LosslessAutoVerify.setForegroundForTest(false)
        LosslessAutoVerify.request(LosslessProvider.Tidal)
        LosslessAutoVerify.request(LosslessProvider.Qobuz)
        LosslessAutoVerify.setManualDialogOpen(LosslessProvider.Tidal, true)

        val tidalCalls = AtomicInteger(0)
        val qobuzCalls = AtomicInteger(0)
        val outcomes = mutableListOf<Pair<LosslessProvider, BackgroundVerifyOutcome>>()

        val tidalResult = LosslessAutoVerify.tryInBackground(
            provider = LosslessProvider.Tidal,
            verificationUrl = { tidalCalls.incrementAndGet(); "" },
            onOutcome = { p, o, _ -> outcomes += p to o },
        )
        assertNull("Tidal with manual dialog open must no-op", tidalResult)
        assertEquals(0, tidalCalls.get())
        assertTrue("Tidal must remain in pending so dialog survives return", LosslessProvider.Tidal in LosslessAutoVerify.pending.value)

        val qobuzResult = LosslessAutoVerify.tryInBackground(
            provider = LosslessProvider.Qobuz,
            verificationUrl = { qobuzCalls.incrementAndGet(); "" },
            onOutcome = { p, o, _ -> outcomes += p to o },
        )
        assertEquals(BackgroundVerifyOutcome.Granted, qobuzResult)
        assertEquals(1, qobuzCalls.get())
        assertEquals(listOf(LosslessProvider.Tidal), LosslessAutoVerify.pending.value)
        assertEquals(listOf(LosslessProvider.Qobuz to BackgroundVerifyOutcome.Granted), outcomes)
    }

    // ---- Plan 5.2 #9: alert sound once per unverified window ----------------

    @Test
    fun `markAndCheckAlreadyAlerted sounds once until verified, source off, or auto verify off`() = runTest {
        // 1. First alert sounds (alreadyAlerted = false), second is muted (alreadyAlerted = true).
        assertFalse(LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Tidal))
        assertTrue(LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Tidal))
        // Independent per provider.
        assertFalse(LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Qobuz))

        // 2. Manual clear / auto verify off resets suppression.
        LosslessAutoVerify.setEnabled(false)
        assertFalse(LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Tidal))
        assertTrue(LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Tidal))
        LosslessAutoVerify.clearAlerted(LosslessProvider.Tidal)

        // 3. Session verified or source switched off resets suppression via install().
        val configsBefore = SourceRegistry.configs.value
        SourceRegistry.configs.value = listOf(
            SourceConfig(kind = SourceKind.TIDAL, enabled = true),
            SourceConfig(kind = SourceKind.QOBUZ, enabled = true),
        )
        try {
            LosslessAutoVerify.setEnabled(true)
            val cancelled = mutableListOf<LosslessProvider>()
            LosslessAutoVerify.install(
                backgroundScope,
                onSourceCancelled = { cancelled += it },
            ) {}
            runCurrent()

            assertFalse(LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Tidal))
            assertTrue(LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Tidal))
            // Tidal verified -> reset
            store["zarz_session_tidal-web"] =
                """{"install_id":"i","session_id":"s","session_secret":"k","expires_at":"2999-01-01T00:00:00Z"}"""
            LosslessProvider.Tidal.session.reload()
            runCurrent()
            assertFalse("verified must reset alert sound suppression", LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Tidal))

            // Qobuz switched off -> reset and cancel callback fired
            assertFalse(LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Qobuz))
            assertTrue(LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Qobuz))
            SourceRegistry.configs.value = listOf(
                SourceConfig(kind = SourceKind.TIDAL, enabled = true),
                SourceConfig(kind = SourceKind.QOBUZ, enabled = false),
            )
            runCurrent()
            assertTrue(LosslessProvider.Qobuz in cancelled)
            assertFalse("source off must reset alert sound suppression", LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Qobuz))
        } finally {
            SourceRegistry.configs.value = configsBefore
            LosslessProvider.Tidal.session.forget()
        }
    }

    // ---- Plan 5.2 #10: resolveForegroundReturn ------------------------------

    @Test
    fun `resolveForegroundReturn covers verified, in-flight exchange, in-flight bootstrap, manual, and silent resume`() {
        assertEquals(
            ForegroundReturnAction.ALREADY_VERIFIED_DONE,
            resolveForegroundReturn(verified = true, inFlight = null, directNeedsPerson = false),
        )
        assertEquals(
            ForegroundReturnAction.WAIT_IN_FLIGHT_EXCHANGE,
            resolveForegroundReturn(verified = false, inFlight = InFlightKind.EXCHANGING, directNeedsPerson = false),
        )
        assertEquals(
            ForegroundReturnAction.AWAIT_IN_FLIGHT_BOOTSTRAP,
            resolveForegroundReturn(verified = false, inFlight = InFlightKind.BOOTSTRAP, directNeedsPerson = false),
        )
        assertEquals(
            ForegroundReturnAction.OPEN_MANUAL_DIALOG,
            resolveForegroundReturn(verified = false, inFlight = null, directNeedsPerson = true),
        )
        assertEquals(
            ForegroundReturnAction.START_OR_RESUME_SILENT,
            resolveForegroundReturn(verified = false, inFlight = null, directNeedsPerson = false),
        )
    }

    // ---- Plan 5.2 #11: awaitBootstrap single-flight -------------------------

    @Test
    fun `awaitBootstrap coalesces concurrent calls for the same provider into one broker request`() = runTest {
        val gate = CompletableDeferred<String>()
        val calls = AtomicInteger(0)

        val first = async {
            LosslessAutoVerify.awaitBootstrap(LosslessProvider.Tidal) {
                calls.incrementAndGet()
                gate.await()
            }
        }
        val second = async {
            LosslessAutoVerify.awaitBootstrap(LosslessProvider.Tidal) {
                calls.incrementAndGet()
                gate.await()
            }
        }
        runCurrent()
        assertEquals(1, calls.get())
        assertEquals(InFlightKind.BOOTSTRAP, LosslessAutoVerify.inFlight.value[LosslessProvider.Tidal])

        gate.complete("https://api.zarz.moe/v2/challenge?id=sf1")
        assertEquals(BootstrapResult.Challenge("https://api.zarz.moe/v2/challenge?id=sf1"), first.await())
        assertEquals(BootstrapResult.Challenge("https://api.zarz.moe/v2/challenge?id=sf1"), second.await())
        assertNull(LosslessAutoVerify.inFlight.value[LosslessProvider.Tidal])
    }

    // ---- Plan 5.2 #12 & #13: tryInBackground 4 branches + cached challenge --

    @Test
    fun `tryInBackground splits Granted, NeedsPerson, Failed, and rethrows CancellationException while always cleaning up`() = runTest {
        LosslessAutoVerify.setForegroundForTest(false)

        // 1. Granted outright -> removes from pending, clears progress, and resets alert sound suppression.
        run {
            LosslessAutoVerify.request(LosslessProvider.Tidal)
            LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Tidal)
            val events = mutableListOf<String>()
            val outcome = LosslessAutoVerify.tryInBackground(
                provider = LosslessProvider.Tidal,
                verificationUrl = {
                    assertEquals(LosslessVerifyStage.VERIFYING, LosslessAutoVerify.activeProgress.value?.stage)
                    ""
                },
                onOutcome = { p, o, alerted ->
                    assertNull("progress must be cleared before outcome", LosslessAutoVerify.activeProgress.value)
                    events += "outcome:${p.id}:$o:$alerted"
                },
            )
            assertEquals(BackgroundVerifyOutcome.Granted, outcome)
            assertEquals(listOf("outcome:tidal:Granted:false"), events)
            assertFalse(LosslessProvider.Tidal in LosslessAutoVerify.pending.value)
            assertNull(LosslessAutoVerify.activeProgress.value)
            assertFalse("granted must clear alerted state", LosslessAutoVerify.markAndCheckAlreadyAlerted(LosslessProvider.Tidal))
            LosslessAutoVerify.clearAlerted(LosslessProvider.Tidal)
        }

        // 2. Challenge URL returned -> progress cleared BEFORE NeedsPerson outcome.
        run {
            val events = mutableListOf<String>()
            val outcome = LosslessAutoVerify.tryInBackground(
                provider = LosslessProvider.Qobuz,
                verificationUrl = {
                    assertEquals(LosslessVerifyStage.VERIFYING, LosslessAutoVerify.activeProgress.value?.stage)
                    "https://api.zarz.moe/verify"
                },
                onOutcome = { p, o, alerted ->
                    assertNull("progress must be cleared before NeedsPerson outcome", LosslessAutoVerify.activeProgress.value)
                    events += "outcome:${p.id}:$o:$alerted"
                },
            )
            assertEquals(BackgroundVerifyOutcome.NeedsPerson("https://api.zarz.moe/verify"), outcome)
            assertEquals(
                listOf("outcome:qobuz:NeedsPerson(challengeUrl=https://api.zarz.moe/verify):false"),
                events,
            )
            assertNull(LosslessAutoVerify.activeProgress.value)
        }

        // 3. Regular exception -> progress cleared and reported as Failed (not NeedsPerson).
        run {
            LosslessAutoVerify.resetForTest()
            val events = mutableListOf<String>()
            val outcome = LosslessAutoVerify.tryInBackground(
                provider = LosslessProvider.Tidal,
                verificationUrl = {
                    assertEquals(LosslessVerifyStage.VERIFYING, LosslessAutoVerify.activeProgress.value?.stage)
                    throw IllegalStateException("broker down")
                },
                onOutcome = { p, o, alerted ->
                    assertNull(LosslessAutoVerify.activeProgress.value)
                    events += "outcome:${p.id}:$o:$alerted"
                },
            )
            assertEquals(BackgroundVerifyOutcome.Failed("broker down"), outcome)
            assertEquals(listOf("outcome:tidal:Failed(message=broker down):false"), events)
            assertNull(LosslessAutoVerify.activeProgress.value)
        }

        // 4. Cancellation -> progress still cleared in finally and cancellation rethrown.
        run {
            LosslessAutoVerify.resetForTest()
            val events = mutableListOf<String>()
            val thrown = runCatching {
                LosslessAutoVerify.tryInBackground(
                    provider = LosslessProvider.Tidal,
                    verificationUrl = {
                        assertEquals(LosslessVerifyStage.VERIFYING, LosslessAutoVerify.activeProgress.value?.stage)
                        throw CancellationException("cancelled")
                    },
                    onOutcome = { p, o, alerted -> events += "outcome:${p.id}:$o:$alerted" },
                )
            }.exceptionOrNull()
            assertTrue(thrown is CancellationException)
            assertTrue(events.isEmpty())
            assertNull(LosslessAutoVerify.activeProgress.value)
        }
    }

    @Test
    fun `tryInBackground reuses recorded challenge URL within 3 minutes and requests fresh URL once expired, exchanged, or load-failed`() = runTest {
        var nowMs = 10_000L
        LosslessAutoVerify.clock = { nowMs }
        LosslessAutoVerify.setForegroundForTest(false)
        LosslessAutoVerify.recordChallengeUrl(LosslessProvider.Tidal, "https://api.zarz.moe/v2/challenge?id=cached")
        val calls = AtomicInteger(0)
        val outcomes = mutableListOf<Pair<BackgroundVerifyOutcome, Boolean>>()

        // Within 3-minute TTL: reuses cached challenge without calling broker.
        nowMs += LosslessAutoVerify.CHALLENGE_URL_TTL_MS - 1L
        val first = LosslessAutoVerify.tryInBackground(
            provider = LosslessProvider.Tidal,
            verificationUrl = { calls.incrementAndGet(); "" },
            onOutcome = { _, o, alerted -> outcomes += o to alerted },
        )
        assertEquals(0, calls.get())
        assertEquals(BackgroundVerifyOutcome.NeedsPerson("https://api.zarz.moe/v2/challenge?id=cached"), first)

        // Past 3-minute TTL (P2-4): stale URL is dropped and broker is called afresh.
        nowMs += 1L
        val afterExpiry = LosslessAutoVerify.tryInBackground(
            provider = LosslessProvider.Tidal,
            verificationUrl = { calls.incrementAndGet(); "https://api.zarz.moe/v2/challenge?id=fresh1" },
            onOutcome = { _, o, alerted -> outcomes += o to alerted },
        )
        assertEquals(1, calls.get())
        assertEquals(BackgroundVerifyOutcome.NeedsPerson("https://api.zarz.moe/v2/challenge?id=fresh1"), afterExpiry)

        // Starting exchangeGrant immediately drops the cached URL even when exchange fails (P2-4).
        LosslessAutoVerify.install(backgroundScope) {}
        runCurrent()
        LosslessAutoVerify.exchangeGrant(
            provider = LosslessProvider.Tidal,
            grant = "gr_fail",
            complete = { _, _ -> throw IllegalStateException("network error") },
        )
        runCurrent()
        val afterFailedExchange = LosslessAutoVerify.tryInBackground(
            provider = LosslessProvider.Tidal,
            verificationUrl = { calls.incrementAndGet(); "https://api.zarz.moe/v2/challenge?id=fresh2" },
            onOutcome = { _, o, alerted -> outcomes += o to alerted },
        )
        assertEquals("failed exchange must drop used challenge URL", 2, calls.get())
        assertEquals(BackgroundVerifyOutcome.NeedsPerson("https://api.zarz.moe/v2/challenge?id=fresh2"), afterFailedExchange)

        // Page load failure drops the cached URL too (P2-4).
        LosslessAutoVerify.clearChallengeUrl(LosslessProvider.Tidal, "https://api.zarz.moe/v2/challenge?id=fresh2")
        val afterPageFail = LosslessAutoVerify.tryInBackground(
            provider = LosslessProvider.Tidal,
            verificationUrl = { calls.incrementAndGet(); "" },
            onOutcome = { _, o, alerted -> outcomes += o to alerted },
        )
        assertEquals("page load failure must drop cached challenge URL", 3, calls.get())
        assertEquals(BackgroundVerifyOutcome.Granted, afterPageFail)
    }

    // ---- Plan 5.2 #14: exchangeGrant result routing -------------------------

    private fun markVerifiedInStore(provider: LosslessProvider, suffix: String = "1") {
        val key = when (provider) {
            LosslessProvider.Tidal -> "zarz_session_tidal-web"
            LosslessProvider.Qobuz -> "zarz_session_qobuz-web"
        }
        store[key] =
            """{"install_id":"i","session_id":"s$suffix","session_secret":"k$suffix","expires_at":"2999-01-01T00:00:00Z"}"""
        provider.session.reload()
    }

    @Test
    fun `exchangeGrant routes results to foreground Toast or background notification and clears inFlight`() = runTest {
        val fgEvents = mutableListOf<Triple<LosslessProvider, Boolean, String?>>()
        val bgEvents = mutableListOf<Triple<LosslessProvider, BackgroundVerifyOutcome, Boolean>>()
        LosslessAutoVerify.install(
            backgroundScope,
            onBackgroundOutcome = { p, o, alerted -> bgEvents += Triple(p, o, alerted) },
            onForegroundResult = { p, ok, msg -> fgEvents += Triple(p, ok, msg) },
        ) {}
        runCurrent()

        // 1. Foreground success (complete must actually establish a verified session)
        LosslessAutoVerify.setForegroundForTest(true)
        LosslessAutoVerify.exchangeGrant(
            LosslessProvider.Tidal,
            "gr_1",
            complete = { p, _ -> markVerifiedInStore(p, "fg1") },
        )
        runCurrent()
        assertEquals(listOf(Triple(LosslessProvider.Tidal, true, null)), fgEvents)
        assertTrue(bgEvents.isEmpty())
        assertNull(LosslessAutoVerify.inFlight.value[LosslessProvider.Tidal])
        assertNull(LosslessAutoVerify.activeProgress.value)

        // 2. Foreground failure
        fgEvents.clear()
        LosslessProvider.Tidal.session.forget()
        LosslessAutoVerify.exchangeGrant(LosslessProvider.Tidal, "gr_2", complete = { _, _ -> throw IllegalStateException("bad grant") })
        runCurrent()
        assertEquals(listOf(Triple(LosslessProvider.Tidal, false, "bad grant")), fgEvents)
        assertTrue(bgEvents.isEmpty())

        // 3. Background success (leaving mid-exchange finishes and notifies in background)
        fgEvents.clear()
        val gate = CompletableDeferred<Unit>()
        LosslessAutoVerify.setForegroundForTest(true)
        LosslessAutoVerify.exchangeGrant(
            LosslessProvider.Qobuz,
            "gr_3",
            complete = { p, _ ->
                gate.await()
                markVerifiedInStore(p, "bg1")
            },
        )
        assertEquals(InFlightKind.EXCHANGING, LosslessAutoVerify.inFlight.value[LosslessProvider.Qobuz])
        assertEquals(LosslessVerifyStage.EXCHANGING, LosslessAutoVerify.activeProgress.value?.stage)
        // User leaves app while exchange is in flight
        LosslessAutoVerify.setForegroundForTest(false)
        gate.complete(Unit)
        runCurrent()
        assertTrue(fgEvents.isEmpty())
        assertEquals(listOf(Triple(LosslessProvider.Qobuz, BackgroundVerifyOutcome.Granted, false)), bgEvents)
        assertNull(LosslessAutoVerify.inFlight.value[LosslessProvider.Qobuz])
        assertNull(LosslessAutoVerify.activeProgress.value)

        // 4. Background failure -> 1st sounds, 2nd silent
        bgEvents.clear()
        LosslessAutoVerify.exchangeGrant(LosslessProvider.Tidal, "gr_4", complete = { _, _ -> throw IllegalStateException("timeout") })
        runCurrent()
        LosslessAutoVerify.exchangeGrant(LosslessProvider.Tidal, "gr_5", complete = { _, _ -> throw IllegalStateException("timeout2") })
        runCurrent()
        assertTrue(fgEvents.isEmpty())
        assertEquals(
            listOf(
                Triple(LosslessProvider.Tidal, BackgroundVerifyOutcome.Failed("timeout"), false),
                Triple(LosslessProvider.Tidal, BackgroundVerifyOutcome.Failed("timeout2"), true),
            ),
            bgEvents,
        )
    }

    // ---- Beta.5 review regressions: P2-1, P2-5, P2-6, P3-3, P3-4, P3-5 ------

    @Test
    fun `P2-1 install with wanted initially false does not fire onSourceCancelled until a true-to-false transition`() = runTest {
        val configsBefore = SourceRegistry.configs.value
        SourceRegistry.configs.value = listOf(
            SourceConfig(kind = SourceKind.TIDAL, enabled = true),
            SourceConfig(kind = SourceKind.QOBUZ, enabled = false),
        )
        try {
            // Auto verify starts disabled (default, via load()) -> wanted emits initial false for every provider.
            LosslessAutoVerify.load()
            assertFalse(LosslessAutoVerify.enabled.value)
            val cancelled = mutableListOf<LosslessProvider>()
            LosslessAutoVerify.install(
                backgroundScope,
                onSourceCancelled = { cancelled += it },
            ) {}
            runCurrent()
            assertTrue("initial wanted=false at startup must not wipe expiry notifications", cancelled.isEmpty())

            // Turning auto verify on then turning Tidal off transitions true -> false and cancels Tidal only.
            LosslessAutoVerify.setEnabled(true)
            runCurrent()
            assertTrue(cancelled.isEmpty())

            SourceRegistry.configs.value = listOf(
                SourceConfig(kind = SourceKind.TIDAL, enabled = false),
                SourceConfig(kind = SourceKind.QOBUZ, enabled = false),
            )
            runCurrent()
            assertEquals(listOf(LosslessProvider.Tidal), cancelled)
        } finally {
            SourceRegistry.configs.value = configsBefore
        }
    }

    @Test
    fun `P2-5 cancelling shared bootstrap Deferred on source toggle-off does not kill background auto-verify collector`() = runTest {
        val configsBefore = SourceRegistry.configs.value
        LosslessProvider.Tidal.session.forget()
        SourceRegistry.configs.value = listOf(SourceConfig(kind = SourceKind.TIDAL, enabled = true))
        try {
            val firstGate = CompletableDeferred<String>()
            val calls = AtomicInteger(0)
            val outcomes = mutableListOf<Pair<LosslessProvider, BackgroundVerifyOutcome>>()

            LosslessAutoVerify.setEnabled(true)
            LosslessAutoVerify.setForegroundForTest(false)
            LosslessAutoVerify.request(LosslessProvider.Tidal)
            LosslessAutoVerify.install(
                backgroundScope,
                onBackgroundOutcome = { p, o, _ -> outcomes += p to o },
                verificationUrl = { provider ->
                    val n = calls.incrementAndGet()
                    if (n == 1) {
                        firstGate.await()
                    } else {
                        markVerifiedInStore(provider, "after-cancel")
                        ""
                    }
                },
            ) {}
            runCurrent()
            assertEquals("first background bootstrap must be in flight", 1, calls.get())

            // User switches source off while bootstrap is in flight -> cancels shared Deferred.
            SourceRegistry.configs.value = listOf(SourceConfig(kind = SourceKind.TIDAL, enabled = false))
            runCurrent()
            assertNull(LosslessAutoVerify.inFlight.value[LosslessProvider.Tidal])

            // User switches source back on and triggers background verification again.
            SourceRegistry.configs.value = listOf(SourceConfig(kind = SourceKind.TIDAL, enabled = true))
            LosslessAutoVerify.request(LosslessProvider.Tidal)
            runCurrent()

            assertEquals("collector must stay alive after Deferred cancel and run second check", 2, calls.get())
            assertEquals(listOf(LosslessProvider.Tidal to BackgroundVerifyOutcome.Granted), outcomes)
        } finally {
            SourceRegistry.configs.value = configsBefore
            LosslessProvider.Tidal.session.forget()
        }
    }

    @Test
    fun `P2-6 forgetting session mid-exchange suppresses fake verified toast and background success alert`() = runTest {
        val fgEvents = mutableListOf<Triple<LosslessProvider, Boolean, String?>>()
        val bgEvents = mutableListOf<Triple<LosslessProvider, BackgroundVerifyOutcome, Boolean>>()
        LosslessAutoVerify.install(
            backgroundScope,
            onBackgroundOutcome = { p, o, alerted -> bgEvents += Triple(p, o, alerted) },
            onForegroundResult = { p, ok, msg -> fgEvents += Triple(p, ok, msg) },
        ) {}
        runCurrent()

        // Foreground: source turned off -> session.forget() -> complete returns normally with verified=false.
        LosslessAutoVerify.setForegroundForTest(true)
        val fgGate = CompletableDeferred<Unit>()
        var completed = false
        LosslessAutoVerify.exchangeGrant(
            provider = LosslessProvider.Tidal,
            grant = "gr_forgotten_fg",
            complete = { p, _ ->
                fgGate.await()
                // Simulates ZarzSession.completeGrant discarding result after forget() bumped generation.
                p.session.forget()
            },
            onComplete = { completed = true },
        )
        fgGate.complete(Unit)
        runCurrent()
        assertTrue("onComplete still runs so dialog closes cleanly", completed)
        assertTrue("must not toast verified when session was forgotten mid-exchange", fgEvents.isEmpty())
        assertTrue(bgEvents.isEmpty())

        // Background: same discard must not post a background success or failure notification.
        LosslessAutoVerify.setForegroundForTest(false)
        LosslessAutoVerify.exchangeGrant(
            provider = LosslessProvider.Qobuz,
            grant = "gr_forgotten_bg",
            complete = { p, _ -> p.session.forget() },
        )
        runCurrent()
        assertTrue(fgEvents.isEmpty())
        assertTrue("must not post background success/failure when exchange result was discarded", bgEvents.isEmpty())
    }

    @Test
    fun `P3-3 requestManualVerify moves an already-queued tail provider to the front of pending`() {
        LosslessAutoVerify.request(LosslessProvider.Tidal)
        LosslessAutoVerify.request(LosslessProvider.Qobuz)
        assertEquals(listOf(LosslessProvider.Tidal, LosslessProvider.Qobuz), LosslessAutoVerify.pending.value)

        LosslessAutoVerify.requestManualVerify(LosslessProvider.Qobuz)
        assertEquals(listOf(LosslessProvider.Qobuz, LosslessProvider.Tidal), LosslessAutoVerify.pending.value)
        assertEquals(LosslessQueuePosition(1, 2), LosslessAutoVerify.queuePosition(LosslessProvider.Qobuz))
        assertEquals(LosslessQueuePosition(2, 2), LosslessAutoVerify.queuePosition(LosslessProvider.Tidal))
    }

    @Test
    fun `P3-4 second exchangeGrant while in flight still invokes its onComplete when active job finishes`() = runTest {
        LosslessAutoVerify.install(backgroundScope) {}
        runCurrent()

        val gate = CompletableDeferred<Unit>()
        var firstDone = false
        var secondDone = false
        val job1 = LosslessAutoVerify.exchangeGrant(
            provider = LosslessProvider.Tidal,
            grant = "gr_first",
            complete = { p, _ ->
                gate.await()
                markVerifiedInStore(p, "p34")
            },
            onComplete = { firstDone = true },
        )
        val job2 = LosslessAutoVerify.exchangeGrant(
            provider = LosslessProvider.Tidal,
            grant = "gr_second",
            complete = { _, _ -> error("second complete must not run while first is active") },
            onComplete = { secondDone = true },
        )
        assertSame(job1, job2)
        assertFalse(firstDone)
        assertFalse(secondDone)

        gate.complete(Unit)
        runCurrent()
        assertTrue(firstDone)
        assertTrue("second caller's onComplete must also be invoked when exchange finishes", secondDone)
    }

    @Test
    fun `P3-5 afterActiveExchange defers switch-off while exchange runs and lets exchange outcome decide`() = runTest {
        val configsBefore = SourceRegistry.configs.value
        val tidalCfg = SourceConfig(id = "tidal-p35", kind = SourceKind.TIDAL, enabled = true)
        val qobuzCfg = SourceConfig(id = "qobuz-p35", kind = SourceKind.QOBUZ, enabled = true)
        SourceRegistry.configs.value = listOf(tidalCfg, qobuzCfg)
        try {
            LosslessAutoVerify.install(backgroundScope) {}
            runCurrent()

            // 1. Dialog closes mid-exchange; exchange SUCCEEDS -> switch stays ON.
            val okGate = CompletableDeferred<Unit>()
            LosslessAutoVerify.exchangeGrant(
                provider = LosslessProvider.Tidal,
                grant = "gr_p35_ok",
                complete = { p, _ ->
                    okGate.await()
                    markVerifiedInStore(p, "p35ok")
                },
            )
            LosslessAutoVerify.afterActiveExchange(LosslessProvider.Tidal) {
                if (!LosslessProvider.Tidal.session.verified.value) {
                    SourceRegistry.setEnabled(tidalCfg.id, false)
                }
            }
            assertTrue("switch must not turn off before exchange finishes", SourceRegistry.config(tidalCfg.id)!!.enabled)
            okGate.complete(Unit)
            runCurrent()
            assertTrue("switch must stay ON when exchange verifies session", SourceRegistry.config(tidalCfg.id)!!.enabled)

            // 2. Dialog closes mid-exchange; exchange FAILS -> switch turns OFF after failure.
            val failGate = CompletableDeferred<Unit>()
            LosslessAutoVerify.exchangeGrant(
                provider = LosslessProvider.Qobuz,
                grant = "gr_p35_fail",
                complete = { _, _ ->
                    failGate.await()
                    throw IllegalStateException("broker rejected")
                },
            )
            LosslessAutoVerify.afterActiveExchange(LosslessProvider.Qobuz) {
                if (!LosslessProvider.Qobuz.session.verified.value) {
                    SourceRegistry.setEnabled(qobuzCfg.id, false)
                }
            }
            assertTrue("switch waits for in-flight exchange", SourceRegistry.config(qobuzCfg.id)!!.enabled)
            failGate.complete(Unit)
            runCurrent()
            assertFalse("switch must turn OFF once exchange fails", SourceRegistry.config(qobuzCfg.id)!!.enabled)

            // 3. No active exchange (dialog cancelled before captcha) -> turns OFF immediately.
            SourceRegistry.setEnabled(qobuzCfg.id, true)
            LosslessAutoVerify.afterActiveExchange(LosslessProvider.Qobuz) {
                if (!LosslessProvider.Qobuz.session.verified.value) {
                    SourceRegistry.setEnabled(qobuzCfg.id, false)
                }
            }
            assertFalse(SourceRegistry.config(qobuzCfg.id)!!.enabled)
        } finally {
            SourceRegistry.configs.value = configsBefore
            LosslessProvider.all.forEach { it.session.forget() }
        }
    }

    @Test
    fun `exchangeGrant coalesces second call and afterActiveExchange while LAZY job has not yet started`() = runTest {
        LosslessAutoVerify.install(backgroundScope) {}
        runCurrent()

        val completeCalls = AtomicInteger(0)
        val firstDone = AtomicInteger(0)
        val secondDone = AtomicInteger(0)
        val afterDone = AtomicInteger(0)

        val job1 = LosslessAutoVerify.exchangeGrant(
            provider = LosslessProvider.Tidal,
            grant = "gr_lazy_1",
            complete = { p, _ ->
                completeCalls.incrementAndGet()
                markVerifiedInStore(p, "lazy")
            },
            onComplete = { firstDone.incrementAndGet() },
            startImmediately = false,
        )
        assertFalse("LAZY job is not active before start()", job1.isActive)
        assertFalse("LAZY job is not completed before start()", job1.isCompleted)

        // Second exchangeGrant and afterActiveExchange arrive in the gap before start():
        // must reuse job1 instead of launching a second exchange for the one-use grant.
        val job2 = LosslessAutoVerify.exchangeGrant(
            provider = LosslessProvider.Tidal,
            grant = "gr_lazy_1",
            complete = { _, _ -> error("duplicate exchange must not launch") },
            onComplete = { secondDone.incrementAndGet() },
        )
        assertSame(job1, job2)
        LosslessAutoVerify.afterActiveExchange(LosslessProvider.Tidal) {
            afterDone.incrementAndGet()
        }
        assertEquals(0, completeCalls.get())
        assertEquals(0, firstDone.get())
        assertEquals(0, secondDone.get())
        assertEquals(0, afterDone.get())

        job1.start()
        runCurrent()
        assertEquals(1, completeCalls.get())
        assertEquals(1, firstDone.get())
        assertEquals(1, secondDone.get())
        assertEquals(1, afterDone.get())
        assertNull(LosslessAutoVerify.inFlight.value[LosslessProvider.Tidal])
    }

    @Test
    fun `exchangeGrant cancellation runs callbacks once, clears inFlight, and posts no result message`() = runTest {
        val fgEvents = mutableListOf<Triple<LosslessProvider, Boolean, String?>>()
        val bgEvents = mutableListOf<Triple<LosslessProvider, BackgroundVerifyOutcome, Boolean>>()
        LosslessAutoVerify.install(
            backgroundScope,
            onBackgroundOutcome = { p, o, alerted -> bgEvents += Triple(p, o, alerted) },
            onForegroundResult = { p, ok, msg -> fgEvents += Triple(p, ok, msg) },
        ) {}
        runCurrent()
        LosslessAutoVerify.setForegroundForTest(true)

        // 1. Cancelled mid-flight (after start).
        run {
            val gate = CompletableDeferred<Unit>()
            val onCompleteCount = AtomicInteger(0)
            val afterCount = AtomicInteger(0)
            val job = LosslessAutoVerify.exchangeGrant(
                provider = LosslessProvider.Tidal,
                grant = "gr_cancel_running",
                complete = { _, _ -> gate.await() },
                onComplete = { onCompleteCount.incrementAndGet() },
            )
            LosslessAutoVerify.afterActiveExchange(LosslessProvider.Tidal) {
                afterCount.incrementAndGet()
            }
            runCurrent()
            assertEquals(InFlightKind.EXCHANGING, LosslessAutoVerify.inFlight.value[LosslessProvider.Tidal])

            job.cancel()
            runCurrent()
            assertEquals("onComplete must fire exactly once on mid-flight cancellation", 1, onCompleteCount.get())
            assertEquals("afterActiveExchange must fire exactly once on mid-flight cancellation", 1, afterCount.get())
            assertNull("_inFlight must be cleared on cancellation", LosslessAutoVerify.inFlight.value[LosslessProvider.Tidal])
            assertNull(LosslessAutoVerify.activeProgress.value)
            assertTrue("cancelled exchange must not post foreground result", fgEvents.isEmpty())
            assertTrue("cancelled exchange must not post background result", bgEvents.isEmpty())
        }

        // 2. Cancelled before start() (coroutine body never executes).
        run {
            val onCompleteCount = AtomicInteger(0)
            val afterCount = AtomicInteger(0)
            val job = LosslessAutoVerify.exchangeGrant(
                provider = LosslessProvider.Qobuz,
                grant = "gr_cancel_prestart",
                complete = { _, _ -> error("must never run") },
                onComplete = { onCompleteCount.incrementAndGet() },
                startImmediately = false,
            )
            LosslessAutoVerify.afterActiveExchange(LosslessProvider.Qobuz) {
                afterCount.incrementAndGet()
            }
            assertEquals(InFlightKind.EXCHANGING, LosslessAutoVerify.inFlight.value[LosslessProvider.Qobuz])

            job.cancel()
            runCurrent()
            assertEquals("onComplete must fire exactly once on pre-start cancellation", 1, onCompleteCount.get())
            assertEquals("afterActiveExchange must fire exactly once on pre-start cancellation", 1, afterCount.get())
            assertNull("_inFlight must be cleared on pre-start cancellation", LosslessAutoVerify.inFlight.value[LosslessProvider.Qobuz])
            assertNull(LosslessAutoVerify.activeProgress.value)
            assertTrue("pre-start cancelled exchange must not post foreground result", fgEvents.isEmpty())
            assertTrue("pre-start cancelled exchange must not post background result", bgEvents.isEmpty())
        }
    }

    // ---- Plan 5.2 #15: progress vs result notification IDs ------------------

    @Test
    fun `verifyProgressNotificationId avoids collisions with failure IDs and separates providers`() {
        val tidalProgress = LosslessReminderAlarms.verifyProgressNotificationId(LosslessProvider.Tidal.id)
        val qobuzProgress = LosslessReminderAlarms.verifyProgressNotificationId(LosslessProvider.Qobuz.id)

        assertNotEquals(LosslessProvider.Tidal.id.hashCode(), tidalProgress)
        assertNotEquals(LosslessProvider.Qobuz.id.hashCode(), qobuzProgress)
        assertNotEquals(tidalProgress, qobuzProgress)
        assertEquals("lossless_verify_progress", LosslessReminderAlarms.CHANNEL_PROGRESS_ID)
    }

    // ---- Pure rules: config change, notification tap routing, manual request -

    @Test
    fun `configuration change is not treated as leaving the app`() {
        assertFalse(
            "config change must not stop silent verification",
            shouldStopSilentVerifyOnStop(isChangingConfigurations = true, exchanging = false, settled = false),
        )
        assertFalse(
            "active token exchange must not stop on background",
            shouldStopSilentVerifyOnStop(isChangingConfigurations = false, exchanging = true, settled = false),
        )
        assertFalse(
            shouldStopSilentVerifyOnStop(isChangingConfigurations = false, exchanging = false, settled = true),
        )
        assertTrue(
            shouldStopSilentVerifyOnStop(isChangingConfigurations = false, exchanging = false, settled = false),
        )
    }

    @Test
    fun `classifyNotificationTap routes needs-person directly to captcha and never loops progress taps into renew`() {
        assertEquals(
            NotificationIntentAction.OPEN_MANUAL_VERIFY to "tidal",
            classifyNotificationTap(verifyProviderId = "tidal", needsPerson = true, renewProviderId = null),
        )
        assertEquals(
            NotificationIntentAction.RETRY_VERIFY to "qobuz",
            classifyNotificationTap(verifyProviderId = "qobuz", needsPerson = false, renewProviderId = null),
        )
        assertEquals(
            NotificationIntentAction.RENEW_SESSION to "tidal",
            classifyNotificationTap(verifyProviderId = null, needsPerson = false, renewProviderId = "tidal"),
        )
        // Progress / success notification has no extras -> NONE (never triggers renew loop).
        assertEquals(
            NotificationIntentAction.NONE to null,
            classifyNotificationTap(verifyProviderId = null, needsPerson = false, renewProviderId = null),
        )
    }

    @Test
    fun `requestManualVerify queues provider at front and consumeManualVerify delivers cached challenge once`() {
        LosslessAutoVerify.request(LosslessProvider.Qobuz)
        LosslessAutoVerify.recordChallengeUrl(LosslessProvider.Tidal, "https://api.zarz.moe/v2/challenge?id=tap1")
        LosslessAutoVerify.requestManualVerify(LosslessProvider.Tidal)

        assertEquals(listOf(LosslessProvider.Tidal, LosslessProvider.Qobuz), LosslessAutoVerify.pending.value)
        assertEquals(
            true to "https://api.zarz.moe/v2/challenge?id=tap1",
            LosslessAutoVerify.consumeManualVerify(LosslessProvider.Tidal),
        )
        assertEquals(
            false to "https://api.zarz.moe/v2/challenge?id=tap1",
            LosslessAutoVerify.consumeManualVerify(LosslessProvider.Tidal),
        )
    }

    @Test
    fun `central progress notification observer stays silent at startup and cancels only shown providers on foreground return`() = runTest {
        val opsLog = mutableListOf<ProgressNotificationOps>()
        LosslessAutoVerify.install(
            backgroundScope,
            onProgressNotificationOps = { opsLog += it },
        ) {}
        runCurrent()
        assertTrue("startup null must not emit cancel ops", opsLog.isEmpty())

        // Progress in foreground -> no notification ops.
        LosslessAutoVerify.setForegroundForTest(true)
        LosslessAutoVerify.reportStage(LosslessProvider.Tidal, LosslessVerifyStage.VERIFYING)
        runCurrent()
        assertTrue("foreground progress must never post notifications", opsLog.isEmpty())

        // Leave to background while active -> show Tidal progress notification.
        LosslessAutoVerify.setForegroundForTest(false)
        runCurrent()
        assertEquals(1, opsLog.size)
        assertEquals(LosslessProvider.Tidal, opsLog[0].show.single().provider)
        assertTrue(opsLog[0].cancel.isEmpty())

        // Return to foreground -> cancel only Tidal's progress notification.
        LosslessAutoVerify.setForegroundForTest(true)
        runCurrent()
        assertEquals(2, opsLog.size)
        assertTrue(opsLog[1].show.isEmpty())
        assertEquals(setOf(LosslessProvider.Tidal), opsLog[1].cancel)
    }

    // ---- Plan 5.2 #16: resolveVerifyBannerUiState ---------------------------

    @Test
    fun `resolveVerifyBannerUiState computes visibility, dismiss state, queue chip, and multi-provider progress`() {
        val single = LosslessVerifyProgress(LosslessProvider.Tidal, LosslessVerifyStage.VERIFYING, 1, 1)
        val multi1 = LosslessVerifyProgress(LosslessProvider.Tidal, LosslessVerifyStage.VERIFYING, 1, 2)
        val multi2 = LosslessVerifyProgress(LosslessProvider.Qobuz, LosslessVerifyStage.VERIFYING, 2, 2)
        val exchanging = LosslessVerifyProgress(LosslessProvider.Tidal, LosslessVerifyStage.EXCHANGING, 1, 2)

        assertEquals(
            VerifyBannerUiState(visible = false, progress = null, showQueueChip = false, determinateFraction = null),
            resolveVerifyBannerUiState(progress = null, dismissed = false),
        )
        assertEquals(
            VerifyBannerUiState(visible = true, progress = single, showQueueChip = false, determinateFraction = null),
            resolveVerifyBannerUiState(progress = single, dismissed = false),
        )
        assertEquals(
            VerifyBannerUiState(visible = false, progress = null, showQueueChip = false, determinateFraction = null),
            resolveVerifyBannerUiState(progress = single, dismissed = true),
        )
        assertEquals(
            VerifyBannerUiState(visible = true, progress = multi1, showQueueChip = true, determinateFraction = 0.25f),
            resolveVerifyBannerUiState(progress = multi1, dismissed = false),
        )
        assertEquals(
            VerifyBannerUiState(visible = true, progress = multi2, showQueueChip = true, determinateFraction = 0.75f),
            resolveVerifyBannerUiState(progress = multi2, dismissed = false),
        )
        assertEquals(
            VerifyBannerUiState(visible = true, progress = exchanging, showQueueChip = false, determinateFraction = null),
            resolveVerifyBannerUiState(progress = exchanging, dismissed = false),
        )
        // Dialog visible (including finishing/closing) suppresses banner even during EXCHANGING.
        assertEquals(
            VerifyBannerUiState(visible = false, progress = null, showQueueChip = false, determinateFraction = null),
            resolveVerifyBannerUiState(progress = exchanging, dismissed = false, dialogVisible = true),
        )
        // Once the dialog is gone while exchange is still active, the banner may appear.
        assertEquals(
            VerifyBannerUiState(visible = true, progress = exchanging, showQueueChip = false, determinateFraction = null),
            resolveVerifyBannerUiState(progress = exchanging, dismissed = false, dialogVisible = false),
        )
    }

    @Test
    fun `exchangeGrant clears manualDialogOpen for background handoff while keeping dialogVisible until dialog disposes`() = runTest {
        val gate = CompletableDeferred<Unit>()
        LosslessAutoVerify.install(backgroundScope) {}
        runCurrent()

        LosslessAutoVerify.setDialogVisible(LosslessProvider.Tidal, true)
        LosslessAutoVerify.setManualDialogOpen(LosslessProvider.Tidal, true)
        LosslessAutoVerify.setForegroundForTest(true)

        LosslessAutoVerify.exchangeGrant(LosslessProvider.Tidal, "gr_dialog", complete = { _, _ -> gate.await() })
        assertFalse("exchangeGrant must clear manualDialogOpen so background handoff works", LosslessProvider.Tidal in LosslessAutoVerify.manualDialogOpen.value)
        assertTrue("dialogVisible must stay true while LosslessVerifyDialog is still mounted", LosslessProvider.Tidal in LosslessAutoVerify.dialogVisible.value)
        assertFalse(
            "banner must remain hidden while dialog is still visible in finishing state",
            resolveVerifyBannerUiState(
                progress = LosslessAutoVerify.activeProgress.value,
                dismissed = false,
                dialogVisible = LosslessAutoVerify.dialogVisible.value.isNotEmpty(),
            ).visible,
        )

        // If the dialog closes while exchange is still running, the banner may now appear.
        LosslessAutoVerify.setDialogVisible(LosslessProvider.Tidal, false)
        assertTrue(
            "banner may appear once dialog is gone and exchange is still running",
            resolveVerifyBannerUiState(
                progress = LosslessAutoVerify.activeProgress.value,
                dismissed = false,
                dialogVisible = LosslessAutoVerify.dialogVisible.value.isNotEmpty(),
            ).visible,
        )

        gate.complete(Unit)
        runCurrent()
        assertNull(LosslessAutoVerify.activeProgress.value)
    }

    @Test
    fun `shouldDismissResultNotificationOnVerified clears stale alerts on foreground or renewal while keeping background success and unverified alerts`() {
        // Foreground automatic / dialog verification -> dismiss stale needs-person/failure alert.
        assertTrue(
            shouldDismissResultNotificationOnVerified(
                becameVerified = true,
                renewed = false,
                foreground = true,
                backgroundSuccessActive = false,
            ),
        )
        assertTrue(
            shouldDismissResultNotificationOnVerified(
                becameVerified = true,
                renewed = false,
                foreground = true,
                backgroundSuccessActive = true,
            ),
        )
        // Session renewal -> dismiss stale failure alert in the foreground; in the background the renewal's
        // own completion notice replaces it on the same ID.
        assertTrue(
            shouldDismissResultNotificationOnVerified(
                becameVerified = false,
                renewed = true,
                foreground = true,
                backgroundSuccessActive = false,
            ),
        )
        assertFalse(
            shouldDismissResultNotificationOnVerified(
                becameVerified = false,
                renewed = true,
                foreground = false,
                backgroundSuccessActive = false,
            ),
        )
        // Background auto-verify / exchange success -> preserve success notification on result ID.
        assertFalse(
            shouldDismissResultNotificationOnVerified(
                becameVerified = true,
                renewed = false,
                foreground = false,
                backgroundSuccessActive = true,
            ),
        )
        // External background verification (outside auto-verify) -> dismiss stale alert.
        assertTrue(
            shouldDismissResultNotificationOnVerified(
                becameVerified = true,
                renewed = false,
                foreground = false,
                backgroundSuccessActive = false,
            ),
        )
        // Returning to app without verification -> never dismiss still-valid alert.
        assertFalse(
            shouldDismissResultNotificationOnVerified(
                becameVerified = false,
                renewed = false,
                foreground = true,
                backgroundSuccessActive = false,
            ),
        )
    }

    @Test
    fun `install dismisses stale result notifications on foreground verify and renewal, keeps them on unverified return, and preserves background success`() = runTest {
        val dismissed = mutableListOf<LosslessProvider>()
        val bgOutcomes = mutableListOf<Pair<LosslessProvider, BackgroundVerifyOutcome>>()
        LosslessAutoVerify.install(
            backgroundScope,
            onBackgroundOutcome = { p, o, _ -> bgOutcomes += p to o },
            onVerifiedDismissResult = { dismissed += it },
        ) {}
        runCurrent()

        // 1. Returning to foreground while still unverified must NOT dismiss a still-valid alert.
        LosslessAutoVerify.setForegroundForTest(true)
        runCurrent()
        assertTrue("unverified return must not dismiss alert", dismissed.isEmpty())

        // 2. Becoming verified in foreground (auto or dialog) dismisses stale needs-person/failure alert.
        store["zarz_session_tidal-web"] =
            """{"install_id":"i","session_id":"s1","session_secret":"k1","expires_at":"2999-01-01T00:00:00Z"}"""
        LosslessProvider.Tidal.session.reload()
        runCurrent()
        assertEquals(listOf(LosslessProvider.Tidal), dismissed)

        // 3. Renewing an already-verified session (expiry extends) dismisses any stale renewal failure alert.
        dismissed.clear()
        store["zarz_session_tidal-web"] =
            """{"install_id":"i","session_id":"s2","session_secret":"k2","expires_at":"2999-01-02T00:00:00Z"}"""
        LosslessProvider.Tidal.session.reload()
        runCurrent()
        assertEquals(listOf(LosslessProvider.Tidal), dismissed)

        // 3b (P3-3). Silent re-grant after passing expiry (future -> null -> newFuture) also dismisses stale expiry notice.
        dismissed.clear()
        LosslessProvider.Tidal.session.transportReplyForTest = { _, _, _, _ ->
            ZarzSession.TestReply(503, "{}")
        }
        store["zarz_session_tidal-web"] =
            """{"install_id":"i","session_id":"s2","session_secret":"k2","expires_at":"2000-01-01T00:00:00Z"}"""
        LosslessProvider.Tidal.session.reload()
        runCurrent()
        assertTrue(LosslessProvider.Tidal.session.verified.value)
        assertNull(LosslessProvider.Tidal.session.expiresAtMs.value)
        store["zarz_session_tidal-web"] =
            """{"install_id":"i","session_id":"s3","session_secret":"k3","expires_at":"2999-01-03T00:00:00Z"}"""
        LosslessProvider.Tidal.session.reload()
        runCurrent()
        LosslessProvider.Tidal.session.transportReplyForTest = null
        assertEquals(listOf(LosslessProvider.Tidal), dismissed)

        // 4. Background auto-verify success must keep the success notification (no dismiss call).
        dismissed.clear()
        LosslessAutoVerify.setForegroundForTest(false)
        runCurrent()
        val outcome = LosslessAutoVerify.tryInBackground(
            provider = LosslessProvider.Qobuz,
            verificationUrl = {
                store["zarz_session_qobuz-web"] =
                    """{"install_id":"i","session_id":"q1","session_secret":"qk1","expires_at":"2999-01-01T00:00:00Z"}"""
                LosslessProvider.Qobuz.session.reload()
                ""
            },
        )
        runCurrent()
        assertEquals(BackgroundVerifyOutcome.Granted, outcome)
        assertEquals(listOf(LosslessProvider.Qobuz to BackgroundVerifyOutcome.Granted), bgOutcomes)
        assertTrue("background auto-verify success must preserve success notification", dismissed.isEmpty())
    }

    @Test
    fun `LosslessRenewLink tracks RENEWING state and clears on success, failure, and exception`() = runTest {
        assertNull(LosslessRenewLink.activeProgress.value)

        // 1. Renewed outcome
        run {
            val events = mutableListOf<String>()
            var duringBlock: LosslessVerifyProgress? = null
            val outcome = LosslessRenewLink.runRenewing(
                provider = LosslessProvider.Tidal,
                onStart = { events += "start" },
                onEnd = { events += "end" },
            ) {
                duringBlock = LosslessRenewLink.activeProgress.value
                LosslessReminders.Outcome.Renewed(1234L)
            }
            assertEquals(LosslessReminders.Outcome.Renewed(1234L), outcome)
            assertEquals(
                LosslessVerifyProgress(LosslessProvider.Tidal, LosslessVerifyStage.RENEWING, 1, 1),
                duringBlock,
            )
            assertNull(LosslessRenewLink.activeProgress.value)
            assertEquals(listOf("start", "end"), events)
        }

        // 2. Failed outcome
        run {
            val events = mutableListOf<String>()
            var duringBlock: LosslessVerifyProgress? = null
            val outcome = LosslessRenewLink.runRenewing(
                provider = LosslessProvider.Qobuz,
                onStart = { events += "start" },
                onEnd = { events += "end" },
            ) {
                duringBlock = LosslessRenewLink.activeProgress.value
                LosslessReminders.Outcome.Failed
            }
            assertEquals(LosslessReminders.Outcome.Failed, outcome)
            assertEquals(
                LosslessVerifyProgress(LosslessProvider.Qobuz, LosslessVerifyStage.RENEWING, 1, 1),
                duringBlock,
            )
            assertNull(LosslessRenewLink.activeProgress.value)
            assertEquals(listOf("start", "end"), events)
        }

        // 3. Exception thrown
        run {
            val events = mutableListOf<String>()
            var duringBlock: LosslessVerifyProgress? = null
            val thrown = runCatching {
                LosslessRenewLink.runRenewing(
                    provider = LosslessProvider.Tidal,
                    onStart = { events += "start" },
                    onEnd = { events += "end" },
                ) {
                    duringBlock = LosslessRenewLink.activeProgress.value
                    throw IllegalStateException("network boom")
                }
            }.exceptionOrNull()
            assertTrue(thrown is IllegalStateException)
            assertEquals(
                LosslessVerifyProgress(LosslessProvider.Tidal, LosslessVerifyStage.RENEWING, 1, 1),
                duringBlock,
            )
            assertNull(LosslessRenewLink.activeProgress.value)
            assertEquals(listOf("start", "end"), events)
        }
    }

    @Test
    fun `resolveLosslessRowStatus shows active and queued verification neutrally and keeps other states`() {
        val pendingBoth = listOf(LosslessProvider.Tidal, LosslessProvider.Qobuz)
        val tidalActive = LosslessVerifyProgress(
            provider = LosslessProvider.Tidal,
            stage = LosslessVerifyStage.VERIFYING,
            queueIndex = 1,
            queueTotal = 2,
        )

        val activeRow = resolveLosslessRowStatus(
            provider = LosslessProvider.Tidal,
            enabled = true,
            verified = false,
            expired = true,
            autoVerify = true,
            pending = pendingBoth,
            activeProgress = tidalActive,
        )
        assertEquals(LosslessRowStatus.VERIFYING, activeRow)
        assertFalse(activeRow.isError)

        val queuedRow = resolveLosslessRowStatus(
            provider = LosslessProvider.Qobuz,
            enabled = true,
            verified = false,
            expired = true,
            autoVerify = true,
            pending = pendingBoth,
            activeProgress = tidalActive,
        )
        assertEquals(LosslessRowStatus.QUEUED, queuedRow)
        assertFalse(queuedRow.isError)

        // When activeProgress is null (e.g. manual dialog open for the head of pending), head stays active and tail stays queued.
        assertEquals(
            LosslessRowStatus.VERIFYING,
            resolveLosslessRowStatus(
                provider = LosslessProvider.Tidal,
                enabled = true,
                verified = false,
                expired = false,
                autoVerify = true,
                pending = pendingBoth,
                activeProgress = null,
            ),
        )
        assertEquals(
            LosslessRowStatus.QUEUED,
            resolveLosslessRowStatus(
                provider = LosslessProvider.Qobuz,
                enabled = true,
                verified = false,
                expired = false,
                autoVerify = true,
                pending = pendingBoth,
                activeProgress = null,
            ),
        )

        // Once finished without verification, falls back to waiting (error colour).
        val waitingRow = resolveLosslessRowStatus(
            provider = LosslessProvider.Tidal,
            enabled = true,
            verified = false,
            expired = false,
            autoVerify = true,
            pending = emptyList(),
            activeProgress = null,
        )
        assertEquals(LosslessRowStatus.AUTO_VERIFY_WAITING, waitingRow)
        assertTrue(waitingRow.isError)

        // Other states keep their existing status.
        assertEquals(
            LosslessRowStatus.VERIFIED,
            resolveLosslessRowStatus(
                provider = LosslessProvider.Tidal,
                enabled = true,
                verified = true,
                expired = false,
                autoVerify = true,
                pending = pendingBoth,
                activeProgress = tidalActive,
            ),
        )
        assertEquals(
            LosslessRowStatus.EXPIRED,
            resolveLosslessRowStatus(
                provider = LosslessProvider.Tidal,
                enabled = false,
                verified = false,
                expired = true,
                autoVerify = false,
                pending = pendingBoth,
                activeProgress = tidalActive,
            ),
        )
        assertEquals(
            LosslessRowStatus.VERIFY_ON_ENABLE,
            resolveLosslessRowStatus(
                provider = LosslessProvider.Qobuz,
                enabled = false,
                verified = false,
                expired = false,
                autoVerify = false,
                pending = emptyList(),
                activeProgress = null,
            ),
        )
    }

    @Test
    fun `resolveLosslessRowStatus shows refused neutrally and returns to verified once refusal elapses`() {
        val nowMs = 1_700_000_000_000L
        val untilMs = nowMs + 30L * 60_000L

        val refusedRow = resolveLosslessRowStatus(
            provider = LosslessProvider.Qobuz,
            enabled = true,
            verified = true,
            expired = false,
            autoVerify = true,
            pending = emptyList(),
            activeProgress = null,
            refusedUntilMs = untilMs,
            nowMs = nowMs,
        )
        assertEquals(LosslessRowStatus.REFUSED, refusedRow)
        assertFalse("refused row must be neutral, not error colour", refusedRow.isError)

        // Returns to VERIFIED automatically once nowMs reaches refusedUntilMs.
        val recoveredRow = resolveLosslessRowStatus(
            provider = LosslessProvider.Qobuz,
            enabled = true,
            verified = true,
            expired = false,
            autoVerify = true,
            pending = emptyList(),
            activeProgress = null,
            refusedUntilMs = untilMs,
            nowMs = untilMs,
        )
        assertEquals(LosslessRowStatus.VERIFIED, recoveredRow)

        // If the session truly expired meanwhile, EXPIRED wins over a stale refusal timestamp.
        val expiredRow = resolveLosslessRowStatus(
            provider = LosslessProvider.Qobuz,
            enabled = false,
            verified = false,
            expired = true,
            autoVerify = false,
            pending = emptyList(),
            activeProgress = null,
            refusedUntilMs = untilMs,
            nowMs = nowMs,
        )
        assertEquals(LosslessRowStatus.EXPIRED, expiredRow)
    }
}
