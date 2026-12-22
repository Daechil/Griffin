package com.music.bitchord.connect

import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.QueueShuffle
import com.music.bitchord.playback.RecordingPlayer
import com.music.bitchord.playback.startSongs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Music handed to this phone by a computer. */
class ConnectLoadTest {

    private val phone = RecordingPlayer()
    private val songs = List(40) { Song("s$it", "s$it", "Artist", null) }

    @After
    fun tearDown() {
        QueueShuffle.setEnabled(false)
        QueueShuffle.clearCanonicalContext()
    }

    @Test
    fun `the sender's order is kept whatever this phone's shuffle says`() = runBlocking {
        QueueShuffle.setEnabled(true)
        phone.player.startSongs(songs, 7, keepOrder = true)
        assertEquals(songs.map { it.videoId }, phone.items.map { it.mediaId })
        assertEquals(7, phone.index)
        assertTrue("the listener's setting is not touched", QueueShuffle.enabled.value)
        assertEquals(songs.map { it.videoId }, QueueShuffle.canonicalContext.map { it.mediaId })
    }

    @Test
    fun `a queue started here still goes in shuffled`() = runBlocking {
        QueueShuffle.setEnabled(true)
        phone.player.startSongs(songs, 7)
        assertEquals("s7", phone.items.first().mediaId)
        assertEquals(0, phone.index)
        assertFalse(songs.map { it.videoId } == phone.items.map { it.mediaId })
    }

    @Test
    fun `a paused load never plays, and starts at its place`() = runBlocking {
        phone.playWhenReady = true
        phone.player.startSongs(songs, 2, startPositionMs = 61_000, play = false)
        assertFalse("play" in phone.calls)
        assertTrue(phone.calls.indexOf("pause") in 0 until phone.calls.indexOf("setMediaItems"))
        assertFalse(phone.playWhenReady)
        assertEquals(61_000L, phone.positionMs)
        assertEquals(2, phone.index)
    }

    @Test
    fun `an older load finishing late leaves the newer one alone`() = runBlocking {
        phone.player.startSongs(songs.take(3), 1, keepOrder = true)
        val calls = phone.calls.size
        val applied = phone.player.startSongs(songs.drop(10), 0, keepOrder = true, stillWanted = { false })
        assertFalse(applied)
        assertEquals(calls, phone.calls.size)
        assertEquals(listOf("s0", "s1", "s2"), QueueShuffle.canonicalContext.map { it.mediaId })
    }

    @Test
    fun `a dropped queue leaves the one playing and its shuffle as they were`() = runBlocking {
        phone.player.startSongs(songs.take(3), 1, keepOrder = true)
        QueueShuffle.setEnabled(true)
        var cleared = 0
        phone.player.startSongs(songs.drop(10), 0, beforeStart = { cleared++ }, stillWanted = { false })
        assertEquals(0, cleared)
        assertEquals(listOf("s0", "s1", "s2"), QueueShuffle.canonicalContext.map { it.mediaId })
    }

    @Test
    fun `the last queue is let go of before the new one goes in, on its way there`() = runBlocking {
        var before = -1
        phone.player.startSongs(songs, 0, beforeStart = {
            before = phone.items.size
            QueueShuffle.clearCanonicalContext()
        })
        assertEquals(0, before)
        assertEquals(songs.size, phone.items.size)
        assertEquals(songs.size, QueueShuffle.canonicalContext.size)
    }
}
