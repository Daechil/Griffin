package com.music.bitchord.data.canvas

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.Normalizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Which animated cover belongs to a song, in any script.
 *
 * `coverGolden.json` is a byte-identical copy of
 * `griffin-desktop-v3/app/src/griffin/coverGolden.json`, and the other cases
 * mirror Desktop's `motion.test.ts`, so both apps show and refuse the same covers.
 */
class CanvasMatchTest {

    @Serializable
    private data class Golden(val schemaVersion: Int, val matches: List<Case>)

    @Serializable
    private data class Case(
        val id: String,
        val name: String,
        val wanted: Names,
        val found: Names,
        val expectedMatch: Boolean,
    )

    @Serializable
    private data class Names(val title: String, val artist: String, val album: String?)

    private fun matches(found: Names, wanted: Names): Boolean =
        CanvasArtwork(url = "", title = found.title, artist = found.artist, album = found.album)
            .matches(wanted.title, wanted.artist, wanted.album)

    private fun matches(foundTitle: String, foundArtist: String, wantTitle: String, wantArtist: String): Boolean =
        matches(Names(foundTitle, foundArtist, null), Names(wantTitle, wantArtist, null))

    @Test
    fun `every shared cover case is answered as on the desktop`() {
        val json = assertNotNull(javaClass.getResource("/coverGolden.json")).readText(Charsets.UTF_8)
        val golden = Json.decodeFromString<Golden>(json)
        assertEquals(1, golden.schemaVersion)
        assertEquals(65, golden.matches.size)

        val wrong = golden.matches.filter { matches(it.found, it.wanted) != it.expectedMatch }.map { it.id }
        assertEquals(emptyList(), wrong, "${wrong.size} of ${golden.matches.size} cover cases answered wrongly")
    }

    @Test
    fun `a name keeps its letters in every script`() {
        val cases = mapOf(
            "Мата" to "мата",
            "Мета" to "мета",
            "中島美嘉" to "中島美嘉",
            "माता" to "माता",
            "밤편지 (Through the Night)" to "밤편지 through the night",
            "Beyoncé - CRAZY IN LOVE (feat. JAY-Z)" to "beyonce crazy in love feat jay z",
            "MØ" to "mo",
            "Łódź" to "lodz",
            "\u0130stanbul" to "istanbul",
            "Αγαπώ" to "αγαπω",
            "Song™" to "song",
            "Can\u00B4t Stop" to "can t stop",
            "사랑 \u2764\uFE0F" to "사랑",
            "1\uFE0F\u20E3" to "1",
            "चाँद" to "चांद",
            "نسّم" to "نسم",
            "\uD842\uDFB7 太郎" to "\uD842\uDFB7 太郎",
            "か\u3099き" to "がき",
            Normalizer.normalize("밤편지", Normalizer.Form.NFD) to "밤편지",
            "밤 \u093E편지" to "밤 편지",
            "?" to "",
        )
        for ((raw, expected) in cases) assertEquals(expected, raw.normalizeForMatch(), "for $raw")
        assertNotEquals("かき".normalizeForMatch(), "がき".normalizeForMatch())
    }

    @Test
    fun `a credit is split where a name ends and nowhere else`() {
        val cases = mapOf(
            "Anuv Jain, AP Dhillon" to listOf("anuv jain", "ap dhillon"),
            "Calvin Harris feat. Rihanna" to listOf("calvin harris", "rihanna"),
            "A x B & C" to listOf("a", "b", "c"),
            "소유X정기고" to listOf("소유", "정기고"),
            "林、嵐" to listOf("林", "嵐"),
            "아이유feat.슈가" to listOf("아이유", "슈가"),
            "Lil Nas X" to listOf("lil nas x"),
            "Lil Nas X & Jack Harlow" to listOf("lil nas x", "jack harlow"),
            "Lil Nas X feat. Cardi B" to listOf("lil nas x", "cardi b"),
            "X" to listOf("x"),
            "MC몽" to listOf("mc몽"),
        )
        for ((raw, expected) in cases) assertEquals(expected, splitArtists(raw), "for $raw")
    }

    @Test
    fun `an aside that names a take or an edition is not a translated title`() {
        for (aside in listOf("Remix", "Live", "Inst.", "Vocal. 이스마엘", "Deluxe", "2024 Remaster")) {
            assertFalse(matches("사랑", "IU", "사랑 ($aside)", "IU"), "wanted ($aside)")
            assertFalse(matches("사랑 ($aside)", "IU", "사랑", "IU"), "found ($aside)")
        }
        assertFalse(matches("봄", "IU", "봄 (겨울)", "IU"))
        assertFalse(matches("Love", "IU", "Love (Poem)", "IU"))
    }

