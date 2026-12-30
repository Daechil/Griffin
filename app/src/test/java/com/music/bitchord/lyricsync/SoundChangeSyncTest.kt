package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.sync.AudioDelta
import com.music.bitchord.data.lyrics.sync.AutoSync
import com.music.bitchord.data.lyrics.sync.SongOffset
import com.music.bitchord.data.lyrics.sync.SongSyncRecord
import com.music.bitchord.data.lyrics.sync.SyncOffsets
import com.music.bitchord.data.sources.SourceStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors

/** What the lyrics do as the sound under them changes. The player's position is no part of it. */
class SoundChangeSyncTest {

    // Kept by the one LyricsSync all tests share, so these songs are this class's own.
    private lateinit var song: String
    private val other = "zzzzzzzzzz0"
    private val lyrics = "1111111111111111"
    private val lines = listOf(LyricLine(1_000L, "a"))
    private val plain get() = "bitchord://watch?v=$song"
    private val upgraded get() = "$plain&q=hifi"
    private val yt get() = "yt:$song"
    private val flac = "addon:one:42"

    @Before
    fun play() {
        song = "zzzzzzzz" + (100 + counter++)
        LyricsSync.trackChanged(null)
        LyricsSync.trackChanged(song)
        LyricsSync.lyricsShown(song, lyrics)
        LyricsSync.soundChanged(song, plain, yt)
    }

    @After
    fun reset() {
        LyricsSync.setSongMs(song, null)
        LyricsSync.trackChanged(null)
        LyricsSync.lyricsShown(null, null)
        LyricsSync.setAutoEnabled(false)
    }

    private fun swapped(to: String = flac) = LyricsSync.soundChanged(song, upgraded, to, installed = true)
    private fun found(ms: Int, to: String = flac) = AudioDelta(to, ms, 0.99, algo = 1, at = 1L, verified = false)
    private fun finish(asking: Job?) = runBlocking { withTimeout(5_000) { asking!!.join() } }

    /** [trackKey] starts at [uri] with no open to say whose sound it is, and the cache has answered. */
    private fun starts(trackKey: String, uri: String, held: Boolean) = finish(LyricsSync.trackChanged(trackKey, uri) { held })
    private fun audioKey() = LyricsSync.current().now.audioKey

    /** What an automatic value of 1.5 s, measured on YouTube's sound, comes to now. */
    private fun automatic(): SongOffset {
        val auto = AutoSync(1_500, yt, lyrics, 1, AutoSync.Kind.CONSTANT, AutoSync.State.APPLIED, 0.9, 1L)
        val record = SongSyncRecord(trackKey = song, auto = auto, deltas = LyricsSync.current().record?.deltas.orEmpty())
        return SyncOffsets.songOffset(record, LyricsSync.current().now.copy(autoEnabled = true))
    }

    @Test
    fun `a value by hand follows into the lossless sound as soon as the difference is known`() = runBlocking {
        LyricsSync.setSongMs(song, 1_000)
        assertEquals("set on YouTube's", yt, LyricsSync.current().record?.manual?.audioKey)
        swapped()
        assertEquals("kept while it is not", 1_000, LyricsSync.current().appliedMs)
        assertTrue(LyricsSync.measurementBegins(song, flac, sameLength = true))
        LyricsSync.measurementEnds(song, flac, found(250))
        assertEquals(1_250, LyricsSync.current().appliedMs)
        assertEquals("the notification's too", 1_250, LyricsSync.offsetMs(song, lines))
        assertEquals("the screens'", 1_250, withTimeout(5_000) { LyricsSync.applied.first { it.appliedMs == 1_250 } }.appliedMs)
        LyricsSync.soundChanged(song, "$plain&direct_youtube=1&q=original", yt, installed = true)
        assertEquals("and back", 1_000, LyricsSync.current().appliedMs)
    }

