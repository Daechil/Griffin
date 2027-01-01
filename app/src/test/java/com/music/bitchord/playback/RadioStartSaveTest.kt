package com.music.bitchord.playback

import com.music.bitchord.FakePreferences
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Starting a radio clears the old queue and saves the new one, both on the main thread: neither waits for the disk. */
class RadioStartSaveTest {

    private val lastPlayed = LastPlayed::class.java.getDeclaredField("prefs").apply { isAccessible = true }

    private fun song(id: String) = Song(videoId = id, title = id, artist = "A", thumbnailUrl = null)

    private fun tookMs(block: () -> Unit): Long {
        val from = System.nanoTime()
        block()
        return (System.nanoTime() - from) / 1_000_000
    }

    @Test
    fun `the old queue goes and the new one is saved without waiting for the disk, in that order`() {
        val prefs = FakePreferences(diskMs = SLOW_DISK_MS)
        lastPlayed.set(LastPlayed, prefs)
        LastPlayed.saveQueue(listOf(song("old")), 0)

        val took = tookMs {
            LastPlayed.clearImmediately()
            LastPlayed.saveQueueImmediately(listOf(song("seed"), song("next")), 0, positionMs = 1_500)
            LastPlayed.savePlaybackState(1, 2_500)
        }
        assertTrue("$took ms on the main thread", took < SLOW_DISK_MS / 2)
        val kept = LastPlayed.load()!!
        assertEquals(listOf("seed", "next"), kept.songs.map { it.videoId })
        assertEquals(1, kept.index)
        assertEquals(2_500, kept.positionMs)
        // Each later write holds all of the earlier ones, so the disk ends where memory did.
        assertEquals(listOf(emptySet(), setOf("queue", "index", "position")), prefs.writes.drop(1).take(2).map { it.values.keys })
    }

    @Test
    fun `clearing last leaves nothing to bring back`() {
        lastPlayed.set(LastPlayed, FakePreferences(diskMs = SLOW_DISK_MS))
        val took = tookMs {
            LastPlayed.saveQueueImmediately(listOf(song("seed")), 0, positionMs = 0)
            LastPlayed.clearImmediately()
        }
        assertTrue("$took ms on the main thread", took < SLOW_DISK_MS / 2)
        assertNull(LastPlayed.load())
    }

    private companion object {
        const val SLOW_DISK_MS = 400L
    }
}
