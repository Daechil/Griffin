package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.sync.AutoSync
import com.music.bitchord.data.lyrics.sync.ManualSync
import com.music.bitchord.data.lyrics.sync.SongOffset
import com.music.bitchord.data.lyrics.sync.SongSyncRecord
import com.music.bitchord.data.lyrics.sync.SyncNow
import com.music.bitchord.data.lyrics.sync.SyncOffsets
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SyncStoreTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val folder by lazy { File(temporary.root, "lyrics_sync") }
    private val song = "dQw4w9WgXcQ"
    private val json = Json { encodeDefaults = true }
    private val now = SyncNow(lyricsId = "aaaaaaaaaaaaaaaa")

    /** The app started again: a store with nothing in memory, over the same folder. */
    private fun TestScope.opened(salt: String = "salt") = SyncStore().also {
        it.open(folder, salt, backgroundScope)
        runCurrent()
    }

    private fun files() = folder.listFiles().orEmpty().toList()
    private fun SyncStore.songMs(trackKey: String, at: SyncNow = now) = SyncOffsets.songOffset(record(trackKey), at).songMs

    private fun put(name: String, record: SongSyncRecord) {
        folder.mkdirs()
        File(folder, name).writeText(json.encodeToString(SongSyncRecord.serializer(), record))
    }

    @Test
    fun `a value set by hand is there after a restart, on its own song`() = runTest {
        opened().setManual(song, 1_300, now, setAt = 5L)
        runCurrent()
        val again = opened()
        assertEquals(ManualSync(ms = 1_300, lyricsId = now.lyricsId, setAt = 5L), again.record(song)?.manual)
        assertEquals(1_300, again.songMs(song))
        assertEquals(0, again.songMs("another0001"))
        assertNull(again.record(null))
    }

    @Test
    fun `a value of 0 is kept, and clearing leaves nothing behind`() = runTest {
        opened().setManual(song, 0, now)
        runCurrent()
        val again = opened()
        assertEquals(SongOffset.Source.MANUAL, SyncOffsets.songOffset(again.record(song), now).source)
        again.clearManual(song)
        runCurrent()
        assertNull(again.record(song))
        assertTrue(files().isEmpty())
        assertNull(opened().record(song))
    }

    @Test
    fun `clearing leaves what was measured`() = runTest {
        val auto = AutoSync(900, "yt:$song", now.lyricsId!!, 1, AutoSync.Kind.CONSTANT, AutoSync.State.APPLIED, 1.0, 1L)
        put("a.json", SongSyncRecord(trackKey = song, auto = auto))
        val store = opened()
        store.setManual(song, 200, now)
        assertEquals(auto, store.record(song)?.auto)
        store.clearManual(song)
        assertEquals(SongSyncRecord(trackKey = song, auto = auto), store.record(song))
    }

    @Test
    fun `what is set before the disk answers goes on top of what it held`() = runTest {
        val auto = AutoSync(900, "yt:$song", now.lyricsId!!, 1, AutoSync.Kind.CONSTANT, AutoSync.State.APPLIED, 1.0, 1L)
        opened().setManual(song, 100, now)
        runCurrent()
        val file = files().single()
        file.writeText(Json.encodeToString(SongSyncRecord.serializer(), SongSyncRecord(trackKey = song, auto = auto)))
        val store = SyncStore().also { it.open(folder, "salt", backgroundScope) }
        store.setManual(song, 700, now)
        assertEquals("at once, without waiting for the disk", 700, store.songMs(song))
        runCurrent()
        assertEquals(700, store.songMs(song))
        assertEquals(auto, store.record(song)?.auto)
        assertEquals(store.record(song), opened().record(song))
    }

    @Test
    fun `the oldest songs go past the limit, in memory and on disk`() = runTest {
        val limit = SyncStore.MAX_SONGS
        fun id(n: Int) = "s%010d".format(n)
        val store = opened()
        for (n in 1..limit) store.setManual(id(n), 100, now, setAt = n.toLong())
        // The first is touched again, which makes the second the oldest.
        store.setManual(id(1), 200, now, setAt = limit + 1L)
        store.setManual(id(limit + 1), 100, now, setAt = limit + 2L)
        runCurrent()
        assertEquals(limit, store.records.value.size)
        assertEquals(limit, files().size)
        val again = opened()
        assertEquals(limit, again.records.value.size)
        assertNull(again.record(id(2)))
        assertNotNull(again.record(id(1)))
        assertNotNull(again.record(id(limit + 1)))
    }

    @Test
    fun `files that cannot be read count as no value, and the others still load`() = runTest {
        opened().setManual(song, 1_300, now)
        runCurrent()
        File(folder, "broken.json").writeText("{\"v\":1,\"trackKey\":\"brok")
        File(folder, "empty.json").writeText("")
        put("newer.json", SongSyncRecord(v = 2, trackKey = "newer000001", manual = ManualSync(ms = 500, setAt = 1L)))
        File(folder, "half.json.tmp").writeText("{")
        val again = opened()
        assertEquals(setOf(song), again.records.value.keys)
        assertEquals(0, again.songMs("newer000001"))
        assertTrue("left on disk", File(folder, "newer.json").exists())
    }

    @Test
    fun `a folder that cannot be used leaves every song at 0 and keeps new values until the app closes`() = runTest {
        folder.writeText("a file where the folder should be")
        val store = opened()
        assertEquals(0, store.songMs(song))
        store.setManual(song, 400, now)
        runCurrent()
        assertEquals(400, store.songMs(song))
        assertEquals(0, opened().songMs(song))
    }

    @Test
    fun `a write that fails leaves no half-written file behind`() = runTest {
        val store = opened()
        store.setManual(song, 400, now)
        runCurrent()
        val file = files().single()
        // A folder with something in it stands where the file goes: nothing can be moved over that.
        file.delete()
        File(file, "in the way").mkdirs()
        store.setManual(song, 500, now)
        runCurrent()
        assertEquals(500, store.songMs(song))
        assertEquals(listOf(file.name), files().map { it.name })
    }

    @Test
    fun `the same value again writes nothing`() = runTest {
        val store = opened()
        store.setManual(song, 400, now, setAt = 1L)
        val before = store.record(song)
        store.setManual(song, 400, now, setAt = 2L)
        assertTrue(before === store.record(song))
    }

    @Test
    fun `a file's address never reaches the disk, and its value is found again`() = runTest {
        val address = "content://com.android.externalstorage.documents/tree/primary%3AMusic/Someone%20-%20Something.flac"
        opened().setManual(address, 600, now)
        runCurrent()
        assertEquals(600, opened().songMs(address))
        val kept = files().single()
        assertFalse((kept.name + kept.readText()).contains(Regex("content:|Music|Someone|Something")))
        assertEquals("another install names it otherwise", 0, opened(salt = "other").songMs(address))
    }

    @Test
    fun `only numbers and ids are written`() = runTest {
        opened().setManual(song, 1_300, now, setAt = 5L)
        runCurrent()
        val written = Json.parseToJsonElement(files().single().readText()).jsonObject
        assertEquals(setOf("v", "trackKey", "manual", "autoOff", "rejects", "deltas"), written.keys)
        assertEquals(setOf("ms", "baseMs", "epoch", "lyricsId", "setAt"), written.getValue("manual").jsonObject.keys)
    }

    /** The PC app's cases again, each through the disk: what is kept answers as what was kept. */
    @Test
    fun `the 12 cells hold for records read back from disk`() = runTest {
        // The file calls its song "song1", which is not the length of a YouTube id.
        val text = File("../shared/src/jvmTest/resources/syncOffsets12Cells.fixture.json").readText().replace("song1", song)
        val fixture = Json.parseToJsonElement(text).jsonObject
        val cases = (fixture.getValue("cells").jsonArray + fixture.getValue("rules").jsonArray).map { it.jsonObject }
        assertTrue(cases.size > 40)
        for (case in cases) {
            folder.deleteRecursively()
            folder.mkdirs()
            File(folder, "case.json").writeText(case.getValue("record").toString())
            val store = opened()
            val at = Json.decodeFromJsonElement<SyncNow>(case.getValue("now"))
            val expect = Json.decodeFromJsonElement<SongOffset>(case.getValue("expect"))
            assertEquals(case.getValue("name").toString(), expect, SyncOffsets.songOffset(store.record(song), at))
        }
    }
}
