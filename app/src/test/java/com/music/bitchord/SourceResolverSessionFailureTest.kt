package com.music.bitchord

import com.music.bitchord.data.LosslessMissReason
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.MusicSource
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SourceResolverSessionFailureTest {

    @Before
    fun setUp() {
        SourceResolver.clearPlaybackFailures()
        NerdStats.forgetLastSession()
    }

    @After
    fun tearDown() {
        SourceResolver.clearPlaybackFailures()
        NerdStats.forgetLastSession()
    }

    private class FakeSource(
        override val configId: String,
        override val kind: SourceKind,
        override val displayName: String,
        private val url: String,
        private val durationText: String = "3:20",
    ) : MusicSource {
        var searchCalls = 0
        override suspend fun health() = SourceHealth.Ok()
        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> {
            searchCalls++
            return listOf(Song("$configId-1", target?.title ?: "Song", target?.artist ?: "Artist", null, durationText = durationText, sourceQuality = "LOSSLESS"))
        }

        override suspend fun stream(trackId: String, request: StreamRequest) =
            SourceStream(url = url, format = StreamFormat(codec = "flac"))
    }

    @Test
    fun `session failed source memory skips broken sources in priority order until exhausted`() = runBlocking {
        val muzo = FakeSource("muzo", SourceKind.ADDON, "Muzo", "https://muzo/1.flac")
        val tidal = FakeSource("tidal", SourceKind.TIDAL, "Tidal", "https://tidal/1.flac")
        val qobuz = FakeSource("qobuz", SourceKind.QOBUZ, "Qobuz", "https://qobuz/1.flac")
        val sources = listOf(muzo, tidal, qobuz)
        val broken = TrackMatcher.Target("Broken Track", "Artist", durationSec = 200, videoId = "vid_fail")
        val healthy = TrackMatcher.Target("Other Track", "Artist", durationSec = 200, videoId = "vid_ok")

        // 1. Muzo fails -> skips Muzo, picks Tidal (while Other Track still gets Muzo)
        SourceResolver.notePlaybackFailed(broken, "muzo")
        assertEquals("https://muzo/1.flac", SourceResolver.bestAcross(sources, healthy, StreamRequest.Lossless)?.second?.url)
        val afterMuzo = SourceResolver.bestAcross(sources, broken, StreamRequest.Lossless)
        assertEquals("tidal", afterMuzo?.first?.configId)
        assertEquals(1, muzo.searchCalls) // only called for healthy track

        // 2. Tidal also fails -> skips Muzo & Tidal, picks Qobuz
        SourceResolver.notePlaybackFailed(broken, "tidal")
        val afterTidal = SourceResolver.bestAcross(sources, broken, StreamRequest.Lossless)
        assertEquals("qobuz", afterTidal?.first?.configId)

        // 3. Qobuz also fails -> all exhausted, returns null (caller falls back to YouTube) and notes skip reason
        SourceResolver.notePlaybackFailed(broken, "qobuz")
        assertNull(SourceResolver.bestAcross(sources, broken, StreamRequest.Lossless))
        assertEquals(LosslessMissReason.SOURCE_SKIPPED, NerdStats.upgradeMisses.value["vid_fail"]?.reason)

        // 4. Clearing one source config re-enables only that source
        SourceResolver.clearPlaybackFailuresFor("muzo")
        val recovered = SourceResolver.bestAcross(sources, broken, StreamRequest.Lossless)
        assertEquals("muzo", recovered?.first?.configId)
    }

    @Test
    fun `session failure cache is bounded by MAX_UNPLAYABLE_TRACKS`() {
        val total = SourceResolver.MAX_UNPLAYABLE_TRACKS + 30
        for (i in 0 until total) {
            SourceResolver.notePlaybackFailed(TrackMatcher.Target("Song $i", "Artist", 200), "src-$i")
        }
        // Oldest entry evicted, newest entry retained
        assertTrue(SourceResolver.failedSourcesFor(TrackMatcher.Target("Song 0", "Artist", 200)).isEmpty())
        assertEquals(
            setOf("src-${total - 1}"),
            SourceResolver.failedSourcesFor(TrackMatcher.Target("Song ${total - 1}", "Artist", 200)),
        )
    }

    @Test
    fun `900 second cutoff allows 900s tracks and excludes 901s tracks from automatic lossless substitution`() =
        runBlocking {
            val atLimit = TrackMatcher.Target("Long Track", "Artist", durationSec = 900, videoId = "vid_900")
            val overLimit = TrackMatcher.Target("Podcast Mix", "Artist", durationSec = 901, videoId = "vid_901")

            assertEquals(900, SourceResolver.MAX_SUBSTITUTE_DURATION_SEC)
            assertFalse(SourceResolver.skipsLongTrackSubstitution(atLimit))
            assertTrue(SourceResolver.skipsLongTrackSubstitution(overLimit))
            assertFalse(SourceResolver.skipsLongTrackSubstitution(atLimit.copy(durationSec = null)))

            // Calling automatic substitution entry points with 901s excludes immediately and records NerdStats miss
            assertNull(SourceResolver.substituteForYouTube(overLimit))
            assertEquals(LosslessMissReason.DURATION_TOO_LONG, NerdStats.upgradeMisses.value["vid_901"]?.reason)

            NerdStats.clearUpgradeMiss("vid_901")
            assertNull(SourceResolver.directStream(overLimit))
            assertEquals(LosslessMissReason.DURATION_TOO_LONG, NerdStats.upgradeMisses.value["vid_901"]?.reason)

            NerdStats.clearUpgradeMiss("vid_901")
            assertNull(SourceResolver.upgradeFor(overLimit))
            assertEquals(LosslessMissReason.DURATION_TOO_LONG, NerdStats.upgradeMisses.value["vid_901"]?.reason)

            // 900s track is allowed through bestAcross
            val fake = FakeSource("tidal", SourceKind.TIDAL, "Tidal", "https://tidal/900.flac", durationText = "15:00")
            assertNotNull(SourceResolver.bestAcross(listOf(fake), atLimit, StreamRequest.Lossless))
        }
}
