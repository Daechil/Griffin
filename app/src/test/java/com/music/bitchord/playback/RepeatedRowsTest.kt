package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.SongSort
import com.music.bitchord.ui.screens.matching
import com.music.bitchord.ui.screens.sortedForDetail
import org.junit.Assert.assertEquals
import org.junit.Test

/** An album, a folder or an imported list holding one song twice, whose rows carry no slot of their own. */
class RepeatedRowsTest {

    private fun song(id: String, title: String = id, slot: String? = null) =
        Song(videoId = id, title = title, artist = "Artist", thumbnailUrl = null, setVideoId = slot)

    private val page = listOf(song("intro"), song("hit"), song("other"), song("hit"), song("outro"))

    /** What the player ends up on when the row at [index] of [shown] is pressed. */
    private fun press(shown: List<Song>, index: Int): Song = RepeatedRows.marked(shown)[index]

    private fun lit(rows: List<Song>, current: Song?): List<Int> = rows.indices.filter(RepeatedRows.playing(rows, current))

    @Test
    fun `the second copy pressed is found again among the list's own rows`() {
        val marked = RepeatedRows.marked(page)
        // As playFrom does, once the rows that can't play are out.
        assertEquals(3, marked.indexOf(marked[3]))
        assertEquals(1, marked.indexOf(marked[1]))
    }

    @Test
    fun `the page snapshot starts at the copy pressed`() {
        assertEquals(3, RepeatedRows.indexIn(page, page, 3))
        assertEquals(1, RepeatedRows.indexIn(page, page, 1))
    }

    @Test
    fun `a search down to the song keeps which copy was pressed`() {
        val found = page.matching("hit").map { it.value }
        assertEquals(3, RepeatedRows.indexIn(page, found, 1))
    }

    @Test
    fun `the service's list keeps both copies and starts at the second`() {
        val rows = RepeatedRows.marked(page)
        val registered = ContextRegistry().register("token", "ALBUM:x", "x", rows)
        assertEquals(page.map { it.videoId }, registered.songs.map { it.videoId })
        assertEquals(3, registered.songs.indexOfFirst { it.contextEntryKey() == rows[3].contextEntryKey() })
    }

    @Test
    fun `the service's list sent back to the page adds no rows to it`() {
        assertEquals(emptyList<Song>(), RepeatedRows.notOn(page, RepeatedRows.marked(page)))
        assertEquals(listOf("next"), RepeatedRows.notOn(page, RepeatedRows.marked(page) + song("next")).map { it.videoId })
    }

    @Test
    fun `only the copy playing is lit, in any order`() {
        assertEquals(listOf(3), lit(page, press(page, 3)))
        assertEquals(listOf(1), lit(page, press(page, 1)))
        val sorted = page.sortedForDetail(SongSort.TITLE_DESC)
        val second = sorted.indexOfLast { it.videoId == "hit" }
        assertEquals(listOf(second), lit(sorted, press(sorted, second)))
        val found = page.matching("hit").map { it.value }
        assertEquals(listOf(1), lit(found, press(found, 1)))
    }

    @Test
    fun `a song played from elsewhere lights its first copy`() {
        assertEquals(listOf(1), lit(page, song("hit")))
        assertEquals(listOf(1), lit(page, song("hit", slot = "a-playlist-slot")))
    }

    @Test
    fun `a YouTube playlist's own slots are left as they are`() {
        val rows = listOf(song("hit", slot = "s1"), song("other", slot = "s2"), song("hit", slot = "s3"))
        assertEquals(rows, RepeatedRows.marked(rows))
        assertEquals(listOf(2), lit(rows, rows[2]))
        assertEquals(2, RepeatedRows.indexIn(rows, rows, 2))
        // Played from elsewhere, nothing says which slot: both, as before.
        assertEquals(listOf(0, 2), lit(rows, song("hit")))
    }

    @Test
    fun `marking twice changes nothing`() {
        val once = RepeatedRows.marked(page + song("hit"))
        assertEquals(once, RepeatedRows.marked(once))
        assertEquals(3, once.filter { it.videoId == "hit" }.map { it.contextEntryKey() }.toSet().size)
    }
}
