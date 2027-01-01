package com.music.bitchord.connect

import androidx.media3.common.Player
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.RecordingPlayer
import com.music.bitchord.playback.cast.CastController
import com.music.bitchord.playback.toMediaItem
import com.music.bitchord.wear.WatchSpeaker
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** BitChord #2728: in a party the sound stays on the phone, whichever way it is asked to leave. */
class PartyOutputTest {

    private val phone = RecordingPlayer().apply {
        state = Player.STATE_READY
        playWhenReady = true
        items += Song("songsongson", "song", "Artist", null).toMediaItem()
    }
    private var notices = 0

    @Suppress("UNCHECKED_CAST")
    private val party = ListenTogether::class.java.getDeclaredField("_state")
        .apply { isAccessible = true }.get(ListenTogether) as MutableStateFlow<ListenTogether.State>

    private fun inParty(on: Boolean) {
        party.value = ListenTogether.State(code = if (on) "PARTY1" else null)
    }

    @Before
    fun setUp() {
        PartyOutput.notice = { notices++ }
    }

    @After
    fun tearDown() {
        inParty(false)
        PartyOutput.notice = {}
        LanConnect.releaseSpeaker()
    }

    @Test
    fun `a computer is refused in a party and taken outside one`() {
        LanConnect.createSpeaker(localPlayer = { phone.player }, onChanged = {})
        inParty(true)
        LanConnect.selectPeer("pc")
        assertEquals("the phone is asked nothing", emptyList<String>(), phone.calls)
        assertEquals(1, notices)

        inParty(false)
        LanConnect.selectPeer("pc")
        assertTrue("the phone goes quiet for the computer", "stop" in phone.calls)
        assertEquals(1, notices)
    }

    @Test
    fun `the sound can come back from another device in a party`() {
        val watch = WatchSpeaker(android.app.Application(), { phone.player }, {})
        watch.start()
        assertTrue(watch.active)
        inParty(true)
        watch.stop(resumeHere = true)
        assertFalse(watch.active)
        assertTrue("and the phone gets ready to play here", "prepare" in phone.calls)
        assertEquals(0, notices)
    }

    @Test
    fun `a Cast receiver is refused in a party`() {
        inParty(true)
        CastController.connect("tv")
        assertEquals(1, notices)
        assertFalse(CastController.state.value.connecting)
        inParty(false)
        CastController.connect("tv")
        assertEquals(1, notices)
    }

    @Test
    fun `the watch is refused in a party`() {
        val watch = WatchSpeaker(android.app.Application(), { phone.player }, {})
        inParty(true)
        watch.start()
        assertFalse(watch.active)
        assertTrue("the phone plays on", phone.playWhenReady)
        assertEquals(1, notices)
    }
}
