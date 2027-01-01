package com.music.bitchord

import com.music.bitchord.playback.FrozenPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrozenPositionTest {
    private val position = FrozenPosition()

    private fun read(liveMs: Long, atMs: Long, speed: Float = 1f, running: Boolean = true, seeks: Int = 0) =
        position.read(liveMs, atMs * 1_000_000, speed, running, seeks)

    @Test fun aReadingThatMovesIsTakenAsItIs() {
        assertEquals(10_000, read(10_000, 0))
        assertEquals(10_480, read(10_480, 500))
        assertFalse(position.standing)
    }

    @Test fun aReadingThatStandsStillIsCarriedAtThePlaybackSpeed() {
        read(10_000, 0, speed = 1.5f)
        assertEquals(10_750, read(10_000, 500, speed = 1.5f))
        assertTrue(position.standing)
        assertEquals("the new speed counts from here", 11_500, read(10_000, 1_000, speed = 2f))
        assertEquals(12_500, read(10_000, 1_500, speed = 2f))
    }

    @Test fun nothingIsAddedWhilePausedOrBuffering() {
        read(10_000, 0)
        assertEquals(10_000, read(10_000, 500, running = false))
        assertEquals("nor for the time it stood still", 10_000, read(10_000, 1_000))
        assertEquals(10_500, read(10_000, 1_500))
    }

    @Test fun aJumpStartsOver() {
        read(10_000, 0)
        read(10_000, 500)
        assertEquals(10_000, read(10_000, 1_000, seeks = 1))
    }

    @Test fun itIsNeverCarriedPastThreeSeconds() {
        read(10_000, 0)
        for (at in 500L..10_000L step 500) read(10_000, at)
        assertEquals(13_000, read(10_000, 10_500))
    }
}
