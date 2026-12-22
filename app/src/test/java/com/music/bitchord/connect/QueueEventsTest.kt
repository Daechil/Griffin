package com.music.bitchord.connect

import androidx.media3.common.Player
import androidx.media3.common.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When this phone tells a computer about its queue. */
class QueueEventsTest {

    @Test
    fun `a new song brings the queue along, between two looks at the queue`() {
        assertTrue(queueDue(asked = false, previousTrack = "a", track = "b"))
        assertFalse(queueDue(asked = false, previousTrack = "a", track = "a"))
        assertTrue(queueDue(asked = true, previousTrack = "a", track = "a"))
    }

    @Test
    fun `a burst of queue edits is told once, and the next burst again`() {
        val waiting = mutableListOf<() -> Unit>()
        var published = 0
        val events = QueueEvents({ waiting += it }, { published++ })
        repeat(12) { events.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) }
        assertEquals(1, waiting.size)
        waiting.removeAt(0)()
        assertEquals(1, published)
        events.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        assertEquals(1, waiting.size)
    }

    @Test
    fun `a song finding its length is not a queue edit`() {
        val waiting = mutableListOf<() -> Unit>()
        val events = QueueEvents({ waiting += it }, {})
        events.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
        assertEquals(0, waiting.size)
    }
}
