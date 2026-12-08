package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class AudioCacheReadAheadAndIndexTest {

    @Test
    fun `multi-track read-ahead keeps 1st 2nd and 3rd queued tracks active`() {
        val queue = listOf("track1", "track2", "track3")

        assertTrue(isReadAheadTarget("track1", generation = 5L, activeGeneration = 5L, queue = queue))
        assertTrue(isReadAheadTarget("track2", generation = 5L, activeGeneration = 5L, queue = queue))
        assertTrue(isReadAheadTarget("track3", generation = 5L, activeGeneration = 5L, queue = queue))
    }

    @Test
    fun `filtered head item does not abort read-ahead for following youtube track`() {
        val queue = listOf("src:tidal:100", "ytTrack2")

        assertTrue(isReadAheadTarget("ytTrack2", generation = 2L, activeGeneration = 2L, queue = queue))
    }

    @Test
    fun `stale generation stops read-ahead even when track remains in new queue`() {
        val newQueue = listOf("track2", "track3")

        assertFalse(isReadAheadTarget("track2", generation = 1L, activeGeneration = 2L, queue = newQueue))
        assertFalse(isReadAheadTarget("track1", generation = 2L, activeGeneration = 2L, queue = newQueue))
        assertFalse(isReadAheadTarget("track2", generation = 2L, activeGeneration = 2L, queue = emptyList()))
    }

    @Test
    fun `cache key index groups all renditions of a track and removes only after last span`() {
        val index = CacheKeyIndex()

        index.onSpanAdded("abc123")
        index.onSpanAdded("abc123#alt")
        index.onSpanAdded("abc123#alt") // second chunk span under same key
        index.onSpanAdded("abc123#hifi#watch")
        index.onSpanAdded("other999")

        assertEquals(
            setOf("abc123", "abc123#alt", "abc123#hifi#watch"),
            index.keysFor("abc123"),
        )
        assertEquals(setOf("other999"), index.keysFor("other999"))

        // Removing one of two spans keeps abc123#alt indexed.
        index.onSpanRemoved("abc123#alt")
        assertTrue("abc123#alt" in index.keysFor("abc123"))

        // Removing the second span drops abc123#alt cleanly.
        index.onSpanRemoved("abc123#alt")
        assertEquals(setOf("abc123", "abc123#hifi#watch"), index.keysFor("abc123"))

        index.removeKey("abc123#hifi#watch")
        assertEquals(setOf("abc123"), index.keysFor("abc123"))
    }

    @Test
    fun `cache key index resolves source-backed and metadata-aliased keys and clears cleanly`() {
        val index = CacheKeyIndex()

        index.onSpanAdded("tidal|42#stereo")
        index.indexKey("tidal|42#stereo", mediaId = "src:tidal:42")
        index.indexKey("legacy://custom/key", mediaId = "yt42")

        assertEquals(
            setOf("tidal|42#stereo"),
            index.keysFor(mediaId = "src:tidal:42", base = "tidal|42"),
        )
        assertEquals(
            setOf("legacy://custom/key"),
            index.keysFor(mediaId = "yt42", base = "yt42"),
        )

        index.removeKey("tidal|42#stereo")
        assertTrue(index.keysFor(mediaId = "src:tidal:42", base = "tidal|42").isEmpty())

        index.clear()
        assertTrue(index.keysFor(mediaId = "yt42", base = "yt42").isEmpty())
    }

    @Test
    fun `cache key index remains consistent under concurrent updates and reads`() {
        val index = CacheKeyIndex()
        val pool = Executors.newFixedThreadPool(4)
        val error = AtomicReference<Throwable?>(null)
        val latch = CountDownLatch(4)

        try {
            repeat(4) { worker ->
                pool.execute {
                    try {
                        for (i in 0 until 200) {
                            val id = "vid_${worker}_$i"
                            val alt = "$id#alt"
                            index.onSpanAdded(id)
                            index.onSpanAdded(alt)
                            index.indexKey(alt, mediaId = id)
                            assertTrue(id in index.keysFor(id))
                            index.onSpanRemoved(id)
                            index.onSpanRemoved(alt)
                        }
                    } catch (t: Throwable) {
                        error.compareAndSet(null, t)
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertEquals(null, error.get())
            for (worker in 0 until 4) {
                for (i in 0 until 200) {
                    assertTrue(index.keysFor("vid_${worker}_$i").isEmpty())
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
