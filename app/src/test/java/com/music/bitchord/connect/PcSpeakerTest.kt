package com.music.bitchord.connect

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.toMediaItem
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

/** The phone as the remote of a computer: what its own player's moves ask of the computer. */
class PcSpeakerTest {

    private val items = mutableListOf<MediaItem>()
    private var current = 0
    private var state = Player.STATE_READY
    private var wantsPlay = true
    private val calls = mutableListOf<String>()

    private val player = Proxy.newProxyInstance(
        ExoPlayer::class.java.classLoader,
        arrayOf(ExoPlayer::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getMediaItemCount" -> items.size
            "getMediaItemAt" -> items[args[0] as Int]
            "getCurrentMediaItem" -> items.getOrNull(current)
            "getCurrentMediaItemIndex" -> current
            "getPlaybackState" -> state
            "getPlayWhenReady" -> wantsPlay
            "getCurrentPosition" -> 0L
            "getRepeatMode" -> Player.REPEAT_MODE_OFF
            "seekTo" -> {
                if (args.size == 2) current = args[0] as Int
                null
            }
            "play", "pause", "prepare", "stop", "seekToNextMediaItem" -> {
                calls += method.name
                if (method.name == "stop") state = Player.STATE_IDLE
                null
            }
            else -> null
        }
    } as ExoPlayer

    private val sent = mutableListOf<ConnectMessage>()
    private val speaker = PcSpeaker({ player }, { _, message -> sent += message; true }, {}, {})

    private fun id(name: String) = name.padEnd(11, '_')

    private fun queue(vararg names: String) {
        items.clear()
        items += names.map { Song(id(it), it, "Artist", null).toMediaItem() }
    }

    private fun report(name: String, playing: Boolean = true) =
        speaker.onState(State(active = true, track = ConnectTrack(id(name), name, "Artist"), playing = playing))

    private fun moveTo(index: Int) {
        current = index
        speaker.onLocalTransition(items[index], Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
    }

    private fun jumps() = sent.filterIsInstance<Control>().filter { it.action == "jump" }.map { it.index }

    @Test
    fun `the second copy of a song in the queue is the one jumped to`() {
        queue("a", "hit", "b", "hit", "c")
        speaker.start("pc")
        report("a")
        moveTo(3)
        assertEquals(listOf(3), jumps())
    }

    @Test
    fun `the place is the one in the queue the computer listed last`() {
        queue("a", "hit", "b", "hit", "c")
        speaker.start("pc")
        report("a")
        // The computer keeps two songs of its own before what it was handed.
        speaker.onQueue(Queue(listOf("x", "hit", "a", "hit", "b", "hit", "c").map { ConnectTrack(id(it), it) }, 2))
        moveTo(3)
        assertEquals(listOf(5), jumps())
    }

    @Test
    fun `from one copy of a song to the other is a jump too`() {
        queue("a", "hit", "b", "hit", "c")
        speaker.start("pc")
        report("a")
        moveTo(1)
        report("hit")
        moveTo(3)
        assertEquals(listOf(1, 3), jumps())
    }

    @Test
    fun `far down a long queue the copy is still found where the window starts later`() {
        queue(*Array(60) { if (it == 30 || it == 45) "hit" else "s$it" })
        speaker.start("pc")
        report("s0")
        moveTo(45)
        assertEquals(listOf(45), jumps())
    }

    @Test
    fun `the phone following the computer asks nothing of it`() {
        queue("a", "hit", "hit", "c")
        speaker.start("pc")
        report("a")
        report("hit")
        assertEquals(1, current)
        speaker.onLocalTransition(items[1], Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        assertEquals(emptyList<Int>(), jumps())
    }
}
