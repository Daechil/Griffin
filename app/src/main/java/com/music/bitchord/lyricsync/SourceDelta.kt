package com.music.bitchord.lyricsync

import android.media.MediaDataSource
import android.net.Uri
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.lyrics.sync.AudioDelta
import com.music.bitchord.data.runCatchingCancellable
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.StreamContainer
import com.music.bitchord.playback.smart.AudioDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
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

    /** A fetch under way is not cut short, so this much is the most that is still fetched for a song already left. */
    private const val PIECE_BYTES = MB
    private const val SAME_LENGTH_MS = 1_000L

    /** How far from where it was asked to begin a sound may: a codec's own run-in, and no more. */
    private const val START_WITHIN_SEC = 0.1

    /** One at a time: a head unpacked is several megabytes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val unpacking = Dispatchers.Default.limitedParallelism(1)

    /** Not the swap's own: a second swap waits for the first one's job to end, and must not wait for this. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** What the last swap set going. */
    private var running: Job? = null

    /** The beginning of one sound: its loudness curve, and where the decoder really began. */
    internal class Head(val curve: DoubleArray, val startSec: Double)

    /**
     * [stream] took over [trackKey] at [uri], after a sound that is [playedMs] long.
     * Fetches its beginning, [leastBytes] of it as ever, and more where it is about to
     * be measured; [swap] does not wait for that, and only a cancelled one stops it here. Called on the main thread, so the cache is only asked
     * later: its lock is shared with whoever is writing to it.
     */
    fun afterSwap(swap: CoroutineScope, trackKey: String, uri: Uri, stream: SourceStream, playedMs: Long, leastBytes: Long) {
        if (!swap.isActive) return
        val audioKey = TrackSounds.audioKeyOf(trackKey, stream)
        // Said before the cache is asked, so that an automatic value holds from the swap on.
        val measured = audioKey?.takeIf {
            mayMeasure(trackKey, stream, ListenTogether.state.value.inParty) &&
                LyricsSync.measurementBegins(trackKey, it, sameLength(playedMs, (stream.durationSec ?: 0) * 1_000L))
        }
        // A sound in pieces has no file in the cache to be read back from: it goes from hand to hand.
        var segments: DashHead.Sound? = null
        alongside(
            trackKey,
            measured,
            // Always YouTube's own, also after a swap from another source; never fetched for this.
            original = { AudioCache.renditionsOf(uri).filter { AudioCache.heldByYouTube(it.key) }.maxByOrNull { it.cachedPrefix } },
            fetch = { youtube ->
                // Not knowing the connection is no leave to spend on it.
                val bytes = if (youtube != null) max(leastBytes, headBytes(stream.format, AppSettings.meteredConnection.value != false)) else leastBytes
                fetchOf(
                    stream.url,
                    compared = youtube != null,
                    file = {
                        inPieces(bytes, { AudioCache.contentLengthOf(uri) }, { AudioCache.cachedPrefixBytes(uri) }) { at, length ->
                            // In a party nothing is measured, and what is only for that is not fetched.
                            if (at < leastBytes || !ListenTogether.state.value.inParty) AudioCache.warmRange(uri, at, length)
                        }
                    },
                    segments = {
                        val wanted = { !ListenTogether.state.value.inParty && LyricsSync.isPlaying(trackKey, audioKey!!) }
                        segments = outsideParty(ListenTogether.state.map { it.inParty }) { DashHead.fetch(stream.url, stream.headers, bytes, wanted) }
                    },
                )
            },
            measure = { youtube, left ->
                val sound = segments.also { segments = null }
                if (DashHead.reads(stream.url) && sound == null) null else measure(trackKey, audioKey!!, uri, sound, youtube, playedMs, left)
            },
        )
    }

    /**
     * Fetches, then measures [audioKey] if there is one and an [original] to compare
     * with. Ends as soon as [trackKey] is no longer the song playing, which it is not
     * either once the service stops, and gives way to the next swap's.
     */
    @Synchronized
    internal fun <T : Any> alongside(
        trackKey: String,
        audioKey: String?,
        original: () -> T?,
        fetch: suspend (T?) -> Unit,
        measure: (T, () -> Boolean) -> AudioDelta?,
    ): Job {
        running?.cancel()
        return scope.launch(TrackLog.about(trackKey)) {
            val work = this
            val leaving = launch {
                LyricsSync.untilLeft(trackKey)
                work.cancel()
            }
            val youtube = audioKey?.let { runCatching(original).getOrNull() }
            if (audioKey != null && youtube == null) LyricsSync.measurementEnds(trackKey, audioKey, null)
            runCatchingCancellable { fetch(youtube) }
            if (audioKey != null && youtube != null) {
                val found = withContext(unpacking) { runCatching { measure(youtube) { !work.isActive } }.getOrNull() }
                LyricsSync.measurementEnds(trackKey, audioKey, found)
            }
            leaving.cancel()
        }.also { running = it }
    }

    /**
     * The first [bytes], a piece at a time: cancelling is only heeded between two.
     * Stops at the end of the file, and where a piece did not land.
     */
    internal suspend fun inPieces(bytes: Long, size: () -> Long, cached: () -> Long, fetch: suspend (Long, Long) -> Unit) {
        var at = 0L
        while (at < bytes) {
            coroutineContext.ensureActive()
            val length = min(PIECE_BYTES, bytes - at)
            fetch(at, length)
            at += length
            if (cached() < at || size() in 1..at) return
        }
    }

    /** What [fetch] comes back with, or null as soon as a [party] begins, which breaks it off. */
    internal suspend fun <T : Any> outsideParty(party: Flow<Boolean>, fetch: suspend () -> T?): T? =
        merge<T?>(flow { emit(fetch()) }, party.filter { it }.map { null }).first()

    /**
     * How the beginning of [url] is had: a [file]'s whether or not it is [compared],
     * as Automix reads it too, and [segments] only to be compared. A playlist's is not.
     */
    internal suspend fun fetchOf(url: String, compared: Boolean, file: suspend () -> Unit, segments: suspend () -> Unit) = when {
        !StreamContainer.isManifest(url) -> file()
        compared && DashHead.reads(url) -> segments()
        else -> Unit
    }

    /** Compares [original] with the sound in [segments], or without any with the file at [uri]. */
    private fun measure(trackKey: String, audioKey: String, uri: Uri, segments: DashHead.Sound?, original: AudioCache.Rendition, playedMs: Long, left: () -> Boolean): AudioDelta? {
        val abort = { left() || ListenTogether.state.value.inParty || !LyricsSync.isPlaying(trackKey, audioKey) }
        val copy = if (segments != null) null else AudioCache.cacheKeyOf(uri).let { key -> AudioCache.renditionsOf(uri).firstOrNull { it.key == key } } ?: return null
        val lengthMs = if (copy == null) segments?.lengthMs else AudioCache.renditionDataSource(uri, copy).use { source ->
            if (copy.contentLength > 0) AudioDecoder.containerDurationSeconds(CachedHead(source, copy.contentLength, copy.cachedPrefix)) else null
        }?.let { (it * 1_000).toLong() }
        if (lengthMs != null && !sameLength(playedMs, lengthMs)) LyricsSync.holdNoLonger(trackKey, audioKey)
        fun head(of: AudioCache.Rendition) =
            if (abort()) null else AudioCache.renditionDataSource(uri, of).use { headOf(it, of.contentLength, of.cachedPrefix, abort) }
        val youtube = head(original)
        val lossless = when {
            youtube == null || abort() -> null
            copy != null -> head(copy)
            else -> segments?.source?.let { headOf(it, it.size, it.size, abort) }
        }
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

    /** Whether there is a YouTube sound to compare with, and one this phone can open from its beginning. */
    internal fun mayMeasure(trackKey: String, stream: SourceStream, inParty: Boolean): Boolean =
        (!StreamContainer.isManifest(stream.url) || DashHead.reads(stream.url)) && !inParty && stream.format.codec != "alac" && TrackSounds.isYouTube(trackKey) && TrackSounds.audioKeyOf(trackKey, stream) != null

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
