package com.music.bitchord.data.lyrics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** BitChord #2727: whose song a Genius hit is. */
class GeniusMatchTest {

    private fun hit(title: String, artist: String) =
        JsonObject(mapOf("title" to JsonPrimitive(title), "artist_names" to JsonPrimitive(artist)))

    private fun match(title: String, artist: String, vararg hits: JsonObject, english: String? = null) =
        Genius.bestMatch(hits.toList(), title, artist, english)

    @Test
    fun `the same title by another artist is rejected`() {
        assertNull(match("Rainfall", "Robbins Island Music Group", hit("Rainfall", "Stormzy (Ft. Tiana Major9)")))
        assertNull(match("Hello", "Lionel Richie", hit("Hello", "Adele")))
        assertNull(match("좋은 날", "아이유", hit("좋은 날", "박효신")))
    }

    @Test
    fun `another song by the same artist is rejected`() {
        assertNull(match("Hello", "Adele", hit("Skyfall", "Adele")))
    }

    @Test
    fun `a blank title or artist on the hit matches nothing`() {
        assertNull(match("Hello", "Adele", hit("", "Adele")))
        assertNull(match("Hello", "Adele", hit("Hello", "")))
        assertNull(match("Hello", "", hit("", "Adele")))
    }

    @Test
    fun `an artist filed under a name in another script is accepted`() {
        assertNotNull(match("Palette", "아이유", hit("Palette", "IU"), english = "IU"))
        assertNotNull(match("팔레트 (Palette)", "아이유", hit("팔레트 (Palette)", "IU (Ft. G-DRAGON)"), english = "IU"))
        assertNotNull(match("Lemon", "米津玄師", hit("Lemon", "Kenshi Yonezu"), english = "Kenshi Yonezu"))
        assertNotNull(match("Idol", "ヨアソビ", hit("Idol", "YOASOBI"), english = "YOASOBI"))
        assertNotNull(match("Palette", "아이유 (IU)", hit("Palette", "IU")))
        // As Genius itself writes them: both names, so no English one is needed.
        assertNotNull(match("밤편지", "아이유", hit("밤편지 (Through the Night)", "IU (아이유)")))
        assertNotNull(match("Lemon", "Kenshi Yonezu", hit("Lemon", "米津玄師 (Kenshi Yonezu)")))
    }

    /** "Lemon" by N.E.R.D. & Rihanna is what Genius really answers 米津玄師's song with. */
    @Test
    fun `the English name tells another artist's song of the same title apart`() {
        val stranger = hit("Lemon", "N.E.R.D. & Rihanna")
        assertNull(match("Lemon", "米津玄師", stranger, english = "Kenshi Yonezu"))
        assertNull(match("Hello", "아이유", hit("Hello", "Adele"), english = "IU"))
        // Nor does a title in the artist's own script make up for a name that differs.
        assertNull(match("좋은 날", "아이유", hit("좋은 날", "Park Hyo Shin"), english = "IU"))
        val right = hit("Lemon", "Kenshi Yonezu")
        assertEquals(right, match("Lemon", "米津玄師", stranger, right, english = "Kenshi Yonezu"))
    }

    @Test
    fun `without an English name a Latin title says nothing of whose song it is`() {
        assertNull(match("Lemon", "米津玄師", hit("Lemon", "N.E.R.D. & Rihanna")))
        assertNull(match("Lemon", "Kenshi Yonezu", hit("Lemon", "米津玄師")))
        assertNull(match("Hello", "아이유", hit("Hello", "Adele")))
        assertNull(match("Hello", "아이유", hit("Hello", "Adele"), english = ""))
        // What came back as the English name can be the same one again.
        assertNull(match("Hello", "아이유", hit("Hello", "Adele"), english = "아이유"))
    }

    @Test
    fun `without an English name a title in the song's own script still does, unless it is a word or two`() {
        assertNotNull(match("밤편지", "아이유", hit("밤편지", "IU")))
        assertNotNull(match("밤편지", "IU", hit("밤편지", "아이유")))
        assertNotNull(match("打上花火", "米津玄師", hit("打上花火", "DAOKO")))
        assertNull(match("안녕", "폴킴", hit("안녕", "Joy")))
        assertNull(match("花", "藤井風", hit("花", "Orange Range")))
    }

    /** Names that can't be compared vouch for nothing, so the title has to be exactly this one. */
    @Test
    fun `an artist in another script is not enough for a title that only resembles this one`() {
        assertNull(match("팔레트", "아이유", hit("팔레트 타운", "IU")))
        assertNull(match("Lemon", "米津玄師", hit("Lemon Tree", "Fools Garden")))
    }

    @Test
    fun `an English name alongside the Korean one is compared`() {
        assertNull(match("Hello", "아이유 (IU)", hit("Hello", "Adele")))
    }

    @Test
    fun `the right artist written differently is accepted`() {
        assertNotNull(match("Umbrella", "Rihanna", hit("Umbrella", "Rihanna (Ft. JAY-Z)")))
        assertNotNull(match("Perfect Duet", "Ed Sheeran, Beyoncé", hit("Perfect Duet", "Ed Sheeran & Beyonce")))
        assertNotNull(match("The Boxer", "Simon and Garfunkel", hit("The Boxer", "Simon & Garfunkel")))
        assertNotNull(match("99 Problems", "Jay Z", hit("99 Problems", "JAY-Z")))
    }

    @Test
    fun `the right title written differently is accepted`() {
        assertNotNull(match("Don't Stop Me Now", "Queen", hit("Don’t Stop Me Now", "Queen")))
        assertNotNull(match("Don t Stop Me Now", "Queen", hit("Don’t Stop Me Now", "Queen")))
        assertNotNull(match("Hoppipolla", "Sigur Rós", hit("Hoppípolla", "Sigur Rós")))
    }

    @Test
    fun `an unknown artist still matches on the title`() {
        val right = hit("Hello", "Adele")
        assertEquals(right, match("Hello", "", hit("Skyfall", "Adele"), right))
    }

    @Test
    fun `the named artist wins over a stranger in another script`() {
        val right = hit("Lemon", "Kenshi Yonezu (米津玄師)")
        assertEquals(right, match("Lemon", "米津玄師", hit("Lemon", "Someone Else"), right))
    }

    @Test
    fun `a guest in this name's script does not make the artist comparable`() {
        assertNotNull(match("Palette", "아이유", hit("Palette", "IU (Ft. 지드래곤)"), english = "IU"))
        assertNotNull(match("밤편지", "아이유", hit("밤편지", "IU (Ft. 지드래곤)")))
    }

    /** A video's channel is often not the artist. */
    @Test
    fun `a title that names its artist is also checked against that one`() {
        val named = Genius.searchAttempts("Doja Cat - Woman", "Some Uploads").filter { it.artist == "Doja Cat" }
        assertEquals(listOf("Woman"), named.map { it.title })
    }
}