    @Test
    fun `an automatic value holds only while it is really being measured`() {
        assertEquals(1_500, automatic().songMs)
        swapped()
        assertEquals("not begun", 0, automatic().songMs)
        assertTrue(LyricsSync.measurementBegins(song, flac, sameLength = true))
        assertEquals("held", 1_500, automatic().songMs)
        LyricsSync.measurementEnds(song, flac, found(-250))
        assertEquals("moved", 1_250, automatic().songMs)
    }

    @Test
    fun `it rests when the measurement fails, and a value by hand stays`() {
        LyricsSync.setSongMs(song, 700)
        swapped()
        LyricsSync.measurementBegins(song, flac, sameLength = true)
        LyricsSync.measurementEnds(song, flac, null)
        assertEquals(0, automatic().songMs)
        assertEquals(700, LyricsSync.current().appliedMs)
    }

    @Test
    fun `sounds of other lengths are measured, but nothing is held meanwhile`() {
        swapped()
        assertTrue(LyricsSync.measurementBegins(song, flac, sameLength = false))
        assertEquals(0, automatic().songMs)
        LyricsSync.measurementEnds(song, flac, found(250))
        assertEquals(1_750, automatic().songMs)
    }

    @Test
    fun `the hold ends by itself, or once the real lengths differ`() = runBlocking {
        swapped()
        LyricsSync.measurementBegins(song, flac, sameLength = true, holdMs = 100L)
        assertEquals(1_500, automatic().songMs)
        withTimeout(5_000) { LyricsSync.applied.first { it.trackKey == song && !it.now.measuring && it.now.audioKey == flac && !LyricsSync.current().now.measuring } }
        assertEquals("too long", 0, automatic().songMs)
        LyricsSync.measurementBegins(song, flac, sameLength = true)
        assertEquals(1_500, automatic().songMs)
        LyricsSync.holdNoLonger(song, flac)
        assertEquals(0, automatic().songMs)
    }

    @Test
    fun `20 s is the most it holds`() = assertEquals(20_000L, LyricsSync.MAX_HOLD_MS)

    @Test
    fun `another swap in between ends the hold, and each sound keeps its own difference to YouTube's`() {
        swapped("addon:one:lossy")
        LyricsSync.measurementBegins(song, "addon:one:lossy", sameLength = true)
        LyricsSync.soundChanged(song, "$plain&q=hifi-2", flac, installed = true)
        assertFalse(LyricsSync.current().now.measuring)
        assertFalse(LyricsSync.isPlaying(song, "addon:one:lossy"))
        assertEquals(0, automatic().songMs)
        LyricsSync.measurementEnds(song, "addon:one:lossy", found(100, "addon:one:lossy"))
        assertEquals("the first one's answer is not the second's", 0, automatic().songMs)
        LyricsSync.measurementBegins(song, flac, sameLength = true)
        LyricsSync.measurementEnds(song, flac, found(250))
        assertEquals(1_750, automatic().songMs)
        assertEquals(mapOf("addon:one:lossy" to 100, flac to 250), LyricsSync.current().record!!.deltas.associate { it.toAudio to it.ms })
    }

    @Test
    fun `the same play proves nothing twice, the next one does`() {
        fun verified() = LyricsSync.current().record!!.deltas.single().verified
        swapped()
        assertTrue(LyricsSync.measurementBegins(song, flac, sameLength = true))
        LyricsSync.measurementEnds(song, flac, found(250))
        assertFalse("again in this play", LyricsSync.measurementBegins(song, flac, sameLength = true))
        LyricsSync.measurementEnds(song, flac, found(250))
        assertFalse(verified())
        LyricsSync.trackChanged(other)
        LyricsSync.trackChanged(song)
        swapped()
        assertTrue(LyricsSync.measurementBegins(song, flac, sameLength = true))
        LyricsSync.measurementEnds(song, flac, found(260))
        assertTrue(verified())
        LyricsSync.trackChanged(other)
        LyricsSync.trackChanged(song)
        swapped()
        assertFalse("nothing left to find out", LyricsSync.measurementBegins(song, flac, sameLength = true))
        assertEquals("known from the start", 1_750, automatic().songMs)
    }

