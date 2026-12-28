package com.music.bitchord.data.lyrics

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Whole lookups against made-up servers: what doubtful times do to the choice, the retry and the recording. */
class LyricsDoubtTest {

    private var web: FakeLyricsWeb? = null

    @AfterTest
    fun close() = web?.close() ?: Unit

    private fun serve(answer: (okhttp3.HttpUrl) -> String?) = FakeLyricsWeb(answer).also { web = it }

    private var made = 0

    /** Never 11 characters, so no lookup here asks YouTube for the video's English name. */
    private fun newId() = "doubt-${System.nanoTime()}-${made++}"

    private fun bini(vararg hits: String) = """{"total":${hits.size},"results":[${hits.joinToString(",")}]}"""

    private fun hit(isrc: String, duration: Int?, title: String = "Song", artist: String = "Singer") =
        """{"track_name":"$title","artist_name":"$artist","duration":$duration,"isrc":"$isrc","lyricsUrl":"https://docs.test/$isrc.ttml"}"""

    /** Unison's answer. LRCLIB is left out of these: it does not go through the client that is swapped. */
    private fun lrc(text: String) = """{"success":true,"data":{"lyrics":"$text","format":"lrc","syncType":"linesync"}}"""

    private suspend fun lookup(id: String, sources: Set<LyricsSource>, durationMs: Long = 200_000L, title: String = "Song") =
        LyricsRepository.lyrics(id, title, "Singer", durationMs, sources = sources)

    private val apple = setOf(LyricsSource.LRC_RED, LyricsSource.BINI_LYRICS)

    // ---- The order ---------------------------------------------------------------

    @Test
    fun `right lyrics lower down are taken before doubtful ones`() = runBlocking {
        serve { url ->
            when (url.host) {
                "lyrics-api.binimum.org" -> bini(hit("USAAA0000001", 200))
                "docs.test" -> ttml(10, 260)
                "unison.boidu.dev" -> lrc("[00:10.00] ten\\n[01:00.00] sixty")
                else -> null
            }
        }
        val found = lookup(newId(), setOf(LyricsSource.BINI_LYRICS, LyricsSource.UNISON))
        assertEquals(LyricsSource.UNISON, found?.source)
        assertEquals(false, found?.timingSuspect)
    }

    @Test
    fun `doubtful lyrics alone are still an answer, with their times`() = runBlocking {
        serve { url ->
            when (url.host) {
                "lyrics-api.binimum.org" -> bini(hit("USAAA0000002", 200))
                "docs.test" -> ttml(10, 260)
                else -> null
            }
        }
        val told = mutableMapOf<LyricsSource, LyricsRepository.Result?>()
        val found = LyricsRepository.lyrics(
            newId(), "Song", "Singer", 200_000L,
            sources = setOf(LyricsSource.BINI_LYRICS, LyricsSource.UNISON),
            onSourceResult = { source, result -> synchronized(told) { told[source] = result } },
        )
        assertEquals(LyricsSource.BINI_LYRICS, found?.source)
        assertTrue(found!!.timingSuspect)
        assertEquals(260_000L, found.lines.last().timeMs)
        // What the provider list keeps is the same result, times and all.
        assertEquals(found, told[LyricsSource.BINI_LYRICS])
    }

    /** Unison states no length, and has every line 17 s ahead of a document as long as the song. */
    @Test
    fun `what the others' times speak against is marked in the provider list too`() = runBlocking {
        val seconds = (0 until 12).map { 30 + it * 10 }
        serve { url ->
            when (url.host) {
                "lyrics-api.binimum.org" -> bini(hit("USAAA0000020", 200))
                "docs.test" -> ttml(*seconds.toIntArray())
                "unison.boidu.dev" -> lrc(seconds.joinToString("\\n") { "[%02d:%02d.00] line %d".format((it - 17) / 60, (it - 17) % 60, it) })
                else -> null
            }
        }
        val told = java.util.concurrent.CopyOnWriteArrayList<LyricsRepository.Result>()
        val found = LyricsRepository.lyrics(
            newId(), "Song", "Singer", 200_000L,
            sources = setOf(LyricsSource.UNISON, LyricsSource.BINI_LYRICS), order = listOf(LyricsSource.UNISON, LyricsSource.BINI_LYRICS),
            onSourceResult = { _, result -> result?.let(told::add) },
        )
        assertEquals(LyricsSource.BINI_LYRICS to false, found?.source to found?.timingSuspect)
        val unison = told.last { it.source == LyricsSource.UNISON }
        assertTrue(unison.timingSuspect)
        assertEquals(13_000L, unison.lines.first { it.text.isNotBlank() }.timeMs, "its times are kept")
        assertEquals(listOf(false), told.filter { it.source == LyricsSource.BINI_LYRICS }.map { it.timingSuspect })
    }

