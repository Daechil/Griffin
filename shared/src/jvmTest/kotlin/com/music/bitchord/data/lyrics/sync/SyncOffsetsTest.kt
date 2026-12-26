package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricAlignment
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules against the answers the PC app is held to: the same file, byte for byte. */
class SyncOffsetsTest {

    @Serializable
    private data class Case(val name: String, val record: SongSyncRecord, val now: SyncNow, val expect: SongOffset)

    @Serializable
    private data class Applied(val globalMs: Int, val deviceMs: Int, val songMs: Int, val expect: Int)

    @Serializable
    private data class SameAudio(val a: String, val b: String, val same: Boolean)

    @Serializable
    private data class DurationKey(val configId: String, val durationSec: Double, val expect: String)

    @Serializable
    private data class Ids(val name: String, val lines: List<JsonArray>, val expect: String?)

    @Serializable
    private data class Fixture(
        val about: String,
        val cells: List<Case>,
        val rules: List<Case>,
        val applied: List<Applied>,
        /** Held to their answers by :sharedUi's LyricsSyncSignsTest, where the two sums are. */
        val signs: List<JsonObject>,
        val sameAudio: List<SameAudio>,
        val durationKeys: List<DurationKey>,
        val lyricsIds: List<Ids>,
    )

    // Strict, so a field the PC app adds is noticed here rather than dropped.
    private val fixture: Fixture = Json.decodeFromString(
        Fixture.serializer(),
        checkNotNull(javaClass.getResource("/syncOffsets12Cells.fixture.json")).readText(),
    )

    private val yt = "yt:song1"
    private val manual = ManualSync(ms = 300, baseMs = 23_000, lyricsId = "L1", setAt = 1L)
    private val now = SyncNow(lyricsId = "L1")

    @Test
    fun `the 12 cells`() {
        assertEquals((1..12).toList(), fixture.cells.map { it.expect.cell }.distinct())
        for (case in fixture.cells) assertEquals(case.name, case.expect, SyncOffsets.songOffset(case.record, case.now))
    }

    @Test
    fun `inactive results, rejections, limits and what is carried over`() {
        assertTrue(fixture.rules.size >= 20)
        for (case in fixture.rules) assertEquals(case.name, case.expect, SyncOffsets.songOffset(case.record, case.now))
    }

    @Test
    fun `without a record the song adds nothing`() {
        assertEquals(SongOffset.None, SyncOffsets.songOffset(null, SyncNow(autoEnabled = true)))
    }

    @Test
    fun `while what plays or shows is unknown no difference is claimed, and auto rests`() {
        val unknown = SyncNow(autoEnabled = true)
        val byHand = SyncOffsets.songOffset(SongSyncRecord(trackKey = "song1", manual = manual.copy(audioKey = yt)), unknown)
        assertEquals(23_300, byHand.songMs)
        assertNull(byHand.notice)
        val auto = AutoSync(900, yt, "L1", 1, AutoSync.Kind.CONSTANT, AutoSync.State.APPLIED, 1.0, 1L)
        val record = SongSyncRecord(trackKey = "song1", auto = auto)
        assertEquals(0, SyncOffsets.songOffset(record, unknown).songMs)
        assertEquals(0, SyncOffsets.songOffset(record, unknown.copy(audioKey = yt)).songMs)
    }

    @Test
    fun `the layers add up, each within its own range`() {
        for (c in fixture.applied) assertEquals("$c", c.expect, SyncOffsets.appliedMs(c.globalMs, c.deviceMs, c.songMs))
        assertEquals(800, SyncOffsets.appliedMs(globalMs = 500, songMs = 300))
    }

    @Test
    fun `the same sound`() {
        for (c in fixture.sameAudio) assertEquals("$c", c.same, SyncOffsets.sameAudioKey(c.a, c.b))
        for (c in fixture.durationKeys) assertEquals(c.expect, SyncOffsets.addonDurationKey(c.configId, c.durationSec))
        assertTrue(SyncOffsets.sameAudioKey(SyncOffsets.addonDurationKey("tidal", 213.4), SyncOffsets.addonDurationKey("tidal", 213.6)))
    }