    @Test
    fun `the sound is each song's own, also of one opened ahead of its turn`() {
        LyricsSync.soundChanged(other, "bitchord://watch?v=$other", "addon:one:9")
        assertEquals(yt, audioKey())
        LyricsSync.trackChanged(other)
        assertEquals("addon:one:9", audioKey())
        starts(song, plain, held = false)
        assertNull("nothing opened it again: from disk, by who knows whom", audioKey())
        assertFalse(LyricsSync.measurementBegins(song, flac, sameLength = true))
    }

    @Test
    fun `a song played from the cache alone has YouTube's name, and a value by hand follows the swap`() {
        LyricsSync.trackChanged(other)
        starts(song, plain, held = true)
        assertEquals(yt, audioKey())
        LyricsSync.setSongMs(song, 500)
        assertEquals(yt, LyricsSync.current().record?.manual?.audioKey)
        swapped()
        LyricsSync.measurementBegins(song, flac, sameLength = true)
        LyricsSync.measurementEnds(song, flac, found(-200))
        assertEquals(300, LyricsSync.current().appliedMs)
    }

    @Test
    fun `a song started anew after a swap loses the lossless name, and may be measured again`() {
        swapped()
        assertTrue(LyricsSync.measurementBegins(song, flac, sameLength = true))
        LyricsSync.measurementEnds(song, flac, found(250))
        val answer = CountDownLatch(1)
        val asking = LyricsSync.trackChanged(song, plain) { answer.await(); true }
        assertNull("not the last play's while the cache is asked", audioKey())
        assertNull("the service says it twice, and it is asked once", LyricsSync.trackChanged(song, plain) { error("asked again") })
        answer.countDown()
        finish(asking)
        assertEquals(yt, audioKey())
        LyricsSync.setSongMs(song, 1_000)
        assertEquals(yt, LyricsSync.current().record?.manual?.audioKey)
        swapped()
        assertEquals(1_250, LyricsSync.current().appliedMs)
        assertTrue("another play, other proof", LyricsSync.measurementBegins(song, flac, sameLength = true))
        LyricsSync.measurementEnds(song, flac, found(255))
        assertTrue(LyricsSync.current().record!!.deltas.single().verified)
    }

    @Test
    fun `one song on repeat plays the same item, and keeps its name and what was measured`() {
        swapped()
        assertTrue(LyricsSync.measurementBegins(song, flac, sameLength = true))
        LyricsSync.measurementEnds(song, flac, found(250))
        repeat(2) { assertNull(LyricsSync.trackChanged(song, upgraded) { error("nothing to ask") }) }
        assertEquals(flac, audioKey())
        assertFalse("the same bytes", LyricsSync.measurementBegins(song, flac, sameLength = true))
    }

    @Test
    fun `what was opened before the service said the song had started counts`() {
        LyricsSync.soundChanged(other, "bitchord://watch?v=$other", "addon:one:9")
        assertNull(LyricsSync.trackChanged(other, "bitchord://watch?v=$other") { error("it is known") })
        assertEquals("the next song, opened ahead", "addon:one:9", audioKey())
        LyricsSync.trackChanged(song)
        swapped()
        LyricsSync.soundChanged(song, plain, "addon:one:9")
        assertNull("whose turn it is cannot be told yet", audioKey())
        assertNull(LyricsSync.trackChanged(song, plain) { error("it is known") })
        assertEquals("the same song anew, opened ahead", "addon:one:9", audioKey())
    }

