package com.music.bitchord.data.lyrics.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.floor

/*
 * KO: how far one song's lyrics are moved, and why. The PC app keeps the same
 * rules; syncOffsets12Cells.fixture.json, shared by both, holds them to the
 * same answers.
 *
 *   lyric time  = playback position - applied value   (positive: words come later)
 *   seek target = line time + applied value
 *   applied     = global + device + song
 *
 * Pure: nothing here reads a store, a clock or a setting.
 */

/** Set by hand. Its worth is [ms] + [baseMs], plus what was carried over from the global value. */
@Serializable
data class ManualSync(
    /** What the slider was moved by: 0.1 s steps, 10 s either way. */
    val ms: Int,
    /** The accepted large proposal the slider was moved on top of; 0 otherwise. Belongs to [lyricsId]. */
    val baseMs: Int = 0,
    /** Older than [CarriedOver.epoch]: the carried amount is still to be added. */
    val epoch: Int = 0,
    /** The lyrics on screen when it was set; null when none were known. */
    val lyricsId: String? = null,
    /** The sound playing when it was set; null until sounds are told apart. */
    val audioKey: String? = null,
    val setAt: Long,
)

/** The last measurement of the song. */
@Serializable
data class AutoSync(
    val ms: Int,
    val audioKey: String,
    val lyricsId: String,
    /** The method's number: formula, thresholds and platform. */
    val algo: Int,
    val kind: Kind,
    val state: State,
    val confidence: Double,
    val at: Long,
) {
    @Serializable
    enum class Kind {
        @SerialName("constant") CONSTANT,
        @SerialName("verified") VERIFIED,
        @SerialName("inconsistent") INCONSISTENT,
        @SerialName("unsure") UNSURE,
    }

    @Serializable
    enum class State {
        @SerialName("recorded") RECORDED,
        @SerialName("applied") APPLIED,
        @SerialName("proposed") PROPOSED,
        @SerialName("accepted") ACCEPTED,
        @SerialName("rejected") REJECTED,
    }
}

/** A measurement the listener threw away: not to come back under the same three. */
@Serializable
data class RejectedSync(val algo: Int, val audioKey: String, val lyricsId: String)

/** The same sound is at `p` in the YouTube original and at `p + ms` in [toAudio]. */
@Serializable
data class AudioDelta(
    val toAudio: String,
    val ms: Int,
    val confidence: Double,
    val algo: Int,
    val at: Long,
    val verified: Boolean,
    /** How many measurements in a row disagreed with the one before. */
    val misses: Int = 0,
)

/** All that is kept of a song: numbers and ids, never sound or words. */
@Serializable
data class SongSyncRecord(
    val v: Int = VERSION,
    /** The queue's id for the song. */
    val trackKey: String,
    val manual: ManualSync? = null,
    val autoOff: Boolean = false,
    val auto: AutoSync? = null,
    val rejects: List<RejectedSync> = emptyList(),
    val deltas: List<AudioDelta> = emptyList(),
) {
    companion object {
        const val VERSION = 1
    }
}

/** A former global value moved into every manual value set before [epoch]. */
@Serializable
data class CarriedOver(val epoch: Int, val ms: Int)

/** What is playing and shown right now. */
@Serializable
data class SyncNow(
    /** Null when unknown: then no difference is claimed for a manual value, and an automatic one rests. */
    val audioKey: String? = null,
    val lyricsId: String? = null,
    val autoEnabled: Boolean = false,
    val carry: CarriedOver? = null,
    /** The difference between the two sounds is being measured this moment: the automatic value holds meanwhile. */
    val measuring: Boolean = false,
)

