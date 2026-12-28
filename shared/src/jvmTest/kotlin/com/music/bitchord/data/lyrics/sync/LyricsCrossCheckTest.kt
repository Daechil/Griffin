package com.music.bitchord.data.lyrics.sync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsRepository.Result
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.lyrics.LyricsSource.BETTER_LYRICS
import com.music.bitchord.data.lyrics.LyricsSource.GENIUS
import com.music.bitchord.data.lyrics.LyricsSource.KUGOU
import com.music.bitchord.data.lyrics.LyricsSource.LRCLIB
import com.music.bitchord.data.lyrics.LyricsSource.LRC_RED
import com.music.bitchord.data.lyrics.LyricsSource.LYRICS_PLUS
import com.music.bitchord.data.lyrics.LyricsSource.UNISON
import com.music.bitchord.data.lyrics.LyricsSource.YOUTUBE_TRANSCRIPT
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lyrics that state no length, held against the times others give the same words. Every word here is made up. */
class LyricsCrossCheckTest {

    private val song = 229_000L

    /** [count] lines, each its own, 5 s apart; [late] ms after where the recording that plays has them. */
    private fun words(late: Long = 0, count: Int = 30, wordSynced: Boolean = false, from: Int = 0): List<LyricLine> = List(count) { at ->
        val start = 20_000L + (from + at) * 5_000L + late
        val text = "made up line ${'a' + (from + at) % 26}${'a' + (from + at) / 26}"
        LyricLine(start, text, words = if (wordSynced) listOf(LyricWord(start, start + 900, text)) else emptyList())
    }

    /** [source]'s answer, and the length it states if [seconds]. */
    private fun says(source: LyricsSource, lines: List<LyricLine>, seconds: Double? = null) = Result(source, LyricsFit.stated(lines, seconds))

    private fun off(candidate: Result, vararg others: Result, durationMs: Long = song) = LyricsCrossCheck.isOff(candidate, others.toList(), durationMs)

    private val early = says(LYRICS_PLUS, words(late = -17_800, wordSynced = true))

    // ---- Another recording's ----------------------------------------------------------

    @Test
    fun `17 s ahead of words whose length is the song's, it is another recording's`() {
        assertTrue(off(early, says(KUGOU, words(), 229.254)))
        assertTrue("and as far behind", off(says(LYRICS_PLUS, words(late = 17_800)), says(KUGOU, words(), 229.254)))
    }

    private fun assertTrue(what: String, value: Boolean) = assertTrue(value, what)
    private fun assertFalse(what: String, value: Boolean) = assertFalse(value, what)

    @Test
    fun `captions of the playing video count as its length does`() = assertTrue(off(early, says(YOUTUBE_TRANSCRIPT, words(late = 300))))

    @Test
    fun `two who state no length either, but agree with each other`() {
        assertTrue(off(early, says(UNISON, words(late = 400)), says(LRCLIB, words())))
        assertFalse("one alone may be the wrong one", off(early, says(UNISON, words())))
        assertFalse("they do not agree", off(early, says(UNISON, words()), says(LRCLIB, words(late = 12_000))))
        assertFalse("one document handed on twice", off(early, says(BETTER_LYRICS, words()), says(UNISON, words(late = 1))))
    }

    @Test
    fun `lines cut in other places are still told by their beginnings`() {
        val joined = words().chunked(2).map { (first, second) -> first.copy(text = first.text + " " + second.text) }
        assertTrue(off(early, says(KUGOU, joined, 229.0)))
    }

    // ---- The same recording's ------------------------------------------------------------

    @Test
    fun `a length of its own, or no other times, settles it`() {
        assertFalse(off(says(LRC_RED, words(late = -17_800), 230.0), says(KUGOU, words(), 229.0)))
        assertFalse(off(says(YOUTUBE_TRANSCRIPT, words(late = -17_800)), says(KUGOU, words(), 229.0)))
        assertFalse(off(early))
        assertFalse("plain words", off(early, says(KUGOU, words().map { it.copy(timeMs = 0) }, 229.0)))
        assertFalse("itself", off(early, early.copy(lines = LyricsFit.stated(words(), 229.0))))
    }

    /** The most the 24 tuning songs' right answers were apart was 5.8 s, KuGou's of a cut 5 s longer. */
    @Test
    fun `seconds apart are the same recording`() {
        for (late in listOf(-7_900L, -5_800L, -3_000L, -1_300L, 0L, 1_000L, 2_000L, 3_000L, 7_900L)) {
            assertFalse("$late", off(says(LYRICS_PLUS, words(late)), says(KUGOU, words(), 229.0), says(LRCLIB, words(), 229.0)))
        }
        for (late in listOf(-8_000L, 8_000L)) assertTrue("$late", off(says(LYRICS_PLUS, words(late)), says(KUGOU, words(), 229.0)))
    }

