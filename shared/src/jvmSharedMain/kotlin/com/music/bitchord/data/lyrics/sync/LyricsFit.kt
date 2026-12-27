package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.BiniLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository.Result
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.runCatchingCancellable
import kotlin.math.abs

/**
 * KO: whether found lyrics are timed to the recording that is playing. Doubtful
 * ones keep their times and carry a mark; only [forDisplay] takes the times off,
 * on a copy, for whoever draws them.
 */
object LyricsFit {

    /** A last line that starts this long after the song ended was timed to a longer cut. */
    private const val PAST_END_MS = 2_000L

    /** A song this long, with no more lines than these, all sung by then, came with a document that broke off. */
    private const val LONG_SONG_MS = 90_000L
    private const val FEW_LINES = 3
    private const val BARELY_BEGUN_MS = 3_000L

    /** Asked by the id of the video that plays: whatever they answer is timed to it. */
    private val BY_VIDEO = setOf(LyricsSource.YOUTUBE_TRANSCRIPT, LyricsSource.YOUTUBE_MUSIC)

    /** Asked by the recording's ISRC once it is known, besides [BiniLyrics] itself. */
    private val BY_RECORDING = setOf(LyricsSource.LRC_RED, LyricsSource.LYRICS_PLUS)

    /** Whether a sung line starts after the song has ended. A length of 0 is unknown, and says nothing. */
    fun runsPast(lines: List<LyricLine>, durationMs: Long): Boolean =
        durationMs > 0 && lines.any { it.text.isNotBlank() && it.timeMs > durationMs + PAST_END_MS }

    /** Whether timed words stop as the song starts. A single line may be a word called out over an instrumental, so it is left alone. */
    private fun breaksOff(lines: List<LyricLine>, durationMs: Long): Boolean {
        if (durationMs < LONG_SONG_MS || !Retime.isTimed(lines)) return false
        val sung = lines.filter { it.text.isNotBlank() }
        return sung.size in 2..FEW_LINES && sung.all { it.endMs <= BARELY_BEGUN_MS }
    }

    /** [result], marked where its times cannot be this song's. Nothing else about it changes. */
    fun judged(result: Result, durationMs: Long): Result =
        if (result.source !in BY_VIDEO && (runsPast(result.lines, durationMs) || breaksOff(result.lines, durationMs))) result.copy(timingSuspect = true) else result

    // ---- The recording ---------------------------------------------------------

    /** Whether [match] says which recording plays: the song's length is known, and its words fit in it. */
    fun proven(match: BiniLyrics.Match, durationMs: Long): Boolean = durationMs > 0 && !runsPast(match.lines, durationMs)

    /**
     * The ISRC [source] may ask by: what was [known] before the lookup, else that of
     * [hit] once its own words have been read and fit the song. Only the sources that
     * use one wait for that; [get] shares the download with [BiniLyrics].
     */
    suspend fun isrcFor(
        source: LyricsSource,
        known: String?,
        hit: BiniLyrics.Hit?,
        durationMs: Long,
        get: suspend (String) -> String?,
        remember: (String) -> Unit,
    ): String? {
        if (known != null || hit == null || durationMs <= 0 || source !in BY_RECORDING) return known
        val match = runCatchingCancellable { BiniLyrics.lyricsFor(hit, get) }.getOrNull() ?: return null
        return match.isrc?.takeIf { proven(match, durationMs) }?.also(remember)
    }

    /** How far apart a catalogue's length, in seconds or in milliseconds, and the song's are; 0 where it states none. */
    fun secondsApart(stated: Int?, seconds: Double): Double =
        stated?.let { abs((if (it > 10_000) it / 1000.0 else it.toDouble()) - seconds) } ?: 0.0

    // ---- What a lookup falls back to ----------------------------------------------

    /**
     * Stands in for a lookup's report of each source's answer, and keeps the
     * doubtful ones: the lookup itself takes them for misses, and so goes on to the
     * song's other names, and [best] is what is left when nothing right turned up.
     */
    class Doubted(private val report: ((LyricsSource, Result?) -> Unit)?) : (LyricsSource, Result?) -> Unit {
        private val first = mutableMapOf<LyricsSource, Result?>()
        private val later = mutableMapOf<LyricsSource, Result>()

        override fun invoke(source: LyricsSource, result: Result?) {
            val told = synchronized(this) {
                // A source answers once per name searched under, so a second answer is another name's.
                if (source !in first) first[source] = result else if (result?.timingSuspect == true) later.putIfAbsent(source, result)
                // Doubtful words found before are not unfound by another name's miss.
                if (result == null || result.timingSuspect) doubtful(first[source]) ?: later[source] ?: result else result
            }
            report?.invoke(source, told)
        }

        /** The doubtful answer to settle for: the first name's before another's, then by [order]. */
        @Synchronized
        fun best(order: List<LyricsSource>): Result? {
            val sources = (order + LyricsSource.offered).distinct()
            return sources.firstNotNullOfOrNull { doubtful(first[it]) } ?: sources.firstNotNullOfOrNull { later[it] }
        }

        private fun doubtful(result: Result?): Result? = result?.takeIf { it.timingSuspect }
    }

    // ---- The screen ---------------------------------------------------------------

    /**
     * What a screen that moves by itself draws: doubtful words without their times,
     * [result] itself otherwise. The original is left as it was found.
     */
    fun forDisplay(result: Result): Result =
        if (result.timingSuspect) result.copy(lines = DoubtedLines(result.lines.mapNotNull(::untimed), timed = false)) else result

    /** For a source picked by hand: the times stay, since that was a choice, and only the notice comes with them. */
    fun asPicked(result: Result): Result =
        if (result.timingSuspect) result.copy(lines = DoubtedLines(result.lines, timed = true)) else result

    private fun untimed(line: LyricLine): LyricLine? = line.takeUnless { it.text.isBlank() }?.copy(
        timeMs = 0L,
        words = emptyList(),
        sungUntilMs = null,
        background = line.background?.let(::untimed),
    )

    /**
     * Doubtful lyrics on their way to a screen. They travel as the plain list every
     * screen already takes, so the notice cannot arrive without its lines or outstay them.
     */
    class DoubtedLines(private val lines: List<LyricLine>, val timed: Boolean) : AbstractList<LyricLine>() {
        override val size: Int get() = lines.size
        override fun get(index: Int): LyricLine = lines[index]
    }
}