@Serializable
data class SongOffset(
    val songMs: Int,
    val source: Source,
    /** The row of the design's table that applied; null when there was no value to place. */
    val cell: Int?,
    /** The manual value was set against something else than what is here now. */
    val notice: Notice?,
) {
    @Serializable
    enum class Source {
        @SerialName("manual") MANUAL,
        @SerialName("auto") AUTO,
        @SerialName("none") NONE,
    }

    @Serializable
    enum class Notice {
        @SerialName("otherLyrics") OTHER_LYRICS,
        @SerialName("otherAudio") OTHER_AUDIO,
    }

    companion object {
        val None = SongOffset(songMs = 0, source = Source.NONE, cell = null, notice = null)
    }
}

object SyncOffsets {
    const val STEP_MS = 100
    const val MAX_MANUAL_MS = 10_000
    private const val MAX_GLOBAL_MS = 5_000
    private const val MAX_APPLIED_AUTO_MS = 6_000
    private const val MAX_ACCEPTED_AUTO_MS = 45_000

    /** To the nearest [step], halves upwards, as the PC app rounds. */
    fun roundTo(ms: Int, step: Int): Int = Math.floorDiv(2 * ms + step, 2 * step) * step

    private fun within(ms: Int, limit: Int) = ms.coerceIn(-limit, limit)

    /** Each layer is held to its own range before it gets here or on the way in; their sum is not. */
    fun appliedMs(globalMs: Int, deviceMs: Int = 0, songMs: Int): Int = within(globalMs, MAX_GLOBAL_MS) + deviceMs + songMs

    private val durationKey = Regex("^(addon:.+):d(\\d+)$")

    /** An addon's sound whose track number is unknown, by the length the player really found. */
    fun addonDurationKey(configId: String, durationSec: Double): String = "addon:$configId:d${floor(durationSec + 0.5).toLong()}"

    /**
     * Whether two keys name the same sound: the only comparison there is, so
     * use nothing else. Lengths may be a second apart, and only within one
     * source: that recognises the same file again, never two sources with
     * similar lengths.
     */
    fun sameAudioKey(a: String, b: String): Boolean {
        if (a == b) return true
        val (leftSource, leftSec) = durationKey.find(a)?.destructured ?: return false
        val (rightSource, rightSec) = durationKey.find(b)?.destructured ?: return false
        val apart = (leftSec.toLongOrNull() ?: return false) - (rightSec.toLongOrNull() ?: return false)
        return leftSource == rightSource && apart in -1L..1L
    }

    /** The difference from the YouTube original to [audioKey], or null when nobody measured it. */
    private fun fromOriginal(record: SongSyncRecord, audioKey: String): Int? =
        if (sameAudioKey(audioKey, "yt:${record.trackKey}")) 0 else record.deltas.find { sameAudioKey(it.toAudio, audioKey) }?.ms

    /** The difference between two sounds: 0 for the same one, null when unknown. */
    private fun audioDelta(record: SongSyncRecord, from: String, to: String): Int? {
        if (sameAudioKey(from, to)) return 0
        val a = fromOriginal(record, from) ?: return null
        val b = fromOriginal(record, to) ?: return null
        return b - a
    }

    /** Applied or accepted, one value for the whole song, not switched off, and not something the listener threw away. */
    private fun isActive(record: SongSyncRecord, auto: AutoSync, now: SyncNow): Boolean {
        if (!now.autoEnabled || record.autoOff) return false
        if (auto.kind != AutoSync.Kind.CONSTANT && auto.kind != AutoSync.Kind.VERIFIED) return false
        if (auto.state != AutoSync.State.APPLIED && auto.state != AutoSync.State.ACCEPTED) return false
        return record.rejects.none {
            it.algo == auto.algo && it.lyricsId == auto.lyricsId && audioDelta(record, it.audioKey, auto.audioKey) != null
        }
    }

    private fun carriedMs(epoch: Int, carry: CarriedOver?): Int = if (carry != null && epoch < carry.epoch) carry.ms else 0

    private fun setForOtherLyrics(manual: ManualSync, lyricsId: String?): Boolean =
        manual.lyricsId != null && lyricsId != null && manual.lyricsId != lyricsId

