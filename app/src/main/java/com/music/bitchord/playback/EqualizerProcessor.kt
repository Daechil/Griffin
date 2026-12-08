package com.music.bitchord.playback

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.PcmBoundary
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 10-band parametric equaliser, tone controls, pre-amp and left/right balance.
 *
 * ## The layout
 *
 * [EqLayout] fixes the layout of sections. Bands 0 and 9 are shelves (cornered
 * at 60 Hz and 14 kHz); the eight between them are peaking bells. The tone
 * controls (Bass / Treble) share the two shelf sections rather than sitting in
 * series with them, so a curve that touches both adds the two gains together.
 *
 * Balance is an output trim rather than an extra section, and does not run at
 * all for mono files — see [onConfigure].
 *
 * ## State-variable filters
 *
 * Implemented as two-integrator state-variable sections using the bilinear
 * transform with frequency pre-warping (the standard trapezoidal SVF). Chosen
 * because SVFs decouple frequency from Q — changing gain or bandwidth does not
 * shift the centre — and because their internal states stay bounded under
 * parameter modulation, which lets the user drag a band smoothly without
 * generating transients.
 *
 * ## Gliding
 *
 * Every slider change is a target, not a step. The processor updates its
 * coefficients once per [GLIDE_FRAMES] frames, chasing the target curve
 * smoothly. This turns an abrupt preset switch into a short, inaudible glide
 * instead of a transient that would clip or click.
 *
 * ## Overs
 *
 * The make-up only takes back half of a boost ([EqCurve.preampDb]), so the
 * odd peak can land past full scale. On the float path that is left alone
 * here — a later stage may well turn it back down — and caught at the end of
 * the chain by [LoudnessProcessor]'s limiter, which [isShaping] keeps engaged.
 * The 16-bit path has nowhere to keep it, so it runs its own [PeakLimiter].
 */
@UnstableApi
class EqualizerProcessor : BaseAudioProcessor() {

    /** What the processor is aiming at. Swapped whole, never mutated in place. */
    private class Tuning(val curve: EqCurve, val balance: Float) {
        companion object {
            val OFF = Tuning(EqCurve.FLAT, 0f)
        }
    }

    @Volatile
    private var target: Tuning = Tuning.OFF

    private var channelCount = 0
    private var sampleRate = 0

    private val currentGainDb = FloatArray(EqLayout.SLOTS)
    private val currentQ = FloatArray(EqLayout.SLOTS) { 0.707f }
    private var currentPreampDb = 0f
    private var currentBalance = 0f

    private val coeffA1 = FloatArray(EqLayout.SLOTS)
    private val coeffA2 = FloatArray(EqLayout.SLOTS)
    private val coeffA3 = FloatArray(EqLayout.SLOTS)
    private val mixInput = FloatArray(EqLayout.SLOTS)
    private val mixBand = FloatArray(EqLayout.SLOTS)
    private val mixLow = FloatArray(EqLayout.SLOTS)

    /** Which sections are worth running this sub-block, and how many. */
    private val activeSlots = IntArray(EqLayout.SLOTS)
    private val running = BooleanArray(EqLayout.SLOTS)

    /** Audio-thread convergence tracking so settled curves skip per-sub-block transcendentals. */
    private var settled = false
    private var settledTuning: Tuning? = null
    private var cachedActive = 0

    internal val isSettledFastPath: Boolean
        get() = settled

    /** Two integrator states per section, per channel. */
    private var state = FloatArray(0)

    /** Output trim per channel: make-up attenuation, and balance where stereo. */
    private var channelGain = FloatArray(0)

    /** One frame held back on the 16-bit path, so the limiter can see every channel of it. */
    private var frame = FloatArray(0)

    private val limiter = PeakLimiter()

    /**
     * Whether the last float block came out altered. Read by [DspChain] on the
     * audio thread to keep the end-of-chain limiter engaged for as long as
     * this can be pushing peaks past full scale.
     */
    var isShaping: Boolean = false
        private set

    /**
     * Aims the equaliser. Called from whoever owns the settings, not from the
     * audio thread; nothing here is read until the next sub-block boundary.
     *
     * `enabled = false` is a flat curve and a centred balance rather than a
     * bypass flag, so switching the equaliser off glides down to nothing like
     * every other change instead of cutting the current curve out from under a
     * playing track.
     */
    fun setTuning(enabled: Boolean, curve: EqCurve, balance: Float) {
        target = if (enabled) Tuning(curve, balance.coerceIn(-1f, 1f)) else Tuning.OFF
    }

