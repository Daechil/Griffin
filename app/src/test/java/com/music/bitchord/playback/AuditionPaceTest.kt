package com.music.bitchord.playback

import com.music.bitchord.data.LosslessMissReason
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.TrackMatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AuditionPaceTest {

    @Before
    fun setUp() {
        SourceResolver.clearPlaybackFailures()
        QualityUpgrade.forgetLastSession()
    }

    @After
    fun tearDown() {
        SourceResolver.clearPlaybackFailures()
        QualityUpgrade.forgetLastSession()
    }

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

    @Test
    fun `the bytes a fully buffered track must show shrink with what is left of it`() {
        fun verdict(remainingMs: Long, bytes: Long) = evaluateAuditionBuffer(
            bufferedMs = 60_000L,
            bufferedPercentage = 100,
            currentPositionMs = 60_000L - remainingMs,
            bytesLoaded = bytes,
            nowMs = 500L,
            pace = AuditionPace(),
            remainingMs = remainingMs,
        )
        // 32 kbps over 30 s is 120 kB: under it is still a claim, not a download.
        assertEquals(AuditionBufferDecision.Waiting("transferred_bytes"), verdict(30_000L, 119_999L))
        assertEquals(AuditionBufferDecision.Ready(60_000L), verdict(30_000L, 120_000L))
        // Never below 16 KB, never above the full floor.
        assertEquals(AuditionBufferDecision.Waiting("transferred_bytes"), verdict(1_000L, 16L * 1024 - 1))
        assertEquals(AuditionBufferDecision.Ready(60_000L), verdict(600_000L, 1L * 1024 * 1024))
    }

    @Test
    fun `P2-2 slow audition does not blacklist source for future plays while genuine rejections do`() {
        val target = TrackMatcher.Target(title = "Slow Train", artist = "Test Artist", durationSec = 210)
        val sourceId = "tidal-builtin"

        // Simulate TooSlow audition verdict (TIMEOUT): must NOT record playback failure in SourceResolver.
        val pace = AuditionPace()
        pace.sample(0L, 10_000L, 0L)
        val slowDecision = evaluateAuditionBuffer(
            bufferedMs = 15_000L,
            bufferedPercentage = 10,
            currentPositionMs = 18_000L,
            bytesLoaded = 2_500_000L,
            nowMs = 8_000L,
            pace = pace,
        )
        assertTrue(slowDecision is AuditionBufferDecision.TooSlow)
        assertFalse(
            "TIMEOUT (TooSlow) must not mark source failed across plays",
            shouldRecordAuditionSourceFailure(LosslessMissReason.TIMEOUT),
        )
        if (shouldRecordAuditionSourceFailure(LosslessMissReason.TIMEOUT)) {
            SourceResolver.notePlaybackFailed(target, sourceId)
        }
        assertTrue("source remains eligible for future plays", SourceResolver.failedSourcesFor(target).isEmpty())

        // During the same play, QualityUpgrade has already marked the track answered so it won't loop;
        // starting a fresh play re-opens eligibility without the source being blacklisted.
        QualityUpgrade.markAnsweredForTest("vid_slow_1")
        assertTrue(QualityUpgrade.hasAnsweredFor("vid_slow_1"))
        QualityUpgrade.onPlaybackStarted("vid_slow_1", rendition = null)
        assertFalse(QualityUpgrade.hasAnsweredFor("vid_slow_1"))
        assertTrue(SourceResolver.failedSourcesFor(target).isEmpty())

        // Genuine rejections (wrong duration, fake lossless, refused stream, source error) DO blacklist.
        for (reason in listOf(
            LosslessMissReason.DURATION_MISMATCH,
            LosslessMissReason.FAKE_LOSSLESS,
            LosslessMissReason.STREAM_REFUSED,
            LosslessMissReason.SOURCE_ERROR,
        )) {
            assertTrue("$reason must blacklist source", shouldRecordAuditionSourceFailure(reason))
        }
        if (shouldRecordAuditionSourceFailure(LosslessMissReason.FAKE_LOSSLESS)) {
            SourceResolver.notePlaybackFailed(target, sourceId)
        }
        assertEquals(setOf(sourceId), SourceResolver.failedSourcesFor(target))
    }
}
