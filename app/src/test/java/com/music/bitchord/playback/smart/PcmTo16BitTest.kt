package com.music.bitchord.playback.smart

import android.media.AudioFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmTo16BitTest {

    private fun shorts(buffer: ByteBuffer): ShortArray {
        val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(view.remaining()) { view.get() }
    }

    private fun le(size: Int, fill: ByteBuffer.() -> Unit): ByteBuffer =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply { fill(); flip() }

    @Test
    fun floatSamplesAreScaledAndClamped() {
        val src = le(16) { putFloat(0f); putFloat(0.5f); putFloat(-1f); putFloat(2f) }
        val out = pcmTo16Bit(src, 0, 16, AudioFormat.ENCODING_PCM_FLOAT)
        assertArrayEquals(shortArrayOf(0, 16383, -32767, 32767), shorts(out))
    }

    @Test
    fun packed24BitKeepsTheTopSixteenBits() {
        // 0x123456 and -2 (0xFFFFFE), little-endian, after a 2-byte offset.
        val src = le(8) { put(0); put(0); put(0x56); put(0x34); put(0x12); put(0xFE.toByte()); put(0xFF.toByte()); put(0xFF.toByte()) }
        val out = pcmTo16Bit(src, 2, 6, AudioFormat.ENCODING_PCM_24BIT_PACKED)
        assertArrayEquals(shortArrayOf(0x1234, -1), shorts(out))
    }

    @Test
    fun thirtyTwoBitAndEightBit() {
        val ints = le(8) { putInt(0x40000000); putInt(Int.MIN_VALUE) }
        assertArrayEquals(shortArrayOf(0x4000, Short.MIN_VALUE), shorts(pcmTo16Bit(ints, 0, 8, AudioFormat.ENCODING_PCM_32BIT)))
        val bytes = le(2) { put(128.toByte()); put(0) }
        assertArrayEquals(shortArrayOf(0, Short.MIN_VALUE), shorts(pcmTo16Bit(bytes, 0, 2, AudioFormat.ENCODING_PCM_8BIT)))
    }
}
