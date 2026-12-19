package com.music.bitchord

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.music.bitchord.auth.resolveBannerProgress
import com.music.bitchord.auth.silentVerifyStage
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.data.sources.LosslessQueuePosition
import com.music.bitchord.data.sources.LosslessReminderAlarms
import com.music.bitchord.data.sources.LosslessRenewLink
import com.music.bitchord.data.sources.LosslessVerifyProgress
import com.music.bitchord.data.sources.LosslessVerifyStage
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessReminders
import com.music.bitchord.data.sources.lossless.LosslessStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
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
import kotlin.concurrent.thread

class LosslessAutoVerifyTest {
    private val store = mutableMapOf<String, String>()

    @Before
    fun wire() {
        LosslessStore.read = { store[it] }
        LosslessStore.write = { k, v -> if (v == null) store.remove(k) else store[k] = v }
    }

    @After
    fun reset() {
        LosslessAutoVerify.setEnabled(false)
        LosslessAutoVerify.clearProgress()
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

    @Test
    fun `verifyProgressNotificationId avoids collisions with failure IDs and separates providers`() {
        val tidalProgress = LosslessReminderAlarms.verifyProgressNotificationId(LosslessProvider.Tidal.id)
        val qobuzProgress = LosslessReminderAlarms.verifyProgressNotificationId(LosslessProvider.Qobuz.id)

        assertNotEquals(LosslessProvider.Tidal.id.hashCode(), tidalProgress)
        assertNotEquals(LosslessProvider.Qobuz.id.hashCode(), qobuzProgress)
        assertNotEquals(tidalProgress, qobuzProgress)
        assertEquals("lossless_verify_progress", LosslessReminderAlarms.CHANNEL_PROGRESS_ID)
    }

    @Test
    fun `tryInBackground always releases verifying callback in finally on success, failure, error, and cancellation`() = runTest {
        // 1. Granted outright
        run {
            val events = mutableListOf<String>()
            LosslessAutoVerify.tryInBackground(
                provider = LosslessProvider.Tidal,
                needsPerson = { events += "needsPerson:${it.id}" },
                onVerifyingChanged = { p, active -> events += "verifying:${p.id}:$active" },
                verificationUrl = { "" },
            )
            assertEquals(listOf("verifying:tidal:true", "verifying:tidal:false"), events)
        }

        // 2. Challenge URL returned -> verifying cleared BEFORE needsPerson notification
        run {
            val events = mutableListOf<String>()
            LosslessAutoVerify.tryInBackground(
                provider = LosslessProvider.Qobuz,
                needsPerson = { events += "needsPerson:${it.id}" },
                onVerifyingChanged = { p, active -> events += "verifying:${p.id}:$active" },
                verificationUrl = { "https://api.zarz.moe/verify" },
            )
            assertEquals(
                listOf("verifying:qobuz:true", "verifying:qobuz:false", "needsPerson:qobuz"),
                events,
            )
        }

        // 3. Regular exception -> verifying cleared and falls back to needsPerson
        run {
            val events = mutableListOf<String>()
            LosslessAutoVerify.tryInBackground(
                provider = LosslessProvider.Tidal,
                needsPerson = { events += "needsPerson:${it.id}" },
                onVerifyingChanged = { p, active -> events += "verifying:${p.id}:$active" },
                verificationUrl = { throw IllegalStateException("broker down") },
            )
            assertEquals(
                listOf("verifying:tidal:true", "verifying:tidal:false", "needsPerson:tidal"),
                events,
            )
        }

        // 4. Cancellation -> verifying still cleared in finally and cancellation rethrown
        run {
            val events = mutableListOf<String>()
            val thrown = runCatching {
                LosslessAutoVerify.tryInBackground(
                    provider = LosslessProvider.Tidal,
                    needsPerson = { events += "needsPerson:${it.id}" },
                    onVerifyingChanged = { p, active -> events += "verifying:${p.id}:$active" },
                    verificationUrl = { throw CancellationException("cancelled") },
                )
            }.exceptionOrNull()
            assertTrue(thrown is CancellationException)
            assertEquals(listOf("verifying:tidal:true", "verifying:tidal:false"), events)
        }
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
}
