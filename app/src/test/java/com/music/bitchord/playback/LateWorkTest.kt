package com.music.bitchord.playback

import com.music.bitchord.connect.LanConnect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Work begun for this phone's player that ends after the music, or the song, has moved on. */
class LateWorkTest {

    private fun source(path: String) = File("src/main/java/com/music/bitchord/$path").readText().replace("\r\n", "\n")

    private fun body(source: String, head: String): String {
        val from = source.indexOf(head)
        assertTrue("$head is gone", from >= 0)
        return source.substring(from, source.indexOf("\n    }\n", from))
    }

    private fun handOver() {
        val counter = LanConnect::class.java.getDeclaredField("handOvers").apply { isAccessible = true }
        counter.setInt(LanConnect, counter.getInt(LanConnect) + 1)
    }

    @Test
    fun `a station looked up before a hand-over is dropped`() {
        val request = PlayRequest(4)
        assertTrue(request.stillWanted(4))
        handOver()
        assertFalse(request.stillWanted(4))
        assertTrue("one asked for afterwards plays", PlayRequest(5).stillWanted(5))
        assertFalse(PlayRequest(5).stillWanted(6))
    }

    @Test
    fun `a failure counts only for the song still playing here`() {
        assertTrue(failureStillMatters("a", "a", remote = false))
        assertFalse(failureStillMatters("a", "b", remote = false))
        assertFalse(failureStillMatters("a", null, remote = false))
        assertFalse(failureStillMatters("a", "a", remote = true))
    }

    @Test
    fun `the phone's player is not prepared while it is only the remote`() {
        val phone = RecordingPlayer()
        phone.player.prepareHere(remote = true)
        assertEquals(emptyList<String>(), phone.stirred)
        phone.player.prepareHere(remote = false)
        assertEquals(listOf("prepare"), phone.stirred)
    }

    @Test
    fun `every place the service prepares its player asks who is playing`() {
        val service = source("playback/PlaybackService.kt")
        for (head in listOf(
            "private fun recoverFrom(", "private fun skipPastUnplayable(", "private fun applyRendition(",
            "private fun rebuildPlayersForOutput(", "private suspend fun undoQueueEdit(",
        )) {
            val code = body(service, head).lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
            assertFalse("$head prepares unasked", ".prepare()" in code)
            assertTrue("$head no longer prepares", ".prepareHere(speakers.active)" in code)
        }
        assertTrue("failureStillMatters(" in body(service, "private fun recoverFrom("))
        assertTrue("failureStillMatters(" in body(service, "private fun skipPastUnplayable("))
        assertFalse("a guard that knows only Cast", "casting || castPlayback.active" in service)
    }

    @Test
    fun `a song looked up or built before a hand-over is checked before it plays`() {
        assertTrue("handOvers" in source("playback/PlayerConnection.kt").substringAfter("fun MediaController.playSongs(").substringBefore("\n}\n"))
        val main = source("MainActivity.kt")
        assertEquals(2, main.split("PlayRequest(++playRequestGeneration)").size - 1)
        assertFalse("bounded && !CastController" in main)
    }
}
