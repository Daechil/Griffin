package com.music.bitchord.data.innertube

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamResolverSessionTest {

    @Before
    fun setUp() {
        StreamResolver.resolveUncachedForTest = null
        StreamResolver.onSessionChanged()
    }

    @After
    fun tearDown() {
        StreamResolver.resolveUncachedForTest = null
        StreamResolver.onSessionChanged()
    }

    @Test
    fun `onSessionChanged cancels inFlight resolves and clears recent cache`() = runBlocking {
        withTimeout(10_000L) {
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Boolean>()
            StreamResolver.resolveUncachedForTest = { _ ->
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } catch (e: CancellationException) {
                    cancelled.complete(true)
                    throw e
                }
            }
            StreamResolver.putRecentForTest("cached_vid", "https://googlevideo.example/old")
            assertTrue(StreamResolver.hasRecentForTest("cached_vid"))

            val pending = async(Dispatchers.IO) {
                runCatching { StreamResolver.resolve("inflight_vid") }.onFailure { err ->
                    if (!started.isCompleted) started.completeExceptionally(err)
                }
            }
            started.await()
            assertEquals(1, StreamResolver.inFlightCountForTest())

            StreamResolver.onSessionChanged()

            assertTrue("in-flight coroutine must be cancelled on session change", cancelled.await())
            val outcome = pending.await()
            assertTrue("expected failure, got $outcome", outcome.isFailure)
            assertTrue("expected CancellationException, got ${outcome.exceptionOrNull()}", outcome.exceptionOrNull() is CancellationException)
            assertEquals(0, StreamResolver.inFlightCountForTest())
            assertFalse("recent cache must be cleared on session change", StreamResolver.hasRecentForTest("cached_vid"))
            assertFalse(StreamResolver.hasRecentForTest("inflight_vid"))
        }
    }

    @Test
    fun `whyRefused returns empty string for non-StreamResolveException`() {
        assertEquals("", StreamResolver.whyRefused(IllegalStateException("generic")))
    }
}
