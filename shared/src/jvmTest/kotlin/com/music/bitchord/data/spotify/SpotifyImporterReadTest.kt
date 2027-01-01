package com.music.bitchord.data.spotify

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** KO: a long public playlist read past the embed page's first 100, or said to be cut short. */
class SpotifyImporterReadTest {

    private fun embed(titles: IntRange, token: String? = "t", episodes: Set<Int> = emptySet()): String {
        val rows = titles.joinToString(",") {
            val kind = if (it in episodes) "episode" else "track"
            """{"uri":"spotify:$kind:$it","title":"T$it","subtitle":"A"}"""
        }
        val session = token?.let { ""","settings":{"session":{"accessToken":"$it"}}""" }.orEmpty()
        return """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{""" +
            """"data":{"entity":{"name":"List","trackList":[$rows]}}$session}}}}</script>"""
    }

    private fun page(titles: IntRange, total: Int): String {
        val rows = titles.joinToString(",") { """{"itemV2":{"data":{"uri":"spotify:track:$it","name":"T$it"}}}""" }
        return """{"data":{"playlistV2":{"content":{"totalCount":$total,"items":[$rows]}}}}"""
    }

    private fun SpotifyImportPlaylist.titles() = tracks.map { it.title }
    private fun names(range: IntRange) = range.map { "T$it" }

    @Test
    fun `a short playlist is whole`() = runBlocking {
        val list = SpotifyImporter.readPlaylist(embed(1..40)) { _, _ -> error("not asked") }
        assertEquals("List", list.title)
        assertEquals(names(1..40), list.titles())
        assertFalse(list.partial)
    }

    @Test
    fun `later pages are added and the list is whole`() = runBlocking {
        val list = SpotifyImporter.readPlaylist(embed(1..100)) { _, offset -> page(offset + 1..minOf(offset + 100, 250), 250) }
        assertEquals(names(1..250), list.titles())
        assertFalse(list.partial)
    }

    @Test
    fun `a playlist of exactly 100 is whole`() = runBlocking {
        assertFalse(SpotifyImporter.readPlaylist(embed(1..100)) { _, _ -> page(IntRange.EMPTY, 100) }.partial)
    }

    @Test
    fun `a refused second page is said to be missing`() = runBlocking {
        val list = SpotifyImporter.readPlaylist(embed(1..100)) { _, _ -> error("HTTP 403") }
        assertEquals(names(1..100), list.titles())
        assertTrue(list.partial)
    }

    @Test
    fun `pages read before one fails are kept`() = runBlocking {
        val list = SpotifyImporter.readPlaylist(embed(1..100)) { _, offset ->
            if (offset == 100) page(101..200, 250) else error("HTTP 429")
        }
        assertEquals(names(1..200), list.titles())
        assertTrue(list.partial)
    }

    @Test
    fun `an answer without the rows, or no token to ask with, is a cut list`() = runBlocking {
        assertTrue(SpotifyImporter.readPlaylist(embed(1..100)) { _, _ -> """{"errors":[]}""" }.partial)
        assertTrue(SpotifyImporter.readPlaylist(embed(1..100)) { _, _ -> page(IntRange.EMPTY, 250) }.partial)
        assertTrue(SpotifyImporter.readPlaylist(embed(1..100, token = null)) { _, _ -> error("not asked") }.partial)
    }

    @Test
    fun `a podcast among the first 100 does not hide the rest`() = runBlocking {
        val list = SpotifyImporter.readPlaylist(embed(1..100, episodes = setOf(7))) { _, offset -> page(offset + 1..120, 120) }
        assertEquals(names(1..120) - "T7", list.titles())
        assertFalse(list.partial)
    }

    @Test
    fun `closing the window while pages are read is not a cut list`() = runBlocking<Unit> {
        assertFailsWith<CancellationException> {
            SpotifyImporter.readPlaylist(embed(1..100)) { _, _ -> throw CancellationException("closed") }
        }
    }
}
