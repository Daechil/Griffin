package com.music.bitchord.data.lyrics.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** The same answers as the PC app's exportExpected.test.ts. */
class ExpectedOffsetExportTest {

    private fun byHand(ms: Int, baseMs: Int = 0) = SongSyncRecord(
        trackKey = "song1",
        manual = ManualSync(ms = ms, baseMs = baseMs, lyricsId = "L1", audioKey = "yt:song1", setAt = 1L),
    )

    private val auto = AutoSync(
        ms = 900,
        audioKey = "yt:song1",
        lyricsId = "L1",
        algo = 1,
        kind = AutoSync.Kind.CONSTANT,
        state = AutoSync.State.APPLIED,
        confidence = 1.0,
        at = 1L,
    )

    @Test
    fun `the global value and the song value are added up`() {
        assertEquals(ExpectedOffset(1000, 300, 1300), exportExpected(globalMs = 1000, record = byHand(300)))
    }

    @Test
    fun `one of the two alone, or neither`() {
        assertEquals(ExpectedOffset(1000, 0, 1000), exportExpected(globalMs = 1000, record = null))
        assertEquals(ExpectedOffset(0, -700, -700), exportExpected(globalMs = 0, record = byHand(-700)))
        assertEquals(ExpectedOffset(0, 0, 0), exportExpected(globalMs = 0, record = null))
        assertEquals(ExpectedOffset(0, 0, 0), exportExpected(globalMs = 0, record = byHand(0)))
    }

    @Test
    fun `the floating window's own value is left out`() {
        assertEquals(ExpectedOffset(1000, 300, 1300), exportExpected(globalMs = 1000, record = byHand(300), floatingMs = 500))
        assertEquals(ExpectedOffset(0, 0, 0), exportExpected(globalMs = 0, record = null, floatingMs = -500))
    }

    @Test
    fun `the whole manual value counts, with its base and what was carried over`() {
        assertEquals(23_300, exportExpected(globalMs = 0, record = byHand(300, baseMs = 23_000)).expectedMs)
        assertEquals(1300, exportExpected(globalMs = 0, record = byHand(300), carry = CarriedOver(epoch = 1, ms = 1000)).expectedMs)
    }

    @Test
    fun `the answer is never taken from the automatic value it is to judge`() {
        val measured = SongSyncRecord(trackKey = "song1", auto = auto)
        assertEquals(ExpectedOffset(200, 0, 200), exportExpected(globalMs = 200, record = measured))
        assertEquals(500, exportExpected(globalMs = 200, record = byHand(300).copy(auto = auto)).expectedMs)
    }

    @Test
    fun `the global value is given as it is applied, so the sum always holds`() {
        assertEquals(ExpectedOffset(5000, 300, 5300), exportExpected(globalMs = 9000, record = byHand(300)))
    }
}