    @Test
    fun `lyrics ids`() {
        val ids = fixture.lyricsIds.map { case ->
            val lines = case.lines.map { row ->
                val text = when ((row[1] as JsonPrimitive).content) {
                    "sung" -> "x"
                    "blank" -> "  "
                    else -> ""
                }
                LyricLine((row[0] as JsonPrimitive).long, text)
            }
            lyricsIdOf(lines).also { assertEquals(case.name, case.expect, it) }
        }
        assertEquals("gaps placed otherwise", ids[0], ids[1])
        assertNotEquals("one line moved", ids[0], ids[2])
        assertNotEquals("one line past the 33rd moved", ids[3], ids[4])
    }

    @Test
    fun `a lyrics id depends on the times alone`() {
        val plain = listOf(LyricLine(1_000L, "one"), LyricLine(2_000L, "two"))
        val other = listOf(
            LyricLine(1_004L, "uno", words = listOf(LyricWord(1_004L, 1_500L, "uno")), alignment = LyricAlignment.End),
            LyricLine(1_996L, "dos", background = LyricLine(2_100L, "tres")),
        )
        assertEquals(lyricsIdOf(plain), lyricsIdOf(other))
        assertTrue(lyricsIdOf(plain)!!.matches(Regex("[0-9a-f]{16}")))
        assertNull(lyricsIdOf(emptyList()))
    }

    @Test
    fun `an edit from nothing has no base, to a tenth of a second and within 10 s`() {
        assertEquals(ManualSync(ms = 1_300, lyricsId = "L1", setAt = 50L), SyncOffsets.editedManual(null, 1_340, now, 50L))
        assertEquals(10_000, SyncOffsets.editedManual(null, 99_000, now, 50L).ms)
        assertEquals(-10_000, SyncOffsets.editedManual(null, -99_000, now, 50L).ms)
    }

    @Test
    fun `an edit keeps the base under the same lyrics, and while they are unknown`() {
        val same = SyncOffsets.editedManual(manual, 23_500, now, 50L)
        assertEquals(500 to 23_000, same.ms to same.baseMs)
        val unknown = SyncOffsets.editedManual(manual, 23_500, SyncNow(), 50L)
        assertEquals(same, unknown)
    }

    @Test
    fun `an edit under other lyrics starts from a base of 0 and reads back as what was set`() {
        val elsewhere = now.copy(lyricsId = "L2")
        val saved = SyncOffsets.editedManual(manual, 400, elsewhere, 50L)
        assertEquals(ManualSync(ms = 400, baseMs = 0, lyricsId = "L2", setAt = 50L), saved)
        val read = SyncOffsets.songOffset(SongSyncRecord(trackKey = "song1", manual = saved), elsewhere)
        assertEquals(400, read.songMs)
        assertNull(read.notice)
    }

    @Test
    fun `an edit keeps what was carried over from the global value under it`() {
        val carrying = now.copy(carry = CarriedOver(epoch = 1, ms = 1_000))
        val older = SyncOffsets.editedManual(manual.copy(baseMs = 0), 1_400, carrying, 50L)
        assertEquals(400 to 0, older.ms to older.epoch)
        val newer = SyncOffsets.editedManual(null, 1_400, carrying, 50L)
        assertEquals(1_400 to 1, newer.ms to newer.epoch)
        assertEquals(24_000, SyncOffsets.manualMiddleMs(manual, "L1", carrying.carry))
        assertEquals(1_000, SyncOffsets.manualMiddleMs(manual, "L2", carrying.carry))
    }

    @Test
    fun `an edit records the sound once it is known`() {
        assertEquals(yt, SyncOffsets.editedManual(null, 100, now.copy(audioKey = yt), 50L).audioKey)
        assertEquals(yt, SyncOffsets.editedManual(manual.copy(audioKey = yt), 100, now, 50L).audioKey)
    }

    @Test
    fun `the applied value is for one song and one set of lyrics`() {
        val record = SongSyncRecord(trackKey = "song1", manual = manual)
        val applied = AppliedLyricsSync(trackKey = "song1", globalMs = 1_000, record = record, now = now)
        assertEquals(24_300, applied.appliedMs)
        assertEquals(24_300, applied.offsetMsFor("song1"))
        assertEquals(24_300, applied.offsetMsFor("song1", "L1"))
        assertEquals("other lyrics drop the base", 1_300, applied.offsetMsFor("song1", "L2"))
        assertEquals("another song gets the global value alone", 1_000, applied.offsetMsFor("song2"))
        assertEquals(1_000, applied.offsetMsFor(null))
        assertEquals(0, AppliedLyricsSync().offsetMsFor("song1"))
    }
}
