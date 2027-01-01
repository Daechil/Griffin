package com.music.bitchord.playback

/**
 * Carries the playhead on through the moments the player's own position stands still.
 *
 * Over Bluetooth the position can move only once a second or so, and the 500 ms poll read the same value
 * again with a new time on it. That told the lyrics the song had stopped, and they slowed down for it and
 * then ran after it (BitChord #2763). A reading that has not moved while the song plays is carried forward
 * at the playback speed instead, until the player moves it again.
 */
class FrozenPosition {
    private var last = Long.MIN_VALUE
    private var lastAtNanos = 0L
    private var lastSeeks = 0
    private var lastSpeed = 1f
    private var wasRunning = false
    private var carriedMs = 0.0

    /** Whether the latest reading had not moved: a poll this far apart would date the next move late. */
    var standing = false
        private set

    /**
     * Where the song is, [liveMs] being what the player says now. Nothing is added while it is not
     * [running] (paused, buffering) or right after a jump (a new [seeks]), nor beyond [LIMIT_MS]: a player
     * that quiet has stopped.
     */
    fun read(liveMs: Long, nowNanos: Long, speed: Float, running: Boolean, seeks: Int): Long {
        standing = running && wasRunning && liveMs == last && seeks == lastSeeks
        if (standing) {
            // At the speed until now: one changed since the last reading applies from here on.
            carriedMs = (carriedMs + (nowNanos - lastAtNanos) / NANOS_PER_MS * lastSpeed).coerceAtMost(LIMIT_MS)
        } else {
            carriedMs = 0.0
        }
        last = liveMs
        lastAtNanos = nowNanos
        lastSeeks = seeks
        lastSpeed = speed
        wasRunning = running
        return liveMs + carriedMs.toLong()
    }

    private companion object {
        const val LIMIT_MS = 3_000.0
        const val NANOS_PER_MS = 1_000_000.0
    }
}
