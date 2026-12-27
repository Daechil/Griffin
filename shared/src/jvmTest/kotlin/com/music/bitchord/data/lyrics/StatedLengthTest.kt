package com.music.bitchord.data.lyrics

import com.music.bitchord.data.lyrics.sync.LyricsFit
import com.music.bitchord.data.lyrics.sync.LyricsFit.Cut
import com.music.bitchord.data.lyrics.sync.LyricsFit.Fit
import com.music.bitchord.data.lyrics.sync.LyricsSyncStats
import kotlinx.coroutines.runBlocking
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The length a provider states for its words' cut: carried to the answer, and held against the song's. */
class StatedLengthTest {

    private val song = 200_000L

    // ---- The steps -----------------------------------------------------------------

    private fun fit(seconds: Double?, exactly: Boolean = false, byRecording: Boolean = false, durationMs: Long = song) =
        LyricsFit.lengthFit(durationMs, seconds, exactly, byRecording)

    @Test
    fun `up to 3 s apart is right, whatever the names`() {
        for (seconds in listOf(197.0, 200.0, 203.0)) assertEquals(Fit.RIGHT, fit(seconds))
        assertEquals(Fit.SUSPECT, fit(203.001))
        assertEquals(Fit.SUSPECT, fit(196.999))
    }

    @Test
    fun `up to 6 s apart is right only for the very same names`() {
        assertEquals(Fit.RIGHT, fit(206.0, exactly = true))
        assertEquals(Fit.SUSPECT, fit(206.0))
        assertEquals(Fit.SUSPECT, fit(206.001, exactly = true))
    }

    @Test
    fun `up to 10 s apart is doubted, further is another recording`() {
        assertEquals(Fit.SUSPECT, fit(210.0, exactly = true))
        assertEquals(Fit.SUSPECT, fit(190.0))
        assertEquals(Fit.WRONG, fit(210.001, exactly = true))
        assertEquals(Fit.WRONG, fit(189.999))
    }

    @Test
    fun `asked by its recording, a far length is doubted and never dropped`() {
        assertEquals(Fit.SUSPECT, fit(260.0, byRecording = true))
        assertEquals(Fit.SUSPECT, fit(204.0, byRecording = true))
        assertEquals(Fit.RIGHT, fit(203.0, byRecording = true))
    }

    @Test
    fun `a length nobody knows says nothing`() {
        for (seconds in listOf(null, 0.0, -1.0)) assertEquals(Fit.RIGHT, fit(seconds))
        assertEquals(Fit.RIGHT, fit(260.0, durationMs = 0L))
    }

    private fun held(cut: Cut?, source: LyricsSource = LyricsSource.LRCLIB, lines: List<LyricLine> = listOf(LyricLine(1_000L, "a"), LyricLine(150_000L, "b"))) =
        LyricsFit.held(LyricsRepository.Result(source, lines), song, "Song", "Singer", cut)

    @Test
    fun `an answer is held to its cut, by the names it was filed under`() {
        assertEquals(false, held(Cut(205.0, "SONG", "singer"))?.timingSuspect)
        assertEquals(true, held(Cut(205.0, "Song (Remastered)", "Singer"))?.timingSuspect)
        assertEquals(true, held(Cut(205.0, "Song", "Singer, Another"))?.timingSuspect)
        assertEquals(true, held(Cut(205.0))?.timingSuspect)
        assertNull(held(Cut(211.0, "Song", "Singer")))
        assertEquals(true, held(Cut(211.0, "Song", "Singer", byRecording = true))?.timingSuspect)
        assertEquals(false, held(null)?.timingSuspect)
    }

    @Test
    fun `the playing video's own words are not held to a length, and plain ones have no times to doubt`() {
        for (source in listOf(LyricsSource.YOUTUBE_TRANSCRIPT, LyricsSource.YOUTUBE_MUSIC)) assertEquals(false, held(Cut(260.0), source)?.timingSuspect)
        assertEquals(false, held(Cut(205.0), lines = listOf(LyricLine(0L, "a"), LyricLine(0L, "b")))?.timingSuspect)
    }

    @Test
    fun `words that run past the song are still doubted when their stated length is right`() =
        assertEquals(true, held(Cut(200.0, "Song", "Singer"), lines = listOf(LyricLine(1_000L, "a"), LyricLine(260_000L, "b")))?.timingSuspect)

    @Test
    fun `the length goes with the lines to the screen, doubted or not`() {
        val right = held(Cut(201.5))!!
        assertEquals(201.5, LyricsFit.statedSeconds(right.lines))
        assertEquals(201.5, LyricsSyncStats.of(null, LyricsFit.forDisplay(right).lines, song, 0).statedSeconds)
        val doubted = held(Cut(205.0))!!
        assertEquals(205.0, LyricsSyncStats.of(null, LyricsFit.forDisplay(doubted).lines, song, 0).statedSeconds)
        assertEquals(205.0, LyricsSyncStats.of(null, LyricsFit.asPicked(doubted).lines, song, 0).statedSeconds)
        assertNull(LyricsSyncStats.of(null, listOf(LyricLine(1_000L, "a")), song, 0).statedSeconds)
    }

