package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.MusicSource
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A download weighs a later built-in source that could hold a higher resolution, as an upgrade does. */
class DownloadHiResCompareTest {

    private val otherNamesBefore = SourceResolver.otherNames

    @Before
    fun setUp() {
        SourceResolver.otherNames = { _, _, _ -> }
    }

    @After
    fun tearDown() {
        SourceResolver.otherNames = otherNamesBefore
    }

    private val target = TrackMatcher.Target("Midnight City", "M83", durationSec = 243)
    private val cd = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100)
    private val hiRes = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000)
    private val lossy = StreamFormat(codec = "aac", kbps = 320)
    private val atmos = StreamFormat(codec = "eac3-joc", kbps = 768)

    /** One catalogue row, streamed as [stream] answers; null [stream] is a catalogue without the song. */
    private class Source(
        override val kind: SourceKind,
        private val advertised: StreamFormat? = null,
        private val artist: String = "M83",
        private val isrc: String? = null,
        private val stream: (suspend () -> StreamFormat?)?,
    ) : MusicSource {
        override val configId = kind.name
        override val displayName = kind.name
        override val fixedLosslessCeiling = kind == SourceKind.TIDAL
        var searches = 0
        var opened = 0

        override suspend fun health() = SourceHealth.Ok()

        override fun advertisedLosslessFormat(trackId: String) = advertised

        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> {
            searches++
            if (stream == null) return emptyList()
            return listOf(
                Song(
                    videoId = "$configId-track",
                    title = "Midnight City",
                    artist = artist,
                    thumbnailUrl = null,
                    durationText = "4:03",
                    sourceQuality = "LOSSLESS",
                    sourceIsrc = isrc,
                ),
            )
        }

        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
            opened++
            return stream?.invoke()?.let { SourceStream(url = "https://cdn.example/$configId", format = it) }
        }
    }

    private fun tidal(format: StreamFormat? = cd) = Source(SourceKind.TIDAL, stream = { format })

    private fun qobuz(format: StreamFormat, advertised: StreamFormat? = format) =
        Source(SourceKind.QOBUZ, advertised) { format }

    private suspend fun resolve(
        vararg sources: MusicSource,
        until: Long? = null,
        keep: suspend (SourceStream) -> SourceStream? = { it },
    ) = SourceResolver.resolveBitExactForDownload(
        sources.toList(), target, StreamRequest.Lossless, strictLength = true, keep = keep, until = until,
    )

    private suspend fun winner(vararg sources: MusicSource) =
        resolve(*sources).premium?.let { (source, stream) -> source.kind to stream.format }

    @Test
    fun `a higher resolution on qobuz is taken over tidal's cd copy`() = runBlocking {
        assertEquals(SourceKind.QOBUZ to hiRes, winner(tidal(), qobuz(hiRes)))
        // The same depth at a higher rate is a higher resolution too.
        val cd48 = cd.copy(sampleRateHz = 48_000)
        assertEquals(SourceKind.QOBUZ to cd48, winner(tidal(), qobuz(cd48)))
    }

    @Test
    fun `a higher resolution under another credit is taken only with the same recording number`() = runBlocking {
        fun rows(tidalIsrc: String?, qobuzIsrc: String?) = arrayOf<MusicSource>(
            Source(SourceKind.TIDAL, isrc = tidalIsrc) { cd },
            Source(SourceKind.QOBUZ, hiRes, artist = "M83, Anthony Gonzalez", isrc = qobuzIsrc) { hiRes },
        )
        assertEquals(SourceKind.QOBUZ to hiRes, winner(*rows("USAAA1100001", "USAAA1100001")))
        assertEquals(SourceKind.TIDAL to cd, winner(*rows(null, null)))
        assertEquals(SourceKind.TIDAL to cd, winner(*rows("USAAA1100001", "USAAA1100002")))
    }

    @Test
    fun `a tie goes to the source ranked first, and an advertised tie is not even opened`() = runBlocking {
        val advertisedTie = qobuz(cd)
        assertEquals(SourceKind.TIDAL to cd, winner(tidal(), advertisedTie))
        assertEquals(1, advertisedTie.searches)
        assertEquals(0, advertisedTie.opened)

        val unlabelledTie = qobuz(cd, advertised = null)
        assertEquals(SourceKind.TIDAL to cd, winner(tidal(), unlabelledTie))
        assertEquals(1, unlabelledTie.opened)
    }

    @Test
    fun `tidal's copy is kept when qobuz has nothing better to give`() = runBlocking {
        val answers = mapOf(
            "no such song" to Source(SourceKind.QOBUZ, stream = null),
            "no stream" to Source(SourceKind.QOBUZ) { null },
            "server error" to Source(SourceKind.QOBUZ) { error("HTTP 500") },
            "only lossy" to Source(SourceKind.QOBUZ) { lossy },
        )
        for ((name, qobuz) in answers) {
            assertEquals(name, SourceKind.TIDAL to cd, winner(tidal(), qobuz))
            assertTrue("$name: qobuz was asked", qobuz.searches > 0)
        }
        assertEquals("qobuz switched off", SourceKind.TIDAL to cd, winner(tidal()))
    }

    @Test
    fun `tidal's copy is kept when qobuz's cannot be made into a file`() = runBlocking {
        val outcome = resolve(tidal(), qobuz(hiRes), keep = { it.takeIf { s -> s.format == cd } })
        assertEquals(SourceKind.TIDAL, outcome.premium?.first?.kind)

        val broken = resolve(tidal(), qobuz(hiRes), keep = { if (it.format == cd) it else error("unreadable") })
        assertEquals(SourceKind.TIDAL, broken.premium?.first?.kind)
    }

    /** Qobuz's broker states no resolution, so the download's own look at the file has to settle it. */
    @Test
    fun `what the file turned out to be decides, not what the source left unsaid`() = runBlocking {
        val unsaid = StreamFormat(codec = "flac")
        for ((real, expected) in listOf(hiRes to SourceKind.QOBUZ, cd to SourceKind.TIDAL)) {
            val outcome = resolve(tidal(), qobuz(unsaid, advertised = hiRes)) {
                if (it.format == unsaid) it.copy(format = real) else it
            }
            assertEquals(expected, outcome.premium?.first?.kind)
        }
    }

    @Test
    fun `running out of time on qobuz costs the comparison and not the download`() = runBlocking {
        val slow = Source(SourceKind.QOBUZ) { delay(60_000); hiRes }
        val outcome = resolve(tidal(), slow, until = System.nanoTime() + 1_000_000_000L)
        assertEquals(1, slow.opened)
        assertEquals(SourceKind.TIDAL to cd, outcome.premium?.let { it.first.kind to it.second.format })
    }

    @Test
    fun `qobuz is still used when tidal has nothing`() = runBlocking {
        for (format in listOf(hiRes, cd)) {
            assertEquals(SourceKind.QOBUZ to format, winner(tidal(format = null), qobuz(format)))
            assertEquals(SourceKind.QOBUZ to format, winner(Source(SourceKind.TIDAL, stream = null), qobuz(format)))
        }
        // Tidal may settle for AAC, which any lossless copy still beats.
        assertEquals(SourceKind.QOBUZ to cd, winner(tidal(lossy), qobuz(cd)))
    }

    @Test
    fun `nothing further is asked once no later source could do better`() = runBlocking {
        val afterHiRes = tidal()
        assertEquals(SourceKind.QOBUZ to hiRes, winner(qobuz(hiRes), afterHiRes))
        assertEquals(0, afterHiRes.searches)

        val afterAtmos = qobuz(hiRes)
        assertEquals(SourceKind.TIDAL to atmos, winner(tidal(atmos), afterAtmos))
        assertEquals(0, afterAtmos.searches)
    }

    @Test
    fun `an addon the listener ranked first still wins outright`() = runBlocking {
        val tidal = tidal()
        val qobuz = qobuz(hiRes)
        assertEquals(SourceKind.ADDON to cd, winner(Source(SourceKind.ADDON) { cd }, tidal, qobuz))
        assertEquals(0, tidal.searches + qobuz.searches)
    }

    @Test
    fun `an addon that breaks while its file is checked costs only itself`() = runBlocking {
        val addon = Source(SourceKind.ADDON) { hiRes }
        val outcome = resolve(addon, tidal(), keep = { if (it.format == cd) it else error("unreadable") })
        assertEquals(SourceKind.TIDAL, outcome.premium?.first?.kind)

        val thrown = runCatching { resolve(addon, tidal(), keep = { throw CancellationException("stop") }) }
        assertTrue(thrown.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `cancelling during the comparison cancels the download, not just the comparison`() = runBlocking {
        val hung = Source(SourceKind.QOBUZ) { awaitCancellation() }
        val lookup = async { resolve(tidal(), hung) }
        val reached = withTimeoutOrNull(5_000) { while (hung.opened == 0) delay(5) } != null
        lookup.cancelAndJoin()
        assertTrue("qobuz was being compared", reached)
        assertTrue(lookup.isCancelled)

        val thrown = runCatching { resolve(tidal(), Source(SourceKind.QOBUZ) { throw CancellationException("stop") }) }
        assertTrue(thrown.exceptionOrNull() is CancellationException)
        assertNull(thrown.getOrNull())
    }
}
