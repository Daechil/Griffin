package androidx.media3.decoder.ffmpeg

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

@UnstableApi
class FfmpegFlacExtraDataTest {

    private fun sampleStreamInfo(): ByteArray = ByteArray(34) { idx -> (idx + 1).toByte() }

    @Test
    fun bare34ByteStreamInfoIsReturnedVerbatim() {
        val streamInfo = sampleStreamInfo()
        assertArrayEquals(streamInfo, FfmpegAudioDecoder.extractFlacStreamInfo(streamInfo))
    }

    @Test
    fun flacExtractorMarkerAndHeaderFormReturns34ByteStreamInfo() {
        val streamInfo = sampleStreamInfo()
        val payload = byteArrayOf(
            'f'.code.toByte(),
            'L'.code.toByte(),
            'a'.code.toByte(),
            'C'.code.toByte(),
            0x00,
            0x00,
            0x00,
            0x22,
        ) + streamInfo
        assertArrayEquals(streamInfo, FfmpegAudioDecoder.extractFlacStreamInfo(payload))
    }

    @Test
    fun dflaIsLastFlagFormsReturn34ByteStreamInfo() {
        val streamInfo = sampleStreamInfo()
        val headerWithLastFlag = byteArrayOf(0x80.toByte(), 0x00, 0x00, 0x22)

        val bareDfla = headerWithLastFlag + streamInfo
        assertArrayEquals(streamInfo, FfmpegAudioDecoder.extractFlacStreamInfo(bareDfla))

        val markedDfla = byteArrayOf(
            'f'.code.toByte(),
            'L'.code.toByte(),
            'a'.code.toByte(),
            'C'.code.toByte(),
        ) + headerWithLastFlag + streamInfo
        assertArrayEquals(streamInfo, FfmpegAudioDecoder.extractFlacStreamInfo(markedDfla))
    }

    @Test
    fun invalidBlocksReturnNullAndGetFlacExtraDataFindsLaterValidEntry() {
        val streamInfo = sampleStreamInfo()
        val vorbisCommentHeader = byteArrayOf(0x04, 0x00, 0x00, 0x22) + streamInfo
        val truncated = byteArrayOf(0x00, 0x00, 0x00, 0x22, 0x01, 0x02)

        assertNull(FfmpegAudioDecoder.extractFlacStreamInfo(ByteArray(0)))
        assertNull(FfmpegAudioDecoder.extractFlacStreamInfo(truncated))
        assertNull(FfmpegAudioDecoder.extractFlacStreamInfo(vorbisCommentHeader))

        val markerAndLast = byteArrayOf(
            'f'.code.toByte(),
            'L'.code.toByte(),
            'a'.code.toByte(),
            'C'.code.toByte(),
            0x80.toByte(),
            0x00,
            0x00,
            0x22,
        ) + streamInfo
        assertArrayEquals(
            streamInfo,
            FfmpegAudioDecoder.getFlacExtraData(listOf(vorbisCommentHeader, truncated, markerAndLast)),
        )
    }
}