    @Test
    fun `two lines that end as the song starts are passed over, and marked when they are all there is`() = runBlocking {
        fun serving(unison: String?) = serve { url ->
            when (url.host) {
                "lyrics-api.binimum.org" -> bini(hit("USAAA0000019", 214))
                "docs.test" -> """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="0.000" end="0.280">one</p><p begin="0.280" end="0.371">two</p></div></body></tt>"""
                "unison.boidu.dev" -> unison
                else -> null
            }
        }
        val sources = setOf(LyricsSource.BINI_LYRICS, LyricsSource.UNISON)
        serving(lrc("[00:14.00] one\\n[03:10.00] two"))
        val right = lookup(newId(), sources, 214_000L)
        assertEquals(LyricsSource.UNISON, right?.source)
        assertEquals(false, right?.timingSuspect)
        web?.close()
        serving(null)
        val alone = lookup(newId(), sources, 214_000L)
        assertEquals(LyricsSource.BINI_LYRICS, alone?.source)
        assertEquals(true, alone?.timingSuspect)
    }

    @Test
    fun `pick takes no doubtful answer`() = runBlocking {
        val doubtful = LyricsRepository.Result(LyricsSource.LRC_RED, listOf(LyricLine(1_000L, "a")), timingSuspect = true)
        val plain = LyricsRepository.Result(LyricsSource.GENIUS, listOf(LyricLine(0L, "a")))
        val racing = listOf<Pair<LyricsSource, suspend () -> LyricsRepository.Result?>>(
            LyricsSource.LRC_RED to { doubtful },
            LyricsSource.GENIUS to { plain },
        )
        assertEquals(plain, LyricsRepository.pick(racing, false))
        assertNull(LyricsRepository.pick(racing.take(1), false))
    }

    // ---- The song's other name ------------------------------------------------------

    /** Remembers [english] as the original name of [hangul], as an earlier search would have. */
    private fun <T> knowing(hangul: String, english: String, block: () -> T): T {
        val keep = LyricsTranslation.keepDir
        val names = OriginalNames::class.java.getDeclaredField("entries").apply { isAccessible = true }
        val before = names.get(OriginalNames)
        val folder = Files.createTempDirectory("names").toFile()
        try {
            val key = OriginalNames.key(hangul, "Singer").replace("\u0000", "\\u0000")
            File(folder, "original_names_v1.json").writeText(
                """{"entries":{"$key":{"youtubeChecked":true,"youtubeTitle":"$english","youtubeArtist":"Singer","aiChecked":true,"aiVersion":2}}}""",
            )
            LyricsTranslation.keepDir = folder
            names.set(OriginalNames, null)
            return block()
        } finally {
            LyricsTranslation.keepDir = keep
            names.set(OriginalNames, before)
            folder.deleteRecursively()
        }
    }

    /** Unison, with a last line at the given time for each title. */
    private fun unisonBy(times: Map<String, String>) = serve { url ->
        times[url.queryParameter("song")]?.takeIf { url.host == "unison.boidu.dev" }?.let { lrc("[00:10.00] first\\n[$it] last") }
    }

    private val lineSources = setOf(LyricsSource.UNISON, LyricsSource.BETTER_LYRICS)

    @Test
    fun `only doubtful lyrics under the Korean name, so the original name is searched too`() = knowing("의심노래", "Original Song") {
        runBlocking {
            unisonBy(mapOf("의심노래" to "05:00.00", "Original Song" to "03:00.00"))
            val found = lookup(newId(), lineSources, title = "의심노래")
            assertEquals(180_000L, found?.lines?.last()?.timeMs)
            assertFalse(found!!.timingSuspect)
        }
    }

    @Test
    fun `the first answer stands when the original name brings only doubt again`() = knowing("의심노래둘", "Second Song") {
        runBlocking {
            unisonBy(mapOf("의심노래둘" to "05:00.00", "Second Song" to "06:00.00"))
            val found = lookup(newId(), lineSources, title = "의심노래둘")
            assertEquals(300_000L, found?.lines?.last()?.timeMs)
            assertTrue(found!!.timingSuspect)
        }
    }

