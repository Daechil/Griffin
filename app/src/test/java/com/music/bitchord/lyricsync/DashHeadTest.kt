package com.music.bitchord.lyricsync

import android.media.MediaDataSource
import com.music.bitchord.data.sources.lossless.LosslessManifests
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.playback.StreamContainer
import com.music.bitchord.playback.smart.AudioDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DashHeadTest {

    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val asked = CopyOnWriteArrayList<String>()
    private val files = mutableMapOf<String, ByteArray>()

    /** What the server does with a request instead of answering it from [files]. */
    @Volatile private var instead: (RecordedRequest) -> MockResponse? = { null }

    private fun box(type: String, content: ByteArray): ByteArray =
        Buffer().writeInt(content.size + 8).writeUtf8(type).write(content).readByteArray()

    private val init = box("ftyp", ByteArray(8)) + box("moov", "....fLaC....dfLa".toByteArray())
    private fun sound(n: Int, size: Int = 1_000) = box("moof", ByteArray(16) { n.toByte() }) + box("mdat", ByteArray(size) { (n + it).toByte() })

    private val number = "\$Number\$"

    /** A song of [count] segments of 4 s, as Tidal describes it but for what [change] makes of it. */
    private fun song(count: Int, size: Int = 1_000, change: (String) -> String = { it }): String {
        files["/a/0.mp4"] = init
        for (n in 1..count) files["/a/$n.mp4"] = sound(n, size)
        return change(
            """<?xml version='1.0' encoding='UTF-8'?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT${count * 4}S">""" +
                """<Period id="0"><AdaptationSet id="0" contentType="audio" mimeType="audio/mp4"><Representation id="FLAC,44100,16" codecs="flac" bandwidth="928340">""" +
                """<SegmentTemplate timescale="44100" initialization="${server.url("/a/0.mp4")}?P=1&amp;S=2" media="${server.url("/a/")}$number.mp4?P=1&amp;S=2" startNumber="1">""" +
                """<SegmentTimeline><S d="176400" r="${count - 2}"/><S d="176400"/></SegmentTimeline></SegmentTemplate></Representation></AdaptationSet></Period></MPD>""",
        )
    }

    private fun served(manifest: String): String {
        files["/m/song.mpd"] = manifest.toByteArray()
        return server.url("/m/song.mpd").toString()
    }

    private fun fetched(url: String, most: Long = 1_000_000, headers: Map<String, String> = emptyMap(), wanted: () -> Boolean = { true }): DashHead.Sound? =
        runBlocking { withTimeout(10_000) { DashHead.fetch(url, headers, most, wanted, client) } }

    private fun MediaDataSource.all(piece: Int = 700): ByteArray {
        val out = Buffer()
        val buffer = ByteArray(piece)
        while (true) out.write(buffer, 0, readAt(out.size, buffer, 0, piece).takeIf { it > 0 } ?: return out.readByteArray())
    }

    private fun segmentsAsked() = asked.filter { it.startsWith("/a/") }

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                asked += path
                return instead(request) ?: files[path]?.let { MockResponse().setBody(Buffer().write(it)) } ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
        client.dispatcher.executorService.shutdown()
    }

    // ---- What is fetched ---------------------------------------------------------

    @Test
    fun `the beginning is the first segments behind the initialisation, in order and of a stated size`() {
        val head = fetched(served(song(5)))!!
        val whole = init + (1..5).map { sound(it) }.reduce(ByteArray::plus)
        assertEquals(whole.size.toLong(), head.source.size)
        assertArrayEquals(whole, head.source.all())
        assertArrayEquals("read across every seam", whole, head.source.all(piece = 5_000))
        assertEquals(20_000L, head.lengthMs)
        assertEquals("each once", listOf("/a/0.mp4", "/a/1.mp4", "/a/2.mp4", "/a/3.mp4", "/a/4.mp4", "/a/5.mp4"), segmentsAsked().sorted())
    }

    @Test
    fun `no more is fetched than the 30 s that are compared`() {
        val head = fetched(served(song(60)))!!
        assertEquals("8 of 4 s", init.size + 8L * sound(1).size, head.source.size)
        assertEquals(9, segmentsAsked().size)
        assertEquals("of the whole song", 240_000L, head.lengthMs)
    }

    @Test
    fun `it ends with the last whole segment within the bytes allowed`() {
        val one = sound(1).size
        val head = fetched(served(song(60)), most = init.size + 4L * one + 10)!!
        assertEquals(init.size + 4L * one, head.source.size)
        assertArrayEquals(init + (1..4).map { sound(it) }.reduce(ByteArray::plus), head.source.all())
        assertEquals("nothing asked for that would not fit", 5, segmentsAsked().size)
    }

    /** The third is ten times what the first two let expect: it is given up part way, not let through. */
    @Test
    fun `a segment larger than what is left is left out`() {
        val manifest = served(song(20))
        files["/a/3.mp4"] = sound(3, 500_000)
        val head = fetched(manifest, most = 10_000)!!
        assertEquals(init.size + 2L * sound(1).size, head.source.size)
    }

    /** A server that does not say how long a segment is does not get past the bytes allowed either. */
    @Test
    fun `segments of no stated size are held to the bytes allowed as well`() {
        val manifest = served(song(20))
        instead = { request -> files[request.requestUrl!!.encodedPath]?.let { MockResponse().setChunkedBody(Buffer().write(it), 300) } }
        val one = sound(1).size
        assertEquals(init.size + 8L * one, fetched(manifest)!!.source.size)
        files["/a/3.mp4"] = sound(3, 500_000)
        assertEquals(init.size + 2L * one, fetched(manifest, most = 10_000)!!.source.size)
    }

    @Test
    fun `where not even one segment fits there is nothing to compare`() {
        assertNull(fetched(served(song(5)), most = 600))
    }

    @Test
    fun `three segments are on their way at once, and never more`() {
        val now = AtomicInteger()
        val most = AtomicInteger()
        val three = CountDownLatch(3)
        instead = { request ->
            if (request.requestUrl!!.encodedPath.let { it.startsWith("/a/") && it != "/a/0.mp4" }) {
                most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
                three.countDown()
                three.await(3, TimeUnit.SECONDS)
                Thread.sleep(30)
                now.decrementAndGet()
            }
            null
        }
        assertNotNull(fetched(served(song(20))))
        assertEquals(3, most.get())
    }

    @Test
    fun `an index within each segment is left out, being the whole file's to a decoder`() {
        val manifest = served(song(2))
        files["/a/1.mp4"] = box("styp", ByteArray(4)) + box("sidx", ByteArray(24)) + sound(1)
        assertArrayEquals(init + sound(1) + sound(2), fetched(manifest)!!.source.all())
    }

    // ---- How it is described -------------------------------------------------------

    private fun laidOut(manifest: String): List<String> {
        assertNotNull(fetched(served(manifest)))
        return segmentsAsked().sorted()
    }

    private val list = listOf("/a/0.mp4", "/a/1.mp4", "/a/2.mp4", "/a/3.mp4")

    private fun mpd(inside: String, length: String = "PT12S") =
        """<MPD type="static" mediaPresentationDuration="$length"><BaseURL>/a/</BaseURL><Period><AdaptationSet mimeType="audio/mp4">$inside</AdaptationSet></Period></MPD>"""

    @Test
    fun `segments named in a list, against the address the manifest gives`() {
        song(3)
        val urls = (1..3).joinToString("") { """<SegmentURL media="$it.mp4"/>""" }
        assertEquals(list, laidOut(mpd("""<Representation id="a" codecs="flac"><SegmentList timescale="1" duration="4"><Initialization sourceURL="0.mp4"/>$urls</SegmentList></Representation>""")))
    }

    @Test
    fun `a template shared by every quality, of equally long segments, the lossless one being taken`() {
        song(3)
        for (n in 0..3) files["/a/hi-$n.mp4"] = files["/a/$n.mp4"]!!
        val shared = """<SegmentTemplate timescale="10" duration="40" initialization="${"\$RepresentationID\$"}-0.mp4" media="${"\$RepresentationID\$-\$Number%01d\$"}.mp4"/>"""
        val asked = laidOut(mpd("""$shared<Representation id="lo" codecs="mp4a.40.2" bandwidth="999999"/><Representation id="hi" codecs="flac" bandwidth="800000"/>"""))
        assertEquals(listOf("/a/hi-0.mp4", "/a/hi-1.mp4", "/a/hi-2.mp4", "/a/hi-3.mp4"), asked)
    }

    @Test
    fun `segments named by the time they start at, repeated to the end`() {
        song(3)
        for (n in 1..3) files["/a/t${(n - 1) * 4}.mp4"] = files["/a/$n.mp4"]!!
        val timed = """<Representation id="a" codecs="flac"><SegmentTemplate initialization="0.mp4" media="t${"\$Time\$"}.mp4"><SegmentTimeline><S t="0" d="4" r="-1"/></SegmentTimeline></SegmentTemplate></Representation>"""
        assertEquals(listOf("/a/0.mp4", "/a/t0.mp4", "/a/t4.mp4", "/a/t8.mp4"), laidOut(mpd(timed)))
    }

    @Test
    fun `a manifest the app saved is read from its file, and no other file is`() {
        val cache = Files.createTempDirectory("dash-head").toFile()
        try {
            LosslessManifests.install(cache)
            val dir = java.io.File(cache, "lossless-manifests").apply { mkdirs() }
            val saved = java.io.File(dir, "tidal-1.mpd").apply { writeText(song(3)) }
            val other = java.io.File(cache, "other.mpd").apply { writeText(song(3)) }
            assertNull(fetched(other.toURI().toString()))
            assertNotNull(fetched(saved.toURI().toString()))
            assertEquals(list, segmentsAsked().sorted())
        } finally {
            LosslessStore.manifestFile = { _, _ -> null }
            cache.deleteRecursively()
        }
    }

    @Test
    fun `the source's own headers go with every request`() {
        val without = CopyOnWriteArrayList<String>()
        instead = { if (it.getHeader("X-Own") != "1") without += it.path!!; null }
        assertNotNull(fetched(served(song(3)), headers = mapOf("X-Own" to "1")))
        assertEquals(emptyList<String>(), without)
    }

    // ---- What is not known -----------------------------------------------------------

    @Test
    fun `a segment that is missing, refused or broken off leaves it unknown`() {
        val manifest = served(song(20))
        fun answering(response: () -> MockResponse) {
            instead = { if (it.requestUrl!!.encodedPath == "/a/2.mp4") response() else null }
            assertNull(fetched(manifest))
        }
        answering { MockResponse().setResponseCode(404) }
        answering { MockResponse().setResponseCode(403).setBody("no") }
        answering { MockResponse().setResponseCode(500) }
        answering { MockResponse().setBody(Buffer().write(sound(2))).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) }
        answering { MockResponse().setBody("<html>not a segment, though the server says it is</html>") }
        instead = { null }
        assertNotNull("once it is there again", fetched(manifest))
    }

    @Test
    fun `without its initialisation, or its manifest, it is unknown`() {
        val manifest = served(song(5))
        files.remove("/a/0.mp4")
        assertNull(fetched(manifest))
        assertNull(fetched(server.url("/m/none.mpd").toString()))
        assertNull(fetched("nothing at all"))
    }

    @Test
    fun `a manifest this cannot follow is unknown, and none of its sound is fetched`() {
        val refused = listOf(
            song(5) { it.replace("<SegmentTemplate", "<ContentProtection schemeIdUri=\"urn:x\"/><SegmentTemplate") },
            song(5) { it.replace("</MPD>", "<Period id=\"1\"/></MPD>") },
            song(5) { it.replace("static", "dynamic") },
            song(5) { it.replace("codecs=\"flac\"", "codecs=\"alac\"") },
            song(5) { it.replace("audio/mp4", "video/mp4").replace("contentType=\"audio\"", "contentType=\"video\"") },
            song(5) { it.replace("r=\"3\"", "r=\"99999999\"") },
            song(5) { it.replace("d=\"176400\"", "d=\"0\"") },
            song(5) { it.replace("<MPD", "<!DOCTYPE MPD [<!ENTITY a \"b\">]><MPD") },
            mpd("""<Representation id="a" codecs="flac"><BaseURL>whole.mp4</BaseURL><SegmentBase indexRange="0-9"/></Representation>"""),
            mpd("""<Representation id="a" codecs="flac"><SegmentList duration="4"><Initialization range="0-9"/><SegmentURL mediaRange="10-20"/></SegmentList></Representation>"""),
            "<MPD",
            "#EXTM3U\n#EXT-X-MAP:URI=\"/a/0.mp4\"\n/a/1.mp4\n",
            "",
        )
        refused.forEachIndexed { at, manifest -> assertNull("$at", fetched(served(manifest))) }
        assertEquals(emptyList<String>(), segmentsAsked())
    }

    // ---- When it ends --------------------------------------------------------------

    @Test
    fun `cancelled, the requests under way are broken off at once`() = runBlocking {
        val manifest = served(song(20))
        val hanging = CountDownLatch(3)
        instead = { request ->
            if (request.requestUrl!!.encodedPath.let { it.startsWith("/a/") && it != "/a/0.mp4" }) {
                hanging.countDown()
                MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            } else {
                null
            }
        }
        val work = launch(Dispatchers.IO) { DashHead.fetch(manifest, emptyMap(), 1_000_000, { true }, client) }
        assertTrue(hanging.await(5, TimeUnit.SECONDS))
        withTimeout(1_000) { work.cancelAndJoin() }
        assertEquals("nothing fetched for nobody", 5, asked.size)
        withTimeout(1_000) { while (client.dispatcher.runningCallsCount() > 0) kotlinx.coroutines.delay(10) }
    }

    @Test
    fun `no longer wanted, no further segment is asked for`() {
        val manifest = served(song(20))
        assertNull(fetched(manifest, wanted = { false }))
        assertEquals(emptyList<String>(), asked.toList())
        assertNull("a party began", fetched(manifest, wanted = { "/a/1.mp4" !in asked }))
        assertTrue("${segmentsAsked()}", segmentsAsked().size <= 4)
    }

    // ---- What it is to the decoder -------------------------------------------------------

    /** Stands in for the phone's: [samples] of sound, from [startSec] on, if the size of the file is stated. */
    private fun decoded(head: DashHead.Sound, startSec: Double = 0.0, samples: Int = 30_000): SourceDelta.Head? =
        SourceDelta.headOf(head.source, head.source.size, head.source.size) { source, _, _, _ ->
            assertTrue("a FLAC of no stated size is not unpacked", source.size > 0)
            AudioDecoder.Pcm(FloatArray(samples) { 0.5f }, 1_000.0) to startSec
        }

    @Test
    fun `it is unpacked as a file is, unless it begins elsewhere or fails`() {
        val head = fetched(served(song(10)))!!
        assertNotNull(decoded(head))
        assertNotNull(decoded(head, startSec = 0.1))
        assertNull(decoded(head, startSec = 0.11))
        assertNull(decoded(head, startSec = -0.11))
        assertNull(SourceDelta.headOf(head.source, head.source.size, head.source.size) { _, _, _, _ -> null })
    }

    @Test
    fun `less than 10 s of it says nothing`() {
        val head = fetched(served(song(10)))!!
        val whole = decoded(head)!!
        assertEquals(EnvelopeAlign.Unknown.SHORT, SourceDelta.between(whole, decoded(head, samples = 9_900)!!).unknown)
        assertTrue(SourceDelta.between(whole, decoded(head, samples = 10_000)!!).unknown != EnvelopeAlign.Unknown.SHORT)
    }

    @Test
    fun `an ALAC nobody announced is not handed to the decoder`() {
        val manifest = served(song(5))
        files["/a/0.mp4"] = box("ftyp", ByteArray(8)) + box("moov", "....alac....".toByteArray())
        assertNull(decoded(fetched(manifest)!!))
    }

    // ---- Which way a swap goes -----------------------------------------------------------

    @Test
    fun `of the manifests only DASH is read, however it is told`() {
        assertTrue(DashHead.reads("https://host.invalid/a.mpd?x=1"))
        assertFalse(DashHead.reads("https://host.invalid/a.m3u8"))
        assertFalse(DashHead.reads("https://host.invalid/a.flac"))
        StreamContainer.declare("https://host.invalid/told-dash", "dash")
        StreamContainer.declare("https://host.invalid/told-hls.mpd", "hls")
        assertTrue(DashHead.reads("https://host.invalid/told-dash"))
        assertFalse(DashHead.reads("https://host.invalid/told-hls.mpd"))
    }

    @Test
    fun `a file is warmed as ever, DASH only fetched to be compared, and HLS not at all`() = runBlocking {
        suspend fun way(url: String, compared: Boolean): String {
            var way = ""
            SourceDelta.fetchOf(url, compared, file = { way += "file" }, segments = { way += "segments" })
            return way
        }
        for (compared in listOf(true, false)) {
            assertEquals("file", way("https://host.invalid/a.flac", compared))
            assertEquals("", way("https://host.invalid/a.m3u8", compared))
        }
        assertEquals("segments", way("https://host.invalid/a.mpd", true))
        assertEquals("", way("https://host.invalid/a.mpd", false))
    }

    @Test
    fun `a DASH sound may be measured and an HLS one not, neither in a party`() {
        val stream = com.music.bitchord.data.sources.SourceStream("https://host.invalid/a.mpd", com.music.bitchord.data.sources.StreamFormat(codec = "flac"), sourceConfigId = "one", sourceTrackId = "42")
        fun may(url: String, inParty: Boolean = false) = SourceDelta.mayMeasure("aaaaaaaaaaa", stream.copy(url = url), inParty)
        assertTrue(may("https://host.invalid/a.mpd"))
        assertTrue(may("https://host.invalid/a.flac"))
        assertFalse(may("https://host.invalid/a.m3u8"))
        assertFalse(may("https://host.invalid/a.mpd", inParty = true))
    }
}
