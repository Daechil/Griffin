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
        val rows: List<Song>,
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
    fun `qobuz search parses maximum_bit_depth and maximum_sampling_rate without setting a hi-res badge`() = runBlocking {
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
                        "isrc": "USAAA1300001",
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
        assertFalse(songs[1].sourceHiRes)
        assertFalse(songs[2].sourceHiRes)
        assertEquals(listOf(null, "USAAA1300001", null), songs.map { it.sourceIsrc })
        assertEquals(StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100), source.advertisedLosslessFormat("101"))
        assertEquals(StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000), source.advertisedLosslessFormat("102"))
        assertNull(source.advertisedLosslessFormat("103"))
    }

    private val movie = target.copy(title = "Song (From \"Movie\")")
    private val cd = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100)
    private val hd = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000)
    private fun row(id: String, album: String = "Alpha", title: String = movie.title) =
        peerSong(id).copy(title = title, albumName = album)

    private fun catalogue(kind: SourceKind, vararg items: Pair<Song, StreamFormat>): FakeLosslessSource {
        val labels = items.associate { (song, format) -> song.videoId to format }
        return FakeLosslessSource(kind.name, kind, rows = items.map { it.first }, advertisedById = labels) {
            SourceStream(url = it, format = labels.getValue(it))
        }
    }

    @Test
    fun `skipping the first peer cannot promote a different album`() = runBlocking {
        val tidal = catalogue(SourceKind.TIDAL, row("t", title = "Song") to cd)
        val qobuz = catalogue(SourceKind.QOBUZ, row("q") to cd, row("other", "Beta") to cd)
        val result = SourceResolver.bestAcross(listOf(tidal, qobuz), movie, StreamRequest.Lossless, waitForAll = true)
        assertEquals("t", result?.second?.url)
        assertTrue(qobuz.openedTrackIds.isEmpty())
    }

    @Test
    fun `stronger album must finish comparing its peers before final confidence ranking`() = runBlocking {
        val tidal = catalogue(SourceKind.TIDAL, row("t", "Beta", "Song") to cd)
        val qobuz = catalogue(SourceKind.QOBUZ, row("title") to cd, row("peer", title = "Song") to hd)
        val result = SourceResolver.bestAcross(listOf(tidal, qobuz), movie, StreamRequest.Lossless, waitForAll = true)
        assertEquals(listOf("title", "peer"), qobuz.openedTrackIds)
        assertEquals("t", result?.second?.url)
    }

    private val lucky = TrackMatcher.Target("Get Lucky", "Daft Punk, Pharrell Williams, Nile Rodgers", durationSec = 369)
    private fun lucky(id: String, artist: String, isrc: String?) =
        peerSong(id).copy(title = "Get Lucky", artist = artist, durationText = "6:09", albumName = "RAM", sourceIsrc = isrc)

    @Test
    fun `tidal search carries the recording number`() = runBlocking {
        verifySession(LosslessProvider.Tidal, "zarz_session_tidal-web")
        LosslessProvider.httpForTest = { url, _, _, _ ->
            200 to (
                if ("oauth2" in url) """{"access_token":"t","expires_in":3600}"""
                else """{"items":[{"id":1,"title":"Get Lucky","artists":[{"name":"Daft Punk"}],"isrc":"USAAA1300001"},
                    {"id":2,"title":"Get Lucky","artists":[{"name":"Daft Punk"}]}]}"""
            )
        }
        val songs = LosslessSource(SourceConfig(id = "tidal", kind = SourceKind.TIDAL)).search("Get Lucky", 10)
        assertEquals(listOf("USAAA1300001", null), songs.map { it.sourceIsrc })
    }

    @Test
    fun `the same recording number takes the 24-bit copy whoever it is credited to`() = runBlocking {
        suspend fun pick(tidalIsrc: String?, qobuzIsrc: String?, qobuzFirst: Boolean): String? {
            val tidal = catalogue(SourceKind.TIDAL, lucky("t", lucky.artist, tidalIsrc) to cd)
            val qobuz = catalogue(SourceKind.QOBUZ, lucky("q", "Daft Punk", qobuzIsrc) to hd)
            val sources = if (qobuzFirst) listOf(qobuz, tidal) else listOf(tidal, qobuz)
            return SourceResolver.bestAcross(sources, lucky, StreamRequest.Lossless, waitForAll = true)?.second?.url
        }
        for (qobuzFirst in listOf(false, true)) {
            assertEquals("same, qobuzFirst=$qobuzFirst", "q", pick("USAAA1300001", "us-aaa-13-00001", qobuzFirst))
            assertEquals("none, qobuzFirst=$qobuzFirst", "t", pick(null, null, qobuzFirst))
            assertEquals("one side, qobuzFirst=$qobuzFirst", "t", pick("USAAA1300001", null, qobuzFirst))
            assertEquals("other, qobuzFirst=$qobuzFirst", "t", pick("USAAA1300001", "USAAA1300002", qobuzFirst))
        }
    }

    @Test
    fun `the same recording number reorders rows within one catalogue only when they are comparable`() = runBlocking {
        suspend fun pick(vararg rows: Pair<Song, StreamFormat>) = SourceResolver.bestAcross(
            listOf(catalogue(SourceKind.QOBUZ, *rows)), lucky, StreamRequest.Lossless, waitForAll = true,
        )?.second?.url
        val full = lucky("full", lucky.artist, "USAAA1300001") to cd
        val same = lucky("same", "Daft Punk", "USAAA1300001") to hd
        val other = lucky("other", "Daft Punk", "USAAA1300002") to hd
        assertEquals("same", pick(full, other, same))
        assertEquals("same", pick(same, other, full))
        assertEquals("full", pick(full, other))
        assertEquals("full", pick(other, full))
    }

    @Test
    fun `live selection preserves title context bonus ahead of advertised quality`() = runBlocking {
        val qobuz = catalogue(SourceKind.QOBUZ, row("top") to cd, row("peer", title = "Song") to hd)
        assertEquals("top", SourceResolver.bestAcross(listOf(qobuz), movie, StreamRequest.Lossless)?.second?.url)
    }

    @Test
    fun `live selection keeps original order when any quality label is incomplete`() = runBlocking {
        for (label in listOf(null, hd.copy(bitDepth = null), hd.copy(sampleRateHz = null))) {
            val qobuz = FakeLosslessSource(
                "q", SourceKind.QOBUZ, rows = listOf(row("unknown"), row("cd")),
                advertisedById = mapOf("cd" to cd) + (label?.let { mapOf("unknown" to it) } ?: emptyMap()),
            ) { SourceStream(url = it, format = if (it == "cd") cd else hd) }
            assertEquals("unknown", SourceResolver.bestAcross(listOf(qobuz), movie, StreamRequest.Lossless)?.second?.url)
        }
    }

    @Test
    fun `custom addon can anchor a different album from the first built-in answer`() = runBlocking {
        val addon = catalogue(SourceKind.ADDON, row("a") to cd)
        val tidal = catalogue(SourceKind.TIDAL, row("t", "Beta") to cd)
        val qobuz = catalogue(SourceKind.QOBUZ, row("q") to hd)
        val result = SourceResolver.bestAcross(listOf(addon, tidal, qobuz), movie, StreamRequest.Lossless, waitForAll = true)
        assertEquals("q", result?.second?.url)
    }

    @Test
    fun `parallel addon also disables provider early stop`() = runBlocking {
        val addon = catalogue(SourceKind.ADDON, row("a") to cd)
        val qobuz = catalogue(SourceKind.QOBUZ, row("q", "Beta") to hd)
        val tidal = catalogue(SourceKind.TIDAL, row("t") to cd)
        SourceResolver.bestAcross(listOf(addon, qobuz, tidal), movie, StreamRequest.Lossless, waitForAll = true)
        assertEquals(listOf("t"), tidal.openedTrackIds)
    }

    @Test
    fun `2500 seeded catalogues preserve the old recording and quality`() = runBlocking {
        val random = kotlin.random.Random(73821)
        fun generate(kind: SourceKind) = catalogue(kind, *Array(random.nextInt(1, 4)) { i ->
            val song = row("$kind$i", if (random.nextBoolean()) "Alpha" else "Beta",
                if (random.nextBoolean()) movie.title else "Song")
            song to if (kind == SourceKind.TIDAL) cd else listOf(cd, hd.copy(sampleRateHz = 44_100), hd).random(random)
        })
        repeat(2500) { i ->
            val providers = listOf(generate(SourceKind.TIDAL), generate(SourceKind.QOBUZ)).shuffled(random)
            val wait = random.nextBoolean()
            // Old streamBest: all rows open, same duration, no badges. Compare every top peer on upgrade.
            val answers = providers.take(if (wait) 2 else 1).map { source ->
                val ranked = TrackMatcher.rankedForSource(source.rows, movie)
                val peers = ranked.filter { it.canCompareQualityWith(ranked.first()) }
                peers.take(if (wait) peers.size else 1).map {
                    it to source.advertisedLosslessFormat(it.song.videoId)!!
                }.reduce { best, next -> if (SourceResolver.isBetter(next.second, best.second)) next else best }
            }
            val anchor = answers.map { it.first }.minWith(TrackMatcher.confidence)
            val old = answers.filter { it.first.canCompareQualityWith(anchor) }
                .reduce { best, next -> if (SourceResolver.isBetter(next.second, best.second)) next else best }
            val picked = SourceResolver.bestAcross(providers, movie, StreamRequest.Lossless, waitForAll = wait)!!.second
            val actual = providers.flatMap { it.rows }.single { it.videoId == picked.url }
            assertEquals("catalogue $i", old.first.song.albumName, actual.albumName)
            assertFalse("catalogue $i", SourceResolver.isBetter(old.second, picked.format))
            // A download has to land on the copy an upgrade would.
            val upgrade = SourceResolver.bestAcross(providers, movie, StreamRequest.Lossless, waitForAll = true)!!.second
            val download = SourceResolver.resolveBitExactForDownload(providers, movie, StreamRequest.Lossless, strictLength = true)
            assertEquals("download of catalogue $i", upgrade.url, download.premium?.second?.url)
        }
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
            rows = listOf(peerSong("q1"), peerSong("q2"), peerSong("q3")),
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
    fun `original first-choice 16-44_1 row is still tried when three equal-confidence hi-res peers fail to open`() = runBlocking {
        for (waitForAll in listOf(false, true)) {
            val qobuz = FakeLosslessSource(
                configId = "qobuz",
                kind = SourceKind.QOBUZ,
                rows = listOf(peerSong("cd1"), peerSong("hi1"), peerSong("hi2"), peerSong("hi3")),
                advertisedById = mapOf(
                    "cd1" to cd,
                    "hi1" to hd,
                    "hi2" to hd,
                    "hi3" to hd,
                ),
                streamFor = { id ->
                    if (id == "cd1") SourceStream(url = "https://qobuz/cd1.flac", format = cd) else null
                },
            )

            val winner = SourceResolver.bestAcross(listOf(qobuz), target, StreamRequest.Lossless, waitForAll = waitForAll)
            assertEquals("waitForAll=$waitForAll", "https://qobuz/cd1.flac", winner?.second?.url)
            assertEquals("waitForAll=$waitForAll", cd, winner?.second?.format)
            assertEquals("waitForAll=$waitForAll", listOf("hi1", "hi2", "cd1"), qobuz.openedTrackIds)
            assertEquals("no row may be opened twice", qobuz.openedTrackIds.distinct(), qobuz.openedTrackIds)
        }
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
