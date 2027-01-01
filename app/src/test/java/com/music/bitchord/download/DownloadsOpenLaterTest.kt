package com.music.bitchord.download

import com.music.bitchord.FakePreferences
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The download record is read behind a launch, and calling a download off doesn't wait for the disk. */
class DownloadsOpenLaterTest {

    private fun tookMs(block: () -> Unit): Long {
        val from = System.nanoTime()
        block()
        return (System.nanoTime() - from) / 1_000_000
    }

    private fun journal(vararg ids: String) =
        DownloadJobCodec.encode(ids.map { PendingDownload(videoId = it, title = it, artist = "A") })

    private fun waiting() = generateSequence { Downloads.takeNext()?.videoId?.also(Downloads::onIdle) }.toList()

    private fun idsIn(journal: Any?) = DownloadJobCodec.decode(journal as? String).map { it.videoId }

    /** Once the writes have stopped. */
    private fun settled(prefs: FakePreferences) {
        var seen = -1
        while (seen != prefs.writes.size) {
            seen = prefs.writes.size
            Thread.sleep(150)
        }
    }

    @After
    fun tearDown() {
        Downloads.open { FakePreferences() }
        runBlocking { Downloads.awaitLoaded() }
        waiting()
    }

    @Test
    fun `the record is read behind the launch, and asking it waits for it`() {
        val prefs = FakePreferences(
            mapOf(
                "downloaded_tracks" to """{"old":"content://7"}""",
                "downloaded_collections" to """{"PL1":{"id":"PL1","title":"Mine","videoIds":["old"]}}""",
            ),
        ) { Thread.sleep(SLOW_MS) }
        assertTrue(tookMs { Downloads.open { prefs } } < SLOW_MS / 2)
        assertEquals(mapOf("old" to "content://7"), Downloads.savedNow)
        assertEquals(setOf("PL1"), Downloads.collectionsNow.keys)
    }

    @Test
    fun `a playlist check that starts first sees every downloaded playlist`() = runBlocking {
        val prefs = FakePreferences(
            mapOf("downloaded_collections" to """{"PL1":{"id":"PL1","title":"Mine","videoIds":["old"]}}"""),
        ) { Thread.sleep(SLOW_MS) }
        Downloads.open { prefs }
        Downloads.awaitLoaded()
        assertEquals(setOf("PL1"), Downloads.collections.value.keys)
    }

    @Test
    fun `a release remembered before the record is in is added to it`() {
        val prefs = FakePreferences(
            mapOf("downloaded_collections" to """{"PL1":{"id":"PL1","title":"Mine","videoIds":["old"]}}"""),
        ) { Thread.sleep(SLOW_MS) }
        Downloads.open { prefs }
        Downloads.rememberCollection(
            DownloadTarget(id = "PL2", title = "New", playlist = true),
            listOf(Song(videoId = "new", title = "New", artist = "A", thumbnailUrl = null)),
        )
        val stored = Json.parseToJsonElement(prefs.values.getValue("downloaded_collections") as String)
        assertEquals(setOf("PL1", "PL2"), (stored as Map<*, *>).keys)
    }

    @Test
    fun `calling off a whole queue returns at once and is written down once it settles`() {
        val ids = Array(40) { "t$it" }
        val prefs = FakePreferences(mapOf(JOBS to journal(*ids, "kept")), diskMs = 30)
        Downloads.open { prefs }
        runBlocking { Downloads.awaitLoaded() }

        val took = tookMs { ids.forEach(Downloads::cancel) }
        assertTrue("$took ms on the main thread", took < 200)
        settled(prefs)
        assertEquals(listOf("kept"), idsIn(prefs.values[JOBS]))
        val journals = prefs.writes.count { JOBS in it.values }
        assertTrue("$journals journals written for one cancel-all", journals <= 5)
        assertTrue(prefs.writes.filter { JOBS in it.values }.none { it.thread === Thread.currentThread() })
    }

    @Test
    fun `a download called off stays off when the app dies right after`() {
        val prefs = FakePreferences(mapOf(JOBS to journal("off", "kept")), diskMs = 500)
        Downloads.open { prefs }
        runBlocking { Downloads.awaitLoaded() }
        Downloads.cancel("off")

        // Before the journal without it is down: what the next launch would read.
        val left = HashMap(prefs.values)
        settled(prefs)
        val next = FakePreferences(left)
        Downloads.open { next }
        runBlocking { Downloads.awaitLoaded() }
        assertEquals(listOf("kept"), waiting())
        assertTrue(Downloads.hasPersistedJobs())
        assertEquals("and the journal is put right", listOf("kept"), idsIn(next.values[JOBS]))
    }

    @Test
    fun `no mark is left behind once the journal is down`() {
        val prefs = FakePreferences(mapOf(JOBS to journal("off")), diskMs = 20)
        Downloads.open { prefs }
        runBlocking { Downloads.awaitLoaded() }
        Downloads.cancel("off")
        settled(prefs)
        assertEquals(emptyList<String>(), idsIn(prefs.values[JOBS]))
        assertFalse(Downloads.hasPersistedJobs())
        assertTrue((prefs.values[CANCELLED] as? Set<*>).isNullOrEmpty())
    }

    private companion object {
        const val SLOW_MS = 600L
        const val JOBS = "pending_download_jobs_v1"
        const val CANCELLED = "download_cancelled_jobs"
    }
}