    // ---- What each provider hands on -------------------------------------------------

    private var web: FakeLyricsWeb? = null

    @AfterTest
    fun close() = web?.close() ?: Unit

    private fun serve(answer: (okhttp3.HttpUrl) -> String?): FakeLyricsWeb {
        web?.close() // first: it puts back the client it found
        return FakeLyricsWeb(answer).also { web = it }
    }

    private fun document(body: String = "", lastAt: Int = 190) =
        """<tt xmlns="http://www.w3.org/ns/ttml"><body$body><div><p begin="10.000s" end="11.000s">a</p><p begin="$lastAt.000s" end="${lastAt + 1}.000s">b</p></div></body></tt>"""

    private fun biniHit(duration: String?, isrc: String = "USAAA0000101", title: String = "Song") =
        """{"results":[{"track_name":"$title","artist_name":"Singer","duration":$duration,"isrc":"$isrc","lyricsUrl":"https://docs.test/$isrc.ttml"}]}"""

    private fun biniCut(duration: String?, body: String = "", isrc: String? = null): Cut? = runBlocking {
        serve { url -> if (url.host == "docs.test") document(body) else biniHit(duration) }
        LyricsFit.cutOf(BiniLyrics.lyrics("Song", "Singer", song, isrc = isrc)!!.lines)
    }

