package com.music.bitchord.lyricsync

import android.media.MediaDataSource
import com.music.bitchord.data.lyrics.sync.AudioDelta
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.playback.smart.AudioDecoder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class SourceDeltaTest {

    private val song = "aaaaaaaaaaa"
    private val mb = 1024L * 1024
    private val flac = "fLaC".toByteArray()

    /** A file of which every byte can be read, holes as zeros: the trap a cached one must not fall into. */
    private class Bytes(val bytes: ByteArray) : MediaDataSource() {
        override fun getSize() = bytes.size.toLong()
        override fun close() = Unit
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(size, bytes.size - position.toInt())
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }
    }

    /** Stands in for the phone's decoder: a byte is a hundredth of a second, read until the end is reported. */
    private fun decoder(startSec: Double = 0.0, rate: Int = 1_000, onRead: (Int) -> Unit = {}) =
        { source: MediaDataSource, _: Double, _: Double, _: () -> Boolean ->
            val buffer = ByteArray(64)
            var read = 0
            while (true) read += source.readAt(read.toLong(), buffer, 0, buffer.size).takeIf { it > 0 } ?: break
            onRead(read)
            AudioDecoder.Pcm(FloatArray(read * rate / 100) { 0.5f }, rate.toDouble()) to startSec
        }

    @Test
    fun `the head is 25 s of the stream, within 4 and 12 MB, and 4 MB where data costs money`() {
        fun bytes(kbps: Int?, metered: Boolean = false) = SourceDelta.headBytes(StreamFormat(codec = "flac", kbps = kbps), metered)
        assertEquals(1_000_000L / 8 * 25 + 3 * mb / 2, bytes(1_000))
        assertEquals(4 * mb, bytes(320))
        assertEquals(12 * mb, bytes(9_216))
        assertEquals(4 * mb, bytes(9_216, metered = true))
        assertEquals("nothing known", 12 * mb, bytes(null))
        val cd = StreamFormat(codec = "flac", sampleRateHz = 44_100, bitDepth = 16)
        assertEquals("no more than it takes unpacked", 1_411_200L / 8 * 25 + 3 * mb / 2, SourceDelta.headBytes(cd, false))
    }

    @Test
    fun `it is not measured in pieces, in a party, for ALAC, or without a YouTube original`() {
        val stream = SourceStream("x", StreamFormat(codec = "flac"), sourceConfigId = "one", sourceTrackId = "42")
        assertTrue(SourceDelta.mayMeasure(song, stream, manifest = false, inParty = false))
        assertFalse(SourceDelta.mayMeasure(song, stream, manifest = true, inParty = false))
        assertFalse(SourceDelta.mayMeasure(song, stream, manifest = false, inParty = true))
        assertFalse(SourceDelta.mayMeasure(song, stream.copy(format = StreamFormat(codec = "alac")), manifest = false, inParty = false))
        assertFalse(SourceDelta.mayMeasure("source:one:42", stream, manifest = false, inParty = false))
        assertFalse(SourceDelta.mayMeasure(song, stream.copy(sourceTrackId = null), manifest = false, inParty = false))
    }

    @Test
    fun `a hole ends the sound, though the bytes after it could be read as zeros`() {
        var read = 0
        val file = Bytes(flac + ByteArray(3_996))
        val head = SourceDelta.headOf(file, size = 4_000, cached = 2_000, decode = decoder { read = it })
        assertEquals("nothing from beyond the hole", 2_000, read)
        assertEquals("20 s", 1_997, head!!.curve.size)
    }

    @Test
    fun `under 10 s of either is not enough to know`() {
        val long = SourceDelta.headOf(Bytes(flac + ByteArray(3_996)), 4_000, 3_000, decode = decoder())!!
        val short = SourceDelta.headOf(Bytes(flac + ByteArray(3_996)), 4_000, 999, decode = decoder())!!
        val answer = SourceDelta.between(long, short)
        assertNull(answer.ms)
        assertEquals(EnvelopeAlign.Unknown.SHORT, answer.unknown)
    }

    @Test
    fun `a sound that does not begin where it was asked to is not used`() {
        fun startingAt(sec: Double) = SourceDelta.headOf(Bytes(flac + ByteArray(3_996)), 4_000, 4_000, decode = decoder(sec))
        assertNull(startingAt(20.3))
        assertNull(startingAt(-1.0))
        assertNotNull("a codec's own run-in", startingAt(0.023))
    }

    @Test
    fun `a file whose size is not known is not even opened`() {
        for (size in listOf(-1L, 0L)) {
            val head = SourceDelta.headOf(Bytes(flac + ByteArray(3_996)), size, 4_000) { _, _, _, _ -> error("opened") }
            assertNull(head)
        }
    }

    private fun box(type: String, body: ByteArray = ByteArray(8)): ByteArray {
        val size = body.size + 8
        return byteArrayOf((size shr 24).toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte()) + type.toByteArray() + body
    }

    @Test
    fun `an M4A with its contents list at the end, or ALAC in it, is not known`() {
        fun head(vararg boxes: ByteArray) = boxes.reduce { a, b -> a + b }.let { SourceDelta.headOf(Bytes(it), it.size.toLong(), it.size.toLong(), decode = decoder()) }
        val sound = box("mdat", ByteArray(2_000))
        assertNotNull(head(box("ftyp"), box("moov"), sound))
        assertNotNull(head(box("ftyp"), box("free"), box("moov", "....fLaC....".toByteArray()), sound))
        assertNull(head(box("ftyp"), sound, box("moov")))
        assertNull(head(box("ftyp"), box("moov", "....alac....".toByteArray()), sound))
        val cutInList = box("ftyp") + box("moov", ByteArray(500))
        assertNull(SourceDelta.headOf(Bytes(cutInList), 4_000, 100, decode = decoder()))
    }

    @Test
    fun `where each sound really began counts too`() {
        val random = Random(3)
        val curve = DoubleArray(2_997)
        for (i in curve.indices) curve[i] = if (i % 9 == 0) 0.05 + random.nextDouble() * 0.6 else curve[i - 1]
        fun head(startSec: Double, late: Int = 0) = SourceDelta.Head(DoubleArray(curve.size) { curve[(it - late).coerceAtLeast(0)] }, startSec)
        assertEquals(0, SourceDelta.between(head(0.0), head(0.0)).ms)
        assertEquals(250, SourceDelta.between(head(0.0), head(0.0, late = 25)).ms)
        assertEquals(290, SourceDelta.between(head(0.007), head(0.047, late = 25)).ms)
        assertEquals(-23, SourceDelta.between(head(0.023), head(0.0)).ms)
    }

    @Test
    fun `sounds of different rates are laid over each other in the same time`() {
        val levels = Random(5).let { random -> FloatArray(400) { 0.05f + random.nextFloat() * 0.6f } }
        fun sound(rate: Int, lateSec: Double) = AudioDecoder.Pcm(
            FloatArray(30 * rate) { i -> (i.toDouble() / rate - lateSec).let { at -> if (at < 0) 0f else levels[(at / 0.09).toInt()] } },
            rate.toDouble(),
        )
        fun head(rate: Int, lateSec: Double) = SourceDelta.headOf(Bytes(flac + ByteArray(10)), 14, 14) { _, _, _, _ -> sound(rate, lateSec) to 0.0 }!!
        val youtube = head(48_000, 0.0)
        for (rate in listOf(44_100, 48_000, 96_000)) assertEquals("$rate", 300, SourceDelta.between(youtube, head(rate, 0.3)).ms)
    }

    @Test
    fun `lengths a second apart are the same length`() {
        assertTrue(SourceDelta.sameLength(200_000, 201_000))
        assertFalse(SourceDelta.sameLength(200_000, 201_001))
        assertFalse("not known", SourceDelta.sameLength(0, 0))
    }

    // ---- Apart from the swap ---------------------------------------------------------

    private val played = "yyyyyyyyyy1"
    private val flacKey = "addon:one:42"

    @After
    fun stop() = LyricsSync.trackChanged(null)

    private fun play() {
        LyricsSync.trackChanged(null)
        LyricsSync.trackChanged(played)
        LyricsSync.soundChanged(played, "bitchord://watch?v=$played&q=hifi", flacKey, installed = true)
    }

    private fun measuring() = LyricsSync.current().now.measuring

    @Test
    fun `the cache is asked off the swap's thread, and the swap waits for none of it`() = runBlocking {
        play()
        val swapThread = Thread.currentThread()
        val askedOn = CompletableDeferred<Thread>()
        val fetching = CompletableDeferred<String?>()
        val landed = CompletableDeferred<Unit>()
        val measured = CompletableDeferred<String>()
        assertTrue(LyricsSync.measurementBegins(played, flacKey, sameLength = true))
        // The swap's own scope ends here, with the fetch still going.
        val work = withTimeout(5_000) {
            coroutineScope {
                SourceDelta.alongside(
                    played, flacKey,
                    original = { "youtube".also { askedOn.complete(Thread.currentThread()) } },
                    fetch = { fetching.complete(it); landed.await() },
                    measure = { youtube, left -> assertFalse(left()); measured.complete(youtube); null },
                )
            }
        }
        withTimeout(5_000) {
            assertTrue(askedOn.await() !== swapThread)
            assertEquals("youtube", fetching.await())
            assertTrue("not measured before it is here", work.isActive && !measured.isCompleted && measuring())
            landed.complete(Unit)
            assertEquals("youtube", measured.await())
            work.join()
        }
        assertFalse(work.isCancelled)
        assertFalse("over", measuring())
    }

    @Test
    fun `without YouTube's own sound the opening is fetched all the same, and nothing is held`() = runBlocking {
        play()
        assertTrue(LyricsSync.measurementBegins(played, flacKey, sameLength = true))
        val heldWhileFetching = CompletableDeferred<Boolean>()
        val work = SourceDelta.alongside<String>(played, flacKey, { null }, { assertNull(it); heldWhileFetching.complete(measuring()) }, { _, _ -> error("measured") })
        withTimeout(5_000) {
            assertFalse(heldWhileFetching.await())
            work.join()
        }
        assertFalse(work.isCancelled)
    }

    /** Leaves a fetch hanging, does [then], and says whether that ended it without a measurement. */
    private fun endedBy(then: () -> Unit): Boolean = runBlocking {
        play()
        val fetching = CompletableDeferred<Unit>()
        var measured = false
        val work = SourceDelta.alongside(played, flacKey, { "youtube" }, { fetching.complete(Unit); awaitCancellation() }, { _, _ -> measured = true; null as AudioDelta? })
        withTimeout(5_000) {
            fetching.await()
            then()
            work.join()
        }
        work.isCancelled && !measured
    }

    @Test
    fun `the next song, the service's end and the next swap each end it`() {
        assertTrue(endedBy { LyricsSync.trackChanged("yyyyyyyyyy2") })
        assertTrue(endedBy { LyricsSync.trackChanged(null) })
        assertTrue(endedBy { SourceDelta.alongside<String>(played, null, { error("asked") }, { }, { _, _ -> null }) })
    }

    @Test
    fun `a measurement under way is told that the song was left`() = runBlocking {
        play()
        val begun = CompletableDeferred<Unit>()
        val told = CompletableDeferred<Unit>()
        SourceDelta.alongside(played, flacKey, { "youtube" }, { }, { _, left ->
            begun.complete(Unit)
            while (!left()) Thread.sleep(5)
            told.complete(Unit)
            null
        })
        withTimeout(5_000) {
            begun.await()
            LyricsSync.trackChanged(null)
            told.await()
        }
    }

    @Test
    fun `it is fetched in pieces, to the end asked for, the file's, or the first that did not land`() = runBlocking {
        suspend fun fetched(bytes: Long, size: Long = 0, lands: Long = Long.MAX_VALUE): List<Pair<Long, Long>> {
            val asked = mutableListOf<Pair<Long, Long>>()
            SourceDelta.inPieces(bytes, { size }, { minOf(asked.sumOf { it.second }, lands) }) { at, length -> asked += at to length }
            return asked
        }
        assertEquals(listOf(0L to mb, mb to mb, 2 * mb to mb / 2), fetched(5 * mb / 2))
        assertEquals("exactly two pieces long", 2, fetched(12 * mb, size = 2 * mb).size)
        assertEquals("the second one was lost", 2, fetched(12 * mb, size = 40 * mb, lands = mb).size)
    }

    @Test
    fun `cancelled, it fetches no further piece even if the one under way does not listen`() = runBlocking {
        var pieces = 0
        launch { SourceDelta.inPieces(12 * mb, { 40 * mb }, { Long.MAX_VALUE }) { _, _ -> pieces++; this@launch.cancel() } }.join()
        assertEquals(1, pieces)
    }

    /** Neither can be seen from here without a phone's cache. */
    @Test
    fun `nothing of a swap touches the cache on the thread it is made on, nor belongs to the swap`() {
        val own = File("src/main/java/com/music/bitchord/lyricsync/SourceDelta.kt").readText().substringAfter("fun afterSwap(").substringBefore("fun <T : Any> alongside(")
        assertTrue("found", "alongside(" in own)
        assertFalse("AudioCache" in own.substringBefore("alongside("))
        assertFalse("swap.launch" in own)
    }
}