    @Test
    fun `right lyrics under the first name are not searched for again`() = knowing("맞는노래", "Right Song") {
        runBlocking {
            val web = unisonBy(mapOf("맞는노래" to "03:00.00", "Right Song" to "02:00.00"))
            assertEquals(180_000L, lookup(newId(), lineSources, title = "맞는노래")?.lines?.last()?.timeMs)
            assertTrue(web.asked.none { it.queryParameter("song") == "Right Song" })
        }
    }

    // ---- The recording ---------------------------------------------------------------

    /** One lookup, then another of the same track: the recording is remembered if the second does not ask for it again. */
    private fun remembers(hit: String, document: String, durationMs: Long): Boolean = runBlocking {
        val web = serve { url ->
            when (url.host) {
                "lyrics-api.binimum.org" -> bini(hit)
                "docs.test" -> document
                else -> null
            }
        }
        val id = newId()
        val bini = setOf(LyricsSource.BINI_LYRICS)
        assertNotNull(lookup(id, bini, durationMs))
        web.asked.clear()
        lookup(id, bini, durationMs)
        web.asked.first { it.host == "lyrics-api.binimum.org" }.queryParameter("isrc") != null
    }

    @Test
    fun `a recording is remembered once its words fit the song`() =
        assertTrue(remembers(hit("USAAA0000003", 200), ttml(10, 190), 200_000L))

    @Test
    fun `the recording of doubtful words is not remembered`() =
        assertFalse(remembers(hit("USAAA0000004", 200), ttml(10, 260), 200_000L))

    @Test
    fun `nor is one found without the song's length`() =
        assertFalse(remembers(hit("USAAA0000005", 200), ttml(10, 190), 0L))

    @Test
    fun `nor is one whose own length nobody stated`() =
        assertFalse(remembers(hit("USAAA0000006", null), ttml(10, 190), 200_000L))

    @Test
    fun `a stated length of 0 is no length either`() {
        assertFalse(remembers(hit("USAAA0000017", 0), ttml(10, 190), 200_000L))
        web?.close()
        assertFalse(lrcRedAskedFor("USAAA0000018", 0, ttml(10, 190)))
    }

    // ---- Handing the answer on --------------------------------------------------------

    @Test
    fun `a lookup that is only part of another is not the track's answer`() = runBlocking {
        serve { null }
        val id = newId()
        assertNull(LyricsRepository.lyrics(id, "Song", "Singer", 200_000L, sources = lineSources, share = false))
        assertNull(LyricsRepository.recent(id))
        lookup(id, lineSources)
        assertNotNull(LyricsRepository.recent(id))
        Unit
    }

    private fun lrcRedAskedFor(isrc: String, duration: Int?, document: String, durationMs: Long = 200_000L): Boolean = runBlocking {
        val web = serve { url ->
            when (url.host) {
                "lyrics-api.binimum.org" -> bini(hit(isrc, duration))
                "docs.test" -> document
                else -> null
            }
        }
        lookup(newId(), apple, durationMs)
        web.asked.any { it.host == "lrc.red" && isrc in it.encodedPath }
    }

    @Test
    fun `another source is asked by the recording only once its words fit the song`() {
        assertTrue(lrcRedAskedFor("USAAA0000007", 200, ttml(10, 190)))
        web?.close()
        assertFalse(lrcRedAskedFor("USAAA0000008", 200, ttml(10, 260)))
        web?.close()
        assertFalse(lrcRedAskedFor("USAAA0000009", null, ttml(10, 190)))
        web?.close()
        assertFalse(lrcRedAskedFor("USAAA0000010", 200, ttml(10, 190), durationMs = 0L))
    }

    @Test
    fun `lengths in milliseconds are ranked as the seconds they are`() = runBlocking {
        // The second is the song's own length; read as seconds, both would be days away and the first would win on a smaller number.
        serve { url -> if (url.host == "lyrics-api.binimum.org") bini(hit("USAAA0000011", 195_000), hit("USAAA0000012", 200_000)) else null }
        assertEquals("USAAA0000012", BiniLyrics.identify("Song", "Singer", 200_000L)?.isrc)
        web?.close()
        // One of each kind: 199 s against 205,000 ms.
        serve { url -> if (url.host == "lyrics-api.binimum.org") bini(hit("USAAA0000013", 205_000), hit("USAAA0000014", 196)) else null }
        assertEquals("USAAA0000014", BiniLyrics.identify("Song", "Singer", 200_000L)?.isrc)
        web?.close()
        serve { url -> if (url.host == "lyrics-api.binimum.org") bini(hit("USAAA0000015", 195), hit("USAAA0000016", 201_000)) else null }
        assertEquals("USAAA0000016", BiniLyrics.identify("Song", "Singer", 200_000L)?.isrc)
    }
}
