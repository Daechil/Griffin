package com.music.bitchord.playback

import android.content.SharedPreferences
import androidx.media3.common.Player
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.listentogether.PartyMember
import com.music.bitchord.data.listentogether.PartyPlayback
import com.music.bitchord.data.listentogether.PartyTrack
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy

/** A phone in a party whose sound comes out of a computer. */
@OptIn(ExperimentalCoroutinesApi::class)
class PartySyncRemoteTest {

    private val scope = TestScope(StandardTestDispatcher())
    private val phone = RecordingPlayer()
    private var remote = false
    private val sync = PartySync(scope, { phone.player }, { remote })

    @Suppress("UNCHECKED_CAST")
    private val party = ListenTogether::class.java.getDeclaredField("_state")
        .apply { isAccessible = true }.get(ListenTogether) as MutableStateFlow<ListenTogether.State>

    private val stash = HashMap<String, String?>()

    @Before
    fun setUp() {
        PartyPersonalQueueStash.initForTesting(preferences())
        party.value = ListenTogether.State()
        sync.start()
        scope.runCurrent()
    }

    @After
    fun tearDown() {
        sync.stop()
        party.value = ListenTogether.State()
        ListenTogether.setAwaitingStart(false)
    }

    private fun preferences(): SharedPreferences {
        lateinit var editor: SharedPreferences.Editor
        editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, method, args ->
            when (method.name) {
                "putString" -> editor.also { stash[args[0] as String] = args[1] as String? }
                "remove" -> editor.also { stash.remove(args[0] as String) }
                "commit" -> true
                else -> null
            }
        } as SharedPreferences.Editor
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> stash[args[0] as String] ?: args[1]
                "contains" -> args[0] in stash
                "edit" -> editor
                else -> null
            }
        } as SharedPreferences
    }

    private fun phoneHolds(vararg ids: String) {
        phone.items.clear()
        phone.items += ids.map { Song(it, it, "Artist", null).toMediaItem() }
    }

    private fun joined(track: String, playing: Boolean = true, locked: Boolean = false, positionMs: Long = 30_000, seq: Long = 1) {
        party.value = ListenTogether.State(
            code = "PARTY1",
            you = PartyMember("me", isHost = !locked),
            hostOnlyControl = locked,
            playback = PartyPlayback(
                seq = seq,
                track = PartyTrack(track, track, "Artist", durationMs = 200_000),
                isPlaying = playing,
                positionMs = positionMs,
                effectivePositionMs = positionMs,
            ),
            connection = ListenTogether.Connection.LIVE,
            clockSynced = true,
        )
    }

    /** A few ticks, with the real threads a load builds its items on given time to answer. */
    private fun ticks(until: () -> Boolean = { false }) {
        repeat(20) {
            scope.advanceTimeBy(701)
            scope.runCurrent()
            if (until()) return
            Thread.sleep(5)
        }
    }

    @Test
    fun `the same song as the party's leaves the phone's player quiet`() {
        phoneHolds("song")
        remote = true
        joined("song")
        ticks()
        assertEquals(emptyList<String>(), phone.stirred)
    }

    @Test
    fun `another song in the party is not loaded into the phone's player`() {
        phoneHolds("song")
        remote = true
        joined("next")
        ticks()
        assertEquals(emptyList<String>(), phone.stirred)
        assertEquals("song", phone.items.single().mediaId)
    }

    @Test
    fun `a hand-over while the party's song is being built stops it`() {
        phoneHolds("song")
        joined("next")
        scope.runCurrent()
        remote = true
        ticks()
        assertEquals(emptyList<String>(), phone.stirred)
        assertEquals("song", phone.items.single().mediaId)
    }

    @Test
    fun `taking the music back catches up with the party`() {
        phoneHolds("song")
        phone.state = Player.STATE_READY
        remote = true
        joined("next")
        ticks()
        remote = false
        ticks { phone.playWhenReady }
        assertEquals("next", phone.items.single().mediaId)
        assertEquals(30_000L, phone.positionMs)
        assertTrue(phone.playWhenReady)
    }

    @Test
    fun `play and pause go to the computer, not to the phone or a party wait`() {
        phoneHolds("song")
        remote = true
        joined("song", locked = true)
        assertFalse(sync.onLockedTransport(true))
        assertFalse(sync.onLockedTransport(false))
        joined("song", playing = false)
        assertFalse(sync.shouldDeferPlay())
        assertFalse(ListenTogether.awaitingStart.value)
        assertEquals(emptyList<String>(), phone.stirred)
    }

    @Test
    fun `a start held back for the party is dropped by a hand-over`() {
        phoneHolds("song")
        joined("song", playing = false, positionMs = 0)
        assertTrue(sync.shouldDeferPlay())
        remote = true
        ticks()
        assertFalse(ListenTogether.awaitingStart.value)
        assertEquals(emptyList<String>(), phone.stirred)
    }

    @Test
    fun `the silent phone's place is not told to the party`() {
        phoneHolds("song")
        remote = true
        joined("song")
        ticks()
        phone.calls.clear()
        sync.onLocalIntent()
        scope.advanceTimeBy(500)
        // Publishing starts from the phone's own playhead, which stands still.
        assertFalse("getCurrentPosition" in phone.calls)
    }

    @Test
    fun `leaving the party puts the listener's queue back without a sound`() {
        phoneHolds("mine", "mine2")
        phone.playWhenReady = true
        joined("next")
        ticks { phone.items.singleOrNull()?.mediaId == "next" }
        remote = true
        phone.playWhenReady = false
        phone.calls.clear()
        party.value = ListenTogether.State()
        scope.runCurrent()
        assertEquals(listOf("mine", "mine2"), phone.items.map { it.mediaId })
        assertEquals(emptyList<String>(), phone.stirred)
        assertFalse(PartyPersonalQueueStash.hasStash())
    }

    @Test
    fun `leaving a party joined while the computer played changes nothing it plays`() {
        phoneHolds("mine", "mine2")
        remote = true
        joined("next")
        ticks()
        phone.index = 1
        phone.calls.clear()
        party.value = ListenTogether.State()
        scope.runCurrent()
        assertFalse("setMediaItems" in phone.calls)
        assertEquals(1, phone.index)
    }

    @Test
    fun `the party's next song still reaches Cast and the watch, and only a computer goes without`() {
        val service = java.io.File("src/main/java/com/music/bitchord/playback/PlaybackService.kt").readText()
        assertTrue("PartySync(scope, { player }, { pcSpeaker.active })" in service)

        phoneHolds("song")
        val pc = com.music.bitchord.connect.PcSpeaker({ phone.player }, { _, _ -> true }, {}, {})
        val cast = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(com.music.bitchord.playback.cast.RemoteSpeaker::class.java)) { _, method, _ ->
            if (method.name == "getActive") true else null
        } as com.music.bitchord.playback.cast.RemoteSpeaker
        assertTrue(com.music.bitchord.playback.cast.Speakers(listOf(cast, pc)).active)
        remote = pc.active
        joined("next")
        ticks { phone.playWhenReady }
        assertEquals("next", phone.items.single().mediaId)
    }
}
