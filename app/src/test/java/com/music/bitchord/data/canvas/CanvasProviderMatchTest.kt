package com.music.bitchord.data.canvas

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * KO: how the providers pick a row before [CanvasArtwork.matches] sees it. The
 * Apple cases mirror Desktop's `motion.test.ts`. A row dropped here never
 * reaches the final check, so both have to read a name the same way.
 */
class CanvasProviderMatchTest {

    private fun hit(name: String, artist: String, album: String = ""): JsonObject = buildJsonObject {
        putJsonObject("attributes") {
            put("name", name)
            put("artistName", artist)
            put("albumName", album)
        }
    }

    private fun score(hit: JsonObject, title: String, artist: String, album: String? = null, albumIsSelf: Boolean = false) =
        AppleMusicCanvas.score(hit, title, artist, album, albumIsSelf)

    private fun ranked(hits: List<JsonObject>, title: String, artist: String, album: String? = null, albumIsSelf: Boolean = false) =
        hits.mapNotNull { hit -> score(hit, title, artist, album, albumIsSelf)?.let { it to hit } }
            .filter { it.first >= AppleMusicCanvas.MIN_SCORE }
            .sortedByDescending { it.first }
            .map { it.second }

    @Test
    fun `Apple ranks the exact hit first and drops another artist and compilations`() {
        val hits = listOf(
            hit("Lavender Haze", "Taylor Swift", "Midnights"),
            hit("Anti-Hero", "Taylor Swift", "Midnights"),
            hit("Anti-Hero", "Somebody Else", "Midnights"),
            hit("Anti-Hero", "Taylor Swift", "Today's Hits"),
        )
        assertEquals(listOf(hits[1], hits[0]), ranked(hits, "Anti-Hero", "Taylor Swift", "Midnights"))
    }

    @Test
    fun `Apple prefers the plain album over a longer edition`() {
        val plain = hit("Midnights", "Taylor Swift")
        val longer = hit("Midnights (The Til Dawn Edition)", "Taylor Swift")
        assertEquals(plain, ranked(listOf(longer, plain), "Midnights", "Taylor Swift", "Midnights", albumIsSelf = true).first())
    }

    @Test
    fun `Apple reads a translated title or album as the same one, not a partial one`() {
        val english = hit("Through the Night", "IU")
        assertEquals(25, score(english, "밤편지 (Through the Night)", "아이유(IU)"))
        assertEquals(25, score(hit("밤편지", "아이유"), "밤편지 (Through the Night)", "아이유(IU)"))

        val onAlbum = hit("내 손을 잡아", "IU", "최고의 사랑")
        assertEquals(45, score(onAlbum, "내 손을 잡아", "IU", "최고의 사랑 (The Greatest Love)"))
    }

    @Test
    fun `Apple puts a single's own name behind the exact album and ahead of a partial one`() {
        assertEquals(45, score(hit("Lemon", "Kenshi Yonezu", "Lemon"), "Lemon", "Kenshi Yonezu", "Lemon"))
        assertEquals(40, score(hit("Lemon", "Kenshi Yonezu", "Lemon - Single"), "Lemon", "Kenshi Yonezu", "Lemon"))
        assertEquals(35, score(hit("Lemon", "Kenshi Yonezu", "Lemon Tree - Single"), "Lemon", "Kenshi Yonezu", "Lemon"))
        assertNull(score(hit("Lemon", "Kenshi Yonezu", "Lemon Essentials - EP"), "Lemon", "Kenshi Yonezu", "Lemon"))
    }

    @Test
    fun `Apple keeps only the Korean song that was asked for`() {
        val right = hit("밤편지", "IU")
        assertEquals(listOf(right), ranked(listOf(hit("겨울잠", "IU"), right), "밤편지", "IU"))
        assertNull(score(hit("밤편지", "태연"), "밤편지", "아이유"))
    }

    @Test
    fun `Apple gives a name made of symbols no credit for being part of another`() {
        assertTrue(ranked(listOf(hit("?", "X")), "Love", "X").isEmpty())
        assertTrue(ranked(listOf(hit("Love", "X")), "?", "X").isEmpty())
        assertEquals(score(hit("Love", "X"), "Love", "X", "Hate"), score(hit("Love", "X", "="), "Love", "X", "Hate"))
        assertEquals(1, ranked(listOf(hit("?", "X")), "?", "X").size)
    }

    // ---- Community index -------------------------------------------------

    private fun field(name: String) = CommunityCanvas::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun publish(vararg rows: Triple<String, String, String>) {
        val entry = Class.forName("com.music.bitchord.data.canvas.CommunityCanvas\$Entry")
            .declaredConstructors.single { it.parameterCount == 4 }.apply { isAccessible = true }
        field("entries").set(null, rows.map { (song, artist, album) -> entry.newInstance(song, artist, album, "https://cdn.example/$song.mp4") })
        field("fetchedAtMs").setLong(null, System.currentTimeMillis())
    }

    @After
    fun forgetCommunityIndex() {
        field("entries").set(null, emptyList<Any>())
        field("fetchedAtMs").setLong(null, 0L)
    }

    @Test
    fun `the community index is read in every script`() {
        publish(
            Triple("겨울잠", "IU", ""),
            Triple("밤편지", "아이유", "Palette"),
            Triple("Blueming", "IU", ""),
        )
        val native = CommunityCanvas.search("밤편지", "아이유(IU)", null)
        assertEquals("밤편지", native?.title)
        assertTrue(native!!.matches("밤편지", "아이유(IU)", null))
        assertEquals("Blueming", CommunityCanvas.search("Blueming", "아이유(IU)", null)?.title)
        assertNull(CommunityCanvas.search("팔레트", "아이유", null))
        assertNull(CommunityCanvas.search("겨울잠", "태연", null))
        assertNotNull(CommunityCanvas.searchAlbum("Palette", "아이유"))
    }

    @Test
    fun `the community index reads a single's album as the one without its kind`() {
        publish(Triple("밤편지", "아이유", "밤편지 - Single"))
        assertNotNull(CommunityCanvas.search("밤편지", "아이유", "밤편지"))
        assertNotNull(CommunityCanvas.searchAlbum("밤편지", "아이유"))
        assertNull(CommunityCanvas.search("밤편지", "아이유", "Palette"))
        assertNull(CommunityCanvas.searchAlbum("Palette", "아이유"))
        assertNull(CommunityCanvas.searchAlbum("밤편지", "태연"))
    }
}
