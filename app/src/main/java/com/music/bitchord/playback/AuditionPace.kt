package com.music.bitchord.playback

import androidx.media3.common.Player
import com.music.bitchord.data.LosslessMissReason

/**
 * Whether an upgrade audition's download is outrunning playback — the test a
 * mid-song swap actually needs, rather than a fixed lead.
 *
 * A fixed lead ([PlaybackService.UPGRADE_PREBUFFER_MS]) has to be reached
 * against a playhead that keeps moving, so it only gains at the rate the
 * download beats playback: a hi-res FLAC server at 1.5x real time needs ~24s
 * to get twelve seconds ahead, and was dropped at the 25s ceiling — while the
 * same file started from 0:00 plays without a stall. What decides whether the
 * real player will stall after the swap is the pace, not the lead: at
 * [KEEP_UP] or better it keeps pulling ahead on its own, so a small cushion is
 * enough; below [FALLS_BEHIND] it stalls mid-song however long it buffered
 * first, and saying so after [VERDICT_MS] beats waiting out the ceiling.
 *
 * Pace is media-seconds buffered per wall-second, from the first sample. A
 * sample whose buffered media isn't backed by bytes (under [MIN_KBPS]) proves
 * nothing — DASH can report a buffered position far past what was fetched.
 */
internal class AuditionPace {

    sealed interface Verdict {
        data object Measuring : Verdict
        data object KeepsUp : Verdict
        class TooSlow(val ratio: Double) : Verdict
    }

    private var startedAt = -1L
    private var bufferedAtStart = 0L
    private var bytesAtStart = 0L

    fun sample(nowMs: Long, bufferedMs: Long, bytes: Long): Verdict {
        if (startedAt < 0) {
            startedAt = nowMs
            bufferedAtStart = bufferedMs
            bytesAtStart = bytes
            return Verdict.Measuring
        }
        val wall = nowMs - startedAt
        if (wall < WINDOW_MS) return Verdict.Measuring
        val media = bufferedMs - bufferedAtStart
        if (media <= 0) return if (wall >= VERDICT_MS) Verdict.TooSlow(0.0) else Verdict.Measuring
        // bits per millisecond of media is kbps.
        if ((bytes - bytesAtStart) * 8 / media < MIN_KBPS) return Verdict.Measuring
        val ratio = media.toDouble() / wall
        return when {
            ratio >= KEEP_UP -> Verdict.KeepsUp
            wall >= VERDICT_MS && ratio < FALLS_BEHIND -> Verdict.TooSlow(ratio)
            else -> Verdict.Measuring
        }
    }

    companion object {
        /** Shortest measurement trusted: one ranged read can land as a burst. */
        const val WINDOW_MS = 2_000L

        /** When a pace below [FALLS_BEHIND] is called final. */
        const val VERDICT_MS = 8_000L

        /** Buffering this much faster than playback keeps the swapped stream ahead. */
        const val KEEP_UP = 1.2

        /** Slower than playback: the swapped stream would stall mid-song. */
        const val FALLS_BEHIND = 1.0

        /** Below any lossless stream: buffered media this thin isn't really on disk. */
        const val MIN_KBPS = 200L
    }
}

/** What the audition player's own state already rules out for a mid-track swap; null while nothing does. */
internal fun auditionRefusal(audition: Player): String? = when {
    // The failure a mid-track swap cannot survive, and the one that never
    // raises an error: a replacement that came up short does not fail, it
    // reaches the end of what it has and reports the track as over. Caught
    // here it costs nothing at all; caught after the swap it costs the
    // listener their song. See PlaybackService.watchUpgrade.
    audition.playbackState == Player.STATE_ENDED -> "replacement ended immediately"
    // Swapped in, it is sent to the playhead; a copy that can't be seeked starts over from 0:00.
    audition.playbackState == Player.STATE_READY && !audition.isCurrentMediaItemSeekable ->
        "replacement can't be seeked"
    else -> null
}

