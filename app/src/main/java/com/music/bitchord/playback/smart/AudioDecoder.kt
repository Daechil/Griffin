/*
 * Modeled on Orchard's own AudioDecoder (https://github.com/SFG5453/Orchard),
 * scoped down to the platform MediaCodec path — Orchard prefers a native
 * libopus decode with the platform decoder as its documented fallback; this
 * only needs the fallback, since BitChord has no reason to carry a second
 * Opus decoder purely for background analysis.
 *
 * Copyright (C) 2026 Kushagra Singh
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General
 * Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.music.bitchord.playback.smart

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Decodes a region of a cached track to mono float PCM, for [TrackAnalyzer].
 *
 * Only a region: a transition only ever reads the tail of the outgoing track
 * and the head of the incoming one, not either track in full, and decoding a
 * whole album's worth of audio to analyse thirty seconds of it would cost
 * battery for nothing.
 *
 * Everything here is best-effort. A codec that will not configure, a
 * container Android cannot parse, a region past the end — all return null,
 * and the caller falls back to no analysis, which the transition policy
 * already handles as its bottom rung.
 */
object AudioDecoder {

    private const val TAG = "BitChordAudioDecoder"
    private const val TIMEOUT_US = 10_000L

    /** Decoded mono PCM at the container's own sample rate; the caller resamples. */
    data class Pcm(val samples: FloatArray, val sampleRate: Double)

    /**
     * Decoded planar stereo PCM at the container's own sample rate.
     *
     * Planar rather than interleaved because the only consumer is the vocal
     * front end, which wants one array per channel; a mono source is widened
     * by sharing the same samples on both sides, which is what the model was
     * trained to see for centre-panned material anyway.
     */
    data class StereoPcm(val left: FloatArray, val right: FloatArray, val sampleRate: Double)

