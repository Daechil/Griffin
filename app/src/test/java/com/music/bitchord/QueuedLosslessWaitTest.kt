package com.music.bitchord

import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.playback.awaitQueuedLossless
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QueuedLosslessWaitTest {

    @Test
    fun `lookup finishes first returns its result`() = runTest {
        val flac = SourceStream("https://example.com/track.flac", format = StreamFormat(codec = "flac"))
        val lookup = async {
            delay(1_200L)
            flac
        }

        val result = awaitQueuedLossless(lookup) { false }

        assertSame(flac, result)
        assertTrue(lookup.isCompleted)
    }

    @Test
    fun `becomes about-to-play first returns null without cancelling lookup`() = runTest {
        val flac = SourceStream("https://example.com/track.flac", format = StreamFormat(codec = "flac"))
        val lookup = CompletableDeferred<SourceStream?>()
        var checks = 0

        val result = awaitQueuedLossless(lookup) { ++checks >= 3 }

        assertNull(result)
        assertTrue("lookup must stay active for QualityUpgrade", lookup.isActive)
        assertFalse(lookup.isCancelled)
        assertEquals(3, checks)
        lookup.complete(flac)
        assertSame(flac, lookup.await())
    }

    @Test
    fun `lookup finishes with null returns null`() = runTest {
        var checks = 0
        val lookup = async<SourceStream?> {
            delay(750L)
            null
        }

        val result = awaitQueuedLossless(lookup) {
            checks++
            false
        }

        assertNull(result)
        assertTrue(lookup.isCompleted)
        assertEquals(2, checks)
    }

    @Test
    fun `already about-to-play returns null immediately without cancelling lookup`() = runTest {
        val lookup = CompletableDeferred<SourceStream?>()

        val result = awaitQueuedLossless(lookup) { true }

        assertNull(result)
        assertTrue(lookup.isActive)
        assertEquals(0L, testScheduler.currentTime)
    }
}
