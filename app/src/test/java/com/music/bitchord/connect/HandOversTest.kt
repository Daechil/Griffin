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
    fun `a computer controlling this phone without a load can still call off a preparing song`() {
        handOvers.controlled("pc")
        val tap = handOvers.played()
        handOvers.released("another")
        assertEquals(tap, handOvers.turn)
        handOvers.released("pc")
        assertNotEquals(tap, handOvers.turn)
    }

    @Test
    fun `a computer that already released or disconnected no longer calls off a later tap`() {
        handOvers.loaded("pc")
        handOvers.released("pc")
        val afterRelease = handOvers.played()
        handOvers.released("pc")
        assertEquals(afterRelease, handOvers.turn)

        handOvers.controlled("pc")
        handOvers.peerGone("pc")
        val afterDisconnect = handOvers.played()
        handOvers.released("pc")
        assertEquals(afterDisconnect, handOvers.turn)
    }

    @Test
    fun `a control from the current speaker does not linger once the music comes back here`() {
        handOvers.outputChanged("pc")
        handOvers.controlled("pc")
        handOvers.outputChanged(null)
        val tap = handOvers.played()
        handOvers.released("pc")
        assertEquals(tap, handOvers.turn)
    }

    @Test
    fun `both ways of playing here count, and a load ends the watch without a sound`() {
        val player = source("playback/PlayerConnection.kt")
        for (name in listOf("playSongs(", "playBoundedContext(")) {
            assertTrue(name, "handOvers.played()" in player.substringAfter("fun MediaController.$name").substringBefore("\n}\n"))
        }
        val connect = source("connect/LanConnect.kt")
        val load = connect.substringAfter("private fun receiveLoad(").substringBefore("\n    }\n")
        assertTrue("leaveWatchOutput(resumeHere = false)" in load)
        val control = connect.substringAfter("private fun receiveControl(").substringBefore("\n    }\n")
        assertTrue("control.action != \"autoplay\"" in control && "handOvers.controlled(from)" in control)
        val removed = connect.substringAfter("private fun removePeer(").substringBefore("\n    }\n")
        assertTrue("handOvers.peerGone(id)" in removed)
    }
}
