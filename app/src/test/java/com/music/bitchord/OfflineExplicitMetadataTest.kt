package com.music.bitchord

import android.content.SharedPreferences
import com.music.bitchord.data.OfflinePlaylist
import com.music.bitchord.data.OfflinePlaylists
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.LocalPlaylist
import com.music.bitchord.data.spotify.LocalPlaylistStore
import com.music.bitchord.download.Downloads
import com.music.bitchord.download.SavedSongMetadata
import com.music.bitchord.download.backfillExplicitMetadata
import com.music.bitchord.playback.AudioCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** BitChord #2732: the explicit mark outlives the connection, wherever a song is kept. */
class OfflineExplicitMetadataTest {

    private val createdPlaylists = mutableListOf<String>()

    @Suppress("UNCHECKED_CAST")
    private val records = Downloads::class.java.getDeclaredField("_savedMetadata")
        .apply { isAccessible = true }.get(Downloads) as MutableStateFlow<Map<String, SavedSongMetadata>>
    private val prefs = Downloads::class.java.getDeclaredField("prefs").apply { isAccessible = true }

    @After
    fun tearDown() {
        createdPlaylists.forEach(OfflinePlaylists::delete)
        records.value = emptyMap()
        prefs.set(Downloads, null)
    }

    private fun record(id: String, uri: String, explicit: Boolean?) =
        SavedSongMetadata(videoId = id, title = id, artist = "Artist", uri = uri, isExplicit = explicit)

    private fun song(id: String, explicit: Boolean?, localUri: String? = null) =
        Song(videoId = id, title = id, artist = "Artist", thumbnailUrl = null, localUri = localUri, isExplicit = explicit)

    // ---- Downloads

    @Test
    fun `a download keeps its mark through saving and reading`() {
        for (explicit in listOf(true, false, null)) {
            val read = Json.decodeFromString<SavedSongMetadata>(Json.encodeToString(record("v", "file:///v.flac", explicit)))
            assertEquals(explicit, read.isExplicit)
            assertEquals(explicit, read.toSong().isExplicit)
        }
    }

    @Test
    fun `backfill reaches every id of a shared file and leaves what is known alone`() {
        val existing = mapOf(
            "video" to record("video", "file:///shared.flac", null),
            "audio" to record("audio", "file:///shared.flac", null),
            "known" to record("known", "file:///known.flac", false),
        )
        val rows = listOf(song("audio", true), song("known", true), song("elsewhere", true))
        val updated = backfillExplicitMetadata(existing, rows)!!
        assertEquals(listOf(true, true, false), listOf("video", "audio", "known").map { updated.getValue(it).isExplicit })
        assertNull("nothing left to fill in", backfillExplicitMetadata(updated, rows))
        assertNull("an unknown mark fills in nothing", backfillExplicitMetadata(existing, listOf(song("audio", null))))
    }

