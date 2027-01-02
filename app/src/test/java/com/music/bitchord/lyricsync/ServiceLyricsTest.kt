package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServiceLyricsTest {

    private val lines = listOf(LyricLine(1_000L, "a"), LyricLine(5_000L, "b"), LyricLine(9_000L, "c"))

    @After
    fun resetOffset() {
        AppSettings.lyricsOffsetMs.value = 0
    }

    @Test
    fun `a positive offset turns the notification line that much later`() {
        AppSettings.lyricsOffsetMs.value = 1_000
        assertEquals(0, ServiceLyrics.lineIndexAt("song", lines, 5_000L))
        assertEquals(0, ServiceLyrics.lineIndexAt("song", lines, 5_999L))
        assertEquals(1, ServiceLyrics.lineIndexAt("song", lines, 6_000L))
    }

    @Test
    fun `a negative offset turns it that much earlier`() {
        AppSettings.lyricsOffsetMs.value = -1_000
        assertEquals(0, ServiceLyrics.lineIndexAt("song", lines, 3_999L))
        assertEquals(1, ServiceLyrics.lineIndexAt("song", lines, 4_000L))
    }

    @Test
    fun `plain lyrics have no line being sung, not their last one`() {
        val plain = listOf(LyricLine(0L, "a"), LyricLine(0L, "b"))
        for (position in listOf(0L, 5_000L, 400_000L)) assertEquals(-1, ServiceLyrics.lineIndexAt("song", plain, position))
        // One line at the very start does not make a synced sheet plain.
        assertEquals(0, ServiceLyrics.lineIndexAt("song", listOf(LyricLine(0L, "a"), LyricLine(5_000L, "b")), 1_000L))
    }

    /** The lengths a song started with no internet is looked up by, [playerMs] being the player's once there is some. */
    private fun lengths(durationText: String?, playerMs: Long): List<Long> {
        val asked = mutableListOf<Long>()
        runTest {
            val online = MutableStateFlow(false)
            launch {
                ServiceLyrics.lookUp(online, Song("song", "Song", "Singer", null, durationText), { if (online.value) playerMs else -1L }) {
                    asked += it
                    online.value
                }
            }
            advanceTimeBy(6_000)
            assertEquals(1, asked.size)
            online.value = true
        }
        return asked
    }

    @Test
    fun `a length missing with no internet is the player's once there is some`() {
        assertEquals(listOf(0L, 200_000L), lengths(null, 200_000L))
    }

    @Test
    fun `and the catalogue's while the player has none`() {
        assertEquals(200_000L, lengths("3:20", -1L).last())
    }

    @Test
    fun `without an offset the line turns at its own time, as before`() {
        for (position in 0L..10_000L step 250L) {
            assertEquals(lines.indexOfLast { it.timeMs <= position }, ServiceLyrics.lineIndexAt("song", lines, position))
        }
    }
}
