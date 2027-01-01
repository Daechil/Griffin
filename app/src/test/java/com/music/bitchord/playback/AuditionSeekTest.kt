package com.music.bitchord.playback

import androidx.annotation.OptIn
import androidx.media3.common.DataReader
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flac.FlacExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Laya #134: swapped in mid-song, a copy that can't be seeked started over from 0:00. */
class AuditionSeekTest {

    private val audition = RecordingPlayer()

    @Test
    fun `a copy that can't be seeked is refused once it is ready`() {
        audition.state = Player.STATE_READY
        audition.seekable = false
        assertNotNull(auditionRefusal(audition.player))
    }

    /** Before its container is read every stream reports it can't be seeked. */
    @Test
    fun `a copy still opening is not refused`() {
        audition.state = Player.STATE_BUFFERING
        audition.seekable = false
        assertNull(auditionRefusal(audition.player))
    }

    @Test
    fun `a copy that can be seeked passes`() {
        audition.state = Player.STATE_READY
        audition.seekable = true
        assertNull(auditionRefusal(audition.player))
    }

    @Test
    fun `one that ended at once is still refused`() {
        audition.state = Player.STATE_ENDED
        assertNotNull(auditionRefusal(audition.player))
    }

    /**
     * A Qobuz FLAC and a downloaded one come with a length and no seek table of their own, and must not be
     * taken for a copy that can't be seeked. Tidal's segments go through DASH, whose timeline always can.
     */
    @Test
    @OptIn(UnstableApi::class)
    fun `a FLAC without a seek table can be seeked as long as its length is known`() {
        assertEquals(true, flacSeekMap(length = 40_000_000L)?.isSeekable)
        assertEquals(false, flacSeekMap(length = -1L)?.isSeekable)
    }

    @OptIn(UnstableApi::class)
    private fun flacSeekMap(length: Long): SeekMap? {
        nameTheBuild()
        val samples = 44_100L * 200
        val info = ByteArray(34)
        info[0] = 0x10; info[2] = 0x10
        // 20 bits of sample rate, 3 of channels less one, 5 of bits less one, 36 of samples.
        val packed = (44_100L shl 44) or (1L shl 41) or (15L shl 36) or samples
        for (i in 0 until 8) info[10 + i] = (packed shr (56 - 8 * i)).toByte()
        val file = "fLaC".toByteArray() + byteArrayOf(0x80.toByte(), 0, 0, 34) + info +
            byteArrayOf(0xFF.toByte(), 0xF8.toByte()) + ByteArray(4_096)
        var at = 0
        val reader = DataReader { buffer, offset, count ->
            val n = minOf(count, file.size - at)
            if (n <= 0) return@DataReader -1
            file.copyInto(buffer, offset, at, at + n)
            at += n
            n
        }
        var found: SeekMap? = null
        val extractor = FlacExtractor()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = DiscardingTrackOutput()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) { found = seekMap }
        })
        val input = DefaultExtractorInput(reader, 0, length)
        repeat(20) { if (found == null) extractor.read(input, PositionHolder()) }
        return found
    }

    /** Media3's byte reader asks the build's fingerprint for its name, and the stub android.jar has none. */
    private fun nameTheBuild() {
        val fingerprint = android.os.Build::class.java.getField("FINGERPRINT")
        if (fingerprint.get(null) != null) return
        val type = Class.forName("sun.misc.Unsafe")
        val unsafe = type.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        fun ask(name: String) = type.getMethod(name, java.lang.reflect.Field::class.java).invoke(unsafe, fingerprint)
        type.getMethod("putObject", Any::class.java, Long::class.javaPrimitiveType, Any::class.java)
            .invoke(unsafe, ask("staticFieldBase"), ask("staticFieldOffset"), "test")
    }
}