/** Pure buffer-coverage and pace decision used by [PlaybackService.auditionVerdict]. */
internal sealed interface AuditionBufferDecision {
    data class Ready(val bufferedTo: Long) : AuditionBufferDecision
    data class Waiting(val reason: String) : AuditionBufferDecision
    data class TooSlow(val ratio: Double) : AuditionBufferDecision
}

/**
 * Evaluates whether an audition player has proven enough buffered audio to swap:
 * - Full lead ([prebufferMs]) or fully buffered track/tail (`bufferedPercentage >= 100`,
 *   where the bytes asked for shrink with [remainingMs] down to [minShortTrackBytes]).
 * - Otherwise consults [pace]: ready with a smaller [cushionMs] once proven to outrun
 *   playback ([AuditionPace.Verdict.KeepsUp]), or dropped early on [AuditionPace.Verdict.TooSlow].
 */
internal fun evaluateAuditionBuffer(
    bufferedMs: Long,
    bufferedPercentage: Int,
    currentPositionMs: Long,
    bytesLoaded: Long,
    nowMs: Long,
    pace: AuditionPace,
    prebufferMs: Long = DEFAULT_PREBUFFER_MS,
    cushionMs: Long = DEFAULT_CUSHION_MS,
    minProvenBytes: Long = DEFAULT_MIN_PROVEN_LOAD_BYTES,
    minShortTrackBytes: Long = DEFAULT_MIN_PROVEN_SHORT_TRACK_BYTES,
    remainingMs: Long = 0L,
): AuditionBufferDecision {
    val wantedThrough = currentPositionMs + prebufferMs
    if (bufferedMs >= wantedThrough || bufferedPercentage >= 100) {
        // Measured: "buffered through 23466ms" with 2.7kB actually cached, and the swap then looped.
        // Allow genuinely completed short tracks/tails (<1 MB) once fully buffered with real audio bytes.
        // The floor shrinks with what is left to play, at a bitrate no real stream falls below,
        // so a few kilobytes claiming a whole song still wait.
        val minBytes = if (bufferedPercentage >= 100) {
            (remainingMs.coerceAtLeast(0L) * MIN_SHORT_TRACK_BYTES_PER_SECOND / 1000)
                .coerceIn(minShortTrackBytes, minProvenBytes)
        } else {
            minProvenBytes
        }
        if (bytesLoaded < minBytes) return AuditionBufferDecision.Waiting("transferred_bytes")
        return AuditionBufferDecision.Ready(bufferedMs)
    }
    return when (val verdict = pace.sample(nowMs, bufferedMs, bytesLoaded)) {
        is AuditionPace.Verdict.TooSlow -> AuditionBufferDecision.TooSlow(verdict.ratio)
        AuditionPace.Verdict.KeepsUp -> {
            if (bufferedMs >= currentPositionMs + cushionMs && bytesLoaded >= minProvenBytes) {
                AuditionBufferDecision.Ready(bufferedMs)
            } else {
                AuditionBufferDecision.Waiting("buffer_coverage")
            }
        }
        AuditionPace.Verdict.Measuring -> AuditionBufferDecision.Waiting("buffer_coverage")
    }
}

internal const val DEFAULT_PREBUFFER_MS = 12_000L
internal const val DEFAULT_CUSHION_MS = 4_000L
internal const val DEFAULT_MIN_PROVEN_LOAD_BYTES = 1L * 1024 * 1024
internal const val DEFAULT_MIN_PROVEN_SHORT_TRACK_BYTES = 16L * 1024

/** The floor for a fully buffered short track: 32 kbps, below any real stream. */
internal const val MIN_SHORT_TRACK_BYTES_PER_SECOND = 4_000L

/**
 * Whether an upgrade audition rejection should record the source as failed for this
 * track across the rest of the session. Only genuine rejections (duration mismatch,
 * fake lossless, refused stream, source error) blacklist the source; transient
 * slowness ([LosslessMissReason.TIMEOUT]) must not, so a later play on a faster
 * network can still upgrade from that source.
 */
internal fun shouldRecordAuditionSourceFailure(reason: LosslessMissReason): Boolean =
    reason != LosslessMissReason.TIMEOUT
