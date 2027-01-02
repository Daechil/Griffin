package com.music.bitchord.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException

class PlaybackFaultsTest {

    private val unspecified = PlaybackException.ERROR_CODE_IO_UNSPECIFIED

    /** Recovery then spares what is complete on disk: see AudioCache.discard's keepComplete. */
    @Test
    fun `ranges that end early are the connection's fault, however deeply wrapped`() {
        val cut = RangeEndedEarlyException(position = 100, missing = 200)
        assertTrue(isConnectionFault(unspecified, cut))
        assertTrue(isConnectionFault(unspecified, IOException(IOException(cut))))
    }

    @Test
    fun `a file that is itself cut short is not`() {
        assertFalse(isConnectionFault(unspecified, EOFException()))
        assertFalse(isConnectionFault(unspecified, null))
    }

    /** Nor then is what is cached spared, or the same load tried again. */
    @Test
    fun `another file answering is told apart, however deeply wrapped`() {
        val changed = RenditionChangedException("id", held = 9_600_000, served = 5_400_000)
        assertTrue(isRenditionChange(IOException(IOException(changed))))
        assertFalse(isRenditionChange(IOException()))
        assertFalse(isRenditionChange(null))
        assertFalse(isConnectionFault(unspecified, changed))
    }

    @Test
    fun `network errors still are`() {
        assertTrue(isConnectionFault(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, null))
        assertTrue(isConnectionFault(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null))
        assertTrue(isConnectionFault(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, null))
    }
}
