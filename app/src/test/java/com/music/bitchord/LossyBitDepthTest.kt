package com.music.bitchord

import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.lossless.tidalFormat
import com.music.bitchord.playback.audio.SourceDescriptor
import com.music.bitchord.playback.audio.reducedLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** A bit depth is a property of lossless audio, and "FLAC" of a stream that is one. */
class LossyBitDepthTest {

    private fun dash(codecs: String?) = """<?xml version='1.0'?><MPD><Period><AdaptationSet mimeType="audio/mp4">
        <Representation id="x" ${codecs?.let { "codecs=\"$it\"" }.orEmpty()} bandwidth="321000"/></AdaptationSet></Period></MPD>"""

    @Test
    fun `a lossy stream is described without a bit depth`() {
        assertFalse("bit" in StreamFormat(codec = "aac", bitDepth = 24, sampleRateHz = 44_100).summary)
        assertEquals("AAC · 44.1 kHz · 320 kbps", StreamFormat("aac", 320, 44_100, 16).summary)
        assertEquals("FLAC · 24-bit · 96 kHz", StreamFormat("flac", null, 96_000, 24).summary)
        assertEquals("24-bit · 96 kHz", StreamFormat(null, null, 96_000, 24).summary)
    }

    @Test
    fun `a Tidal DASH manifest is FLAC only when it says so`() {
        assertEquals(StreamFormat("flac", null, 44_100, 16), tidalFormat(dash("flac"), 44_100, 16))
        assertEquals(StreamFormat("aac", null, 44_100, null), tidalFormat(dash("mp4a.40.2"), 44_100, 16))
        assertEquals(StreamFormat("ec-3", null, 48_000, null), tidalFormat(dash("ec-3"), 48_000, 16))
        assertNull(tidalFormat(dash(null), 44_100, 16).isLossless)
    }

    @Test
    fun `a lossy source sent out at 16 bits is not called a 32-bit one`() {
        assertEquals("Decoded audio", SourceDescriptor("audio/mp4a-latm", 44_100, 2, 32).reducedLabel)
        assertEquals("24-bit source", SourceDescriptor("audio/flac", 96_000, 2, 24).reducedLabel)
        assertEquals("High-res source", SourceDescriptor("audio/raw", 96_000, 2, null).reducedLabel)
    }

    @Test
    fun `a manifest without codecs is FLAC when its type is`() {
        val typed = dash(null).replace("audio/mp4", "audio/flac")
        assertEquals(StreamFormat("flac", null, 44_100, 16), tidalFormat(typed, 44_100, 16))
        assertEquals("aac", tidalFormat(dash("mp4a.40.2").replace("audio/mp4", "audio/flac"), 44_100, 16).codec)
    }
}