    @Test
    fun `credits ahead and an end left out are no shift`() {
        val credits = listOf(LyricLine(0, "written by somebody"), LyricLine(2_000, "composed by another"))
        assertFalse(off(says(LYRICS_PLUS, credits + words()), says(KUGOU, words(count = 20, from = 8), 229.0)))
        assertTrue("nor do they hide one", off(says(LYRICS_PLUS, credits + words(late = -17_800)), says(KUGOU, words(), 229.0)))
    }

    @Test
    fun `whoever is right by their length and agrees outweighs who does not`() {
        assertFalse(off(early, says(KUGOU, words(), 229.0), says(LRC_RED, words(late = -17_500), 229.1)))
        assertFalse("nor do two outvote one", off(early, says(UNISON, words(late = 400)), says(LRCLIB, words()), says(LRC_RED, words(late = -17_500), 229.1)))
    }

    /** Not yet another recording's, 7.5 s is far from the same one's either. */
    @Test
    fun `who states no length speaks for it only within 3 s`() {
        val right = says(KUGOU, words(), 229.0)
        for (apart in listOf(-7_999L, -7_500L, -3_001L, 3_001L, 7_500L, 7_999L)) {
            assertTrue("$apart", off(early, right, says(UNISON, words(late = -17_800 + apart))))
            assertTrue("$apart, against two who agree", off(early, says(BETTER_LYRICS, words(late = 400)), says(LRCLIB, words()), says(UNISON, words(late = -17_800 + apart))))
        }
        for (apart in listOf(-3_000L, 1_000L, 3_000L)) assertFalse("$apart", off(early, right, says(UNISON, words(late = -17_800 + apart))))
    }

    @Test
    fun `a length that is only nearly the song's, doubted, or held to none, proves nothing`() {
        assertFalse(off(early, says(KUGOU, words(), 232.5)))
        assertFalse(off(early, says(KUGOU, words(), 229.0).copy(timingSuspect = true)))
        assertFalse(off(early, says(KUGOU, words(), 229.0), durationMs = 0))
    }

    @Test
    fun `few common lines, or ones not moved alike, are no evidence`() {
        assertFalse("4 lines", off(early, says(KUGOU, words(count = 4), 229.0)))
        assertTrue("5 lines", off(says(LYRICS_PLUS, words(-17_800, count = 6)), says(KUGOU, words(count = 5), 229.0)))
        val scattered = words().mapIndexed { at, line -> line.copy(timeMs = line.timeMs + if (at % 2 == 0) 0 else 9_000) }
        assertFalse("half of them elsewhere", off(early, says(KUGOU, scattered, 229.0)))
        assertFalse("other words", off(early, says(KUGOU, words().map { it.copy(text = "else" + it.text.reversed()) }, 229.0)))
        val few = words(count = 60).mapIndexed { at, line -> if (at < 6) line else line.copy(text = "other ${line.text}") }
        assertFalse("6 of 60", off(says(LYRICS_PLUS, words(-17_800, count = 60)), says(KUGOU, few, 400.0), durationMs = 400_000))
    }

    @Test
    fun `a chorus sung more often in one of them is not counted`() {
        fun withChorus(late: Long, times: List<Int>) = (words(late) + times.map { LyricLine(it * 1_000L + late, "the chorus of it") }).sortedBy { it.timeMs }
        assertFalse(off(says(LYRICS_PLUS, withChorus(0, listOf(62, 102, 142))), says(KUGOU, withChorus(0, listOf(102, 142)), 229.0)))
        val onlyChorus = List(8) { LyricLine(20_000L + it * 20_000, "the chorus of it") }
        assertFalse(off(says(LYRICS_PLUS, onlyChorus), says(KUGOU, onlyChorus.drop(1), 229.0)))
    }

    // ---- Which line is which --------------------------------------------------------------

    private fun lines(texts: List<String>, late: Long = 0) = texts.mapIndexed { at, text -> LyricLine(20_000L + at * 5_000L + late, text) }

