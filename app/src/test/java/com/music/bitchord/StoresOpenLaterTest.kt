package com.music.bitchord

import com.music.bitchord.data.OfflinePlaylist
import com.music.bitchord.data.OfflinePlaylists
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.LocalPlaylist
import com.music.bitchord.data.spotify.LocalPlaylistStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A launch doesn't wait for the playlists on the device, and nothing done before they are in costs one. */
class StoresOpenLaterTest {

    private val song = Song(videoId = "new", title = "New", artist = "A", thumbnailUrl = null, localUri = "content://new")

    private val online = song.copy(localUri = null)

    private fun slow(key: String, json: String) = FakePreferences(mapOf(key to json)) { Thread.sleep(SLOW_MS) }

    private fun tookMs(block: () -> Unit): Long {
        val from = System.nanoTime()
        block()
        return (System.nanoTime() - from) / 1_000_000
    }

    private fun untilWritten(prefs: FakePreferences): String {
        val until = System.currentTimeMillis() + 5_000
        while (prefs.writes.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(5)
        Thread.sleep(50)
        return prefs.values.getValue("playlists_json") as String
    }

    @After
    fun tearDown() {
        LocalPlaylistStore.open { FakePreferences() }
        LocalPlaylistStore.initForTest(null)
        OfflinePlaylists.playlists.value.filterNot { it.isLiked }.forEach { OfflinePlaylists.delete(it.browseId) }
        OfflinePlaylists.playlists.value.first().songs.forEach(OfflinePlaylists::toggleLike)
    }

    @Test
    fun `imported playlists are opened without holding up the launch`() {
        val kept = LocalPlaylist("old", "Old", listOf(online))
        val prefs = slow("playlists_json", LocalPlaylistStore.serializePlaylists(listOf(kept)))
        assertTrue(tookMs { LocalPlaylistStore.open { prefs } } < SLOW_MS / 2)
        assertEquals(kept, LocalPlaylistStore.getPlaylist("old"))
    }

    @Test
    fun `an import made before they are in is added to them, not put in their place`() = runBlocking {
        val kept = LocalPlaylist("old", "Old", listOf(online))
        val prefs = slow("playlists_json", LocalPlaylistStore.serializePlaylists(listOf(kept)))
        LocalPlaylistStore.open { prefs }
        val made = LocalPlaylistStore.savePlaylist("Made early", listOf(online))
        LocalPlaylistStore.flushForTest()
        assertEquals(listOf(made, kept), LocalPlaylistStore.playlists.value)
        assertEquals(listOf(made, kept), LocalPlaylistStore.parsePlaylists(untilWritten(prefs)))
    }

    @Test
    fun `offline playlists are opened without holding up the launch`() {
        val kept = OfflinePlaylist("old", "Old", listOf(song))
        val prefs = slow("playlists_json", OfflinePlaylists.serialize(listOf(kept)))
        assertTrue(tookMs { OfflinePlaylists.open { prefs } } < SLOW_MS / 2)
        assertEquals(kept, OfflinePlaylists.get(kept.browseId))
    }

    @Test
    fun `a like made before they are in joins the songs already liked`() {
        val liked = song.copy(videoId = "liked", localUri = "content://liked")
        val prefs = slow(
            "playlists_json",
            OfflinePlaylists.serialize(
                listOf(OfflinePlaylist(OfflinePlaylists.LIKED_ID, "", listOf(liked)), OfflinePlaylist("old", "Old", listOf(song))),
            ),
        )
        OfflinePlaylists.open { prefs }
        assertTrue("not liked yet, so this likes it", OfflinePlaylists.toggleLike(song))
        assertTrue(OfflinePlaylists.isLiked(liked))
        val written = OfflinePlaylists.parse(untilWritten(prefs))
        assertEquals(listOf("liked", "old"), written.map { it.id })
        assertEquals(listOf("content://new", "content://liked"), written.first().songs.map { it.localUri })
    }

    private companion object {
        const val SLOW_MS = 600L
    }
}
