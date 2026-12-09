package com.music.bitchord.ui.player

import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.music.bitchord.ui.replay.year.computeStoryProgress
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class MusicVideoErrorPolicyTest {

    // The stub android.jar can't build a real Uri, and the exception only stores the spec.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nullOf(): T = null as T

    private fun http(code: Int) = PlaybackException(
        "http",
        HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), nullOf<DataSpec>(), ByteArray(0)),
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    )

    private fun coded(code: Int, cause: Throwable? = null) = PlaybackException("e", cause, code)

    @Test fun networkCodesAreTransient() {
        assertTrue(isTransientVideoError(coded(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)))
        assertTrue(isTransientVideoError(coded(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)))
        assertTrue(isTransientVideoError(coded(PlaybackException.ERROR_CODE_TIMEOUT)))
    }

    @Test fun wrappedIoExceptionIsTransient() {
        assertTrue(isTransientVideoError(coded(PlaybackException.ERROR_CODE_DECODING_FAILED, IOException("reset"))))
    }

    @Test fun serverAndThrottleStatusesAreTransient() {
        assertTrue(isTransientVideoError(http(503)))
        assertTrue(isTransientVideoError(http(429)))
    }

    @Test fun permanentFailuresAreNot() {
        assertFalse(isTransientVideoError(coded(PlaybackException.ERROR_CODE_DECODING_FAILED)))
        assertFalse(isTransientVideoError(http(404)))
        assertFalse(isTransientVideoError(http(403)))
    }

    @Test fun parserExceptionIsNotTransient() {
        assertFalse(
            isTransientVideoError(
                coded(
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    ParserException.createForMalformedContainer("bad", null),
                ),
            ),
        )
    }

    @Test fun storyProgressIsWallClock() {
        assertEquals(0f, computeStoryProgress(0f, 0L, 15_000f), 1e-6f)
        assertEquals(0.5f, computeStoryProgress(0f, 7_500L, 15_000f), 1e-6f)
        assertEquals(1f, computeStoryProgress(0f, 20_000L, 15_000f), 1e-6f)
        assertEquals(0.7f, computeStoryProgress(0.4f, 4_500L, 15_000f), 1e-6f)
    }
}
