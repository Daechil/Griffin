package com.music.bitchord.connect

import androidx.media3.common.Player
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.cast.CastSink
import com.music.bitchord.playback.RecordingPlayer
import com.music.bitchord.playback.toMediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The phone as the remote of a computer: what its own player's moves ask of the computer. */
class PcSpeakerTest {

    private val phone = RecordingPlayer().apply { state = Player.STATE_READY; playWhenReady = true }
    private val sent = mutableListOf<ConnectMessage>()
    private var reachable = true
    private val speaker = PcSpeaker({ phone.player }, { _, message -> sent += message; reachable }, {}, {})

    private fun id(name: String) = name.padEnd(11, '_')

    private fun queue(vararg names: String) {
        phone.items.clear()
        phone.items += names.map { Song(id(it), it, "Artist", null).toMediaItem() }
    }

    private fun report(name: String, playing: Boolean = true) =
        speaker.onState(State(active = true, track = ConnectTrack(id(name), name, "Artist"), playing = playing))

    private fun moveTo(index: Int) {
        phone.index = index
        speaker.onLocalTransition(phone.items[index], Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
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
        assertEquals(1, phone.index)
        speaker.onLocalTransition(phone.items[1], Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        assertEquals(emptyList<Int>(), jumps())
    }

    // ---- taking the music back ------------------------------------------------

    @Test
    fun `taking the music back with nothing queued starts nothing`() {
        queue("a")
        speaker.start("pc")
        report("a")
        phone.items.clear()
        phone.calls.clear()
        speaker.stop(resumeHere = true)
        assertFalse("play" in phone.calls)
    }

    @Test
    fun `the session hears that the state changed once the phone plays again`() {
        val told = mutableListOf<String>()
        speaker.sink = object : CastSink {
            override fun onRemotePlaybackChanged() { told += "playback:${speaker.active}" }
            override fun onRemoteVolumeChanged() {}
            override fun onRemoteRouteChanged() { told += "route:${speaker.active}" }
        }
        queue("a")
        speaker.start("pc")
        told.clear()
        speaker.stop(resumeHere = false)
        assertEquals(listOf("route:false", "playback:false"), told)
    }

    @Test
    fun `a computer that let go of the music reads as idle, not ready`() {
        queue("a")
        speaker.start("pc")
        report("a")
        assertEquals(Player.STATE_READY, speaker.playbackState)
        speaker.onState(State(active = false, playing = false))
        assertEquals(Player.STATE_IDLE, speaker.playbackState)
        assertFalse(speaker.playWhenReady)
    }

    @Test
    fun `a queue edit that can't be sent gives the music back, as any other command does`() {
        queue("a", "b")
        speaker.start("pc")
        report("a")
        reachable = false
        queue("a", "b", "c")
        speaker.onLocalQueueChanged()
        assertFalse(speaker.active)
    }

    @Test
    fun `a queue with nothing the computer can play is not skipped through forever`() {
        queue("a")
        speaker.start("pc")
        report("a")
        phone.items.clear()
        phone.items += List(3) { Song("content://media/$it", "$it", "Artist", null).toMediaItem() }
        phone.calls.clear()
        moveTo(0)
        assertFalse("seekToNextMediaItem" in phone.calls)
    }

    @Test
    fun `a song the computer can't play is skipped for one it can`() {
        queue("a", "b")
        speaker.start("pc")
        report("a")
        phone.items.add(1, Song("content://media/1", "1", "Artist", null).toMediaItem())
        phone.calls.clear()
        moveTo(1)
        assertEquals(1, phone.calls.count { it == "seekToNextMediaItem" })
    }
}
