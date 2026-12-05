package com.music.bitchord

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.data.sources.LosslessRenewLink
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