    /**
     * Reads the audio duration a fully-cached container advertises, without
     * decoding it. Queue metadata isn't always trustworthy, so this is the
     * fallback [TrackAnalyzer] reaches for when a track's own duration is
     * missing or non-finite.
     */
    fun containerDurationSeconds(source: MediaDataSource): Double? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(source)
            (0 until extractor.trackCount)
                .mapNotNull { index ->
                    val format = extractor.getTrackFormat(index)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: return@mapNotNull null
                    if (!mime.startsWith("audio/") || !format.containsKey(MediaFormat.KEY_DURATION)) {
                        return@mapNotNull null
                    }
                    format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0 }?.div(1_000_000.0)
                }
                .maxOrNull()
                ?.takeIf { it.isFinite() && it > 0 }
        } catch (error: Exception) {
            Log.w(TAG, "Could not read duration from cached media", error)
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Decodes [startSeconds] to [endSeconds] of [source], downmixed to mono at
     * the container's native rate.
     *
     * The extractor seeks to the closest sync sample at or before the
     * requested start, so a little more audio than asked for may come back at
     * the front; the caller is given the real start via the returned offset
     * so frame indices still map to true track times.
     *
     * [abort] is polled once per pass of the decode loop; answering true
     * abandons the decode as if it had failed. A whole-track decode is the
     * longest single thing analysis does, and it holds tens of megabytes of
     * PCM while it runs, so the caller that no longer wants the answer wants
     * it stopped rather than merely ignored.
     */
    /**
     * Reusable per-[decodeRaw] scratch allocations so decoding a track region
     * does not allocate temporary [ShortArray], [ByteBuffer], or
     * [MediaCodec.BufferInfo] instances on every output buffer.
     */
    private class DecodeScratch {
        val convertedInfo = MediaCodec.BufferInfo()
        var convertedBuffer: ByteBuffer = ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN)
        var frameScratch: ShortArray = ShortArray(0)

        fun frameBuffer(channels: Int): ShortArray {
            if (frameScratch.size < channels) {
                frameScratch = ShortArray(channels)
            }
            return frameScratch
        }

        fun ensureConvertedBuffer(byteCount: Int): ByteBuffer {
            if (convertedBuffer.capacity() < byteCount) {
                convertedBuffer = ByteBuffer.allocate(byteCount).order(ByteOrder.LITTLE_ENDIAN)
            }
            convertedBuffer.clear()
            convertedBuffer.limit(byteCount)
            return convertedBuffer
        }
    }

    fun decodeRegion(
        source: MediaDataSource,
        startSeconds: Double,
        endSeconds: Double,
        abort: () -> Boolean = { false },
    ): Pair<Pcm, Double>? {
        val chunks = ArrayList<FloatArray>()
        val decoded = decodeRaw(source, startSeconds, endSeconds, abort) { buffer, info, channels, _, scratch ->
            chunks += toMono(buffer, info, channels, scratch)
        } ?: return null
        return Pcm(flatten(chunks), decoded.first) to decoded.second
    }

    /**
     * As [decodeRegion], but keeping the two channels apart.
     *
     * Only the vocal front end needs this: open-unmix was trained on stereo,
     * and handing it a duplicated mono mix throws away the very stereo
     * information it uses to tell a centred vocal from the instruments
     * around it.
     */
    fun decodeRegionStereo(
        source: MediaDataSource,
        startSeconds: Double,
        endSeconds: Double,
        abort: () -> Boolean = { false },
    ): Pair<StereoPcm, Double>? {
        val left = ArrayList<FloatArray>()
        val right = ArrayList<FloatArray>()
        val decoded = decodeRaw(source, startSeconds, endSeconds, abort) { buffer, info, channels, _, scratch ->
            toStereo(buffer, info, channels, left, right, scratch)
        } ?: return null
        return StereoPcm(flatten(left), flatten(right), decoded.first) to decoded.second
    }

    /**
     * As [decodeRegion], but handing each decoded mono chunk to [onChunk] instead
     * of keeping it, so a caller that only reduces the audio never holds the
     * region. Returns the output rate paired with the region's real start.
     */
    fun streamRegion(
        source: MediaDataSource,
        startSeconds: Double,
        endSeconds: Double,
        abort: () -> Boolean = { false },
        onChunk: (samples: FloatArray, atSeconds: Double, sampleRate: Int) -> Unit,
    ): Pair<Double, Double>? =
        decodeRaw(source, startSeconds, endSeconds, abort) { buffer, info, channels, rate, scratch ->
            onChunk(toMono(buffer, info, channels, scratch), info.presentationTimeUs / 1_000_000.0, rate)
        }

    /** Concatenates the decoded chunks into one contiguous buffer. */
    private fun flatten(chunks: List<FloatArray>): FloatArray {
        val samples = FloatArray(chunks.sumOf { it.size })
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(samples, offset)
            offset += chunk.size
        }
        return samples
    }

    /**
     * Runs the decode loop, handing each output buffer to [onBuffer], and
     * returns the output sample rate paired with the region's real start.
     *
     * Shared by the mono and stereo entry points so there is one dequeue loop
     * to get right rather than two that can drift apart; all that differs
     * between them is how a buffer is reduced, which is what [onBuffer] owns.
     */
    private fun decodeRaw(
        source: MediaDataSource,
        startSeconds: Double,
        endSeconds: Double,
        abort: () -> Boolean,
        onBuffer: (ByteBuffer, MediaCodec.BufferInfo, Int, Int, DecodeScratch) -> Unit,
    ): Pair<Double, Double>? {
        if (endSeconds <= startSeconds) return null
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(source)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null

            val startUs = (startSeconds * 1_000_000).toLong()
            val endUs = (endSeconds * 1_000_000).toLong()
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            codec = runCatching { MediaCodec.createDecoderByType(mime) }
                .onFailure { Log.w(TAG, "No decoder for $mime", it) }
                .getOrNull() ?: return null
            // Everything below reads 16-bit samples; ask for them (a decoder may still say otherwise).
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            codec.configure(format, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val scratch = DecodeScratch()
            var outputChannels = format.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 1
            var outputRate = format.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: 0
            var outputEncoding = AudioFormat.ENCODING_PCM_16BIT
            var actualStartSeconds = -1.0
            var sawFirstSample = false
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                // Polled at the top of the loop rather than only around the
                // model passes that follow: everything decoded so far goes with
                // it, and on a long track that is most of what the analysis
                // costs in both time and heap. `finally` still tears the codec
                // and extractor down.
                if (abort()) return null
                // Every free input slot is filled, and every ready output
                // drained, before anything waits. Feeding one packet and then
                // blocking for its frame left the loop waiting on the codec's
                // latency once per 20 ms Opus frame: about 6 ms each, which is
                // most of what decoding a region cost. It only blocks now when
                // neither side could move.
                var progressed = false
                while (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(0L)
                    if (inputIndex < 0) break
                    val inputBuffer = codec.getInputBuffer(inputIndex) ?: break
                    progressed = true
                    val sampleSize = extractor.readSampleData(inputBuffer, 0)
                    val sampleTimeUs = extractor.sampleTime
                    if (sampleSize < 0 || (sampleTimeUs in 0..Long.MAX_VALUE && sampleTimeUs > endUs)) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inputIndex, 0, sampleSize, sampleTimeUs, 0)
                        extractor.advance()
                    }
                }

                var timeout = if (progressed) 0L else TIMEOUT_US
                while (!outputDone) {
                    val outputIndex = codec.dequeueOutputBuffer(bufferInfo, timeout)
                    if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    timeout = 0L
                    when (outputIndex) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFormat = codec.outputFormat
                            outputRate = newFormat.intOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: outputRate
                            outputChannels = newFormat.intOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: outputChannels
                            outputEncoding = newFormat.intOrNull(MediaFormat.KEY_PCM_ENCODING) ?: outputEncoding
                        }
                        MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                        else -> if (outputIndex >= 0) {
                            if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                outputDone = true
                            }
                            if (bufferInfo.size > 0) {
                                if (!sawFirstSample) {
                                    actualStartSeconds = bufferInfo.presentationTimeUs / 1_000_000.0
                                    sawFirstSample = true
                                }
                                codec.getOutputBuffer(outputIndex)?.let { output ->
                                    if (outputEncoding == AudioFormat.ENCODING_PCM_16BIT) {
                                        onBuffer(output, bufferInfo, outputChannels, outputRate, scratch)
                                    } else {
                                        val pcm16 = pcmTo16BitInto(
                                            src = output,
                                            offset = bufferInfo.offset,
                                            size = bufferInfo.size,
                                            encoding = outputEncoding,
                                        ) { byteCount ->
                                            scratch.ensureConvertedBuffer(byteCount)
                                        }
                                        scratch.convertedInfo.set(
                                            0,
                                            pcm16.remaining(),
                                            bufferInfo.presentationTimeUs,
                                            bufferInfo.flags,
                                        )
                                        onBuffer(pcm16, scratch.convertedInfo, outputChannels, outputRate, scratch)
                                    }
                                }
                                if (bufferInfo.presentationTimeUs > endUs) outputDone = true
                            }
                            codec.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
            }

            if (!sawFirstSample || outputRate <= 0) return null
            return outputRate.toDouble() to actualStartSeconds
        } catch (error: Exception) {
            Log.w(TAG, "Region decode failed", error)
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /** Downmixes one 16-bit PCM output buffer to mono float in [-1, 1]. */
    private fun toMono(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        scratch: DecodeScratch,
    ): FloatArray {
        val safeChannels = max(1, channels)
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(0)
        buffer.limit(info.offset + info.size)
        buffer.position(info.offset)
        val shorts = buffer.asShortBuffer()
        val frames = shorts.remaining() / safeChannels
        val mono = FloatArray(frames)
        when (safeChannels) {
            1 -> {
                for (index in 0 until frames) {
                    mono[index] = shorts.get() / 32768f
                }
            }
            2 -> {
                for (index in 0 until frames) {
                    val leftSample = shorts.get().toInt()
                    val rightSample = shorts.get().toInt()
                    mono[index] = (leftSample + rightSample) / 65536f
                }
            }
            else -> {
                val frame = scratch.frameBuffer(safeChannels)
                for (index in 0 until frames) {
                    shorts.get(frame, 0, safeChannels)
                    var sum = 0
                    for (channel in 0 until safeChannels) sum += frame[channel]
                    mono[index] = (sum / safeChannels.toFloat()) / 32768f
                }
            }
        }
        return mono
    }

    /**
     * Splits one 16-bit PCM output buffer into planar left/right float in
     * [-1, 1], appending each to its own accumulator.
     *
     * A mono source is widened by giving both sides the same samples, and
     * anything above two channels keeps only the first two: the model's input
     * is stereo, and a downmix of a 5.1 track would put the centre channel —
     * where the vocal usually is — into both sides at half level, which is
     * the opposite of helpful for telling a vocal apart from the bed.
     */
    private fun toStereo(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        left: MutableList<FloatArray>,
        right: MutableList<FloatArray>,
        scratch: DecodeScratch,
    ) {
        val safeChannels = max(1, channels)
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(0)
        buffer.limit(info.offset + info.size)
        buffer.position(info.offset)
        val shorts = buffer.asShortBuffer()
        val frames = shorts.remaining() / safeChannels
        val leftChunk = FloatArray(frames)
        val rightChunk = FloatArray(frames)
        when (safeChannels) {
            1 -> {
                for (index in 0 until frames) {
                    val sample = shorts.get() / 32768f
                    leftChunk[index] = sample
                    rightChunk[index] = sample
                }
            }
            2 -> {
                for (index in 0 until frames) {
                    leftChunk[index] = shorts.get() / 32768f
                    rightChunk[index] = shorts.get() / 32768f
                }
            }
            else -> {
                val frame = scratch.frameBuffer(safeChannels)
                for (index in 0 until frames) {
                    shorts.get(frame, 0, safeChannels)
                    leftChunk[index] = frame[0] / 32768f
                    rightChunk[index] = frame[1] / 32768f
                }
            }
        }
        left += leftChunk
        right += rightChunk
    }

    private fun MediaFormat.intOrNull(key: String): Int? = if (containsKey(key)) getInteger(key) else null
}

