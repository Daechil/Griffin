package com.music.bitchord.playback

import com.music.bitchord.data.listentogether.PartyTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyTrackValidationTest {

    @Test
    fun acceptsTheIdFormsThisAppPublishes() {
        assertTrue(isSafePartyVideoId("dQw4w9WgXcQ"))
        assertTrue(isSafePartyVideoId("a-b_c1234XY"))
        assertTrue(isSafePartyVideoId("src:tidal::12345678"))
    }

    @Test
    fun refusesLocalUrisAndUriInjection() {
        assertFalse(isSafePartyVideoId("file:///sdcard/Music/a.mp3"))
        assertFalse(isSafePartyVideoId("content://media/external/audio/media/1"))
        assertFalse(isSafePartyVideoId("dQw4w9WgXcQ&direct_youtube=1"))
        assertFalse(isSafePartyVideoId("abc&m=1"))
        assertFalse(isSafePartyVideoId(""))
        assertFalse(isSafePartyVideoId("smb:host/share/a.mp3"))
        assertFalse(isSafePartyVideoId("src:::123"))
        assertFalse(isSafePartyVideoId("src:tidal::"))
        assertFalse(isSafePartyVideoId("src:tidal::1\n2"))
    }

    @Test
    fun peerTrackKeepsOnlyWebArtwork() {
        assertEquals(
            "https://i.ytimg.com/vi/x/hq.jpg",
            PartyTrack("dQw4w9WgXcQ", thumbnailUrl = "https://i.ytimg.com/vi/x/hq.jpg").toSong().thumbnailUrl,
        )
        assertEquals("http://a/b.jpg", PartyTrack("dQw4w9WgXcQ", thumbnailUrl = "http://a/b.jpg").toSong().thumbnailUrl)
        assertNull(PartyTrack("dQw4w9WgXcQ", thumbnailUrl = "file:///data/x.jpg").toSong().thumbnailUrl)
        assertNull(PartyTrack("dQw4w9WgXcQ", thumbnailUrl = "content://x/y").toSong().thumbnailUrl)
    }

    @Test
    fun invalidTracksAreDroppedFromPeerQueues() {
        val upcoming = listOf(PartyTrack("dQw4w9WgXcQ"), PartyTrack("file:///x.mp3"), PartyTrack("src:a::b"))
        assertEquals(listOf("dQw4w9WgXcQ", "src:a::b"), upcoming.filter { it.isSafeFromPeer() }.map { it.videoId })
    }
}
