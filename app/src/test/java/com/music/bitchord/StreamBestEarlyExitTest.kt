package com.music.bitchord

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
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.data.sources.lossless.ZarzSession
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** Tests for A1: Qobuz Hi-Res metadata parsing and `streamBest` early exit on ceiling. */
class StreamBestEarlyExitTest {

    private val store = mutableMapOf<String, String?>()

    @Before
    fun setUp() {
        store.clear()
        LosslessStore.read = { store[it] }
        LosslessStore.write = { key, value -> store[key] = value }
        ZarzSession.sharedThrottle.reset()
        LosslessProvider.httpForTest = null
        LosslessProvider.Tidal.session.transportReplyForTest = null
        LosslessProvider.Qobuz.session.transportReplyForTest = null
        LosslessProvider.Tidal.session.forget()
        LosslessProvider.Qobuz.session.forget()
    }

    @After
    fun tearDown() {
        runBlocking { LosslessProvider.Tidal.tokenCache.clear() }
        LosslessProvider.httpForTest = null
        LosslessProvider.Tidal.session.transportReplyForTest = null
        LosslessProvider.Qobuz.session.transportReplyForTest = null
        LosslessProvider.Tidal.session.forget()
        LosslessProvider.Qobuz.session.forget()
        ZarzSession.sharedThrottle.reset()
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    private fun verifySession(provider: LosslessProvider, key: String) {
        val future = Instant.now().plus(Duration.ofHours(12)).toString()
        store[key] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"s1","session_secret":"k1","expires_at":"$future"}"""
        provider.session.reload()
    }

    private class FakeLosslessSource(
        override val configId: String,
        override val kind: SourceKind,
        override val fixedLosslessCeiling: Boolean = kind == SourceKind.TIDAL,
        private val rows: List<Song>,
        private val advertisedById: Map<String, StreamFormat> = emptyMap(),
        private val streamFor: (String) -> SourceStream?,
    ) : MusicSource {
        override val displayName = configId
        val openedTrackIds = mutableListOf<String>()

        override suspend fun health() = SourceHealth.Ok()

        override fun advertisedLosslessFormat(trackId: String): StreamFormat? = advertisedById[trackId]

        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> = rows

        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
            openedTrackIds += trackId
            return streamFor(trackId)
        }
    }

    private val target = TrackMatcher.Target("Midnight City", "M83", durationSec = 243)

    private fun peerSong(id: String, hiRes: Boolean = false) = Song(
        videoId = id,
        title = "Midnight City",
        artist = "M83",
        thumbnailUrl = null,
        durationText = "4:03",
        sourceQuality = "LOSSLESS",
        sourceHiRes = hiRes,
    )

    @Test
    fun `qobuz search parses maximum_bit_depth and maximum_sampling_rate and marks hi-res`() = runBlocking {
        verifySession(LosslessProvider.Qobuz, "zarz_session_qobuz-web")
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, _, _, _ ->
            ZarzSession.TestReply(
                200,
                """
                {
                  "tracks": {
                    "items": [
                      {
                        "id": 101,
                        "title": "Midnight City",
                        "performer": {"name": "M83"},
                        "duration": 243,
                        "streamable": true,
                        "maximum_bit_depth": 16,
                        "maximum_sampling_rate": 44.1
                      },
                      {
                        "id": 102,
                        "title": "Midnight City",
                        "performer": {"name": "M83"},
                        "duration": 243,
                        "streamable": true,
                        "maximum_bit_depth": 24,
                        "maximum_sampling_rate": 96
                      },
                      {
                        "id": 103,
                        "title": "Midnight City",
                        "performer": {"name": "M83"},
                        "duration": 243,
                        "streamable": true
                      }
                    ]
                  }
                }
                """.trimIndent(),
            )
        }

        val tracks = LosslessProvider.Qobuz.search("Midnight City M83", 15)
        assertEquals(3, tracks.size)
        assertEquals(16, tracks[0].maxBitDepth)
        assertEquals(44_100, tracks[0].maxSampleRateHz)
        assertEquals(24, tracks[1].maxBitDepth)
        assertEquals(96_000, tracks[1].maxSampleRateHz)
        assertNull(tracks[2].maxBitDepth)
        assertNull(tracks[2].maxSampleRateHz)

        val source = LosslessSource(SourceConfig(id = "qobuz", kind = SourceKind.QOBUZ))
        val songs = source.search("Midnight City M83", 15)
        assertFalse(songs[0].sourceHiRes)
        assertTrue(songs[1].sourceHiRes)
        assertFalse(songs[2].sourceHiRes)
        assertEquals(StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100), source.advertisedLosslessFormat("101"))
        assertEquals(StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000), source.advertisedLosslessFormat("102"))
        assertNull(source.advertisedLosslessFormat("103"))
    }

    @Test
    fun `tidal compareRows stops after first 16-44_1 peer instead of opening all three`() = runBlocking {
        val tidal = FakeLosslessSource(
            configId = "tidal",
            kind = SourceKind.TIDAL,
            rows = listOf(peerSong("t1"), peerSong("t2"), peerSong("t3")),
            streamFor = { id ->
                SourceStream(
                    url = "https://tidal/$id.flac",
                    format = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100),
                )
            },
        )

        val winner = SourceResolver.bestAcross(listOf(tidal), target, StreamRequest.Lossless, waitForAll = true)
        assertNotNull(winner)
        assertEquals("https://tidal/t1.flac", winner!!.second.url)
        assertEquals("Tidal fixed ceiling must stop after 1 row", listOf("t1"), tidal.openedTrackIds)
    }

    @Test
    fun `tidal with unknown bit depth or sample rate keeps comparing peers`() = runBlocking {
        val tidal = FakeLosslessSource(
            configId = "tidal",
            kind = SourceKind.TIDAL,
            rows = listOf(peerSong("t1"), peerSong("t2")),
            streamFor = { id ->
                if (id == "t1") {
                    SourceStream(url = "https://tidal/t1.flac", format = StreamFormat(codec = "flac"))
                } else {
                    SourceStream(
                        url = "https://tidal/t2.flac",
                        format = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100),
                    )
                }
            },
        )

        val winner = SourceResolver.bestAcross(listOf(tidal), target, StreamRequest.Lossless, waitForAll = true)
        assertEquals("https://tidal/t2.flac", winner?.second?.url)
        assertEquals(listOf("t1", "t2"), tidal.openedTrackIds)
    }

    @Test
    fun `qobuz opens advertised 24-96 peer first and stops early without opening 16-44_1 peers`() = runBlocking {
        val qobuz = FakeLosslessSource(
            configId = "qobuz",
            kind = SourceKind.QOBUZ,
            rows = listOf(peerSong("q1"), peerSong("q2", hiRes = true), peerSong("q3")),
            advertisedById = mapOf(
                "q1" to StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100),
                "q2" to StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000),
                "q3" to StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100),
            ),
            streamFor = { id ->
                val fmt = if (id == "q2") {
                    StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000)
                } else {
                    StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100)
                }
                SourceStream(url = "https://qobuz/$id.flac", format = fmt)
            },
        )

        val winner = SourceResolver.bestAcross(listOf(qobuz), target, StreamRequest.Lossless, waitForAll = true)
        assertEquals("https://qobuz/q2.flac", winner?.second?.url)
        assertEquals("Qobuz must open 24/96 first and skip remaining 16/44.1 peers", listOf("q2"), qobuz.openedTrackIds)
    }

    @Test
    fun `qobuz keeps opening peer whose advertised quality is unknown`() = runBlocking {
        val qobuz = FakeLosslessSource(
            configId = "qobuz",
            kind = SourceKind.QOBUZ,
            rows = listOf(peerSong("q1", hiRes = true), peerSong("q2")),
            advertisedById = mapOf(
                "q1" to StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000),
                // q2 has unknown metadata
            ),
            streamFor = { id ->
                val fmt = if (id == "q1") {
                    StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000)
                } else {
                    StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 192_000)
                }
                SourceStream(url = "https://qobuz/$id.flac", format = fmt)
            },
        )

        val winner = SourceResolver.bestAcross(listOf(qobuz), target, StreamRequest.Lossless, waitForAll = true)
        assertEquals("https://qobuz/q2.flac", winner?.second?.url)
        assertEquals(listOf("q1", "q2"), qobuz.openedTrackIds)
    }

    @Test
    fun `first peer failing stream falls back cleanly to second peer`() = runBlocking {
        val qobuz = FakeLosslessSource(
            configId = "qobuz",
            kind = SourceKind.QOBUZ,
            rows = listOf(peerSong("q1", hiRes = true), peerSong("q2"), peerSong("q3")),
            advertisedById = mapOf(
                "q1" to StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000),
                "q2" to StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100),
                "q3" to StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100),
            ),
            streamFor = { id ->
                if (id == "q1") {
                    null
                } else {
                    SourceStream(
                        url = "https://qobuz/$id.flac",
                        format = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100),
                    )
                }
            },
        )

        val winner = SourceResolver.bestAcross(listOf(qobuz), target, StreamRequest.Lossless, waitForAll = true)
        assertEquals("https://qobuz/q2.flac", winner?.second?.url)
        assertEquals("q1 failed, q2 succeeded, q3 skipped on ceiling", listOf("q1", "q2"), qobuz.openedTrackIds)
    }

    @Test
    fun `lower confidence hi-res row never overtakes higher confidence 16-44_1 row`() = runBlocking {
        val exactTarget = TrackMatcher.Target("Midnight City", "M83", durationSec = 243, album = "Hurry Up, We're Dreaming")
        val exactAlbum = Song(
            videoId = "exact-16",
            title = "Midnight City",
            artist = "M83",
            albumName = "Hurry Up, We're Dreaming",
            thumbnailUrl = null,
            durationText = "4:03",
            sourceQuality = "LOSSLESS",
        )
        val otherAlbumHiRes = Song(
            videoId = "comp-24",
            title = "Midnight City",
            artist = "M83",
            albumName = "Now That's What I Call Indie",
            thumbnailUrl = null,
            durationText = "4:03",
            sourceQuality = "LOSSLESS",
            sourceHiRes = true,
        )
        val qobuz = FakeLosslessSource(
            configId = "qobuz",
            kind = SourceKind.QOBUZ,
            rows = listOf(otherAlbumHiRes, exactAlbum),
            advertisedById = mapOf(
                "exact-16" to StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100),
                "comp-24" to StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000),
            ),
            streamFor = { id ->
                val fmt = if (id == "comp-24") {
                    StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000)
                } else {
                    StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100)
                }
                SourceStream(url = "https://qobuz/$id.flac", format = fmt)
            },
        )

        val winner = SourceResolver.bestAcross(listOf(qobuz), exactTarget, StreamRequest.Lossless, waitForAll = true)
        assertEquals("https://qobuz/exact-16.flac", winner?.second?.url)
        assertEquals(listOf("exact-16"), qobuz.openedTrackIds)
    }
}