    @Test
    fun `BiniLyrics hands on its hit's length, in seconds, or else its document's`() {
        assertEquals(Cut(201.0, "Song", "Singer"), biniCut("201"))
        assertEquals(Cut(201.0, "Song", "Singer"), biniCut("201000"))
        assertEquals(Cut(202.5, "Song", "Singer"), biniCut("null", """ dur="3:22.500""""))
        assertEquals(Cut(201.0, "Song", "Singer", byRecording = true), biniCut("201", isrc = "USAAA0000101"))
        assertNull(biniCut("null"))
    }

    private fun lrcRedCut(duration: String?, body: String = "", isrc: String? = null): Cut? = runBlocking {
        serve { url -> if (url.encodedPath.startsWith("/s/")) document(body) else """{"hits":[{"isrc":"USAAA0000102","title":"Song","artist":"Singer","duration":$duration}]}""" }
        LyricsFit.cutOf(LrcRed.lyrics("Song", "Singer", song, isrc)!!)
    }

    @Test
    fun `lrc_red hands on its hit's length, or its document's when asked by recording`() {
        assertEquals(Cut(204.4, "Song", "Singer"), lrcRedCut("204.4"))
        assertEquals(Cut(202.5, "Song", "Singer"), lrcRedCut("null", """ dur="202.5s""""))
        assertEquals(Cut(260.0, byRecording = true), lrcRedCut("204.4", """ dur="4:20"""", isrc = "USAAA0000103"))
        assertNull(lrcRedCut("null"))
        assertNull(lrcRedCut("204.4", isrc = "USAAA0000103"))
    }

    private val lrc = "[00:10.00]a\\n[03:10.00]b"

    private fun lrcLibCut(exact: String?, search: String?): Cut? = runBlocking {
        LyricsFit.cutOf(LrcLib.lyrics("Song", "Singer", song) { url -> if ("/api/get" in url) exact else search }!!)
    }

    @Test
    fun `LRCLIB hands on its entry's length, found exactly or by searching`() {
        fun entry(duration: String) = """{"trackName":"Song","artistName":"Singer","duration":$duration,"syncedLyrics":"$lrc"}"""
        assertEquals(Cut(201.0, "Song", "Singer"), lrcLibCut(entry("201.0"), null))
        assertEquals(Cut(208.0, "Song", "Singer"), lrcLibCut(null, "[${entry("209.0")},${entry("208.0")}]"))
        assertNull(lrcLibCut(entry("null"), null))
        assertNull(lrcLibCut("""{"syncedLyrics":"$lrc"}""", null))
    }

    private fun kuGouCut(duration: String, songMs: Long = song): Cut? = runBlocking {
        val words = Base64.getEncoder().encodeToString("[00:10.00]a\n[03:10.00]b".toByteArray())
        serve { url ->
            when (url.encodedPath) {
                "/search" -> """{"candidates":[{"id":"1","accesskey":"k","song":"<em>Song</em>","singer":"Singer","duration":$duration}]}"""
                "/download" -> """{"content":"$words"}"""
                else -> null
            }
        }
        LyricsFit.cutOf(KuGou.lyrics("Song", "Singer", songMs)!!)
    }

    @Test
    fun `KuGou hands on its candidate's length`() {
        assertEquals(Cut(207.0, "Song", "Singer"), kuGouCut("207000"))
        assertNull(kuGouCut("null"))
        assertNull(kuGouCut("0"))
    }

    @Test
    fun `KuGou's length is in milliseconds however short the song`() {
        for (ms in listOf(8_000L, 10_000L)) {
            val cut = kuGouCut("$ms", songMs = ms)
            assertEquals(Cut(ms / 1_000.0, "Song", "Singer"), cut)
            assertEquals(Fit.RIGHT, LyricsFit.lengthFit(ms, cut?.seconds))
        }
    }

    // ---- Whole lookups ----------------------------------------------------------------

    private var made = 0

    private fun lookup(sources: Set<LyricsSource>, isrc: String? = null, id: String = "stated-${System.nanoTime()}-${made++}") =
        runBlocking { LyricsRepository.lyrics(id, "Song", "Singer", song, sources = sources, isrc = isrc) }

    @Test
    fun `a document of another length is doubted when the recording was named, and right at the same length`() {
        serve { url -> if (url.encodedPath.startsWith("/s/")) document(""" dur="4:20.000"""") else null }
        assertEquals(true, lookup(setOf(LyricsSource.LRC_RED), isrc = "USAAA0000104")?.timingSuspect)
        serve { url -> if (url.encodedPath.startsWith("/s/")) document(""" dur="3:21.000"""") else null }
        val right = lookup(setOf(LyricsSource.LRC_RED), isrc = "USAAA0000104")
        assertEquals(false, right?.timingSuspect)
        assertEquals(201.0, LyricsFit.statedSeconds(right!!.lines))
    }

    @Test
    fun `a named search's document of another length is no answer at all`() {
        serve { url ->
            when (url.host) {
                "docs.test" -> document(""" dur="4:20.000"""")
                "lyrics-api.binimum.org" -> biniHit("null")
                else -> null
            }
        }
        assertNull(lookup(setOf(LyricsSource.BINI_LYRICS)))
    }

    @Test
    fun `KuGou's words 7 s off are doubted, and give way to right ones`() {
        val words = Base64.getEncoder().encodeToString("[00:10.00]a\n[03:10.00]b".toByteArray())
        val sources = setOf(LyricsSource.KUGOU, LyricsSource.UNISON)
        fun serving(unison: String?) = serve { url ->
            when {
                url.host == "unison.boidu.dev" -> unison
                url.encodedPath == "/search" -> """{"candidates":[{"id":"1","accesskey":"k","song":"Song","singer":"Singer","duration":207000}]}"""
                url.encodedPath == "/download" -> """{"content":"$words"}"""
                else -> null
            }
        }
        serving(null)
        assertEquals(true, lookup(sources)?.timingSuspect)
        serving("""{"success":true,"data":{"lyrics":"$lrc","format":"lrc","syncType":"linesync"}}""")
        val right = lookup(sources)
        assertEquals(LyricsSource.UNISON to false, right?.source to right?.timingSuspect)
    }

    /** Whether a second lookup of the track names the recording the first one found. */
    private fun remembers(duration: String, title: String = "Song", words: String = document()): Boolean {
        val web = serve { url -> if (url.host == "docs.test") words else if (url.host == "lyrics-api.binimum.org") biniHit(duration, "USAAA0000105", title) else null }
        val id = "stated-${System.nanoTime()}-${made++}"
        assertNotNull(lookup(setOf(LyricsSource.BINI_LYRICS), id = id))
        web.asked.clear()
        lookup(setOf(LyricsSource.BINI_LYRICS), id = id)
        return web.asked.any { it.queryParameter("isrc") != null }
    }

    @Test
    fun `a recording of doubtful length is not remembered nor handed on`() {
        assertTrue(remembers("202"))
        assertTrue(remembers("205")) // the very same names
        assertFalse(remembers("205", title = "Song (Remastered)"))
        assertFalse(remembers("208"))
        val web = serve { url -> if (url.host == "docs.test") document() else if (url.host == "lyrics-api.binimum.org") biniHit("208", "USAAA0000106") else null }
        lookup(setOf(LyricsSource.BINI_LYRICS, LyricsSource.LRC_RED))
        assertTrue(web.asked.none { it.host == "lrc.red" && "USAAA0000106" in it.encodedPath })
    }

    @Test
    fun `a recording whose words break off as it starts is not remembered nor handed on`() {
        val broken = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="0.000s" end="0.280s">a</p><p begin="0.280s" end="0.371s">b</p></div></body></tt>"""
        assertFalse(remembers("201", words = broken))
        val web = serve { url -> if (url.host == "docs.test") broken else if (url.host == "lyrics-api.binimum.org") biniHit("201", "USAAA0000107") else null }
        lookup(setOf(LyricsSource.BINI_LYRICS, LyricsSource.LRC_RED))
        assertTrue(web.asked.none { it.host == "lrc.red" && "USAAA0000107" in it.encodedPath })
    }
}
