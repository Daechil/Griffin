package com.music.bitchord.lyricsync

import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.playback.DIRECT_YOUTUBE_PARAMETER
import com.music.bitchord.playback.QualityUpgrade
import com.music.bitchord.playback.StreamContainer

/**
 * KO: which sound each track is played from, as [SyncOffsets][com.music.bitchord.data.lyrics.sync.SyncOffsets]
 * tells them apart. Kept a track, because the next one is opened while this one
 * still plays. Not known is an answer too, and always the one where there is a
 * doubt: a wrong name would move the words by another sound's difference.
 */
internal data class TrackSounds(private val tracks: Map<String, Rendition> = emptyMap()) {

    /**
     * The copy a track is played from: its [tag] in the address, and the sound in it once that is known.
     * [other] is the last one opened under another tag, which may be the track about to start anew.
     */
    data class Rendition(val tag: String, val audioKey: String?, val other: Rendition? = null)

    fun of(trackKey: String?): String? = tracks[trackKey]?.audioKey

    /**
     * [uri] was opened, and [audioKey] is what came. An open of another copy than
     * the one put in last is a late one of the copy left behind, or of a track
     * started anew: which cannot be told, so neither is claimed.
     */
    fun served(trackKey: String, uri: String, audioKey: String?): TrackSounds {
        val opened = Rendition(tagOf(uri), audioKey)
        val current = tracks[trackKey]
        return with(trackKey, if (current == null || current.tag == opened.tag) opened else Rendition(current.tag, null, opened))
    }

    /**
     * The item at [uri] is where [trackKey] starts. What an open has said of that very
     * copy holds: it can come first, and one song on repeat opens nothing. Otherwise
     * it is what the address itself [settled], or not known.
     */
    fun started(trackKey: String, uri: String, settled: String?): TrackSounds {
        val tag = tagOf(uri)
        val current = tracks[trackKey]
        val known = if (current?.tag == tag) current.audioKey else current?.other?.takeIf { it.tag == tag }?.audioKey
        return with(trackKey, Rendition(tag, known ?: settled))
    }

    /** Whether [uri] is the copy of [trackKey] that is there already. */
    fun isCopy(trackKey: String, uri: String): Boolean = tracks[trackKey]?.tag == tagOf(uri)

    /** [uri] took the place of the item playing. The same copy, only opened as a manifest this time, sounds the same. */
    fun installed(trackKey: String, uri: String, audioKey: String?): TrackSounds {
        val tag = tagOf(uri)
        if (audioKey == null && StreamContainer.hasManifestReopenMarker(uri) && tracks[trackKey]?.tag == tag) return this
        return with(trackKey, Rendition(tag, audioKey))
    }

    fun without(trackKey: String?): TrackSounds = if (trackKey in tracks) TrackSounds(tracks - trackKey!!) else this

    private fun with(trackKey: String, rendition: Rendition): TrackSounds {
        if (tracks[trackKey] == rendition) return this
        val oldest = tracks.keys.firstOrNull().takeIf { trackKey !in tracks && tracks.size >= MAX_TRACKS }
        return TrackSounds((if (oldest == null) tracks else tracks - oldest) + (trackKey to rendition))
    }

    companion object {
        private const val MAX_TRACKS = 64
        private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")

        fun isYouTube(trackKey: String): Boolean = YOUTUBE_ID.matches(trackKey)

        /** The name of [stream]'s sound, or of YouTube's own without one. Null when the source did not say which recording it is. */
        fun audioKeyOf(trackKey: String, stream: SourceStream?): String? = when {
            stream == null -> "yt:$trackKey".takeIf { isYouTube(trackKey) }
            stream.sourceConfigId.isNullOrBlank() || stream.sourceTrackId.isNullOrBlank() -> null
            else -> "addon:${stream.sourceConfigId}:${stream.sourceTrackId}"
        }

        /**
         * The sound of the copy at [uri] before it is opened, if anything has settled
         * it: the stream [forced] on it, YouTube asked for outright, the one [chosen]
         * for the track before, or bytes that are YouTube's already. After a failure
         * none has, and the open itself has to say.
         */
        fun keyOfRendition(
            trackKey: String,
            uri: String,
            forced: SourceStream?,
            chosen: SourceStream?,
            substitute: Boolean,
            heldByYouTube: () -> Boolean,
        ): String? = when {
            forced != null -> audioKeyOf(trackKey, forced)
            parameter(uri, DIRECT_YOUTUBE_PARAMETER) == "1" -> audioKeyOf(trackKey, null)
            // The address names an upgrade whose stream is gone: whatever comes is new.
            parameter(uri, QualityUpgrade.MARKER).isNotEmpty() -> null
            chosen != null -> audioKeyOf(trackKey, chosen.takeIf { substitute })
            // Neither a file nor a source's own song can be YouTube's bytes in the cache.
            !uri.startsWith("bitchord:") || !isYouTube(trackKey) -> null
            heldByYouTube() -> audioKeyOf(trackKey, null)
            else -> null
        }

        /** A file on the device is a copy of its own, whatever was streamed of the same track. */
        private fun tagOf(uri: String): String = if (uri.startsWith("bitchord:")) parameter(uri, QualityUpgrade.MARKER) else uri

        /** By hand rather than with Uri, so that all of this runs in a plain test. */
        private fun parameter(uri: String, name: String): String =
            uri.substringBefore('#').substringAfter('?', "").split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=').orEmpty()
    }
}