/**
 * Re-encodes one decoder output buffer as little-endian 16-bit PCM, for decoders
 * that answer a hi-res stream in float, 24-bit, 32-bit or 8-bit instead.
 * An encoding it doesn't know comes back empty rather than as noise.
 */
internal fun pcmTo16Bit(src: ByteBuffer, offset: Int, size: Int, encoding: Int): ByteBuffer =
    pcmTo16BitInto(src, offset, size, encoding) { byteCount ->
        ByteBuffer.allocate(byteCount).order(ByteOrder.LITTLE_ENDIAN)
    }

private inline fun pcmTo16BitInto(
    src: ByteBuffer,
    offset: Int,
    size: Int,
    encoding: Int,
    outProvider: (Int) -> ByteBuffer,
): ByteBuffer {
    val prevOrder = src.order()
    val prevPos = src.position()
    val prevLimit = src.limit()
    try {
        src.order(ByteOrder.LITTLE_ENDIAN)
        src.position(0)
        src.limit(offset + size)
        src.position(offset)
        val sampleCount = when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT,
            AudioFormat.ENCODING_PCM_32BIT,
            -> size / 4
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> size / 3
            AudioFormat.ENCODING_PCM_8BIT -> size
            else -> 0
        }
        val out = outProvider(sampleCount * 2)
        out.order(ByteOrder.LITTLE_ENDIAN)
        val outShorts = out.asShortBuffer()
        when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = src.asFloatBuffer()
                for (i in 0 until sampleCount) {
                    val v = floats.get().coerceIn(-1f, 1f)
                    outShorts.put((v * 32767f).toInt().toShort())
                }
            }
            AudioFormat.ENCODING_PCM_32BIT -> {
                val ints = src.asIntBuffer()
                for (i in 0 until sampleCount) {
                    outShorts.put((ints.get() shr 16).toShort())
                }
            }
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                for (i in 0 until sampleCount) {
                    src.get() // the lowest byte is dropped
                    val mid = src.get().toInt() and 0xFF
                    val high = src.get().toInt()
                    outShorts.put(((high shl 8) or mid).toShort())
                }
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                for (i in 0 until sampleCount) {
                    outShorts.put((((src.get().toInt() and 0xFF) - 128) shl 8).toShort())
                }
            }
        }
        out.position(0)
        out.limit(sampleCount * 2)
        return out
    } finally {
        src.position(0)
        src.limit(prevLimit)
        src.position(prevPos)
        src.order(prevOrder)
    }
}
