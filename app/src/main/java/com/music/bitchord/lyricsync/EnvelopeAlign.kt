package com.music.bitchord.lyricsync

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * KO: how much later the lossless sound of a song starts than YouTube's, from how
 * loud the beginnings of both are, moment by moment. The PC app keeps the same
 * rules (delta/envelope.ts, delta/correlate.ts); deltaGolden.fixture.json, shared
 * by both, holds them to the same answers.
 *
 * The sign: δ(YouTube → lossless) is positive when the same sound comes LATER in
 * the lossless one. What YouTube plays at p is at p + δ there.
 *
 * A wrong answer moves words that were right, so every test in [accept] has to
 * agree on one; otherwise the difference is not known. Pure arithmetic.
 */
object EnvelopeAlign {
    /** Samples a second the curves are made from. */
    const val RATE = 11_025

    /** Points of a curve in a second. They are exactly 0.01 s apart, also where that is no whole number of samples. */
    const val PER_SEC = 100

    /** Only the beginning is compared. */
    const val HEAD_SEC = 30
    private const val WINDOW_SEC = 0.04
    private val WINDOW_POINTS = points(WINDOW_SEC)

    private const val MIN_HEAD_SEC = 10.0
    private const val MAX_MOVE_SEC = 6.0
    private const val MIN_OVERLAP_SEC = 8.0
    private val QUIET = levelOf(-45.0)
    private const val MIN_SWING = 0.3
    private const val MIN_LIKENESS = 0.8

    /** Asked of the whole where only one half can be checked. */
    private const val MIN_LIKENESS_ON_ONE_HALF = 0.85
    private const val MIN_LEAD = 0.1
    private const val RIVAL_FROM_SEC = 0.3

    /** Where both are louder than this the halves are taken from. */
    private val AUDIBLE = levelOf(-50.0)
    private const val HALF_REACH_SEC = 0.5
    private const val HALVES_WITHIN_SEC = 0.02

    /** A likeness over less than this would be nothing over nothing. */
    private const val MIN_DENOMINATOR = 1e-9

    /** The first test that was failed, in their order. */
    enum class Unknown {
        /** Under 10 s of either sound. */
        SHORT,

        /** Next to silence. */
        QUIET,

        /** A sound that hardly changes, or a click in one that does not. */
        FLAT,

        /** Not the same sound. */
        UNLIKE,

        /** Another place fits nearly as well, as on every beat of a loop. */
        RIVAL,

        /** Best where the search ends; the answer may lie beyond. */
        EDGE,

        /** Too little of it is audible to be halved. */
        FAINT,

        /** The halves disagree or cannot be checked: another edit, or another speed. */
        HALVES,
    }

    data class Answer(
        /** δ(YouTube → lossless), in steps of 10. Null when it is not known. */
        val ms: Int? = null,
        /** Why it is not; null when it is. */
        val unknown: Unknown? = null,
        /** Of the move that fits best, believed or not: its size, and how alike the two are there, -1 to 1. */
        val bestMs: Int? = null,
        val likeness: Double? = null,
        /** The likeness of the best other peak. */
        val rival: Double? = null,
        /** Where each half fits best by itself; null for one that says nothing, or was not asked. */
        val halvesMs: Pair<Int?, Int?> = null to null,
    )

    private fun points(sec: Double): Int = (sec * PER_SEC).roundToInt()
    private fun levelOf(db: Double): Double = 10.0.pow(db / 20)
    private fun msOf(move: Int): Int = move * 1_000 / PER_SEC

