package com.music.bitchord.playback

import androidx.media3.common.PlaybackException
import java.io.IOException

/**
 * Whether a playback failure was the connection's fault rather than the bytes': the network failed or
 * timed out, a URL had expired, or a stream's ranges kept coming back short. Such a failure says nothing
 * against what is cached, so recovery keeps every complete entry — see [AudioCache.discard].
 */
internal fun isConnectionFault(errorCode: Int, cause: Throwable?): Boolean =
    errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
        errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
        generateSequence(cause) { it.cause }.take(MAX_CAUSES).any { it is RangeEndedEarlyException }

/**
 * KO: what is cached of a track is part of one file, and the stream to go on with is another.
 * Its reader has the first file's seek table, so it has to start again: see [AudioCache.requireSameFile].
 */
internal class RenditionChangedException(key: String, held: Long, served: Long) :
    IOException("$key holds part of a $held byte file; a $served byte one answered")

/** KO: whether [error] comes from a [RenditionChangedException]. */
internal fun isRenditionChange(error: Throwable?): Boolean =
    generateSequence(error) { it.cause }.take(MAX_CAUSES).any { it is RenditionChangedException }

/** A cause chain can loop. */
private const val MAX_CAUSES = 8
