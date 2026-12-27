package com.music.bitchord.data.lyrics.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

/**
 * The 64 songs automatic sync is tuned on (24) and judged by (40): the PC app's
 * benchmark64.fixture.json, byte for byte, held to the same as there.
 */
class Benchmark64Test {

    @Serializable
    private data class Lyrics(val source: String, val lineTimed: Boolean)

    @Serializable
    private data class Song(
        val no: Int,
        val set: String,
        val category: String,
        val title: String,
        val artist: String,
        val language: String,
        val videoId: String,
        val audioKind: String,
        val youtubeType: String,
        val durationSec: Int,
        val lossless: String,
        val tags: List<String>,
        val lyrics: Lyrics,
        // No default: the field has to be there, empty.
        val expectedMs: Int?,
    )

    @Serializable
    private data class Fixture(val about: String, val songs: List<Song>)

    private val raw = checkNotNull(javaClass.getResource("/benchmark64.fixture.json")).readText()

    // Strict, so nothing but these fields gets in.
    private val songs = Json.decodeFromString(Fixture.serializer(), raw).songs

    private fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().filterNot { it.isWhitespace() }

    @Test
    fun `each kind has its number of songs in both sets`() {
        val planned = mapOf(
            "already_aligned" to (10 to 20),
            "likely_misaligned" to (6 to 10),
            "rap" to (3 to 5),
            "instrumental_heavy" to (2 to 2),
            "music_video" to (3 to 3),
        )
        assertEquals(planned.keys, songs.map { it.category }.toSet())
        for ((category, numbers) in planned) {
            val ofKind = songs.filter { it.category == category }
            assertEquals(category, numbers, ofKind.count { it.set == "tuning" } to ofKind.count { it.set == "pass" })
        }
        assertEquals(24 to 40, songs.count { it.set == "tuning" } to songs.count { it.set == "pass" })
    }

    @Test
    fun `no song, video or artist is there twice`() {
        assertEquals((1..64).toList(), songs.map { it.no })
        assertEquals(64, songs.distinctBy { it.videoId }.size)
        assertEquals(64, songs.distinctBy { plain(it.title) }.size)
        assertEquals(64, songs.distinctBy { plain(it.artist) }.size)
    }

    @Test
    fun `every song says what is needed to play and sort it`() {
        for (song in songs) {
            assertTrue(song.title, Regex("[\\w-]{11}").matches(song.videoId))
            assertTrue(song.title, song.language in setOf("ko", "en", "ja"))
            assertTrue(song.title, song.youtubeType in setOf("ATV", "OMV", "UGC"))
            assertTrue(song.title, song.lossless in setOf("confirmed", "unknown"))
            assertEquals(song.title, "LRCLIB", song.lyrics.source)
            assertTrue(song.title, song.durationSec >= 60)
            assertEquals(song.title, if (song.category == "music_video") "music_video" else "audio", song.audioKind)
        }
    }

    @Test
    fun `together they cover what the plan asks for`() {
        assertEquals(6, songs.count { it.audioKind == "music_video" })
        assertTrue(songs.count { it.lossless == "confirmed" } >= 8)
        assertTrue(songs.count { it.durationSec < 90 } >= 2)
        assertTrue(songs.count { "long_intro" in it.tags } >= 2)
        assertTrue(songs.count { "live" in it.tags || "remaster" in it.tags } >= 2)
        assertTrue(songs.count { it.set == "tuning" && ("quiet_intro" in it.tags || "fading_end" in it.tags) } >= 2)
        assertEquals(setOf("ko", "en", "ja"), songs.map { it.language }.toSet())
    }

    @Test
    fun `no expected value is filled in yet`() {
        for (song in songs) assertNull(song.title, song.expectedMs)
    }

    @Test
    fun `there are no lyrics and no address in the file`() {
        val forbidden = Regex("[\\r\\n]|\\\\n|\\[\\d+:\\d|https?:|token|[A-Z]:\\\\", RegexOption.IGNORE_CASE)
        assertFalse(forbidden.containsMatchIn(raw))
        for (song in songs) for (text in listOf(song.title, song.artist) + song.tags) assertTrue(text, text.length <= 80)
    }
}
