package com.music.bitchord.playback

import android.os.SystemClock
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression tests for [SourceLinkCache]: mid-track reopen reuse within 30 min,
 * LRU bound, expiry, recovery removal, source-still-serves fallback check, and
 * invalidation on source change or session forget.
 */
class SourceLinkCacheTest {

    private var nowMs = 1_000_000L
    private val configsBefore = SourceRegistry.configs.value

    @Before
    fun setUp() {
        SourceLinkCache.clock = { nowMs }
        SourceLinkCache.clear()
    }

    @After
    fun tearDown() {
        SourceLinkCache.clear()
        SourceLinkCache.clock = SystemClock::elapsedRealtime
        SourceRegistry.configs.value = configsBefore
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    private fun stream(id: String) = SourceStream(
        url = "https://cdn.example/$id.flac",
        headers = mapOf("X-Test" to id),
        format = StreamFormat("flac", sampleRateHz = 44100, bitDepth = 16),
        sourceConfigId = "tidal-1",
    )

    @Test
    fun reusesOpenedLinkWithin30MinutesAndExpiresAfterward() {
        val uri = "bitchord://source?s=tidal-1&t=100"
        val opened = stream("100")
        SourceLinkCache.put(uri, opened)

        nowMs += SourceLinkCache.TTL_MS - 1L
        assertEquals(opened, SourceLinkCache.get(uri))

        nowMs += 1L
        assertNull("link must expire once TTL_MS elapses", SourceLinkCache.get(uri))
        assertEquals(0, SourceLinkCache.size())
    }

    @Test
    fun cacheIsBoundedWithLruEviction() {
        for (i in 0 until SourceLinkCache.MAX_ENTRIES) {
            SourceLinkCache.put("bitchord://source?s=tidal-1&t=$i", stream("$i"))
        }
        assertEquals(SourceLinkCache.MAX_ENTRIES, SourceLinkCache.size())

        // Touch entry 0 so entry 1 becomes least-recently-used.
        assertNotNull(SourceLinkCache.get("bitchord://source?s=tidal-1&t=0"))

        // Adding one more evicts entry 1, keeping entry 0 and the newly inserted one.
        SourceLinkCache.put("bitchord://source?s=tidal-1&t=new", stream("new"))
        assertEquals(SourceLinkCache.MAX_ENTRIES, SourceLinkCache.size())
        assertNotNull("recently used entry must stay cached", SourceLinkCache.get("bitchord://source?s=tidal-1&t=0"))
        assertNull("least-recently-used entry must be evicted", SourceLinkCache.get("bitchord://source?s=tidal-1&t=1"))
        assertNotNull(SourceLinkCache.get("bitchord://source?s=tidal-1&t=new"))
    }

    @Test
    fun removeReturnsWhetherCachedLinkWasPresent() {
        val uri = "bitchord://source?s=tidal-1&t=200"
        SourceLinkCache.put(uri, stream("200"))

        assertTrue(SourceLinkCache.remove(uri))
        assertNull(SourceLinkCache.get(uri))
        assertFalse("second remove reports no cached link", SourceLinkCache.remove(uri))
    }

    @Test
    fun zarzSessionForgetInvalidatesCachedLinks() {
        val uri = "bitchord://source?s=tidal-1&t=300"
        SourceLinkCache.put(uri, stream("300"))
        assertEquals(1, SourceLinkCache.size())

        LosslessProvider.Tidal.session.forget()
        assertEquals("forget() must invalidate cached source links", 0, SourceLinkCache.size())
        assertNull(SourceLinkCache.get(uri))
    }

    @Test
    fun sourceRegistryChangeInvalidatesCachedLinks() {
        val cfg = SourceConfig(id = "tidal-test", kind = SourceKind.TIDAL, enabled = true)
        SourceRegistry.configs.value = listOf(cfg)
        val uri = "bitchord://source?s=tidal-test&t=400"
        SourceLinkCache.put(uri, stream("400"))
        assertEquals(1, SourceLinkCache.size())

        SourceRegistry.setEnabled("tidal-test", false)
        assertEquals("toggling a source must invalidate cached source links", 0, SourceLinkCache.size())
        assertNull(SourceLinkCache.get(uri))
    }

    @Test
    fun sourceStillServesChecksEnabledAndLosslessVerification() {
        val tidalOn = SourceConfig(id = "t1", kind = SourceKind.TIDAL, enabled = true)
        val tidalOff = SourceConfig(id = "t1", kind = SourceKind.TIDAL, enabled = false)
        val addonOn = SourceConfig(id = "a1", kind = SourceKind.ADDON, enabled = true)

        assertFalse(SourceLinkCache.sourceStillServes(null) { true })
        assertFalse(SourceLinkCache.sourceStillServes(tidalOff) { true })
        assertFalse(SourceLinkCache.sourceStillServes(tidalOn) { false })
        assertTrue(SourceLinkCache.sourceStillServes(tidalOn) { true })
        assertTrue(SourceLinkCache.sourceStillServes(addonOn) { false })
    }
}