    /**
     * The loudness curve of one channel's first 30 s, 0 to 1. Point i is the root
     * mean square of the 0.04 s from sample round(i · rate / 100) on; a window past
     * the end is left out, so a curve is 0.03 s shorter than its sound.
     */
    fun envelope(samples: FloatArray, sampleRate: Int = RATE): DoubleArray {
        val window = (WINDOW_SEC * sampleRate).roundToInt()
        val end = min(samples.size, HEAD_SEC * sampleRate)
        if (end < window) return DoubleArray(0)
        return DoubleArray(((end - window).toLong() * PER_SEC / sampleRate).toInt() + 1) { i ->
            val from = min(Math.round(i.toDouble() * sampleRate / PER_SEC).toInt(), end - window)
            var sum = 0.0
            for (s in from until from + window) sum += samples[s].toDouble() * samples[s]
            sqrt(sum / window)
        }
    }

    /** The points of YouTube's curve that have a partner once the lossless one is taken [move] points later. */
    private fun overlap(youtube: DoubleArray, lossless: DoubleArray, move: Int): IntRange =
        max(0, -move) until min(youtube.size, lossless.size - move)

    private val IntRange.size: Int get() = last - first + 1

    /** Pearson's correlation of [at] with the same stretch [move] points later. NaN where there is nothing to correlate. */
    private fun likenessAt(youtube: DoubleArray, lossless: DoubleArray, move: Int, at: IntRange): Double {
        val n = at.size
        if (n <= 0) return Double.NaN
        var a = 0.0
        var b = 0.0
        var aa = 0.0
        var bb = 0.0
        var ab = 0.0
        for (i in at) {
            val y = youtube[i]
            val l = lossless[i + move]
            a += y
            b += l
            aa += y * y
            bb += l * l
            ab += y * l
        }
        val denominator = sqrt(max(0.0, aa - a * a / n) * max(0.0, bb - b * b / n))
        return if (denominator <= MIN_DENOMINATOR) Double.NaN else (ab - a * b / n) / denominator
    }

    /** How alike the two are for every move from -[maxLag] to [maxLag]; NaN for one that could not be worked out. */
    fun correlateAll(youtube: DoubleArray, lossless: DoubleArray, maxLag: Int, minOverlap: Int): DoubleArray =
        DoubleArray(2 * maxLag + 1) { i ->
            val at = overlap(youtube, lossless, i - maxLag)
            if (at.size < minOverlap) Double.NaN else likenessAt(youtube, lossless, i - maxLag, at)
        }

    /** The index of the highest, the first of equals; -1 without one. */
    private fun highest(values: DoubleArray): Int {
        var top = -1
        for (i in values.indices) if (!values[i].isNaN() && (top < 0 || values[i] > values[top])) top = i
        return top
    }

    /** How far apart the loud and the quiet tenth are, over the [mean]. Only asked of what is not silent. */
    private fun swing(values: DoubleArray, mean: Double): Double {
        val sorted = values.sortedArray()
        fun at(q: Double): Double {
            val place = (sorted.size - 1) * q
            val low = floor(place).toInt()
            return sorted[low] + (sorted[min(low + 1, sorted.size - 1)] - sorted[low]) * (place - low)
        }
        return (at(0.9) - at(0.1)) / mean
    }

    /** Why a stretch says nothing about where it fits. Loudness comes first: in silence the swing would be 0 over 0. */
    private fun dullness(youtube: DoubleArray, lossless: DoubleArray, move: Int, at: IntRange): Unknown? {
        if (at.size <= 0) return Unknown.QUIET
        val both = listOf(youtube.copyOfRange(at.first, at.last + 1), lossless.copyOfRange(at.first + move, at.last + 1 + move))
        val means = both.map { it.sum() / it.size }
        if (means.any { !(it >= QUIET) }) return Unknown.QUIET
        return Unknown.FLAT.takeIf { both.indices.any { swing(both[it], means[it]) < MIN_SWING } }
    }