    /** One more line that begins alike must not take the others out of the comparison. */
    @Test
    fun `lines in Hangul are told apart past their first syllables`() {
        val texts = "가나다라마바사아자차".map { "우리함께걸어 $it 번째" }
        assertTrue(off(says(LYRICS_PLUS, lines(texts, late = -17_800)), says(KUGOU, lines(texts + "우리함께걸어 하 번째"), 229.0)))
    }

    @Test
    fun `kana with and without their marks are different lines`() {
        val clear = "かきくけこさ".map { "はる${it}の" }
        val voiced = "がぎぐげござ".map { "はる${it}の" }
        val right = says(KUGOU, lines(voiced).map { it.copy(timeMs = it.timeMs + 30_000) }, 229.0)
        assertTrue(off(says(LYRICS_PLUS, lines(clear + voiced, late = -17_800)), right))
    }

    @Test
    fun `one line however it is written`() {
        val texts = "가나다라마바".map { "Ａb 1, 우리 $it" } + "がぎぐ".map { "はる$it!" }
        val otherwise = texts.map { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFKD).uppercase().replace(" ", "") }
        assertTrue(off(says(LYRICS_PLUS, lines(texts, late = -17_800)), says(KUGOU, lines(otherwise), 229.0)))
    }

    // ---- What is picked -----------------------------------------------------------------

    private fun picked(vararg answers: Result?, wordsFirst: Boolean = false): Result? = runBlocking {
        val racing = answers.mapIndexed { at, answer -> (answer?.source ?: LyricsSource.entries[at]) to (CompletableDeferred(answer) as Deferred<Result?>) }
        LyricsRepository.pick(LyricsCrossCheck.among(racing, song), wordsFirst)
    }

    @Test
    fun `the right ones are picked in its place, by the line if need be`() {
        val right = says(KUGOU, words(), 229.254)
        for (wordsFirst in listOf(false, true)) assertEquals(right, picked(early, right, says(LRCLIB, words(late = 500), 229.0), wordsFirst = wordsFirst))
    }

    @Test
    fun `right words by the syllable stay so, however many others there are by the line`() {
        val right = says(LYRICS_PLUS, words(late = 1_500, wordSynced = true))
        for (wordsFirst in listOf(false, true)) {
            assertEquals(right, picked(right, says(KUGOU, words(), 229.0), says(LRCLIB, words(late = 300), 229.0), wordsFirst = wordsFirst))
            assertEquals(right, picked(right, wordsFirst = wordsFirst), "the only ones")
            assertEquals(early, picked(early, says(UNISON, words()), wordsFirst = wordsFirst), "either could be right")
        }
    }

    @Test
    fun `there are always lyrics left`() {
        assertEquals(UNISON, picked(early, says(UNISON, words(late = 400)), says(LRCLIB, words()))?.source)
        assertNull(picked(null, null))
    }

    @Test
    fun `it is not waited for once someone right agrees, nor for long, and Genius not at all`() = runBlocking {
        val candidate = says(LYRICS_PLUS, words(wordSynced = true))
        withTimeout(2_500) {
            val never = async<Result?> { awaitCancellation() }
            var asked = false
            val lazily = async(start = CoroutineStart.LAZY) { asked = true; null }
            fun racing(other: Result) = listOf(LYRICS_PLUS to CompletableDeferred(candidate), KUGOU to CompletableDeferred(other), LRCLIB to never, GENIUS to lazily)
            suspend fun pick(other: Result, waitMs: Long) = LyricsRepository.pick(LyricsCrossCheck.among(racing(other), song, waitMs), false)
            assertEquals(candidate, pick(says(KUGOU, words(), 229.0), waitMs = 60_000))
            val started = System.nanoTime()
            assertEquals(candidate, pick(says(KUGOU, words(), null), waitMs = 200))
            assertTrue("waited", (System.nanoTime() - started) / 1_000_000 >= 190)
            assertEquals(KUGOU, pick(says(KUGOU, words(late = 20_000), 229.0), waitMs = 200)?.source)
            assertFalse(asked)
            never.cancel()
            lazily.cancel()
        }
    }

    @Test
    fun `a source that fails is one that says nothing`() = runBlocking {
        val failed = CompletableDeferred<Result?>().apply { completeExceptionally(java.io.IOException("made up")) }
        val racing = listOf<Pair<LyricsSource, Deferred<Result?>>>(LYRICS_PLUS to CompletableDeferred(early), LRCLIB to failed, KUGOU to CompletableDeferred(says(KUGOU, words(), 229.0)))
        assertEquals(KUGOU, LyricsRepository.pick(LyricsCrossCheck.among(racing, song), false)?.source)
    }
}
