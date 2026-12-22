package com.music.bitchord

import com.music.bitchord.data.lyrics.OriginalNames
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.LosslessSource
import com.music.bitchord.data.sources.MusicSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.sources.lossless.LosslessProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tests for A4: overlapping YouTube Music `hl=en` (Tier 1 only) with localized primary search.
 */
class OriginalNamesPrefetchOverlapTest {

    private val otherNamesBefore = SourceResolver.otherNames
    private val prefetchBefore = SourceResolver.prefetchEnglishName
    private val shouldPrefetchBefore = SourceResolver.shouldPrefetchEnglishName

    @Before
    fun setUp() {
        SourceResolver.clearPlaybackFailures()
    }

    @After
    fun tearDown() {
        SourceResolver.otherNames = otherNamesBefore
        SourceResolver.prefetchEnglishName = prefetchBefore
        SourceResolver.shouldPrefetchEnglishName = shouldPrefetchBefore
        SourceResolver.clearPlaybackFailures()
    }

    private val hangulTarget = TrackMatcher.Target(
        title = "밤편지",
        artist = "아이유(IU)",
        durationSec = 253,
        videoId = "BzYnNdJhZQw",
    )

    @Test
    fun `hl=en Tier 1 starts in parallel with localized primary search`() = runBlocking {
        val searchEntered = CompletableDeferred<Unit>()
        val prefetchStarted = CompletableDeferred<Unit>()
        val releasePrefetch = CompletableDeferred<Unit>()
        val otherNamesCalled = AtomicInteger()

        SourceResolver.shouldPrefetchEnglishName = { t ->
            !t.videoId.isNullOrBlank() && OriginalNames.worthTrying(t.title, t.artist)
        }
        SourceResolver.prefetchEnglishName = { _, _, _ ->
            prefetchStarted.complete(Unit)
            releasePrefetch.await()
            OriginalNames.Name("Through the Night", "IU")
        }
        SourceResolver.otherNames = { _, _, onCandidate ->
            otherNamesCalled.incrementAndGet()
            onCandidate(OriginalNames.Name("Through the Night", "IU"))
        }

        val source = object : MusicSource {
            override val configId = "tidal"
            override val kind = SourceKind.TIDAL
            override val displayName = "Tidal"
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
                target: TrackMatcher.Target?,
            ): List<Song> {
                if ("밤편지" in query) {
                    searchEntered.complete(Unit)
                    // Proves Tier 1 prefetch started BEFORE primary search returned (would time out without overlap).
                    withTimeout(2_000) { prefetchStarted.await() }
                    releasePrefetch.complete(Unit)
                    return emptyList()
                }
                return listOf(
                    Song("t-en", "Through the Night", "IU", null, durationText = "4:13", sourceQuality = "LOSSLESS"),
                )
            }

            override suspend fun stream(trackId: String, request: StreamRequest) =
                SourceStream("https://tidal/$trackId.flac", StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100))
        }

        val winner = withTimeout(5_000) {
            SourceResolver.bestAcross(listOf(source), hangulTarget, StreamRequest.Lossless)
        }
        assertEquals("https://tidal/t-en.flac", winner?.second?.url)
        assertTrue(searchEntered.isCompleted)
        assertTrue(prefetchStarted.isCompleted)
        assertEquals(1, otherNamesCalled.get())
    }

    @Test
    fun `primary Hangul match wins unchanged and cancels in-flight hl=en prefetch`() = runBlocking {
        val prefetchStarted = CompletableDeferred<Unit>()
        val prefetchCancelled = CompletableDeferred<Unit>()
        val otherNamesCalled = AtomicInteger()

        SourceResolver.shouldPrefetchEnglishName = { true }
        SourceResolver.prefetchEnglishName = { _, _, _ ->
            prefetchStarted.complete(Unit)
            try {
                CompletableDeferred<Unit>().await()
                OriginalNames.Name("Through the Night", "IU")
            } catch (e: CancellationException) {
                prefetchCancelled.complete(Unit)
                throw e
            }
        }
        SourceResolver.otherNames = { _, _, _ ->
            otherNamesCalled.incrementAndGet()
        }

        val source = object : MusicSource {
            override val configId = "tidal"
            override val kind = SourceKind.TIDAL
            override val displayName = "Tidal"
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
                target: TrackMatcher.Target?,
            ): List<Song> {
                withTimeout(2_000) { prefetchStarted.await() }
                return listOf(
                    Song("t-ko", "밤편지", "아이유(IU)", null, durationText = "4:13", sourceQuality = "LOSSLESS"),
                )
            }

            override suspend fun stream(trackId: String, request: StreamRequest) =
                SourceStream("https://tidal/$trackId.flac", StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100))
        }

        val winner = withTimeout(5_000) {
            SourceResolver.bestAcross(listOf(source), hangulTarget, StreamRequest.Lossless)
        }
        assertEquals("https://tidal/t-ko.flac", winner?.second?.url)
        withTimeout(2_000) { prefetchCancelled.await() }
        assertEquals("otherNames must not run when primary matched", 0, otherNamesCalled.get())
    }

    @Test
    fun `hl=en prefetch failure causes no unhandled rejection and lookup continues normally`() = runBlocking {
        val prefetchThrew = CompletableDeferred<Unit>()

        SourceResolver.shouldPrefetchEnglishName = { true }
        SourceResolver.prefetchEnglishName = { _, _, _ ->
            prefetchThrew.complete(Unit)
            throw IOException("simulated hl=en outage")
        }
        SourceResolver.otherNames = { _, _, onCandidate ->
            onCandidate(OriginalNames.Name("Through the Night", "IU"))
        }

        val source = object : MusicSource {
            override val configId = "tidal"
            override val kind = SourceKind.TIDAL
            override val displayName = "Tidal"
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
                target: TrackMatcher.Target?,
            ): List<Song> = if ("밤편지" in query) {
                withTimeout(2_000) { prefetchThrew.await() }
                emptyList()
            } else {
                listOf(Song("t-ok", "Through the Night", "IU", null, durationText = "4:13", sourceQuality = "LOSSLESS"))
            }

            override suspend fun stream(trackId: String, request: StreamRequest) =
                SourceStream("https://tidal/$trackId.flac", StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100))
        }

        val winner = SourceResolver.bestAcross(listOf(source), hangulTarget, StreamRequest.Lossless)
        assertTrue(prefetchThrew.isCompleted)
        assertEquals("https://tidal/t-ok.flac", winner?.second?.url)
    }

    @Test
    fun `cancelling lookup cancels in-flight hl=en prefetch`() = runBlocking {
        val prefetchStarted = CompletableDeferred<Unit>()
        val prefetchCancelled = CompletableDeferred<Unit>()

        SourceResolver.shouldPrefetchEnglishName = { true }
        SourceResolver.prefetchEnglishName = { _, _, _ ->
            prefetchStarted.complete(Unit)
            try {
                CompletableDeferred<Unit>().await()
                null
            } catch (e: CancellationException) {
                prefetchCancelled.complete(Unit)
                throw e
            }
        }
        SourceResolver.otherNames = { _, _, _ -> }

        val slowSource = object : MusicSource {
            override val configId = "tidal"
            override val kind = SourceKind.TIDAL
            override val displayName = "Tidal"
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
                target: TrackMatcher.Target?,
            ): List<Song> {
                CompletableDeferred<Unit>().await()
                return emptyList()
            }

            override suspend fun stream(trackId: String, request: StreamRequest) = null
        }

        val job = launch(Dispatchers.Default) {
            SourceResolver.bestAcross(listOf(slowSource), hangulTarget, StreamRequest.Lossless)
        }
        withTimeout(2_000) { prefetchStarted.await() }
        job.cancelAndJoin()
        withTimeout(2_000) { prefetchCancelled.await() }
    }

    @Test
    fun `does not prefetch for English tracks, YouTube, or unverified LosslessSource`() = runBlocking {
        val prefetchCalls = AtomicInteger()
        SourceResolver.shouldPrefetchEnglishName = { t ->
            !t.videoId.isNullOrBlank() && OriginalNames.worthTrying(t.title, t.artist)
        }
        SourceResolver.prefetchEnglishName = { _, _, _ ->
            prefetchCalls.incrementAndGet()
            null
        }
        SourceResolver.otherNames = { _, _, _ -> }

        val emptyTidal = object : MusicSource {
            override val configId = "tidal"
            override val kind = SourceKind.TIDAL
            override val displayName = "Tidal"
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
                target: TrackMatcher.Target?,
            ): List<Song> = emptyList()

            override suspend fun stream(trackId: String, request: StreamRequest) = null
        }

        // 1. English-only track -> 0 prefetch calls.
        SourceResolver.bestAcross(
            listOf(emptyTidal),
            TrackMatcher.Target("Midnight City", "M83", durationSec = 243, videoId = "dX3k_QDnzHE"),
            StreamRequest.Lossless,
        )
        assertEquals(0, prefetchCalls.get())

        // 2. Missing videoId -> 0 prefetch calls.
        SourceResolver.bestAcross(
            listOf(emptyTidal),
            hangulTarget.copy(videoId = null),
            StreamRequest.Lossless,
        )
        assertEquals(0, prefetchCalls.get())

        // 3. Unverified LosslessSource -> 0 prefetch calls.
        LosslessProvider.Tidal.session.forget()
        SourceResolver.bestAcross(
            listOf(LosslessSource(SourceConfig(kind = SourceKind.TIDAL))),
            hangulTarget,
            StreamRequest.Lossless,
        )
        assertEquals(0, prefetchCalls.get())

        // 4. YouTube source -> 0 prefetch calls.
        val ytSource = object : MusicSource {
            override val configId = "yt"
            override val kind = SourceKind.YOUTUBE
            override val displayName = "YouTube"
            override suspend fun health() = SourceHealth.Ok()
            override suspend fun search(
                query: String,
                limit: Int,
                waitForAll: Boolean,
                request: StreamRequest?,
                target: TrackMatcher.Target?,
            ): List<Song> = emptyList()

            override suspend fun stream(trackId: String, request: StreamRequest) = null
        }
        SourceResolver.bestAcross(listOf(ytSource), hangulTarget, StreamRequest.Best)
        assertEquals(0, prefetchCalls.get())
        assertFalse(OriginalNames.worthTrying("Midnight City", "M83"))
    }
}
