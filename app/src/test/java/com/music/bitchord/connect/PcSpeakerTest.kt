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

    // ---- the computer's edits, and the songs it never had -----------------------

    private val local = listOf("L", "M", "N").associateWith { "content://media/$it" }

    private fun rows(names: String) = names.map { local[it.toString()] ?: id(it.toString()) }

    /** The phone plays the first of [names], capitals L, M and N being songs only it has. */
    private fun handOver(names: String) {
        phone.items.clear()
        phone.items += rows(names).map { Song(it, it, "Artist", null).toMediaItem() }
        speaker.start("pc")
        report(names.take(1))
        phone.onQueueEdited = speaker::onLocalQueueChanged
        sent.clear()
        phone.calls.clear()
    }

    private fun desktopLists(names: String) =
        speaker.onQueue(Queue(names.map { ConnectTrack(id(it.toString()), it.toString()) }, 0))

    private fun phoneHas(names: String) = assertEquals(rows(names), phone.items.map { it.mediaId })

    @Test
    fun `a song only the phone has stays when the computer adds one`() {
        handOver("ALB")
        desktopLists("ABC")
        phoneHas("ALBC")
    }

    @Test
    fun `it stays after the song it followed, or goes last when that one was removed`() {
        handOver("ALBMC")
        desktopLists("AC")
        phoneHas("ALCM")
    }

    @Test
    fun `it moves along with the song it followed`() {
        handOver("ALBMNC")
        desktopLists("ACB")
        phoneHas("ALCBMN")
    }

    @Test
    fun `each copy of a song keeps what followed it`() {
        handOver("ABLXBM")
        desktopLists("ABXBD")
        phoneHas("ABLXBMD")
    }

    @Test
    fun `the computer's edit is not told back to it, and the same queue again changes nothing`() {
        handOver("ALBMC")
        desktopLists("ACB")
        assertEquals(emptyList<ConnectMessage>(), sent.filterIsInstance<Queue>())
        phone.calls.clear()
        repeat(3) { desktopLists("ACB") }
        speaker.onLocalQueueChanged()
        assertFalse("replaceMediaItems" in phone.calls)
        assertEquals(emptyList<ConnectMessage>(), sent.filterIsInstance<Queue>())
    }

    @Test
    fun `a song only the computer has is not kept twice, and the same queue again replaces nothing`() {
        handOver("ALB")
        val desk = Queue(listOf(id("A"), "addon:x:1", id("B")).map { ConnectTrack(it, it) }, 0)
        speaker.onQueue(desk)
        assertEquals(listOf(id("A"), local["L"], "addon:x:1", id("B")), phone.items.map { it.mediaId })
        phone.calls.clear()
        sent.clear()
        repeat(3) { speaker.onQueue(desk) }
        speaker.onLocalQueueChanged()
        assertFalse("replaceMediaItems" in phone.calls)
        assertEquals(emptyList<ConnectMessage>(), sent.filterIsInstance<Queue>())
    }

    @Test
    fun `a non-portable song deleted at the computer goes from the phone, while the phone's own stays`() {
        handOver("ALB")
        speaker.onQueue(Queue(listOf(id("A"), "addon:x:1", id("B")).map { ConnectTrack(it, it) }, 0))
        assertEquals(listOf(id("A"), local["L"], "addon:x:1", id("B")), phone.items.map { it.mediaId })

        // Deleted in place.
        desktopLists("AB")
        phoneHas("ALB")
        assertEquals(emptyList<ConnectMessage>(), sent.filterIsInstance<Queue>())

        // Deleted at the same time another song is added.
        speaker.onQueue(Queue(listOf(id("A"), "addon:x:1", id("B")).map { ConnectTrack(it, it) }, 0))
        desktopLists("ABC")
        phoneHas("ALBC")
        assertEquals(emptyList<ConnectMessage>(), sent.filterIsInstance<Queue>())
    }

    @Test
    fun `a non-portable song deleted from the end of the computer's queue goes too`() {
        handOver("ALB")
        speaker.onQueue(Queue(listOf(id("A"), id("B"), "addon:x:1").map { ConnectTrack(it, it) }, 0))
        assertEquals(listOf(id("A"), local["L"], id("B"), "addon:x:1"), phone.items.map { it.mediaId })

        desktopLists("AB")
        phoneHas("ALB")
        assertEquals(emptyList<ConnectMessage>(), sent.filterIsInstance<Queue>())
    }

    @Test
    fun `a phone-only addon song stays when a computer addon song is removed`() {
        phone.items.clear()
        phone.items += listOf(id("A"), "addon:phone:1", id("B")).map { Song(it, it, "Artist", null).toMediaItem() }
        speaker.start("pc")
        report("A")
        phone.onQueueEdited = speaker::onLocalQueueChanged
        sent.clear()

        speaker.onQueue(Queue(listOf(id("A"), "addon:pc:1", id("B")).map { ConnectTrack(it, it) }, 0))
        assertEquals(listOf(id("A"), "addon:phone:1", "addon:pc:1", id("B")), phone.items.map { it.mediaId })

        desktopLists("AB")
        assertEquals(listOf(id("A"), "addon:phone:1", id("B")), phone.items.map { it.mediaId })
        assertEquals(emptyList<ConnectMessage>(), sent.filterIsInstance<Queue>())
    }

    @Test
    fun `a non-portable song taken with the computer's queue goes once the computer drops it`() {
        handOver("AB")
        val desk = Queue(listOf(id("X"), "addon:x:1", id("Y")).map { ConnectTrack(it, it) }, 0)
        speaker.onQueue(desk)
        report("X")
        assertEquals(listOf(id("X"), "addon:x:1", id("Y")), phone.items.map { it.mediaId })

        speaker.onQueue(Queue(listOf(id("X"), id("Y")).map { ConnectTrack(it, it) }, 0))
        assertEquals(listOf(id("X"), id("Y")), phone.items.map { it.mediaId })
    }

    @Test
    fun `a long queue echoed back within the ahead window keeps its tail untouched`() {
        val all = List(ConnectProtocol.QUEUE_AHEAD + 20) { id("s$it") }
        phone.items.clear()
        phone.items += all.map { Song(it, it, "Artist", null).toMediaItem() }
        speaker.start("pc")
        report("s0")
        phone.calls.clear()

        val echoed = all.take(ConnectProtocol.QUEUE_AHEAD + 1).map { ConnectTrack(it, it) }
        speaker.onQueue(Queue(echoed, 0))
        assertFalse("replaceMediaItems" in phone.calls)
        assertEquals(all, phone.items.map { it.mediaId })
    }

    @Test
    fun `a song added on the phone stays and is sent once when an older computer queue arrives before sendQueue`() {
        handOver("AB")
        phone.items += Song(id("C"), "C", "Artist", null).toMediaItem()
        desktopLists("AB")
        assertFalse("replaceMediaItems" in phone.calls)
        phoneHas("ABC")

        speaker.onLocalQueueChanged()
        speaker.onLocalQueueChanged()
        val queues = sent.filterIsInstance<Queue>()
        assertEquals(1, queues.size)
        assertEquals(listOf(id("A"), id("B"), id("C")), queues.single().tracks.map { it.id })
    }

    @Test
    fun `a song added on the phone stays and is sent once when an older computer queue arrives after sendQueue`() {
        handOver("AB")
        phone.items += Song(id("C"), "C", "Artist", null).toMediaItem()
        speaker.onLocalQueueChanged()
        desktopLists("AB")
        assertFalse("replaceMediaItems" in phone.calls)
        phoneHas("ABC")

        speaker.onLocalQueueChanged()
        val queues = sent.filterIsInstance<Queue>()
        assertEquals(1, queues.size)
        assertEquals(listOf(id("A"), id("B"), id("C")), queues.single().tracks.map { it.id })
    }

    @Test
    fun `AutoPlay rows added at a song change stay and are sent once when the computer publishes its queue`() {
        handOver("AB")
        report("B")
        phone.calls.clear()
        sent.clear()

        // Before sendQueue: AutoPlay tops up as the computer moves to B and publishes its queue.
        phone.items += listOf("C", "D").map { Song(id(it), it, "Artist", null).toMediaItem() }
        speaker.onQueue(Queue(listOf("A", "B").map { ConnectTrack(id(it), it) }, 1))
        assertFalse("replaceMediaItems" in phone.calls)
        phoneHas("ABCD")
        speaker.onLocalTransition(phone.items[1], Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        speaker.onLocalQueueChanged()
        assertEquals(1, sent.filterIsInstance<Queue>().size)
        assertEquals(listOf(id("A"), id("B"), id("C"), id("D")), sent.filterIsInstance<Queue>().single().tracks.map { it.id })

        // After sendQueue: another AutoPlay row sent, then the computer's older queue arrives.
        sent.clear()
        phone.calls.clear()
        phone.items += Song(id("E"), "E", "Artist", null).toMediaItem()
        speaker.onLocalQueueChanged()
        speaker.onQueue(Queue(listOf("A", "B", "C", "D").map { ConnectTrack(id(it), it) }, 1))
        assertFalse("replaceMediaItems" in phone.calls)
        phoneHas("ABCDE")
        speaker.onLocalQueueChanged()
        assertEquals(1, sent.filterIsInstance<Queue>().size)
        assertEquals(listOf(id("A"), id("B"), id("C"), id("D"), id("E")), sent.filterIsInstance<Queue>().single().tracks.map { it.id })
    }

    @Test
    fun `a song added on the phone after a computer's non-portable song survives when that song is dropped`() {
        handOver("ALB")
        speaker.onQueue(Queue(listOf(id("A"), id("B"), "addon:x:1").map { ConnectTrack(it, it) }, 0))
        assertEquals(listOf(id("A"), local["L"], id("B"), "addon:x:1"), phone.items.map { it.mediaId })

        // Before sendQueue.
        phone.items += Song(id("C"), "C", "Artist", null).toMediaItem()
        desktopLists("AB")
        phoneHas("ALBC")
        speaker.onLocalQueueChanged()
        speaker.onLocalQueueChanged()
        assertEquals(1, sent.filterIsInstance<Queue>().size)
        assertEquals(listOf(id("A"), id("B"), id("C")), sent.filterIsInstance<Queue>().single().tracks.map { it.id })

        // After sendQueue.
        sent.clear()
        speaker.onQueue(Queue(listOf(id("A"), id("B"), id("C"), "addon:x:1").map { ConnectTrack(it, it) }, 0))
        phone.items += Song(id("D"), "D", "Artist", null).toMediaItem()
        speaker.onLocalQueueChanged()
        desktopLists("ABC")
        phoneHas("ALBCD")
        speaker.onLocalQueueChanged()
        assertEquals(1, sent.filterIsInstance<Queue>().size)
        assertEquals(listOf(id("A"), id("B"), id("C"), id("D")), sent.filterIsInstance<Queue>().single().tracks.map { it.id })
    }
}
