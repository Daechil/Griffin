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

    private fun match(title: String, artist: String, vararg hits: JsonObject) =
        Genius.bestMatch(hits.toList(), title, artist)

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
        assertNotNull(match("Palette", "아이유", hit("Palette", "IU")))
        assertNotNull(match("팔레트 (Palette)", "아이유", hit("팔레트 (Palette)", "IU (Ft. G-DRAGON)")))
        assertNotNull(match("Lemon", "米津玄師", hit("Lemon", "Kenshi Yonezu")))
        assertNotNull(match("Idol", "ヨアソビ", hit("Idol", "YOASOBI")))
        assertNotNull(match("Palette", "아이유 (IU)", hit("Palette", "IU")))
    }

    /** Names that can't be compared vouch for nothing, so the title has to be exactly this one. */
    @Test
    fun `an artist in another script is not enough for a title that only resembles this one`() {
        assertNull(match("Palette", "아이유", hit("Palette Town", "IU")))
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
        assertNotNull(match("Palette", "아이유", hit("Palette", "IU (Ft. 지드래곤)")))
    }

    /** A video's channel is often not the artist. */
    @Test
    fun `a title that names its artist is also checked against that one`() {
        val named = Genius.searchAttempts("Doja Cat - Woman", "Some Uploads").filter { it.artist == "Doja Cat" }
        assertEquals(listOf("Woman"), named.map { it.title })
    }
}