    /** What the slider moves around: the part of the manual value that is not its own movement. */
    fun manualMiddleMs(manual: ManualSync?, lyricsId: String?, carry: CarriedOver? = null): Int = when {
        manual == null -> 0
        setForOtherLyrics(manual, lyricsId) -> carriedMs(manual.epoch, carry)
        else -> manual.baseMs + carriedMs(manual.epoch, carry)
    }

    /** The song's own part of the applied value: the manual row of the table if there is one, else the automatic row. */
    fun songOffset(record: SongSyncRecord?, now: SyncNow): SongOffset {
        val manual = record?.manual
        val auto = record?.auto
        return when {
            record == null -> SongOffset.None
            manual != null -> manualOffset(record, manual, now)
            auto != null && isActive(record, auto, now) -> autoOffset(record, auto, now)
            else -> SongOffset.None
        }
    }

    private fun manualOffset(record: SongSyncRecord, manual: ManualSync, now: SyncNow): SongOffset {
        val otherLyrics = setForOtherLyrics(manual, now.lyricsId)
        val setOn = manual.audioKey
        val playing = now.audioKey
        // A value from before sounds were told apart counts as set on this one.
        val compared = setOn != null && playing != null
        val sameSound = !compared || sameAudioKey(setOn!!, playing!!)
        val delta = if (compared) audioDelta(record, setOn!!, playing!!) else 0
        val moved = within(roundTo(manual.ms, STEP_MS), MAX_MANUAL_MS)
        return SongOffset(
            songMs = moved + manualMiddleMs(manual, now.lyricsId, now.carry) + (delta ?: 0),
            source = SongOffset.Source.MANUAL,
            cell = (if (sameSound) 1 else if (delta != null) 3 else 5) + (if (otherLyrics) 1 else 0),
            notice = when {
                otherLyrics -> SongOffset.Notice.OTHER_LYRICS
                delta == null -> SongOffset.Notice.OTHER_AUDIO
                else -> null
            },
        )
    }

    private fun autoOffset(record: SongSyncRecord, auto: AutoSync, now: SyncNow): SongOffset {
        val sameLyrics = auto.lyricsId == now.lyricsId
        val sameSound = now.audioKey != null && sameAudioKey(auto.audioKey, now.audioKey)
        val delta = now.audioKey?.let { audioDelta(record, auto.audioKey, it) }
        val cell = (if (sameSound) 7 else if (delta != null) 9 else 11) + (if (sameLyrics) 0 else 1)
        if (!sameLyrics || (delta == null && !now.measuring)) return SongOffset.None.copy(cell = cell)
        val limit = if (auto.state == AutoSync.State.ACCEPTED) MAX_ACCEPTED_AUTO_MS else MAX_APPLIED_AUTO_MS
        val measured = if (auto.kind == AutoSync.Kind.VERIFIED) 0 else within(roundTo(auto.ms, 10), limit)
        return SongOffset(songMs = measured + (delta ?: 0), source = SongOffset.Source.AUTO, cell = cell, notice = null)
    }

    /**
     * The manual value to keep once the slider is put at [songMs], the song's
     * whole value as shown. A base belongs to the lyrics it was accepted for,
     * so saving for others starts again from 0.
     */
    fun editedManual(previous: ManualSync?, songMs: Int, now: SyncNow, setAt: Long): ManualSync {
        val baseMs = if (previous == null || setForOtherLyrics(previous, now.lyricsId)) 0 else previous.baseMs
        val epoch = previous?.epoch ?: now.carry?.epoch ?: 0
        return ManualSync(
            ms = within(roundTo(songMs - baseMs - carriedMs(epoch, now.carry), STEP_MS), MAX_MANUAL_MS),
            baseMs = baseMs,
            epoch = epoch,
            lyricsId = now.lyricsId ?: previous?.lyricsId,
            audioKey = now.audioKey ?: previous?.audioKey,
            setAt = setAt,
        )
    }
}
