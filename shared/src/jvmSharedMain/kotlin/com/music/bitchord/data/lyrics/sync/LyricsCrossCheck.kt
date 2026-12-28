package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository.Result
import com.music.bitchord.data.lyrics.LyricsSource
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * KO: whether lyrics that state no length are another recording's, by when other
 * sources have the same lines. Only a large shift of most of them counts, and only
 * against times there is a reason to believe; in any doubt the lyrics stay.
 */
object LyricsCrossCheck {
    /** So far apart, the same lines are not the same recording's. Right answers were seen up to 5.8 s apart. */
    private const val SHIFTED_MS = 8_000L

    /** Two that are no further apart than this are timed to one recording. */
    private const val AGREE_MS = 3_000L

    /** Lines move alike if this share of them is this near the middle one. */
    private const val ALIKE_MS = 2_500L
    private const val ALIKE_SHARE = 0.7

    /** The fewest lines, and the smallest part of the shorter lyrics, that say anything. */
    private const val MIN_LINES = 5
    private const val MIN_SHARE = 0.25

    /** Within this of each other nearly everywhere, two answers are one document from two hosts. */
    private const val SAME_MS = 20L
    private const val SAME_SHARE = 0.9

    /** How a line begins, in whole letters, so that one broken off elsewhere is still found. A Hangul syllable, or a kana with its mark, is one. */
    private const val KEY_LETTERS = 12
    private val NO_LETTERS = Regex("""[^\p{L}\p{N}]+""")

    /** A length further off than this can be another cut's, whatever its names; see [LyricsFit.lengthFit]. */
    private const val RIGHT_LENGTH_MS = 3_000L

    /** The longest a lookup waits, in all, for others to compare with. */
    internal const val WAIT_MS = 3_000L

    /**
     * [racing] for [com.music.bitchord.data.lyrics.LyricsRepository.pick]: an answer the
     * others' times speak against comes out doubted, and so is passed over. Waits for the
     * others only where there is something to compare, and until one that is right agrees.
     * [onDoubted] hears of each answer doubted here, which its source had reported as a right one.
     */
    fun among(
        racing: List<Pair<LyricsSource, Deferred<Result?>>>,
        durationMs: Long,
        waitMs: Long = WAIT_MS,
        onDoubted: (Result) -> Unit = {},
    ): List<Pair<LyricsSource, suspend () -> Result?>> {
        val until = lazy { System.nanoTime() + waitMs * 1_000_000 }
        return racing.map { (source, job) ->
            source to suspend {
                val found = job.await()
                // Genius has no times, and is not to be asked before the rest have missed.
                val others = racing.filter { it.first != source && it.first != LyricsSource.GENIUS }.map { it.second }
                if (found == null || !statesNothing(found)) {
                    found
                } else {
                    withTimeoutOrNull((until.value - System.nanoTime()) / 1_000_000) { awaitWord(found, others, durationMs) }
                    if (isOff(found, others.mapNotNull(::answered), durationMs)) found.copy(timingSuspect = true).also(onDoubted) else found
                }
            }
        }
    }

    /** Until all of [others] have answered, or one whose times are right has [found]'s. */
    private suspend fun awaitWord(found: Result, others: List<Deferred<Result?>>, durationMs: Long) {
        val pending = others.toMutableList()
        while (pending.isNotEmpty()) {
            val done = select { pending.forEach { job -> job.onJoin { job } } }
            pending -= done
            val answer = answered(done) ?: continue
            if (isRight(answer, durationMs) && shiftOf(found, answer)?.isShifted == false) return
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun answered(job: Deferred<Result?>): Result? = if (job.isCompleted && !job.isCancelled) job.getCompleted() else null

    /**
     * Whether [candidate], stating no length, is timed to another recording than
     * [others] are: than one whose times are right, or than two who agree with each
     * other and are not one document. One whose times are right speaks for it unless
     * they are that far apart; any other only if it agrees, and did not merely copy it.
     */
    fun isOff(candidate: Result, others: List<Result>, durationMs: Long): Boolean {
        if (!statesNothing(candidate)) return false
        val compared = others.filter { it.source != candidate.source && !it.timingSuspect }
            .mapNotNull { other -> shiftOf(candidate, other)?.let { other to it } }
        if (compared.any { (other, shift) -> if (isRight(other, durationMs)) !shift.isShifted else shift.agrees && !shift.isCopy }) return false
        val apart = compared.filter { it.second.isShifted }.map { it.first }
        return apart.any { isRight(it, durationMs) } ||
            apart.indices.any { a -> (a + 1 until apart.size).any { b -> shiftOf(apart[a], apart[b])?.let { it.agrees && !it.isCopy } == true } }
    }

    /** Times that nothing about [result] itself vouches for. */
    private fun statesNothing(result: Result): Boolean =
        !result.timingSuspect && result.source !in LyricsFit.BY_VIDEO && LyricsFit.cutOf(result.lines) == null && Retime.isTimed(result.lines)

    /** The playing video's own, or of a cut as long as the song. */
    private fun isRight(result: Result, durationMs: Long): Boolean = !result.timingSuspect && Retime.isTimed(result.lines) &&
        (result.source in LyricsFit.BY_VIDEO || (durationMs > 0 && LyricsFit.cutOf(result.lines)?.let { abs(durationMs - it.seconds * 1_000) <= RIGHT_LENGTH_MS } == true))

    /** How much later the second has the lines both have, by the middle one. */
    private class Shift(val ms: Long, val isCopy: Boolean) {
        val isShifted: Boolean get() = abs(ms) >= SHIFTED_MS
        val agrees: Boolean get() = abs(ms) <= AGREE_MS
    }

    /** Null where too few lines are common to both, or they are not moved alike. */
    private fun shiftOf(first: Result, second: Result): Shift? {
        if (!Retime.isTimed(first.lines) || !Retime.isTimed(second.lines)) return null
        val from = startsOf(first.lines)
        val to = startsOf(second.lines)
        // A line sung more often in one of them cannot be told which is which.
        val apart = from.flatMap { (key, starts) -> to[key]?.takeIf { it.size == starts.size }?.zip(starts) { b, a -> b - a }.orEmpty() }.sorted()
        if (apart.size < MIN_LINES || apart.size < MIN_SHARE * minOf(from.values.sumOf { it.size }, to.values.sumOf { it.size })) return null
        val middle = apart[apart.size / 2]
        if (apart.count { abs(it - middle) <= ALIKE_MS } < ALIKE_SHARE * apart.size) return null
        return Shift(middle, isCopy = apart.count { abs(it) <= SAME_MS } >= SAME_SHARE * apart.size)
    }

    private fun startsOf(lines: List<LyricLine>): Map<String, List<Long>> =
        lines.groupBy({ keyOf(it.text) }, { it.timeMs }).filterKeys { it.isNotEmpty() }

    /** The letters and digits [text] begins with. The desktop reads a line the same way, but for its length. */
    private fun keyOf(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(NO_LETTERS, "").take(KEY_LETTERS)
}