    @Test
    fun `where the cache does not know either, nothing is claimed and nothing moves`() {
        LyricsSync.trackChanged(other)
        starts(song, plain, held = false)
        LyricsSync.setSongMs(song, 500)
        assertNull(LyricsSync.current().record?.manual?.audioKey)
        swapped()
        LyricsSync.measurementBegins(song, flac, sameLength = true)
        LyricsSync.measurementEnds(song, flac, found(-200))
        assertEquals(500, LyricsSync.current().appliedMs)
        starts(song, plain, held = true)
        assertEquals(yt, audioKey())
        assertNull("a value saved without a name is not given one", LyricsSync.current().record?.manual?.audioKey)
        assertEquals(500, LyricsSync.current().appliedMs)
    }

    @Test
    fun `the open that comes after the start says more than the cache`() {
        LyricsSync.trackChanged(other)
        val answer = CountDownLatch(1)
        val asking = LyricsSync.trackChanged(song, plain) { answer.await(); true }
        LyricsSync.soundChanged(song, plain, "addon:one:9")
        answer.countDown()
        finish(asking)
        assertEquals("addon:one:9", audioKey())
    }

    @Test
    fun `an open at the same moment as the start says more than the cache, whichever comes first`() {
        val loader = Executors.newSingleThreadExecutor()
        try {
            repeat(20_000) {
                LyricsSync.trackChanged(other)
                val together = CyclicBarrier(2)
                val opened = loader.submit { together.await(); LyricsSync.soundChanged(song, plain, "addon:one:9") }
                together.await()
                val asking = LyricsSync.trackChanged(song, plain) { true }
                opened.get()
                asking?.let { finish(it) }
                assertEquals("start $it", "addon:one:9", audioKey())
            }
        } finally {
            loader.shutdownNow()
        }
    }

    @Test
    fun `a source's own song starts without asking the cache`() {
        assertNull(LyricsSync.trackChanged("source:one:42", "bitchord://source?s=one&t=42") { error("not YouTube's") })
        assertNull(audioKey())
    }

    @Test
    fun `an address that names its sound is taken at its word, and a file has another than the stream`() {
        LyricsSync.trackChanged(other)
        val stream = SourceStream("https://example.invalid/x", sourceConfigId = "one", sourceTrackId = "42")
        assertNull(LyricsSync.trackChanged(song, upgraded, stream) { error("it is known") })
        assertEquals("back to a song that was swapped", flac, audioKey())
        assertNull(LyricsSync.trackChanged(song, "$plain&direct_youtube=1&q=original") { error("it is known") })
        assertEquals("reverted by hand", yt, audioKey())
        starts(song, plain, held = true)
        assertEquals(yt, audioKey())
        assertNull(LyricsSync.trackChanged(song, "file:///music/a.flac") { error("a file is not in the cache") })
        assertNull("downloaded since", audioKey())
    }

    @Test
    fun `whose the bytes on disk are is asked apart, and what is said meanwhile counts instead`() = runBlocking {
        fun back() = LyricsSync.soundChanged(song, plain, null, installed = true)
        fun asked(held: Boolean, meanwhile: () -> Unit = {}) = runBlocking {
            swapped()
            back()
            val caller = Thread.currentThread()
            val answer = CountDownLatch(1)
            var askedHere = true
            val asking = LyricsSync.askWhose(song, plain) { answer.await(); askedHere = Thread.currentThread() === caller; held }
            assertNull("not waited for", audioKey())
            meanwhile()
            answer.countDown()
            withTimeout(5_000) { asking.join() }
            assertFalse(askedHere)
            audioKey()
        }
        assertEquals(yt, asked(held = true))
        assertNull(asked(held = false))
        assertNull("the open said it is not known", asked(held = true) { LyricsSync.soundChanged(song, plain, null) })
        assertEquals("another swap", flac, asked(held = true) { swapped() })
        assertEquals("the next song's open is not this one's", yt, asked(held = true) { LyricsSync.soundChanged(other, "bitchord://watch?v=$other", null) })
        assertNull("left and come back", asked(held = true) { LyricsSync.trackChanged(other); LyricsSync.trackChanged(song) })
    }

    private companion object {
        var counter = 0
    }
}
