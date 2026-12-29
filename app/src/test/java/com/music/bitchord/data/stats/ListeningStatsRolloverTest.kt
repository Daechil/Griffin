package com.music.bitchord.data.stats

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.coroutines.CoroutineContext

/**
 * KO: [ListeningStats] reads a month in the background and queues its saves, so
 * a month can end, or an import land, with either still waiting. What was
 * listened to must come through whichever of them runs first.
 */
class ListeningStatsRolloverTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** Holds background work until told to run it, newest first if asked. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(held) { held.addLast(block) }
        }

        fun runAll(newestFirst: Boolean = false) {
            while (true) {
                val next = synchronized(held) {
                    if (newestFirst) held.removeLastOrNull() else held.removeFirstOrNull()
                } ?: return
                next.run()
            }
        }
    }

    private lateinit var directory: File
    private lateinit var store: BucketStore
    private val background = HeldDispatcher()
    private var now = at(2026, 1)

    @Before
    fun setUp() {
        directory = folder.newFolder("listening")
        store = BucketStore(directory)
        ListeningStats.init(directory, background) { now }
    }

    /** The stats outlive this test, and must not go on with its clock or queue. */
    @After
    fun tearDown() = ListeningStats.init(folder.newFolder("after"))

    private fun at(year: Int, month: Int): Long =
        LocalDate.of(year, month, 15).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun play(ms: Long) = ListeningStats.record(
        Song(videoId = "local", title = "Local", artist = "Artist", thumbnailUrl = null),
        ms,
        countsAsPlay = false,
    )

    private fun bucket(key: String, ms: Long) = StoredBucket(
        month = key,
        tracks = listOf(TrackEntry(id = "stored", title = "Stored", artist = "Artist", ms = ms, plays = 1)),
        days = mapOf(1 to ms),
    )

    private fun total(key: String): Long? = store.read(key)?.days?.values?.sum()

    private fun asideOf(key: String) =
        directory.listFiles()!!.filter { it.name.startsWith("$key.json.unreadable-") }

    @Test
    fun theLastSaveOfAMonthSurvivesTheNextOneOpening() {
        store.write("2026-01", bucket("2026-01", 5_000))
        play(1_000)
        background.runAll()

        // Not flushed: only the rollover itself writes these out.
        play(2_000)
        now = at(2026, 2)
        play(300)
        background.runAll()
        ListeningStats.flush()
        background.runAll()

        assertEquals(8_000L, total("2026-01"))
        assertEquals(300L, total("2026-02"))
    }

    @Test
    fun aDamagedMonthThatEndsBeforeItIsReadIsSetAside() = damagedMonthIsSetAside(newestFirst = true)

    @Test
    fun aDamagedMonthThatEndsIsSetAsideWhenTheReadOfItRunsFirst() = damagedMonthIsSetAside(newestFirst = false)

    private fun damagedMonthIsSetAside(newestFirst: Boolean) {
        File(directory, "2026-01.json").writeText("{ truncated")
        play(1_000)
        now = at(2026, 2)
        play(300)

        // Newest first: January is saved before the read of it has run.
        background.runAll(newestFirst)

        assertEquals("{ truncated", asideOf("2026-01").single().readText())
        assertEquals(1_000L, total("2026-01"))
        assertTrue("2026-01" in ListeningStats.unreadableMonths(listOf("2026-01")))
    }

    @Test
    fun aMonthThatEndsBeforeItIsReadIsAddedToWhatWasStored() {
        store.write("2026-01", bucket("2026-01", 5_000))
        play(1_000)
        now = at(2026, 2)
        play(300)

        background.runAll(newestFirst = true)

        assertEquals(6_000L, total("2026-01"))
        assertTrue(asideOf("2026-01").isEmpty())
    }

    @Test
    fun aQueuedSaveIsDroppedByAnImport() {
        play(1_000)
        background.runAll()
        ListeningStats.flush()

        val imported = bucket("2026-01", 9_000_000)
        runBlocking { ListeningStats.importAll(listOf(imported)) }
        background.runAll()

        assertEquals(imported, store.read("2026-01"))
    }

    @Test
    fun aMonthEndedBeforeAnImportIsDroppedByIt() {
        play(1_000)
        now = at(2026, 2)
        play(300)

        val imported = bucket("2026-01", 9_000_000)
        runBlocking { ListeningStats.importAll(listOf(imported)) }
        background.runAll(newestFirst = true)

        assertEquals(imported, store.read("2026-01"))
    }

    @Test
    fun aReadFromBeforeAnImportLeavesTheImportedFolderAlone() {
        play(1_000)

        // More months than are kept, and a copy that opening January would add back in.
        val months = (0L until 40L).map { YearMonth.of(2022, 10).plusMonths(it).toString() }
        runBlocking { ListeningStats.importAll(months.map { bucket(it, 5_000) }) }
        val aside = File(directory, "2026-01.json.unreadable-1")
        aside.writeBytes(BucketMath.canonicalBytes(bucket("2026-01", 700)))
        background.runAll()

        assertEquals(months, store.months().map { it.toString() })
        assertEquals(5_000L, total("2026-01"))
        assertTrue(aside.exists())
    }

    @Test
    fun listeningGoesOnFromTheImportedMonth() {
        play(1_000)
        background.runAll()

        runBlocking { ListeningStats.importAll(listOf(bucket("2026-01", 5_000))) }
        play(300)
        ListeningStats.flush()
        background.runAll()

        assertEquals(5_300L, total("2026-01"))
    }

    @Test
    fun aFailedImportKeepsWhatWasNotSavedYet() {
        play(1_000)
        background.runAll()
        ListeningStats.flush()
        play(200)
        // A folder where the month would be staged makes its write fail.
        File(directory, "2026-03.json.import").mkdirs()

        assertThrows(IOException::class.java) {
            runBlocking { ListeningStats.importAll(listOf(bucket("2026-03", 1))) }
        }
        ListeningStats.flush()
        background.runAll()

        assertEquals(1_200L, total("2026-01"))
    }
}
