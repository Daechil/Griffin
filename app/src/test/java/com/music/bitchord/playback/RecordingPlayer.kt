package com.music.bitchord.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.lang.reflect.Proxy

/** A phone's player with a queue and a playhead but no sound, and a list of what was asked of it. */
class RecordingPlayer {
    val items = mutableListOf<MediaItem>()
    var index = 0
    var positionMs = 0L
    var state = Player.STATE_IDLE
    var playWhenReady = false
    var seekable = true
    val calls = mutableListOf<String>()

    /** The player's listener, told of a queue edit before the edit returns, as ExoPlayer does. */
    var onQueueEdited: () -> Unit = {}

    /** What was asked that would make the phone itself fetch, move or sound. */
    val stirred get() = calls.filter { it in setOf("play", "prepare", "seekTo") }

    @Suppress("UNCHECKED_CAST")
    val player = Proxy.newProxyInstance(
        ExoPlayer::class.java.classLoader,
        arrayOf(ExoPlayer::class.java),
    ) { proxy, method, args ->
        calls += method.name
        when (method.name) {
            "getMediaItemCount" -> items.size
            "getMediaItemAt" -> items[args[0] as Int]
            "getCurrentMediaItem" -> items.getOrNull(index)
            "getCurrentMediaItemIndex" -> index
            "getCurrentPosition" -> positionMs
            "getPlaybackState" -> state
            "getPlayWhenReady" -> playWhenReady
            "isCurrentMediaItemSeekable" -> seekable
            "play" -> run { playWhenReady = true; null }
            "pause" -> run { playWhenReady = false; null }
            "prepare" -> run { if (state == Player.STATE_IDLE) state = Player.STATE_READY; null }
            "stop" -> run { state = Player.STATE_IDLE; null }
            "seekTo" -> run {
                if (args.size == 2) index = args[0] as Int
                positionMs = args.last() as Long
                null
            }
            "setMediaItems" -> run {
                items.clear()
                items += args[0] as List<MediaItem>
                index = args.getOrNull(1) as? Int ?: 0
                positionMs = args.getOrNull(2) as? Long ?: 0L
                null
            }
            "replaceMediaItems" -> run {
                items.subList(args[0] as Int, args[1] as Int).clear()
                items.addAll(args[0] as Int, args[2] as List<MediaItem>)
                onQueueEdited()
                null
            }
            "equals" -> proxy === args[0]
            "hashCode" -> System.identityHashCode(proxy)
            else -> when (method.returnType) {
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                Boolean::class.javaPrimitiveType -> false
                else -> null
            }
        }
    } as ExoPlayer
}
