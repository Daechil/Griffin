package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.lockscreen.NowPlayingLyrics
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Runs what is due until [done], for at most 5 s: [LyricsSync.applied] changes on a thread of its own, not on the test's clock. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.runUntil(done: () -> Boolean) {
    val end = System.nanoTime() + 5_000_000_000L
    while (!done() && System.nanoTime() < end) {
        Thread.sleep(1)
        runCurrent()
    }
}

/** The tick against a playhead that moves with the test's clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class LyricTickerTest {

    private val lines = listOf(LyricLine(1_000L, "a"), LyricLine(5_000L, "b"), LyricLine(9_000L, "c"))
    private val ticker = LyricTicker()
    private val ticks = mutableListOf<Long>()

    /** Added to the test's clock to give the playhead; a seek changes it. */
    private var startedAt = 0L

    private fun TestScope.position() = startedAt + currentTime

    private fun TestScope.play(from: Long): Job {
        startedAt = from - currentTime
        return backgroundScope.launch {
            ticker.run({ LyricTicker.serviceWaitMs(null, position(), 1f, lines) }) { ticks += position() }
        }.also { runCurrent() }
    }

    private fun TestScope.after(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Before
    @After
    fun reset() {
        AppSettings.lyricsOffsetMs.value = 0
        AppSettings.floatingLyricsOffsetMs.value = 0
        AppSettings.floatingLyrics.value = false
        NowPlayingLyrics.playingNow(null)
        NowPlayingLyrics.publish(null, null)
        // It follows on a thread of its own: settled here, no change of one test's wakes the next one's tick.
        runBlocking { withTimeout(5_000) { LyricsSync.applied.first { it == LyricsSync.current() } } }
    }

    @Test
    fun `120 ms before a line it ticks again as the line starts`() = runTest {
        play(from = 4_880L)
        after(119L)
        assertEquals(listOf(4_880L), ticks)
        after(1L)
        assertEquals(listOf(4_880L, 5_000L), ticks)
    }

    @Test
    fun `a seek ends the sleep and plans from the new place`() = runTest {
        play(from = 2_000L)
        after(100L)
        startedAt = 8_850L - currentTime
        ticker.wake()
        runCurrent()
        after(150L)
        assertEquals(listOf(2_000L, 8_850L, 9_000L), ticks)
    }

    @Test
    fun `paused nothing ticks, and playing again ticks at once and plans afresh`() = runTest {
        val playing = play(from = 4_700L)
        after(100L)
        playing.cancel()
        after(5_000L)
        assertEquals(listOf(4_700L), ticks)
        play(from = 4_800L)
        after(200L)
        assertEquals(listOf(4_700L, 4_800L, 5_000L), ticks)
    }

    @Test
    fun `a new offset ends the sleep and moves the next tick with it`() = runTest {
        play(from = 5_600L)
        after(100L)
        // The second line now starts at 6 s, 300 ms ahead of the playhead.
        AppSettings.lyricsOffsetMs.value = 1_000
        runUntil { ticks.size == 2 }
        assertEquals(listOf(5_600L, 5_700L), ticks)
        after(300L)
        assertEquals(6_000L, ticks.last())
    }

    @Test
    fun `the floating bar's own offset counts while the bar is on`() = runTest {
        NowPlayingLyrics.publish("tick-test", lines)
        AppSettings.floatingLyricsOffsetMs.value = 200
        assertEquals(500L, LyricTicker.serviceWaitMs("tick-test", 5_050L, 1f, lines))
        AppSettings.floatingLyrics.value = true
        assertEquals(150L, LyricTicker.serviceWaitMs("tick-test", 5_050L, 1f, lines))
        play(from = 5_050L)
        after(150L)
        assertEquals(listOf(5_050L, 5_200L), ticks)
        after(50L)
        AppSettings.floatingLyricsOffsetMs.value = 400
        runCurrent()
        after(150L)
        assertEquals(listOf(5_050L, 5_200L, 5_250L, 5_400L), ticks)
    }

    @Test
    fun `lyrics arriving end the sleep`() = runTest {
        play(from = 2_000L)
        after(100L)
        NowPlayingLyrics.publish("tick-test", lines)
        runCurrent()
        assertEquals(listOf(2_000L, 2_100L), ticks)
    }
}
