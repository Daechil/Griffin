package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditionPaceTest {

    /** ~4 Mbps 24-bit FLAC: 500 bytes per millisecond of media. */
    private val bytesPerMediaMs = 500L

    private fun runPace(ratio: Double, untilMs: Long): AuditionPace.Verdict {
        val pace = AuditionPace()
        var verdict: AuditionPace.Verdict = AuditionPace.Verdict.Measuring
        var t = 0L
        while (t <= untilMs) {
            val buffered = (t * ratio).toLong()
            verdict = pace.sample(t, buffered, buffered * bytesPerMediaMs)
            if (verdict !is AuditionPace.Verdict.Measuring) return verdict
            t += 200
        }
        return verdict
    }

    @Test
    fun `a 1_5x server keeps up within the window, where the 12s lead took 24s`() {
        assertEquals(AuditionPace.Verdict.KeepsUp, runPace(1.5, untilMs = 3_000))
    }

    @Test
    fun `a server slower than playback is dropped at the verdict, not the ceiling`() {
        val verdict = runPace(0.8, untilMs = 25_000)
        assertTrue(verdict is AuditionPace.Verdict.TooSlow)
    }

    @Test
    fun `a borderline server is still measured rather than judged`() {
        assertEquals(AuditionPace.Verdict.Measuring, runPace(1.1, untilMs = 25_000))
    }

    @Test
    fun `buffered media with no bytes behind it proves nothing`() {
        val pace = AuditionPace()
        pace.sample(0, 0, 0)
        assertEquals(AuditionPace.Verdict.Measuring, pace.sample(3_000, 20_000, 2_700))
    }

    @Test
    fun `fast pace swaps with 4s cushion without waiting for 12s lead`() {
        val pace = AuditionPace()
        // Initial sample at t=0: playhead at 10s, buffered at 10s, 0 bytes.
        assertEquals(
            AuditionBufferDecision.Waiting("buffer_coverage"),
            evaluateAuditionBuffer(
                bufferedMs = 10_000L,
                bufferedPercentage = 5,
                currentPositionMs = 10_000L,
                bytesLoaded = 0L,
                nowMs = 0L,
                pace = pace,
            ),
        )
        // After 3s wall time, download buffered 9s of media (3.0x pace) and 4.5MB loaded.
        // Playhead moved to 13s; buffered is 19s (6s lead: >= 4s cushion, < 12s full lead).
        val decision = evaluateAuditionBuffer(
            bufferedMs = 19_000L,
            bufferedPercentage = 15,
            currentPositionMs = 13_000L,
            bytesLoaded = 4_500_000L,
            nowMs = 3_000L,
            pace = pace,
        )
        assertEquals(AuditionBufferDecision.Ready(19_000L), decision)
    }

    @Test
    fun `slow server is rejected early at 8s verdict`() {
        val pace = AuditionPace()
        pace.sample(0L, 10_000L, 0L)
        val decision = evaluateAuditionBuffer(
            bufferedMs = 16_000L, // +6s in 8s = 0.75x < 1.0x
            bufferedPercentage = 10,
            currentPositionMs = 18_000L,
            bytesLoaded = 3_000_000L,
            nowMs = 8_000L,
            pace = pace,
        )
        assertTrue("expected TooSlow, got $decision", decision is AuditionBufferDecision.TooSlow)
    }

    @Test
    fun `fully buffered short track under 1MB swaps once real audio bytes are proven`() {
        val pace = AuditionPace()
        // Short track / tail: 100% buffered, 256 KB (< 1 MB MIN_PROVEN_LOAD_BYTES, >= 16 KB).
        val ready = evaluateAuditionBuffer(
            bufferedMs = 8_000L,
            bufferedPercentage = 100,
            currentPositionMs = 5_000L,
            bytesLoaded = 256L * 1024,
            nowMs = 500L,
            pace = pace,
        )
        assertEquals(AuditionBufferDecision.Ready(8_000L), ready)

        // Bogus 100% report with only 2.7 KB transferred is still rejected as waiting.
        val bogus = evaluateAuditionBuffer(
            bufferedMs = 8_000L,
            bufferedPercentage = 100,
            currentPositionMs = 5_000L,
            bytesLoaded = 2_700L,
            nowMs = 500L,
            pace = pace,
        )
        assertEquals(AuditionBufferDecision.Waiting("transferred_bytes"), bogus)
    }
}
