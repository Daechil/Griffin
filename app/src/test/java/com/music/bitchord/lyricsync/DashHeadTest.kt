package com.music.bitchord.lyricsync

import android.media.MediaDataSource
import com.music.bitchord.data.sources.lossless.LosslessManifests
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.playback.StreamContainer
import com.music.bitchord.playback.smart.AudioDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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

    /** The server is on this machine and speaks no TLS, neither of which the app has any business with. */
    private val here = DashHead.Reach(schemes = setOf("http", "https"), nearby = true)

    private fun fetched(
        url: String,
        most: Long = 1_000_000,
        headers: Map<String, String> = emptyMap(),
        client: OkHttpClient = this.client,
        reach: DashHead.Reach = here,
        wanted: () -> Boolean = { true },
    ): DashHead.Sound? = runBlocking { withTimeout(10_000) { DashHead.fetch(url, headers, most, wanted, client, reach) } }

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

    /** [client], adding what it reads of the answers to [read]. */
    private fun counting(read: AtomicLong): OkHttpClient = client.newBuilder().addInterceptor { chain ->
        val answer = chain.proceed(chain.request())
        val body = answer.body
        answer.newBuilder().body(object : ResponseBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            private val counted = object : ForwardingSource(body.source()) {
                override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also { if (it > 0) read.addAndGet(it) }
            }.buffer()
            override fun source() = counted
        }).build()
    }.build()

    /** Added to what came before it, such a size is less than nothing, and leaves room for anything. */
    @Test
    fun `a segment said to be longer than can be counted lets no others past the bytes allowed`() {
        val manifest = served(song(20))
        for (n in 3..20) files["/a/$n.mp4"] = sound(n, 500_000)
        for (stated in listOf(Long.MAX_VALUE, Long.MAX_VALUE - 1_000, Long.MAX_VALUE / 2)) {
            instead = { if (it.requestUrl!!.encodedPath == "/a/2.mp4") MockResponse().setBody("x").setHeader("Content-Length", stated) else null }
            val read = AtomicLong()
            val head = fetched(manifest, most = 10_000, client = counting(read))!!
            assertEquals(init.size.toLong() + sound(1).size, head.source.size)
            assertTrue("$stated: $read", read.get() < 30_000)
        }
    }

    @Test
    fun `whatever a segment is said to be long, no more is taken than allowed, and nothing of a length below nothing`() {
        val manifest = served(song(20, size = 9_000))
        fun answering(answer: (ByteArray) -> MockResponse) {
            instead = { request -> request.requestUrl!!.encodedPath.takeIf { it.startsWith("/a/") && it != "/a/0.mp4" }?.let { answer(files[it]!!) } }
        }
        answering { MockResponse().setChunkedBody(Buffer().write(it), 1_000).setHeader("Content-Length", 10) }
        assertEquals("one of them", init.size.toLong() + sound(1, 9_000).size, fetched(manifest, most = 10_000)!!.source.size)
        for (length in listOf(-1L, -5L, Long.MIN_VALUE)) {
            answering { MockResponse().setBody(Buffer().write(it)).setHeader("Content-Length", length).setSocketPolicy(SocketPolicy.DISCONNECT_AT_END) }
            val read = AtomicLong()
            val head = fetched(manifest, most = 10_000, client = counting(read))
            if (length != -1L) assertNull("$length", head) else assertTrue("the same as saying nothing", head!!.source.size <= 10_000)
            assertTrue("$length: $read", read.get() < 60_000)
        }
    }

    @Test
    fun `what fits to the byte is let through`() {
        val all = init.size + 8L * sound(1).size
        assertEquals(all, fetched(served(song(20)), most = all)!!.source.size)
        assertEquals(all - sound(1).size, fetched(served(song(20)), most = all - 1)!!.source.size)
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

    /** Each would go round past the largest number and come out as some other time. */
    @Test
    fun `times too large to be counted are unknown, and nothing of the sound is fetched`() {
        song(3)
        fun listed(attributes: String) = mpd("""<Representation id="a" codecs="flac"><SegmentList $attributes><Initialization sourceURL="0.mp4"/><SegmentURL media="1.mp4"/><SegmentURL media="2.mp4"/><SegmentURL media="3.mp4"/></SegmentList></Representation>""")
        fun timed(timeline: String) = mpd("""<Representation id="a" codecs="flac"><SegmentTemplate initialization="0.mp4" media="$number.mp4"><SegmentTimeline>$timeline</SegmentTimeline></SegmentTemplate></Representation>""")
        assertNotNull(fetched(served(listed("duration=\"4\""))))
        assertNotNull(fetched(served(timed("<S t=\"5\" d=\"4\" r=\"2\"/>"))))
        asked.clear()
        val max = Long.MAX_VALUE
        val refused = listOf(
            // 30 times this is 14 once it has gone round.
            listed("timescale=\"614891469123651721\" duration=\"10\""),
            listed("timescale=\"$max\" duration=\"10\""),
            listed("timescale=\"-1\" duration=\"4\""),
            listed("duration=\"$max\""),
            timed("<S t=\"${max - 5}\" d=\"10\"/>"),
            timed("<S t=\"0\" d=\"${max / 2}\" r=\"2\"/>"),
            timed("<S t=\"-9\" d=\"4\"/>"),
        )
        refused.forEachIndexed { at, manifest -> assertNull("$at", fetched(served(manifest))) }
        assertEquals(emptyList<String>(), segmentsAsked())
    }

    /** Behind the look at the text, which is all there is on a parser that has no such switches. */
    @Test
    fun `the parser itself takes no document type`() {
        fun parsed(text: String) = runCatching { DashHead.parser().parse(org.xml.sax.InputSource(java.io.StringReader(text))) }
        assertTrue(parsed("<MPD/>").isSuccess)
        assertTrue(parsed("<!DOCTYPE MPD [<!ENTITY a \"b\">]><MPD>&a;</MPD>").isFailure)
        assertTrue(parsed("<!DOCTYPE MPD SYSTEM \"file:///nowhere\"><MPD/>").isFailure)
    }

    // ---- Who is asked, and told what -------------------------------------------------

    /** The web as [answer] has it, without a network. What was asked, and whether with the source's own header, is in [told]. */
    private fun web(told: MutableList<Pair<String, Boolean>>, answer: (String) -> Any?): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request: Request = chain.request()
        told += request.url.toString() to (request.header("X-Own") != null)
        val found = answer(request.url.toString())
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("made up")
            .code(when (found) { null -> 404; is String -> 302; else -> 200 })
            .apply { if (found is String) header("Location", found) }
            .body((found as? ByteArray ?: ByteArray(0)).toResponseBody()).build()
    }.build()

    private val own = mapOf("X-Own" to "1")

    private fun named(initialization: String, media: String) =
        """<MPD type="static" mediaPresentationDuration="PT8S"><Period><AdaptationSet mimeType="audio/mp4"><Representation id="a" codecs="flac">""" +
            """<SegmentTemplate duration="4" initialization="$initialization" media="$media"/></Representation></AdaptationSet></Period></MPD>"""

    @Test
    fun `the app asks only over https, and nobody on this phone or its own network`() {
        val app = DashHead.Reach()
        for (url in listOf("https://cdn.example/a", "https://cdn.example:8443/a", "https://8.8.8.8/a", "https://100.128.0.1/", "https://172.32.0.1/", "https://[2606:4700::1111]/")) {
            assertTrue(url, app.allows(url.toHttpUrl()))
        }
        val refused = listOf(
            "http://cdn.example/a", "https://localhost/a", "https://localhost./", "https://a.localhost/", "https://printer.local/", "https://127.0.0.1/", "https://127.8.9.1:9/",
            "https://0.0.0.0/", "https://10.1.2.3/", "https://172.16.0.1/", "https://192.168.0.1/", "https://169.254.169.254/", "https://100.64.0.1/", "https://100.127.255.1/",
            "https://224.0.0.1/", "https://[::1]/", "https://[::]/", "https://[fe80::1]/", "https://[fd00::1]/", "https://[::ffff:127.0.0.1]/", "https://[64:ff9b::7f00:1]/",
        )
        for (url in refused) assertFalse(url, app.allows(url.toHttpUrl()))
    }

    @Test
    fun `a manifest over http, or one naming such an address, is unknown, and none of its sound is fetched`() {
        val told = CopyOnWriteArrayList<Pair<String, Boolean>>()
        fun fetching(manifest: String, address: String = "https://music.example/a.mpd") =
            fetched(address, client = web(told) { url -> if (url == address) manifest.toByteArray() else if ("0.mp4" in url) init else sound(1) }, reach = DashHead.Reach())
        assertNotNull(fetching(named("0.mp4", "$number.mp4")))
        told.clear()
        assertNull(fetching(named("0.mp4", "$number.mp4"), "http://music.example/a.mpd"))
        assertEquals("not even the manifest", 0, told.size)
        for (address in listOf("http://cdn.example/", "https://127.0.0.1:8080/", "https://192.168.0.1/", "https://localhost/", "//10.0.0.1/")) {
            assertNull(address, fetching(named("0.mp4", "$address$number.mp4")))
            assertNull(address, fetching(named("${address}0.mp4", "$number.mp4")))
        }
        assertEquals(setOf("https://music.example/a.mpd"), told.map { it.first }.toSet())
    }

    @Test
    fun `the source's own headers go to where its manifest is, and to nobody else`() {
        val told = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val manifest = named("/0.mp4", "https://cdn.example/$number.mp4")
        assertNotNull(fetched("https://music.example/a.mpd", headers = own, reach = DashHead.Reach(), client = web(told) { url ->
            when (url) {
                "https://music.example/a.mpd" -> manifest.toByteArray()
                "https://music.example/0.mp4" -> init
                else -> sound(1)
            }
        }))
        val expected = mapOf("https://music.example/a.mpd" to true, "https://music.example/0.mp4" to true, "https://cdn.example/1.mp4" to false, "https://cdn.example/2.mp4" to false)
        assertEquals(expected, told.toMap())
        // Another port, or another scheme, is another place.
        told.clear()
        val port = named("https://music.example:8443/0.mp4", "$number.mp4")
        assertNotNull(fetched("https://music.example/a.mpd", headers = own, reach = DashHead.Reach(), client = web(told) { if (it.endsWith("mpd")) port.toByteArray() else if ("/0" in it) init else sound(1) }))
        assertEquals(false, told.toMap()["https://music.example:8443/0.mp4"])
        assertEquals(true, told.toMap()["https://music.example/1.mp4"])
    }

    @Test
    fun `sent on elsewhere, a request leaves the headers behind, and is held to the same addresses`() {
        val told = CopyOnWriteArrayList<Pair<String, Boolean>>()
        fun fetching(moved: String) = fetched("https://music.example/a.mpd", headers = own, reach = DashHead.Reach(), client = web(told) { url ->
            when (url) {
                "https://music.example/a.mpd" -> named("0.mp4", "$number.mp4").toByteArray()
                "https://music.example/0.mp4" -> init
                "https://music.example/1.mp4" -> moved
                "https://music.example/round" -> "/round"
                else -> sound(1)
            }
        })
        assertNotNull(fetching("https://cdn.example/one"))
        assertEquals(true, told.toMap()["https://music.example/1.mp4"])
        assertEquals(false, told.toMap()["https://cdn.example/one"])
        assertNotNull("within the place itself", fetching("/one"))
        assertEquals(true, told.toMap()["https://music.example/one"])
        for (to in listOf("http://music.example/one", "https://127.0.0.1/one", "https://192.168.0.1/one", "file:///one")) {
            told.clear()
            assertNull(to, fetching(to))
            assertFalse(to, to in told.toMap())
        }
        assertNull("without end", fetching("/round"))
    }

    /** [use]s the address of [manifest] as the app would have saved it. */
    private fun <T> saved(manifest: String, use: (String) -> T): T {
        val cache = Files.createTempDirectory("dash-head").toFile()
        try {
            LosslessManifests.install(cache)
            val file = java.io.File(cache, "lossless-manifests").apply { mkdirs() }.resolve("tidal-1.mpd").apply { writeText(manifest) }
            return use(file.toURI().toString())
        } finally {
            LosslessStore.manifestFile = { _, _ -> null }
            cache.deleteRecursively()
        }
    }

    @Test
    fun `a manifest the app saved has no place of its own, so the headers go nowhere`() {
        val told = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val web = web(told) { if ("/0" in it) init else sound(1) }
        assertNotNull(saved(named("https://cdn.example/0.mp4", "https://cdn.example/$number.mp4")) { fetched(it, headers = own, reach = DashHead.Reach(), client = web) })
        assertEquals(listOf(false, false, false), told.map { it.second })
        told.clear()
        assertNull(saved(named("https://127.0.0.1/0.mp4", "https://cdn.example/$number.mp4")) { fetched(it, reach = DashHead.Reach(), client = web) })
        assertEquals(0, told.size)
    }

    @Test
    fun `a name that turns out to be this phone's or its network's is not asked either`() {
        song(3)
        val named = client.newBuilder().dns(object : Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1"))
        }).build()
        val at = "http://cdn.example:${server.port}/a/"
        fun fetching(nearby: Boolean) = saved(named("${at}0.mp4", "$at$number.mp4")) { fetched(it, client = named, reach = DashHead.Reach(setOf("http"), nearby)) }
        assertNull(fetching(nearby = false))
        assertEquals(emptyList<String>(), asked.toList())
        assertNotNull("but for that it would be", fetching(nearby = true))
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
        val work = launch(Dispatchers.IO) { DashHead.fetch(manifest, emptyMap(), 1_000_000, { true }, client, here) }
        assertTrue(hanging.await(5, TimeUnit.SECONDS))
        withTimeout(1_000) { work.cancelAndJoin() }
        assertEquals("nothing fetched for nobody", 5, asked.size)
        withTimeout(1_000) { while (client.dispatcher.runningCallsCount() > 0) kotlinx.coroutines.delay(10) }
    }

    @Test
    fun `a party that begins breaks the requests under way off at once, and they come to nothing`() = runBlocking {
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
        val party = MutableStateFlow(false)
        val work = async(Dispatchers.IO) { SourceDelta.outsideParty(party) { DashHead.fetch(manifest, emptyMap(), 1_000_000, { true }, client, here) } }
        assertTrue(hanging.await(5, TimeUnit.SECONDS))
        assertTrue(work.isActive)
        party.value = true
        assertNull(withTimeout(1_000) { work.await() })
        withTimeout(1_000) { while (client.dispatcher.runningCallsCount() > 0) kotlinx.coroutines.delay(10) }
        assertEquals("nothing more is asked for", 5, asked.size)
        assertFalse("its asker goes on", work.isCancelled)
        instead = { null }
        assertNotNull(SourceDelta.outsideParty(MutableStateFlow(false)) { DashHead.fetch(manifest, emptyMap(), 1_000_000, { true }, client, here) })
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
