package com.music.bitchord.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Which of two things wanted of the phone's player came last. */
class HandOversTest {

    private val handOvers = HandOvers()

    private fun source(path: String) = File("src/main/java/com/music/bitchord/$path").readText().replace("\r\n", "\n")

    @Test
    fun `a song tapped here outranks a queue still being built, and the other way round`() {
        val load = handOvers.loaded("pc")
        val tap = handOvers.played()
        assertNotEquals(load, handOvers.turn)
        assertEquals(tap, handOvers.turn)
        handOvers.loaded("pc")
        assertNotEquals(tap, handOvers.turn)
    }

    @Test
    fun `only the computer that has a part in the music can call it off`() {
        val load = handOvers.loaded("pc")
        handOvers.released("another")
        assertEquals(load, handOvers.turn)
        handOvers.released("pc")
        assertNotEquals(load, handOvers.turn)

        handOvers.outputChanged("another")
        val tap = handOvers.played()
        handOvers.released("another")
        assertNotEquals(tap, handOvers.turn)
    }

    @Test
    fun `choosing a computer counts once the music is there`() {
        val tap = handOvers.played()
        handOvers.outputChanged(null)
        assertEquals(tap, handOvers.turn)
        handOvers.outputChanged("pc")
        val moved = handOvers.turn
        assertNotEquals(tap, moved)
        // Its every report comes through here, and taking the music back is no new request.
        handOvers.outputChanged("pc")
        handOvers.outputChanged(null)
        assertEquals(moved, handOvers.turn)
    }

    @Test
    fun `both ways of playing here count, and a load ends the watch without a sound`() {
        val player = source("playback/PlayerConnection.kt")
        for (name in listOf("playSongs(", "playBoundedContext(")) {
            assertTrue(name, "handOvers.played()" in player.substringAfter("fun MediaController.$name").substringBefore("\n}\n"))
        }
        val load = source("connect/LanConnect.kt").substringAfter("private fun receiveLoad(").substringBefore("\n    }\n")
        assertTrue("leaveWatchOutput(resumeHere = false)" in load)
    }
}
