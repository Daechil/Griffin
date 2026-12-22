package com.music.bitchord.connect

import androidx.media3.common.Player
import androidx.media3.common.Timeline

/**
 * The phone's queue being edited, told once per burst: a row dragged through
 * the list or a page of songs added is many edits in a row.
 */
internal class QueueEvents(
    private val later: (() -> Unit) -> Unit,
    private val publish: () -> Unit,
) : Player.Listener {
    private var waiting = false

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (waiting || reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
        waiting = true
        later {
            waiting = false
            publish()
        }
    }
}

/**
 * Whether a report brings the queue with it: when it was [asked] to, or when
 * the song is another one, which the other device looks up in the queue it has.
 */
internal fun queueDue(asked: Boolean, previousTrack: String?, track: String?): Boolean =
    asked || previousTrack != track
