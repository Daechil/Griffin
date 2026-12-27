package com.music.bitchord.lyricsync

import android.media.MediaDataSource
import android.net.Uri
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.lyrics.sync.AudioDelta
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.StreamContainer
import com.music.bitchord.playback.smart.AudioDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * KO: after a swap, how much later the new sound starts than YouTube's own, so that
 * the words can follow. Both beginnings are unpacked from the cache, apart from
 * playback, and laid over each other by [EnvelopeAlign]. Nothing waits for it, and
 * nothing here moves the player. Whatever is missing, the answer is "not known".
 */
object SourceDelta {
    private const val TAG = "BitChord"

    /** The method's number. It goes up when a rule or a limit changes: what was measured before proves nothing then. */
    internal const val ALGO = 1

    private const val MB = 1024L * 1024
    private const val HEAD_SEC = 25
    private const val HEAD_EXTRA_BYTES = 3 * MB / 2
    private const val MIN_HEAD_BYTES = 4 * MB
    private const val MAX_HEAD_BYTES = 12 * MB
    private const val SAME_LENGTH_MS = 1_000L

    /** How far from where it was asked to begin a sound may: a codec's own run-in, and no more. */
    private const val START_WITHIN_SEC = 0.1

    /** One at a time: a head unpacked is several megabytes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    /** The beginning of one sound: its loudness curve, and where the decoder really began. */
    internal class Head(val curve: DoubleArray, val startSec: Double)

    /**
     * [stream] took over [trackKey] at [uri], after a sound that is [playedMs] long.
     * Fetches its beginning in [swap], [leastBytes] of it as ever, and more where it
     * is about to be measured.
     */
    fun afterSwap(swap: CoroutineScope, trackKey: String, uri: Uri, stream: SourceStream, playedMs: Long, leastBytes: Long) {
        val audioKey = TrackSounds.audioKeyOf(trackKey, stream)
        // Always YouTube's own, also after a swap from another source; never fetched for this.
        val youtube = if (audioKey != null && mayMeasure(trackKey, stream, StreamContainer.isManifest(stream.url), ListenTogether.state.value.inParty)) {
            AudioCache.renditionsOf(uri).filter { AudioCache.heldByYouTube(it.key) }.maxByOrNull { it.cachedPrefix }
        } else {
            null
        }
        val measures = audioKey != null && youtube != null &&
            LyricsSync.measurementBegins(trackKey, audioKey, sameLength(playedMs, (stream.durationSec ?: 0) * 1_000L))
        // Not knowing the connection is no leave to spend on it.
        val bytes = if (measures) max(leastBytes, headBytes(stream.format, AppSettings.meteredConnection.value != false)) else leastBytes
        val fetched = swap.launch(Dispatchers.IO) { AudioCache.warmRange(uri, 0, bytes) }
        if (!measures) return
        scope.launch {
            fetched.join()
            val found = if (fetched.isCancelled) null else runCatching { measure(trackKey, audioKey, uri, youtube, playedMs) }.getOrNull()
            LyricsSync.measurementEnds(trackKey, audioKey, found)
        }
    }

    private fun measure(trackKey: String, audioKey: String, uri: Uri, original: AudioCache.Rendition, playedMs: Long): AudioDelta? {
        val abort = { ListenTogether.state.value.inParty || !LyricsSync.isPlaying(trackKey, audioKey) }
        val key = AudioCache.cacheKeyOf(uri)
        val copy = AudioCache.renditionsOf(uri).firstOrNull { it.key == key } ?: return null
        val lengthMs = AudioCache.renditionDataSource(uri, copy).use { source ->
            if (copy.contentLength > 0) AudioDecoder.containerDurationSeconds(CachedHead(source, copy.contentLength, copy.cachedPrefix)) else null
        }?.let { (it * 1_000).toLong() }
        if (lengthMs != null && !sameLength(playedMs, lengthMs)) LyricsSync.holdNoLonger(trackKey, audioKey)
        fun head(of: AudioCache.Rendition) =
            if (abort()) null else AudioCache.renditionDataSource(uri, of).use { headOf(it, of.contentLength, of.cachedPrefix, abort) }
        val youtube = head(original)
        val lossless = youtube?.let { head(copy) }
        if (abort()) return null
        val answer = if (youtube == null || lossless == null) null else between(youtube, lossless)
        TrackLog.d(TAG, "lyrics sync: sounds apart by ${answer?.ms ?: "?"}ms (${answer?.unknown ?: if (answer == null) "UNREADABLE" else "KNOWN"})", about = trackKey)
        return answer?.ms?.let { AudioDelta(audioKey, it, answer.likeness ?: 0.0, ALGO, System.currentTimeMillis(), verified = false) }
    }