    @Test
    fun `each asked artist is found whatever joins the credit`() {
        val title = "This Is What You Came For"
        for (credit in listOf("Calvin Harris feat. Rihanna", "Calvin Harris x Rihanna", "Calvin Harris & Rihanna")) {
            assertTrue(matches(title, credit, title, "Calvin Harris, Rihanna"), credit)
        }
        assertTrue(matches("Some", "소유X정기고", "Some", "정기고"))
        assertTrue(matches("Industry Baby", "Lil Nas X, Jack Harlow", "Industry Baby", "Lil Nas X & Jack Harlow"))
    }

    @Test
    fun `an artist found in part only is refused`() {
        assertFalse(matches("Song", "Malcolm X", "Song", "X"))
        assertFalse(matches("Song", "林 俊杰", "Song", "林"))
        assertFalse(matches("Song", "IU", "Song", "IU, 슈가"))
    }

    @Test
    fun `what a clip does not name is not held against it`() {
        val unnamed = CanvasArtwork(url = "")
        assertTrue(unnamed.matches("밤편지", "아이유", "팔레트"))
        assertTrue(CanvasArtwork(url = "", title = "밤편지", artist = "아이유").matches("밤편지", "아이유", "팔레트"))
        assertTrue(CanvasArtwork(url = "", title = "밤편지", artist = "아이유", album = "팔레트").matches("밤편지", "아이유", null))
    }

    /** The same pairs as Desktop's. */
    @Test
    fun `only a release kind set off by a dash is left out of an album name`() {
        fun same(found: String, wanted: String) = matches(Names("Song", "IU", found), Names("Song", "IU", wanted))
        val kept = listOf(
            "Ｌｅｍｏｎ － Ｓｉｎｇｌｅ" to "Lemon",
            "Lemon\u00A0-\u00A0EP" to "Lemon",
            "Lemon \u2014 Single" to "Lemon",
            "Lemon \u2212 EP" to "Lemon",
            "Lemon -EP" to "Lemon",
            "밤편지 (Through the Night) - Single" to "밤편지 - Single",
            "EP - EP" to "EP",
            "Lemon (Deluxe) - EP" to "Lemon (Deluxe)",
            "Lemon - Single" to "Lemon (Single)",
        )
        val refused = listOf(
            "Lemon-EP" to "Lemon",
            "Lemon EP" to "Lemon",
            "Lemon (Single)" to "Lemon",
            "Lemon - Singles" to "Lemon",
            "Lemon - EP 2" to "Lemon",
            "Lemon - Single - EP" to "Lemon",
            "Lemon (Deluxe) - EP" to "Lemon",
            "Lemon (Live) - Single" to "Lemon",
            "? - Single" to "Single",
            "? - EP" to "! - EP",
            "- EP" to "Lemon",
            "-" to "- Single",
            "Single" to "EP",
        )
        for ((a, b) in kept) assertTrue(same(a, b) && same(b, a), "'$a' is '$b'")
        for ((a, b) in refused) assertFalse(same(a, b) || same(b, a), "'$a' is not '$b'")
    }

    @Test
    fun `a Spotify or Tidal row is held to the same names`() {
        assertTrue(canvasMatches("밤편지", listOf("아이유"), "밤편지", "아이유(IU)"))
        assertTrue(canvasMatches("Through the Night", listOf("IU"), "밤편지 (Through the Night)", "아이유(IU)"))
        assertTrue(canvasMatches("Some", listOf("소유", "정기고"), "Some", "소유X정기고"))
        assertTrue(canvasMatches("September", listOf("Earth, Wind & Fire"), "September", "Earth, Wind & Fire"))
        assertTrue(canvasMatches("Industry Baby", listOf("Lil Nas X", "Jack Harlow"), "Industry Baby", "Lil Nas X & Jack Harlow"))

        assertFalse(canvasMatches("겨울잠", listOf("아이유"), "밤편지", "아이유(IU)"))
        assertFalse(canvasMatches("밤편지 (Inst.)", listOf("아이유"), "밤편지", "아이유"))
        assertFalse(canvasMatches("밤편지", listOf("태연"), "밤편지", "아이유"))
        assertFalse(canvasMatches("?", listOf("X"), "!", "X"))
        // A row that names nobody is passed over: the next one may.
        assertFalse(canvasMatches("밤편지", emptyList(), "밤편지", "아이유"))
        assertFalse(canvasMatches("밤편지", listOf("아이유"), "밤편지", ""))
    }
}