    /**
     * The best of the peaks that are not the one at [top]: past the first dip to each
     * side of it, and 0.3 s away. A curve still rising where the search ends is one.
     */
    private fun rivalOf(likeness: DoubleArray, top: Int): Double? {
        fun dip(step: Int): Int {
            var i = top
            // A NaN is not less than anything, so it ends the way down too.
            while (i + step in likeness.indices && likeness[i + step] <= likeness[i]) i += step
            return i
        }
        val main = dip(-1)..dip(1)
        fun at(i: Int) = likeness.getOrNull(i)?.takeUnless { it.isNaN() } ?: Double.NEGATIVE_INFINITY
        return likeness.indices
            .filter { it !in main && abs(it - top) >= points(RIVAL_FROM_SEC) && !likeness[it].isNaN() }
            .filter { likeness[it] >= at(it - 1) && likeness[it] >= at(it + 1) }
            .maxOfOrNull { likeness[it] }
    }

    /** The move within 0.5 s of [near] that fits a half best. Null when the half says nothing. */
    private fun moveOfHalf(youtube: DoubleArray, lossless: DoubleArray, near: Int, half: IntRange): Int? {
        if (dullness(youtube, lossless, near, half) != null) return null
        val reach = points(HALF_REACH_SEC)
        val top = highest(
            DoubleArray(2 * reach + 1) { i ->
                val move = near - reach + i
                val whole = overlap(youtube, lossless, move)
                likenessAt(youtube, lossless, move, max(whole.first, half.first)..min(whole.last, half.last))
            },
        )
        return if (top < 0) null else near - reach + top
    }

    /** Judges what [correlateAll] found for the two curves, from -maxLag to maxLag. */
    fun accept(likeness: DoubleArray, youtube: DoubleArray, lossless: DoubleArray): Answer {
        val top = highest(likeness)
        val move = if (top < 0) 0 else top - likeness.size / 2
        val at = overlap(youtube, lossless, move)
        val found = if (top < 0) Answer() else Answer(bestMs = msOf(move), likeness = likeness[top], rival = rivalOf(likeness, top))

        dullness(youtube, lossless, move, at)?.let { return found.copy(unknown = it) }
        val alike = found.likeness
        if (alike == null || alike < MIN_LIKENESS) return found.copy(unknown = Unknown.UNLIKE)
        if (found.rival != null && alike - found.rival < MIN_LEAD) return found.copy(unknown = Unknown.RIVAL)
        if (top == 0 || top == likeness.size - 1) return found.copy(unknown = Unknown.EDGE)

        // From the first to the last moment both are audible, in two halves.
        fun heard(i: Int) = youtube[i] > AUDIBLE && lossless[i + move] > AUDIBLE
        val first = at.firstOrNull(::heard) ?: return found.copy(unknown = Unknown.FAINT)
        val end = at.last(::heard) + 1
        if (end - first < points(MIN_OVERLAP_SEC)) return found.copy(unknown = Unknown.FAINT)
        val middle = first + (end - first) / 2
        val early = moveOfHalf(youtube, lossless, move, first until middle)
        val late = moveOfHalf(youtube, lossless, move, middle until end)
        val halved = found.copy(halvesMs = early?.let(::msOf) to late?.let(::msOf))
        fun near(a: Int, b: Int) = abs(a - b) <= points(HALVES_WITHIN_SEC)
        val only = early ?: late
        val agree = when {
            early != null && late != null -> near(early, late)
            else -> only != null && near(only, move) && alike >= MIN_LIKENESS_ON_ONE_HALF
        }
        return if (agree) halved.copy(ms = msOf(move)) else halved.copy(unknown = Unknown.HALVES)
    }

    /** Lays the beginnings of the two sounds over each other. */
    fun compare(youtube: DoubleArray, lossless: DoubleArray): Answer {
        // The last window reaches past its point: a sound is that much longer than its curve.
        val tail = WINDOW_POINTS - 1
        val shorter = min(youtube.size, lossless.size) + tail
        if (shorter < points(MIN_HEAD_SEC)) return Answer(unknown = Unknown.SHORT)
        val reach = min(points(MAX_MOVE_SEC), shorter - points(MIN_OVERLAP_SEC))
        return accept(correlateAll(youtube, lossless, reach, points(MIN_OVERLAP_SEC) - tail), youtube, lossless)
    }
}
