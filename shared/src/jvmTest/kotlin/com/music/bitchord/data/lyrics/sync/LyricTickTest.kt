package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.sync.LyricTick.Track
import kotlin.test.Test
import kotlin.test.assertEquals

class LyricTickTest {

    private val lines = listOf(LyricLine(1_000L, "a"), LyricLine(5_000L, "b"), LyricLine(9_000L, "c"))

    private fun wait(positionMs: Long, offsetMs: Int = 0, speed: Float = 1f) =
        LyricTick.waitMs(positionMs, speed, Track(lines, offsetMs))

    @Test
    fun `120 ms before the next line it waits 120 ms`() {
        assertEquals(120L, wait(4_880L))
    }

    @Test
    fun `the wait stays between 40 and 500 ms`() {
        assertEquals(40L, wait(4_999L))
        assertEquals(40L, wait(4_960L))
        assertEquals(41L, wait(4_959L))
        assertEquals(499L, wait(4_501L))
        assertEquals(500L, wait(4_500L))
        assertEquals(500L, wait(2_000L))
    }

    @Test
    fun `on a line's own start the next line counts`() {
        assertEquals(500L, wait(5_000L))
    }

    @Test
    fun `after the last line or with no lyrics it keeps the half second`() {
        assertEquals(500L, wait(9_500L))
        assertEquals(500L, LyricTick.waitMs(0L, 1f))
        assertEquals(500L, LyricTick.waitMs(0L, 1f, Track(null, 0), Track(emptyList(), 0)))
    }

    @Test
    fun `the offset moves the wake-up with the line`() {
        assertEquals(120L, wait(5_880L, offsetMs = 1_000))
        assertEquals(120L, wait(3_880L, offsetMs = -1_000))
    }

    @Test
    fun `the surface that turns first decides`() {
        // The floating bar runs 300 ms later than the notification.
        fun both(positionMs: Long) = LyricTick.waitMs(positionMs, 1f, Track(lines, 0), Track(lines, 300))
        assertEquals(100L, both(4_900L))
        assertEquals(200L, both(5_100L))
    }

    @Test
    fun `playback speed shortens or stretches the wait`() {
        assertEquals(100L, wait(4_800L, speed = 2f))
        assertEquals(240L, wait(4_880L, speed = 0.5f))
        assertEquals(134L, wait(4_800L, speed = 1.5f))
    }
}
