package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.BiniLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository.Result
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.lyrics.SongMatch
import com.music.bitchord.data.lyrics.TtmlLyrics
import com.music.bitchord.data.runCatchingCancellable
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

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

    /** How far apart a stated length and the song's may be; see [lengthFit]. */
    private const val RIGHT_MS = 3_000L
    private const val RIGHT_FOR_SAME_NAMES_MS = 6_000L
    private const val SUSPECT_MS = 10_000L

    /** Asked by the id of the video that plays: whatever they answer is timed to it. */
    internal val BY_VIDEO = setOf(LyricsSource.YOUTUBE_TRANSCRIPT, LyricsSource.YOUTUBE_MUSIC)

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

    // ---- The length a provider states -------------------------------------------

    /** What a provider said about the cut its words are timed to: its length, and the names it is filed under. */
    data class Cut(val seconds: Double, val title: String? = null, val artist: String? = null, val byRecording: Boolean = false)

    enum class Fit { RIGHT, SUSPECT, WRONG }

    /**
     * A stated length held against the song's, by the same steps as the desktop. Past
     * [SUSPECT_MS] a search by name found another recording, while a document asked for
     * by its recording is only doubted. A length nobody knows says nothing.
     */
    fun lengthFit(durationMs: Long, seconds: Double?, exactly: Boolean = false, byRecording: Boolean = false): Fit {
        if (durationMs <= 0 || seconds == null || seconds <= 0) return Fit.RIGHT
        val gap = abs(durationMs - seconds * 1_000).roundToLong()
        return when {
            gap <= if (exactly) RIGHT_FOR_SAME_NAMES_MS else RIGHT_MS -> Fit.RIGHT
            gap <= SUSPECT_MS || byRecording -> Fit.SUSPECT
            else -> Fit.WRONG
        }
    }

    private fun fitOf(cut: Cut?, durationMs: Long, title: String, artist: String): Fit =
        if (cut == null) Fit.RIGHT else lengthFit(durationMs, cut.seconds, sameNames(title, artist, cut), cut.byRecording)

    /** [judged] by the lines themselves and by the [cut] they were timed to; null when that is another recording. */
    fun held(result: Result, durationMs: Long, title: String, artist: String, cut: Cut?): Result? {
        if (cut == null || result.source in BY_VIDEO) return judged(result, durationMs)
        val fit = fitOf(cut, durationMs, title, artist)
        if (fit == Fit.WRONG) return null
        val judged = judged(result, durationMs)
        val suspect = judged.timingSuspect || (fit == Fit.SUSPECT && Retime.isTimed(result.lines))
        return judged.copy(lines = StatedLines(result.lines, cut), timingSuspect = suspect)
    }

    /** The names agree letter for letter, whatever their case, accents and punctuation. */
    private fun sameNames(title: String, artist: String, cut: Cut): Boolean =
        artist.isNotBlank() && letters(title).let { it.isNotEmpty() && it == letters(cut.title.orEmpty()) } && SongMatch.sameArtists(artist, cut.artist.orEmpty())

    internal fun letters(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKD).replace(ACCENTS, "").lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private val ACCENTS = Regex("""\p{Mn}+""")

    /** A provider's lines, with what it says about their cut. They travel as the plain list every caller already takes. */
    private class StatedLines(private val lines: List<LyricLine>, val cut: Cut) : AbstractList<LyricLine>() {
        override val size: Int get() = lines.size
        override fun get(index: Int): LyricLine = lines[index]
    }

    /** [lines] of a cut [length] long, in seconds or in milliseconds; as they are where nobody says how long. */
    fun stated(lines: List<LyricLine>, length: Number?, title: String? = null, artist: String? = null, byRecording: Boolean = false): List<LyricLine> {
        val seconds = length?.toDouble()?.let { if (it > 10_000) it / 1_000 else it }?.takeIf { it > 0 } ?: return lines
        return StatedLines(lines, Cut(seconds, title, artist, byRecording))
    }

    fun cutOf(lines: List<LyricLine>?): Cut? = (lines as? StatedLines)?.cut

    /** How long the provider said the cut is, of lines a screen may already have had their times taken off. */
    fun statedSeconds(lines: List<LyricLine>?): Double? = cutOf(lines)?.seconds ?: (lines as? DoubtedLines)?.statedSeconds

    /** The length a TTML document gives itself, in seconds; null where it says nothing usable. */
    fun bodySeconds(ttml: String): Double? =
        BODY_LENGTH.find(ttml)?.groupValues?.get(1)?.let(TtmlLyrics::time)?.takeIf { it > 0 }?.div(1_000.0)

    private val BODY_LENGTH = Regex("""<body\b[^>]*\sdur\s*=\s*["']([^"']+)["']""")

    // ---- The recording ---------------------------------------------------------

    /** Whether [match] says which recording plays: the song's length is known, its own is right by it, and its words fit in it and go on past its start. */
    fun proven(match: BiniLyrics.Match, durationMs: Long, title: String, artist: String): Boolean =
        durationMs > 0 && fitOf(cutOf(match.lines), durationMs, title, artist) == Fit.RIGHT &&
            !runsPast(match.lines, durationMs) && !breaksOff(match.lines, durationMs)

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
        title: String,
        artist: String,
        get: suspend (String) -> String?,
        remember: (String) -> Unit,
    ): String? {
        if (known != null || hit == null || durationMs <= 0 || source !in BY_RECORDING) return known
        val match = runCatchingCancellable { BiniLyrics.lyricsFor(hit, get) }.getOrNull() ?: return null
        return match.isrc?.takeIf { proven(match, durationMs, title, artist) }?.also(remember)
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
        if (result.timingSuspect) result.copy(lines = DoubtedLines(result.lines.mapNotNull(::untimed), timed = false, statedSeconds(result.lines))) else result

    /** For a source picked by hand: the times stay, since that was a choice, and only the notice comes with them. */
    fun asPicked(result: Result): Result =
        if (result.timingSuspect) result.copy(lines = DoubtedLines(result.lines, timed = true, statedSeconds(result.lines))) else result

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
    class DoubtedLines(private val lines: List<LyricLine>, val timed: Boolean, val statedSeconds: Double? = null) : AbstractList<LyricLine>() {
        override val size: Int get() = lines.size
        override fun get(index: Int): LyricLine = lines[index]
    }
}
