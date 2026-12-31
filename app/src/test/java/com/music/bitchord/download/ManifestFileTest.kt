package com.music.bitchord.download

import com.music.bitchord.data.sources.lossless.LosslessManifests
import com.music.bitchord.data.sources.lossless.LosslessStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * An exported download of a manifest: the segments joined back into one file
 * instead of the track being handed to YouTube.
 */
class ManifestFileTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun u32(v: Long) = ByteArray(4) { (v shr (8 * (3 - it))).toByte() }
    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().also { o -> parts.forEach(o::write) }.toByteArray()
        return u32(8L + body.size) + type.toByteArray(Charsets.ISO_8859_1) + body
    }

    /** STREAMINFO for 44.1kHz stereo 16-bit with no sample count, as a segmenter leaves it. */
    private val streamInfo = ByteArray(34).also {
        // 44100 = 0x0AC44 in 20 bits, then (channels-1)=1 in 3 bits, (bps-1)=15 in 5 bits.
        it[10] = 0x0A; it[11] = 0xC4.toByte(); it[12] = (0x40 or (1 shl 1)).toByte(); it[13] = (15 shl 4).toByte()
    }

    private fun init(entry: String): ByteArray {
        val dfla = box("dfLa", u32(0), byteArrayOf(0x80.toByte(), 0, 0, 34), streamInfo)
        val sampleEntry = box(entry, ByteArray(28), dfla)
        val stsd = box("stsd", u32(0), u32(1), sampleEntry)
        val mdhd = box("mdhd", u32(0), u32(0), u32(0), u32(44_100), u32(0), u32(0))
        val tkhd = box("tkhd", u32(0), u32(0), u32(0), u32(1), u32(0), u32(0))
        val trak = box("trak", tkhd, box("mdia", mdhd, box("minf", box("stbl", stsd))))
        val trex = box("trex", u32(0), u32(1), u32(1), u32(0), u32(0), u32(0))
        return box("ftyp", "iso8".toByteArray()) + box("moov", trak, box("mvex", trex))
    }

    /** One CMAF segment: styp + sidx (which must not survive), then moof+mdat. */
    private fun segment(frames: List<ByteArray>, frameTicks: Long, decodeTime: Long): ByteArray {
        val tfhd = box("tfhd", u32(0x20000), u32(1))
        val tfdt = box("tfdt", u32(0), u32(decodeTime))
        val entries = frames.flatMap { listOf(u32(frameTicks), u32(it.size.toLong())) }.toTypedArray()
        // data_offset (0x1) + duration (0x100) + size (0x200); offset filled once moof's size is known.
        fun moof(offset: Long) = box("moof", box("traf", tfhd, tfdt, box("trun", u32(0x301), u32(frames.size.toLong()), u32(offset), *entries)))
        val moofSize = moof(0).size
        val mdat = box("mdat", *frames.toTypedArray())
        return box("styp", "msdh".toByteArray()) + box("sidx", ByteArray(32)) + moof(moofSize + 8L) + mdat
    }

    private val frames = List(6) { n -> ByteArray(100 + n) { (n * 7 + it).toByte() } }
    private val segments get() = listOf(
        segment(frames.subList(0, 3), 4096, 0),
        segment(frames.subList(3, 6), 4096, 3 * 4096),
    )

    @Test
    fun `flac manifest becomes a native flac with a sample count`() {
        val out = ByteArrayOutputStream()
        ManifestFile.assemble(tmp.root, "flac", init("fLaC"), segments.asSequence(), out)
        val bytes = out.toByteArray()

        assertEquals("fLaC", String(bytes, 0, 4, Charsets.ISO_8859_1))
        assertEquals(0x80, bytes[4].toInt() and 0xFF) // STREAMINFO, flagged last
        val info = bytes.copyOfRange(8, 42)
        val total = ((info[13].toLong() and 0x0F) shl 32) or
            (0 until 4).fold(0L) { acc, i -> (acc shl 8) or (info[14 + i].toLong() and 0xFF) }
        assertEquals(6 * 4096L, total)
        assertEquals(15 shl 4, info[13].toInt() and 0xF0) // bits per sample untouched
        assertArrayEquals(frames.reduce { a, b -> a + b }, bytes.copyOfRange(42, bytes.size))
        assertTrue(tmp.root.listFiles().isNullOrEmpty()) // temporary frames file cleaned up
    }

    @Test(expected = IllegalStateException::class)
    fun `a non-flac stream is refused rather than written as flac`() {
        ManifestFile.assemble(tmp.root, "flac", init("mp4a"), segments.asSequence(), ByteArrayOutputStream())
    }

    @Test
    fun `m4a manifest is one fragmented mp4 that the tagger can index`() {
        val out = ByteArrayOutputStream()
        val init = init("ec-3")
        ManifestFile.assemble(tmp.root, "m4a", init, segments.asSequence(), out)
        val bytes = out.toByteArray()

        val top = Mp4Boxes.boxes(bytes).map { it.type }
        assertEquals(listOf("ftyp", "moov", "moof", "mdat", "moof", "mdat"), top)
        val indexed = Mp4Sidx.ensure(bytes)
        assertNotSame(bytes, indexed)
        assertEquals(listOf("ftyp", "moov", "sidx", "moof", "mdat", "moof", "mdat"), Mp4Boxes.boxes(indexed).map { it.type })
    }

    @Test
    fun `hls playlist lists its map and segments`() {
        val (init, media) = ManifestFile.hlsSegments(
            "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4.0,\nseg-1.m4s\n#EXTINF:4.0,\nseg-2.m4s\n#EXT-X-ENDLIST\n",
        )
        assertEquals("init.mp4", init)
        assertEquals(listOf("seg-1.m4s", "seg-2.m4s"), media)
    }

    // ---- KO: a Tidal manifest, which arrives as text and is kept in a file ----

    private val server = MockWebServer()

    @After
    fun tearDown() {
        LosslessStore.manifestFile = { _, _ -> null }
        runCatching { server.shutdown() }
    }

    /** Serves [init], then [segments], at `/0.mp4`, `/1.mp4`… — refusing number [broken]. */
    private fun serveSegments(broken: Int = -1): String {
        val files = listOf(init("fLaC")) + segments
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = request.requestUrl!!.encodedPath.removePrefix("/").removeSuffix(".mp4").toInt()
                if (n == broken) return MockResponse().setResponseCode(404)
                return MockResponse().setBody(okio.Buffer().write(files[n]))
            }
        }
        server.start()
        return server.url("/").toString()
    }

    private fun mpd(base: String, codecs: String = "flac") = """<?xml version='1.0' encoding='UTF-8'?><MPD type="static">""" +
        """<Period id="0"><AdaptationSet contentType="audio" mimeType="audio/mp4">""" +
        """<Representation id="A" codecs="$codecs" bandwidth="928340"><SegmentTemplate timescale="44100" """ +
        """initialization="${base}0.mp4?a=1&amp;b=2" media="$base${'$'}Number${'$'}.mp4?a=1&amp;b=2" startNumber="1">""" +
        """<SegmentTimeline><S d="12288" r="1"/></SegmentTimeline></SegmentTemplate></Representation>""" +
        """</AdaptationSet></Period></MPD>"""

    private fun saved(manifest: String): String {
        LosslessManifests.install(tmp.root)
        val dir = File(tmp.root, "lossless-manifests").apply { mkdirs() }
        return File(dir, "tidal-1.mpd").apply { writeText(manifest) }.toURI().toString()
    }

    /** What is left in the cache besides the manifests' own directory. */
    private fun leftovers() = tmp.root.listFiles().orEmpty().filter { it.isFile }.map { it.name }

    private suspend fun writeFlac(url: String, sink: ByteArrayOutputStream, onProgress: (Long, Long) -> Unit = { _, _ -> }) =
        ManifestFile.write(tmp.newFolder(), url, emptyMap(), dash = true, extension = "flac", sink = sink, onProgress = onProgress)

    @Test
    fun `a manifest the app saved is recognised as one, so its track can be downloaded`() = runBlocking {
        assertEquals(Downloader.Probe.Manifest(dash = true), Downloader.probe(saved(mpd("https://cdn.example/")), emptyMap(), "flac"))
    }

    @Test
    fun `a saved manifest that holds something else is refused rather than read as audio`() = runBlocking {
        for (body in listOf("fLaC and the rest of a file", "ID3 and the rest of a file", """{"error":"expired"}""", "")) {
            assertNull(body, Downloader.probe(saved(body), emptyMap(), "flac"))
        }
    }

    @Test
    fun `a manifest the app saved downloads as the whole track in flac`() = runBlocking {
        val url = saved(mpd(serveSegments()))
        val probe = Downloader.probe(url, emptyMap(), "flac") as Downloader.Probe.Manifest

        val out = ByteArrayOutputStream()
        val told = mutableListOf<Pair<Long, Long>>()
        ManifestFile.write(tmp.root, url, emptyMap(), probe.dash, "flac", out) { at, of -> told += at to of }

        val bytes = out.toByteArray()
        assertEquals("fLaC", String(bytes, 0, 4, Charsets.ISO_8859_1))
        assertArrayEquals(frames.reduce { a, b -> a + b }, bytes.copyOfRange(42, bytes.size))
        assertEquals(listOf(1L to 3L, 2L to 3L, 3L to 3L), told)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `no other file on the device is taken for a stream`() = runBlocking {
        val manifest = saved(mpd("https://cdn.example/"))
        val secret = File(tmp.root, "secret.mpd").apply { writeText(mpd("https://cdn.example/")) }
        val dir = manifest.substringBeforeLast('/')
        for (url in listOf(secret.toURI().toString(), "$dir/../secret.mpd", "$dir/%2e%2e/secret.mpd", "file://host/tidal-1.mpd", "content://media/1")) {
            assertNull(url, Downloader.probe(url, emptyMap(), "flac"))
            assertTrue(url, runCatching { writeFlac(url, ByteArrayOutputStream()) }.isFailure)
            assertTrue(url, runCatching { OfflineDash.planAt(url, emptyMap()) }.isFailure)
        }
    }

    @Test
    fun `a saved manifest cannot name a file as one of its segments`() = runBlocking {
        val secret = File(tmp.root, "0.mp4").apply { writeBytes(init("fLaC")) }
        for (base in listOf(secret.parentFile!!.toURI().toString(), "", "../")) {
            val url = saved(mpd(base))
            assertTrue(base, runCatching { writeFlac(url, ByteArrayOutputStream()) }.isFailure)
            assertTrue(base, runCatching { OfflineDash.planAt(url, emptyMap()) }.isFailure)
        }
    }

    @Test
    fun `a download that fails or is cancelled part way leaves nothing in the cache`() = runBlocking {
        val url = saved(mpd(serveSegments(broken = 2)))
        val failed = runCatching { ManifestFile.write(tmp.root, url, emptyMap(), true, "flac", ByteArrayOutputStream()) { _, _ -> } }
        assertEquals("Segment failed (HTTP 404)", failed.exceptionOrNull()?.message)
        assertEquals(emptyList<String>(), leftovers())

        val cancelled = runCatching {
            ManifestFile.write(tmp.root, url, emptyMap(), true, "flac", ByteArrayOutputStream()) { at, _ ->
                if (at == 2L) throw CancellationException("cancelled")
            }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(emptyList<String>(), leftovers())
    }

    /** AAC is all Tidal has of some tracks, and that is kept as a package rather than joined. */
    @Test
    fun `a saved manifest can be kept as a package, and a remote one still resolves against its address`() {
        val plan = OfflineDash.planAt(saved(mpd("https://cdn.example/t/", codecs = "mp4a.40.2")), emptyMap())
        assertEquals("https://cdn.example/t/0.mp4?a=1&b=2", plan.initialization)
        assertEquals(listOf("https://cdn.example/t/1.mp4?a=1&b=2", "https://cdn.example/t/2.mp4?a=1&b=2"), plan.media)

        server.enqueue(MockResponse().setBody(mpd("")))
        server.start()
        val remote = OfflineDash.planAt(server.url("/a/song.mpd?x=1").toString(), mapOf("X-Own" to "1"))
        assertEquals(server.url("/a/2.mp4?a=1&b=2").toString(), remote.media.last())
        assertEquals("1", server.takeRequest().getHeader("X-Own"))
    }
}
