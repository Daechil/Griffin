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
 * Regression tests for [SourceLinkCache] and [decideSourceRecovery]:
 * - mid-track reopen reuse within 30 min, LRU bound, expiry, and invalidation
 * - fresh-link vs genuinely-reused-link failure classification (cases 1-4)
 * - Media3 loader retries before a link ever opened
 * - dead-link eviction from non-main failure paths (crossfade, audition, prefetch)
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

    @Suppress("UNCHECKED_CAST")
    private fun <T> nullOf(): T = null as T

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
        SourceLinkCache.markOpened(uri, opened.url)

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

    // ---- Case 1: Freshly opened link fails on first attempt -----------------

    @Test
    fun freshLinkFailureReportsNotReusedAndMarksSourceFailedImmediately() {
        val uri = "bitchord://source?s=tidal-1&t=fresh-1"
        val fresh = stream("fresh-1")
        SourceLinkCache.put(uri, fresh)

        // Never reopened from cache -> must report wasReused = false even though entry existed.
        val wasReused = SourceLinkCache.removeOnFailure(uri)
        assertFalse("freshly minted link must not be treated as reused", wasReused)
        assertNull(SourceLinkCache.get(uri))

        val decision = decideSourceRecovery(
            sourceStillServes = true,
            wasReusedFromCache = wasReused,
            alreadyRetriedReusedLink = false,
            attempts = 1,
            maxRecoveries = 2,
        )
        assertEquals(
            SourceRecoveryDecision(
                markSourceFailed = true,
                consumeReusedLinkRetry = false,
            ),
            decision,
        )
    }

    @Test
    fun freshLinkOpenedOnceWithoutReopenStillMarksSourceFailedOnFirstFailure() {
        val uri = "bitchord://source?s=tidal-1&t=fresh-2"
        val fresh = stream("fresh-2")
        SourceLinkCache.put(uri, fresh)
        SourceLinkCache.markOpened(uri, fresh.url)

        // Link opened cleanly, played briefly, and died without any cached reopen.
        assertFalse(SourceLinkCache.removeOnFailure(uri))
    }

    @Test
    fun loaderRetryBeforeInitialOpenSucceedsDoesNotMarkLinkAsReused() {
        val uri = "bitchord://source?s=tidal-1&t=fresh-3"
        val fresh = stream("fresh-3")
        SourceLinkCache.put(uri, fresh)

        // Media3's internal retry hits the resolver before open() ever succeeded:
        // it still gets the cached link (no duplicate ticket) without setting reused = true.
        assertEquals(fresh, SourceLinkCache.get(uri))
        // Stale markOpened for a different URL must also be ignored.
        SourceLinkCache.markOpened(uri, "https://cdn.example/different.flac")

        assertFalse("unopened link retried by loader must not count as a mid-track reuse", SourceLinkCache.removeOnFailure(uri))
    }

    // ---- Case 2: Genuinely reused link gets one fresh retry -----------------

    @Test
    fun reusedLinkFailureDropsStaleLinkAndGetsOneFreshRetryFromSameSource() {
        val uri = "bitchord://source?s=tidal-1&t=reused-1"
        val initial = stream("reused-1")
        SourceLinkCache.put(uri, initial)
        SourceLinkCache.markOpened(uri, initial.url)

        // Mid-track reopen (reconnect/seek) hits cache and marks entry reused.
        assertEquals(initial, SourceLinkCache.get(uri))

        val wasReused = SourceLinkCache.removeOnFailure(uri)
        assertTrue("reopened link must report wasReused = true", wasReused)
        assertNull("stale link must be evicted on failure", SourceLinkCache.get(uri))

        val decision = decideSourceRecovery(
            sourceStillServes = true,
            wasReusedFromCache = wasReused,
            alreadyRetriedReusedLink = false,
            attempts = 1,
            maxRecoveries = 2,
        )
        assertEquals(
            SourceRecoveryDecision(
                markSourceFailed = false,
                consumeReusedLinkRetry = true,
            ),
            decision,
        )
    }

    // ---- Cases 3 & 4: Fresh retry fails -> mark source failed & retry next within MAX_RECOVERIES ----

    @Test
    fun freshRetryFailureMarksSourceFailedAndStillLeavesAttemptForNextSourceWithinMaxRecoveries() {
        val maxRecoveries = 2
        val uri = "bitchord://source?s=tidal-1&t=reused-2"
        val stale = stream("stale")
        SourceLinkCache.put(uri, stale)
        SourceLinkCache.markOpened(uri, stale.url)
        assertEquals(stale, SourceLinkCache.get(uri))

        // Failure 1: reused stale link -> drop link, do not blacklist yet, retry same source (attempt 1 of 2).
        val first = decideSourceRecovery(
            sourceStillServes = true,
            wasReusedFromCache = SourceLinkCache.removeOnFailure(uri),
            alreadyRetriedReusedLink = false,
            attempts = 1,
            maxRecoveries = maxRecoveries,
        )
        assertFalse(first.markSourceFailed)
        assertTrue(first.consumeReusedLinkRetry)

        // Retry mints fresh link from the same source, which also fails.
        val minted = stream("fresh-retry")
        SourceLinkCache.put(uri, minted)
        val secondWasReused = SourceLinkCache.removeOnFailure(uri)
        assertFalse(secondWasReused)

        // Failure 2: fresh retry failed -> mark source failed (attempt 2 of 2).
        val second = decideSourceRecovery(
            sourceStillServes = true,
            wasReusedFromCache = secondWasReused,
            alreadyRetriedReusedLink = true,
            attempts = 2,
            maxRecoveries = maxRecoveries,
        )
        assertEquals(
            SourceRecoveryDecision(
                markSourceFailed = true,
                consumeReusedLinkRetry = false,
            ),
            second,
        )

        // Even if the second failure somehow saw wasReusedFromCache = true, alreadyRetriedReusedLink
        // and attempts == maxRecoveries both forbid a second reused-link retry.
        val secondEvenIfReused = decideSourceRecovery(
            sourceStillServes = true,
            wasReusedFromCache = true,
            alreadyRetriedReusedLink = true,
            attempts = 2,
            maxRecoveries = maxRecoveries,
        )
        assertTrue(secondEvenIfReused.markSourceFailed)
        assertFalse(secondEvenIfReused.consumeReusedLinkRetry)

        // Failure 3: next source failed -> budget exhausted (> maxRecoveries), still marks source failed.
        val third = decideSourceRecovery(
            sourceStillServes = true,
            wasReusedFromCache = false,
            alreadyRetriedReusedLink = true,
            attempts = 3,
            maxRecoveries = maxRecoveries,
        )
        assertTrue(third.markSourceFailed)
        assertFalse(third.consumeReusedLinkRetry)
    }

    @Test
    fun sourceStoppedServingMarksSourceFailedWithoutReusedRetry() {
        val decision = decideSourceRecovery(
            sourceStillServes = false,
            wasReusedFromCache = true,
            alreadyRetriedReusedLink = false,
            attempts = 1,
            maxRecoveries = 2,
        )
        assertEquals(
            SourceRecoveryDecision(
                markSourceFailed = true,
                consumeReusedLinkRetry = false,
            ),
            decision,
        )
    }

    // ---- P3-2: generation guard prevents stale put after clear() ------------

    @Test
    fun staleResolvePutAfterClearIsIgnored() {
        val uri = "bitchord://source?s=tidal-1&t=race-1"
        val startGeneration = SourceLinkCache.generation()

        // Quality ceiling or source settings change clears the cache while resolve is in flight.
        SourceLinkCache.clear()

        val stored = SourceLinkCache.put(uri, stream("stale"), expectedGeneration = startGeneration)
        assertFalse("put with stale generation must be rejected", stored)
        assertNull(SourceLinkCache.get(uri))
        assertEquals(0, SourceLinkCache.size())

        // A resolve started after clear() succeeds with the current generation.
        val freshGeneration = SourceLinkCache.generation()
        assertTrue(SourceLinkCache.put(uri, stream("fresh"), expectedGeneration = freshGeneration))
        assertEquals(stream("fresh"), SourceLinkCache.get(uri))
    }

    // ---- P3-1 & Section 2 #1: real read-ahead & crossfade eviction paths ----

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun readAheadFailureEvictsOnlyOnUpstreamHttpOrIoErrorsAndKeepsLinkOnPlayerLockRace() {
        val uri = "bitchord://source?s=tidal-1&t=prefetch-1"
        val healthy = stream("prefetch-1")
        SourceLinkCache.put(uri, healthy)
        SourceLinkCache.markOpened(uri, healthy.url)

        // Losing the cache-lock race to the player (CacheException), priority yield, or writer
        // cancel (InterruptedIOException) must NOT evict the playing track's healthy link.
        assertFalse(
            evictSourceLinkOnReadAheadFailure(
                authority = "source",
                uriString = uri,
                error = androidx.media3.datasource.cache.Cache.CacheException("locked by player"),
            ),
        )
        assertFalse(
            evictSourceLinkOnReadAheadFailure(
                authority = "source",
                uriString = uri,
                error = androidx.media3.common.PriorityTaskManager.PriorityTooLowException(0, 1),
            ),
        )
        assertFalse(
            evictSourceLinkOnReadAheadFailure(
                authority = "source",
                uriString = uri,
                error = java.io.InterruptedIOException("writer cancelled"),
            ),
        )
        assertEquals("healthy link must survive cache race", healthy, SourceLinkCache.get(uri))

        // Upstream HTTP error DOES evict the dead link immediately.
        val httpError = androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(
            403,
            "Forbidden",
            null,
            emptyMap(),
            nullOf(),
            ByteArray(0),
        )
        assertTrue(
            evictSourceLinkOnReadAheadFailure(
                authority = "source",
                uriString = uri,
                error = httpError,
            ),
        )
        assertNull("dead URL must be evicted after HTTP error", SourceLinkCache.get(uri))

        // Network SocketTimeoutException (subclass of InterruptedIOException) also counts as I/O failure.
        SourceLinkCache.put(uri, healthy)
        assertTrue(
            evictSourceLinkOnReadAheadFailure(
                authority = "source",
                uriString = uri,
                error = java.net.SocketTimeoutException("timed out"),
            ),
        )
        assertNull("dead URL must be evicted after network timeout", SourceLinkCache.get(uri))
    }

    @Test
    fun crossfadeEvictionDropsStandbyDeadLinkWithoutStealingActiveDeckReusedState() {
        val activeDeck = Any()
        val standbyDeck = Any()
        val activeUri = "bitchord://source?s=tidal-1&t=active-reused"
        val standbyUri = "bitchord://source?s=tidal-1&t=standby-dead"

        val activeStream = stream("active-reused")
        SourceLinkCache.put(activeUri, activeStream)
        SourceLinkCache.markOpened(activeUri, activeStream.url)
        assertEquals(activeStream, SourceLinkCache.get(activeUri)) // marks reused = true

        val standbyStream = stream("standby-dead")
        SourceLinkCache.put(standbyUri, standbyStream)

        // Both decks report errors during a post-handoff fade: CrossfadeController must evict
        // only the non-active deck so PlaybackService.recoverFrom still sees wasReused = true
        // on the active session player regardless of listener registration order.
        val evicted = evictErroredStandbySourceLinks(
            activeDeck = activeDeck,
            decks = listOf(
                CrossfadeDeckErrorSnapshot(activeDeck, hasError = true, uriAuthority = "source", uriString = activeUri),
                CrossfadeDeckErrorSnapshot(standbyDeck, hasError = true, uriAuthority = "source", uriString = standbyUri),
            ),
        )
        assertEquals(1, evicted)
        assertNull("standby deck's dead link must be evicted", SourceLinkCache.get(standbyUri))
        assertTrue(
            "active deck's reused flag must stay intact for PlaybackService.recoverFrom",
            SourceLinkCache.removeOnFailure(activeUri),
        )
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun openTrackingDataSourceForwardsResponseHeadersAndLifecycleCalls() {
        val expectedHeaders = mapOf(
            "Content-Type" to listOf("audio/flac"),
            "icy-metaint" to listOf("16000"),
        )
        var listenerAdded = false
        var closed = false
        val delegate = object : androidx.media3.datasource.DataSource {
            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
                listenerAdded = true
            }

            override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long = 4096L

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 128

            override fun getUri(): android.net.Uri? = null

            override fun getResponseHeaders(): Map<String, List<String>> = expectedHeaders

            override fun close() {
                closed = true
            }
        }
        val resolving = androidx.media3.datasource.ResolvingDataSource(delegate) { it }
        // Sanity check: plain Kotlin `by` delegation drops Java default getResponseHeaders() on Media3.
        val brokenByDelegation: androidx.media3.datasource.DataSource =
            object : androidx.media3.datasource.DataSource by resolving {}
        assertEquals(emptyMap<String, List<String>>(), brokenByDelegation.responseHeaders)

        val wrappedResolving: androidx.media3.datasource.DataSource = SourceOpenTrackingDataSource(resolving) {}
        assertEquals(expectedHeaders, wrappedResolving.responseHeaders)

        val wrappedDirect: androidx.media3.datasource.DataSource = SourceOpenTrackingDataSource(delegate) {}
        assertEquals(expectedHeaders, wrappedDirect.responseHeaders)
        wrappedDirect.addTransferListener(object : androidx.media3.datasource.TransferListener {
            override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
            override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
            override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) {}
            override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
        })
        assertTrue(listenerAdded)
        assertNull(wrappedDirect.uri)
        assertEquals(128, wrappedDirect.read(ByteArray(16), 0, 16))
        wrappedDirect.close()
        assertTrue(closed)
    }
}