    @Test
    fun `backfill is written off the calling thread, and only when something changed`() {
        val disk = FakePreferences()
        prefs.set(Downloads, disk as SharedPreferences)
        records.value = mapOf("audio" to record("audio", "file:///shared.flac", null))

        Downloads.backfillExplicit(listOf(song("audio", true)))
        val until = System.currentTimeMillis() + 5_000
        while (disk.writes.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(5)
        assertEquals(1, disk.writes.size)
        assertNotEquals(Thread.currentThread(), disk.writes.single().thread)
        assertEquals(true, records.value.getValue("audio").isExplicit)

        Downloads.backfillExplicit(listOf(song("audio", true)))
        Thread.sleep(100)
        assertEquals(1, disk.writes.size)
    }

    @Test
    fun `Local Music is told only of the files whose mark is known`() {
        val known = Downloads.savedExplicitByUri(
            mapOf("a" to record("a", "content://1", true), "b" to record("b", "content://2", false), "c" to record("c", "content://3", null)),
        )
        assertEquals(mapOf("content://1" to true, "content://2" to false), known)
    }

    // ---- The song cache

    @Test
    fun `the cache's mark is read back as written, and anything else as unknown`() {
        assertEquals(true, AudioCache.parseExplicitFlag(AudioCache.explicitTag(true, stored = null)))
        assertEquals(false, AudioCache.parseExplicitFlag(AudioCache.explicitTag(false, stored = null)))
        for (raw in listOf(null, "", "true")) assertNull(AudioCache.parseExplicitFlag(raw))
    }

    @Test
    fun `the cache writes no mark it doesn't know or already has`() {
        assertNull(AudioCache.explicitTag(null, stored = null))
        assertNull(AudioCache.explicitTag(true, stored = "0"))
        assertNull(AudioCache.explicitTag(true, stored = "1"))
    }

    // ---- Playlists on the device

    @Test
    fun `an offline playlist keeps its songs' marks, in memory and on disk`() {
        val songs = listOf(song("e", true, "file:///e"), song("c", false, "file:///c"), song("u", null, "file:///u"))
        val made = OfflinePlaylists.create("Mix", songs)
        createdPlaylists += made.browseId
        assertEquals(listOf(true, false, null), made.songs.map { it.isExplicit })
        val read = OfflinePlaylists.parse(OfflinePlaylists.serialize(listOf(made))).single()
        assertEquals(made, read)
    }

    @Test
    fun `an imported playlist keeps its songs' marks on disk`() {
        val kept = LocalPlaylist("p1", "Mix", listOf(song("e", true), song("c", false), song("u", null)))
        assertEquals(listOf(kept), LocalPlaylistStore.parsePlaylists(LocalPlaylistStore.serializePlaylists(listOf(kept))))
    }

    // ---- What v2.3.3 and the betas before this one left behind: no mark, and nothing else lost

    @Test
    fun `a download recorded by v2_3_3 opens without a mark`() {
        val old = Json { ignoreUnknownKeys = true }.decodeFromString<Map<String, SavedSongMetadata>>(
            """{"abc":{"videoId":"abc","title":"Song","artist":"Artist","thumbnailUrl":"https://i/1","durationText":"3:20",""" +
                """"albumName":"Album","uri":"content://media/external/audio/media/7","downloadFormat":"FLAC","dateAddedSeconds":1700000000}}""",
        ).getValue("abc")
        assertNull(old.toSong().isExplicit)
        assertEquals("Album", old.albumName)
        assertEquals(1_700_000_000L, old.toSong().localDateAddedSeconds)
    }

    @Test
    fun `an offline playlist saved by v2_3_3 opens whole`() {
        // As org.json wrote it: slashes escaped, numbers bare.
        val old = """[{"id":"liked","title":"Liked songs","songs":[{"videoId":"abc","title":"곡","artist":"Artist",""" +
            """"thumbnailUrl":"https:\/\/i\/1","localUri":"content:\/\/media\/7","localPath":"\/sdcard\/a.flac",""" +
            """"added":1700000000,"modified":1700000001,"track":3}]},{"id":"p1","title":"Mine","songs":[]}]"""
        val (liked, mine) = OfflinePlaylists.parse(old)
        assertEquals(
            Song(
                videoId = "abc", title = "곡", artist = "Artist", thumbnailUrl = "https://i/1",
                localUri = "content://media/7", localPath = "/sdcard/a.flac",
                localDateAddedSeconds = 1_700_000_000, localDateModifiedSeconds = 1_700_000_001, trackNumber = 3,
            ),
            liked.songs.single(),
        )
        assertEquals(OfflinePlaylist("p1", "Mine", emptyList()), mine)
    }

    @Test
    fun `an imported playlist saved by v2_3_3 opens whole`() {
        val old = """[{"id":"sp_local_1","title":"Mix","songs":[{"videoId":"abc","title":"Song","artist":"Artist","isVideo":false}]}]"""
        val song = LocalPlaylistStore.parsePlaylists(old).single().songs.single()
        assertEquals("abc", song.videoId)
        assertNull(song.isExplicit)
    }

    /** Going back a version: it ignores keys it has no field for, in all three. */
    @Test
    fun `what is added is one key that an older build skips`() {
        val marked = OfflinePlaylists.serialize(listOf(OfflinePlaylist("p", "P", listOf(song("e", true, "file:///e")))))
        val unmarked = OfflinePlaylists.serialize(listOf(OfflinePlaylist("p", "P", listOf(song("e", null, "file:///e")))))
        assertEquals(unmarked, marked.replace(""","explicit":true""", ""))
        assertTrue(marked != unmarked)
    }
}