    /**
     * How much of the lossless file to fetch: [HEAD_SEC] of it and its headers. Where
     * the source states no bitrate it is what the sound takes unpacked, which a file
     * never exceeds.
     */
    internal fun headBytes(format: StreamFormat, metered: Boolean): Long {
        if (metered) return MIN_HEAD_BYTES
        val bitsPerSec = format.kbps?.let { it * 1_000L }
            ?: format.sampleRateHz?.let { rate -> format.bitDepth?.let { 2L * rate * it } }
            ?: return MAX_HEAD_BYTES
        return (bitsPerSec / 8 * HEAD_SEC + HEAD_EXTRA_BYTES).coerceIn(MIN_HEAD_BYTES, MAX_HEAD_BYTES)
    }

    /** Whether there is a YouTube sound to compare with, and a file this phone can open from its beginning. */
    internal fun mayMeasure(trackKey: String, stream: SourceStream, manifest: Boolean, inParty: Boolean): Boolean =
        !manifest && !inParty && stream.format.codec != "alac" && TrackSounds.isYouTube(trackKey) && TrackSounds.audioKeyOf(trackKey, stream) != null

    /** Within a second of each other, both known. */
    internal fun sameLength(aMs: Long, bMs: Long): Boolean = aMs > 0 && bMs > 0 && abs(aMs - bMs) <= SAME_LENGTH_MS

    /** The beginning of the file in [source], [size] bytes long with the first [cached] on disk. Null when it cannot be had. */
    internal fun headOf(
        source: MediaDataSource,
        size: Long,
        cached: Long,
        abort: () -> Boolean = { false },
        decode: (MediaDataSource, Double, Double, () -> Boolean) -> Pair<AudioDecoder.Pcm, Double>? = AudioDecoder::decodeRegion,
    ): Head? {
        // A FLAC is not unpacked without the size of the whole, however much of it is here.
        if (size <= 0 || cached <= 0) return null
        val head = CachedHead(source, size, min(cached, size))
        if (!opensFromItsHead(head)) return null
        val (pcm, startSec) = decode(head, 0.0, EnvelopeAlign.HEAD_SEC.toDouble(), abort) ?: return null
        // Pieces joined into one file can answer with another place than the one asked for.
        if (pcm.sampleRate <= 0 || abs(startSec) > START_WITHIN_SEC) return null
        return Head(EnvelopeAlign.envelope(resampled(pcm.samples, pcm.sampleRate)), startSec)
    }

    /** δ(YouTube → lossless): between the curves, and between the places they begin at. */
    internal fun between(youtube: Head, lossless: Head): EnvelopeAlign.Answer {
        val answer = EnvelopeAlign.compare(youtube.curve, lossless.curve)
        val startDiffMs = ((lossless.startSec - youtube.startSec) * 1_000).roundToInt()
        return answer.copy(ms = answer.ms?.plus(startDiffMs))
    }

    /** At the curves' rate, each sample the mean of the time it stands for. Only the 30 s that count. */
    private fun resampled(samples: FloatArray, rate: Double): FloatArray {
        val step = rate / EnvelopeAlign.RATE
        val count = min((samples.size / step).toInt(), EnvelopeAlign.HEAD_SEC * EnvelopeAlign.RATE)
        return FloatArray(count) { i ->
            val from = i * step
            val to = min(from + step, samples.size.toDouble())
            var sum = 0.0
            for (s in from.toInt() until min(ceil(to).toInt(), samples.size)) sum += samples[s] * (min(to, s + 1.0) - max(from, s.toDouble()))
            (sum / (to - from)).toFloat()
        }
    }

    /**
     * Whether an MP4's list of contents comes before its sound and names something
     * this phone unpacks. ALAC is not; a list at the end is out of reach. Any other
     * kind of file is left to the decoder.
     */
    private fun opensFromItsHead(source: MediaDataSource): Boolean {
        fun bytes(at: Long, count: Int): ByteArray? {
            val read = ByteArray(count)
            var have = 0
            while (have < count) have += source.readAt(at + have, read, have, count - have).takeIf { it > 0 } ?: return null
            return read
        }
        fun number(from: ByteArray, at: Int, count: Int) = (at until at + count).fold(0L) { sum, i -> (sum shl 8) or (from[i].toLong() and 0xff) }
        var at = 0L
        while (true) {
            val header = bytes(at, 8) ?: return at == 0L
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            if (at == 0L && type != "ftyp") return true
            var length = number(header, 0, 4)
            if (length == 1L) length = number(bytes(at + 8, 8) ?: return false, 0, 8)
            if (type == "mdat" || length < 8 || length > MAX_HEAD_BYTES) return false
            if (type == "moov") return bytes(at, length.toInt())?.let { "alac" !in String(it, Charsets.ISO_8859_1) } ?: false
            at += length
        }
    }

    /**
     * A cached file as far as it is on disk without a gap. Past that is the end: a
     * hole read as zeros would come out as silence, and be compared.
     */
    private class CachedHead(private val source: MediaDataSource, private val size: Long, private val cached: Long) : MediaDataSource() {
        override fun getSize(): Long = size
        override fun close() = source.close()
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= cached) return -1
            return source.readAt(position, buffer, offset, min(size.toLong(), cached - position).toInt())
        }
    }
}