    val isEnabled: Boolean
        get() = target !== Tuning.OFF

    /**
     * Configures the Float32 DSP engine for [sampleRate] and [channelCount].
     */
    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        val requiredSize = channelCount * EqLayout.SLOTS * 2
        if (state.size != requiredSize) {
            state = FloatArray(requiredSize)
        }
        if (channelGain.size != channelCount) {
            channelGain = FloatArray(channelCount) { 1f }
        }
        if (frame.size != channelCount) {
            frame = FloatArray(channelCount)
        }
        running.fill(false)
        limiter.configure(sampleRate)
        snapToTarget()
    }

    /**
     * Processes interleaved Float32 audio samples in [block] in-place.
     * Preserves dynamic headroom without clamping to [-1.0f, +1.0f].
     */
    fun process(block: AudioBlock) {
        val frameCount = block.frameCount
        if (frameCount == 0 || channelCount < 1 || sampleRate <= 0) return

        val tuning = target
        if (tuning !== settledTuning) {
            settled = false
            settledTuning = tuning
        }
        if (isFlat(tuning) && (settled || isSettled(tuning))) {
            if (!settled) {
                snapToTarget(tuning)
                cachedActive = prepareSections()
                prepareChannelGains()
                settled = true
            }
            isShaping = false
            return
        }
        isShaping = true

        if (settled) {
            processFloatRange(block.samples, 0, frameCount, cachedActive)
            flushDenormals(cachedActive)
            return
        }

        var remaining = frameCount
        var frameOffset = 0
        while (remaining > 0) {
            if (settled) {
                processFloatRange(block.samples, frameOffset, remaining, cachedActive)
                flushDenormals(cachedActive)
                break
            }
            val subBlock = min(remaining, GLIDE_FRAMES)
            glideTowards(tuning)
            if (isFullySettled(tuning)) {
                snapToTarget(tuning)
                settled = true
            }
            val active = prepareSections()
            prepareChannelGains()
            cachedActive = active

            processFloatRange(block.samples, frameOffset, subBlock, active)
            flushDenormals(active)
            frameOffset += subBlock
            remaining -= subBlock
        }
    }

    /**
     * 16-bit PCM, any channel count.
     */
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount < 1) {
            Log.w(
                TAG,
                "Equaliser inactive: encoding=${inputAudioFormat.encoding} " +
                    "channels=${inputAudioFormat.channelCount} is not 16-bit PCM",
            )
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() {
        state.fill(0f)
        running.fill(false)
        limiter.reset()
        snapToTarget()
    }

    override fun onReset() {
        state = FloatArray(0)
        channelGain = FloatArray(0)
        frame = FloatArray(0)
        running.fill(false)
        limiter.reset()
        isShaping = false
        settled = false
        settledTuning = null
        cachedActive = 0
        channelCount = 0
        sampleRate = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytesPerFrame = BYTES_PER_SAMPLE * channelCount
        if (bytesPerFrame == 0) return
        val frameCount = inputBuffer.remaining() / bytesPerFrame
        if (frameCount == 0) return
        val outputBuffer = replaceOutputBuffer(frameCount * bytesPerFrame)

        val tuning = target
        if (tuning !== settledTuning) {
            settled = false
            settledTuning = tuning
        }
        if (isFlat(tuning) && (settled || isSettled(tuning))) {
            if (!settled) {
                snapToTarget(tuning)
                cachedActive = prepareSections()
                prepareChannelGains()
                settled = true
            }
            limiter.reset()
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        val invScale = 1.0f / 32768.0f
        if (settled) {
            processPcm16Range(inputBuffer, outputBuffer, frameCount, cachedActive, invScale)
            flushDenormals(cachedActive)
            outputBuffer.flip()
            return
        }

        var remaining = frameCount
        while (remaining > 0) {
            if (settled) {
                processPcm16Range(inputBuffer, outputBuffer, remaining, cachedActive, invScale)
                flushDenormals(cachedActive)
                break
            }
            val block = min(remaining, GLIDE_FRAMES)
            glideTowards(tuning)
            if (isFullySettled(tuning)) {
                snapToTarget(tuning)
                settled = true
            }
            val active = prepareSections()
            prepareChannelGains()
            cachedActive = active

            processPcm16Range(inputBuffer, outputBuffer, block, active, invScale)
            flushDenormals(active)
            remaining -= block
        }
        outputBuffer.flip()
    }

    private fun processFloatRange(samples: FloatArray, frameOffset: Int, frameCount: Int, active: Int) {
        val channels = channelCount
        val slots = activeSlots
        val gains = channelGain
        for (f in 0 until frameCount) {
            val baseIdx = (frameOffset + f) * channels
            for (channel in 0 until channels) {
                var sample = samples[baseIdx + channel]
                for (index in 0 until active) {
                    sample = section(slots[index], channel, sample)
                }
                // Headroom is preserved: sample is stored directly as Float
                samples[baseIdx + channel] = sample * gains[channel]
            }
        }
    }

    private fun processPcm16Range(
        inputBuffer: ByteBuffer,
        outputBuffer: ByteBuffer,
        frameCount: Int,
        active: Int,
        invScale: Float,
    ) {
        val channels = channelCount
        val slots = activeSlots
        val gains = channelGain
        repeat(frameCount) {
            var peak = 0f
            for (channel in 0 until channels) {
                var sample = inputBuffer.short.toFloat() * invScale
                for (index in 0 until active) {
                    sample = section(slots[index], channel, sample)
                }
                sample *= gains[channel]
                frame[channel] = sample
                if (abs(sample) > peak) peak = abs(sample)
            }
            val gain = limiter.gainFor(peak)
            for (channel in 0 until channels) {
                outputBuffer.putShort(PcmBoundary.clamp16FromFloat(frame[channel] * gain))
            }
        }
    }

    // ---- Gliding -----------------------------------------------------------

    private fun snapToTarget() {
        val tuning = target
        snapToTarget(tuning)
        settledTuning = tuning
        if (sampleRate > 0 && channelCount >= 1) {
            cachedActive = prepareSections()
            prepareChannelGains()
            settled = true
        } else {
            cachedActive = 0
            settled = false
        }
    }

    private fun snapToTarget(tuning: Tuning) {
        tuning.curve.gainsDb.copyInto(currentGainDb)
        for (slot in 0 until EqLayout.SLOTS) {
            currentQ[slot] = tuning.curve.qs[slot].coerceAtLeast(MIN_Q)
        }
        currentPreampDb = tuning.curve.preampDb
        currentBalance = tuning.balance
    }

    private fun glideTowards(tuning: Tuning) {
        for (slot in 0 until EqLayout.SLOTS) {
            currentGainDb[slot] = linearGlide(currentGainDb[slot], tuning.curve.gainsDb[slot])
            currentQ[slot] = geometricGlide(currentQ[slot], tuning.curve.qs[slot])
        }
        currentPreampDb = linearGlide(currentPreampDb, tuning.curve.preampDb)
        currentBalance = linearGlide(currentBalance, tuning.balance)
    }

    private fun linearGlide(current: Float, target: Float): Float =
        current + (target - current) * GLIDE_RATE

    private fun geometricGlide(current: Float, target: Float): Float {
        val from = ln(current.coerceAtLeast(MIN_Q))
        val to = ln(target.coerceAtLeast(MIN_Q))
        return exp(from + (to - from) * GLIDE_RATE)
    }

    private fun isFlat(tuning: Tuning): Boolean =
        abs(tuning.balance) < SETTLED_BALANCE &&
            abs(tuning.curve.preampDb) < SETTLED_DB &&
            tuning.curve.gainsDb.all { abs(it) < SETTLED_DB }

    private fun isSettled(tuning: Tuning): Boolean {
        if (abs(currentBalance - tuning.balance) >= SETTLED_BALANCE) return false
        if (abs(currentPreampDb - tuning.curve.preampDb) >= SETTLED_DB) return false
        for (slot in 0 until EqLayout.SLOTS) {
            if (abs(currentGainDb[slot] - tuning.curve.gainsDb[slot]) >= SETTLED_DB) return false
        }
        return true
    }

    private fun isFullySettled(tuning: Tuning): Boolean {
        if (abs(currentBalance - tuning.balance) >= CONVERGED_BALANCE) return false
        if (abs(currentPreampDb - tuning.curve.preampDb) >= CONVERGED_DB) return false
        for (slot in 0 until EqLayout.SLOTS) {
            if (abs(currentGainDb[slot] - tuning.curve.gainsDb[slot]) >= CONVERGED_DB) return false
            val targetQ = tuning.curve.qs[slot].coerceAtLeast(MIN_Q)
            if (abs(currentQ[slot] - targetQ) >= CONVERGED_Q) return false
        }
        return true
    }

    // ---- Coefficients ------------------------------------------------------

    private fun prepareSections(): Int {
        var active = 0
        for (slot in 0 until EqLayout.SLOTS) {
            if (abs(currentGainDb[slot]) >= SETTLED_DB) {
                updateCoefficients(slot)
                activeSlots[active++] = slot
                running[slot] = true
            } else if (running[slot]) {
                clearState(slot)
                running[slot] = false
            }
        }
        return active
    }

    private fun updateCoefficients(slot: Int) {
        if (sampleRate <= 0) return
        val spec = EqLayout.slots[slot]
        val a = 10f.pow(currentGainDb[slot] / 40f)
        val q = currentQ[slot].coerceAtLeast(MIN_Q)
        val base = tan(Math.PI * usableFrequency(spec.frequencyHz) / sampleRate).toFloat()
        val g: Float
        val k: Float
        when (spec.kind) {
            FilterKind.BELL -> {
                g = base
                k = 1f / (q * a)
                mixInput[slot] = 1f
                mixBand[slot] = k * (a * a - 1f)
                mixLow[slot] = 0f
            }
            FilterKind.LOW_SHELF -> {
                g = base / sqrt(a)
                k = 1f / q
                mixInput[slot] = 1f
                mixBand[slot] = k * (a - 1f)
                mixLow[slot] = a * a - 1f
            }
            FilterKind.HIGH_SHELF -> {
                g = base * sqrt(a)
                k = 1f / q
                mixInput[slot] = a * a
                mixBand[slot] = k * (1f - a) * a
                mixLow[slot] = 1f - a * a
            }
        }
        val d = 1f / (1f + g * (g + k))
        coeffA1[slot] = d
        coeffA2[slot] = g * d
        coeffA3[slot] = g * (g * d)
    }

    private fun usableFrequency(hz: Float): Float =
        hz.coerceIn(MIN_HZ, sampleRate * MAX_FREQUENCY_FRACTION)

    private fun prepareChannelGains() {
        val preamp = 10f.pow(currentPreampDb / 20f)
        if (channelCount == 2) {
            channelGain[0] = preamp * min(1f, 1f - currentBalance)
            channelGain[1] = preamp * min(1f, 1f + currentBalance)
        } else {
            channelGain.fill(preamp)
        }
    }

    // ---- Filter ------------------------------------------------------------

    private fun section(slot: Int, channel: Int, input: Float): Float {
        val i = (channel * EqLayout.SLOTS + slot) * 2
        val ic1 = state[i]
        val ic2 = state[i + 1]
        val v3 = input - ic2
        val v1 = coeffA1[slot] * ic1 + coeffA2[slot] * v3
        val v2 = ic2 + coeffA2[slot] * ic1 + coeffA3[slot] * v3
        state[i] = 2f * v1 - ic1
        state[i + 1] = 2f * v2 - ic2
        return mixInput[slot] * input + mixBand[slot] * v1 + mixLow[slot] * v2
    }

    private fun clearState(slot: Int) {
        for (channel in 0 until channelCount) {
            val i = (channel * EqLayout.SLOTS + slot) * 2
            state[i] = 0f
            state[i + 1] = 0f
        }
    }

    private fun flushDenormals(active: Int) {
        for (index in 0 until active) {
            val slot = activeSlots[index]
            for (channel in 0 until channelCount) {
                val i = (channel * EqLayout.SLOTS + slot) * 2
                if (abs(state[i]) < DENORMAL_FLOOR) state[i] = 0f
                if (abs(state[i + 1]) < DENORMAL_FLOOR) state[i + 1] = 0f
            }
        }
    }

    companion object {
        private const val TAG = "BitChordEqualizer"

        private const val BYTES_PER_SAMPLE = 2

        /** Frames between coefficient updates. ~1.5 ms at 44.1 kHz. */
        private const val GLIDE_FRAMES = 64

        /** Per-sub-block glide fraction. ~18 ms time constant — a fast drag still tracks. */
        private const val GLIDE_RATE = 0.08f

        /** Below this a band is doing nothing anyone can hear, so it counts as flat. */
        private const val SETTLED_DB = 0.01f

        /** Same idea for the balance trim, where the scale is -1 to 1. */
        private const val SETTLED_BALANCE = 0.0005f

        /** Tighter thresholds before locking the settled fast path so snapping is inaudible. */
        private const val CONVERGED_DB = 0.001f
        private const val CONVERGED_BALANCE = 0.0001f
        private const val CONVERGED_Q = 0.001f

        private const val MIN_Q = 0.05f
        private const val MIN_HZ = 10f

        /** Keeps `tan` away from its pole at Nyquist. */
        private const val MAX_FREQUENCY_FRACTION = 0.45f

        /** Safe noise floor threshold to prevent floating point denormals. */
        private const val DENORMAL_FLOOR = 1e-12f
    }
}
