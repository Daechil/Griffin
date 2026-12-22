package com.music.bitchord.playback

import android.os.SystemClock
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceStream

/**
 * Bounded LRU cache of the stream link each source-backed item (`bitchord://source`)
 * last opened on, keyed by its virtual playback URI.
 *
 * ExoPlayer reopens a track mid-song (a dropped connection, a seek past what is
 * buffered); asking the source again then spends a fresh broker ticket and needs a
 * live session, so a Tidal/Qobuz verification that ran out under the song failed it.
 * Reusing the already-opened link within [TTL_MS] avoids burning tickets on reopens;
 * playback recovery removes the entry so a real link failure resolves afresh or
 * falls back to YouTube once the source can no longer serve.
 */
object SourceLinkCache {

    /** How long a source track's stream link is reused on reopen; past it the source is asked again. */
    const val TTL_MS = 30 * 60_000L

    /** Bound on remembered links: a queue's worth, evicted least-recently-used. */
    const val MAX_ENTRIES = 32

    private class Entry(val stream: SourceStream, val storedAtMs: Long)

    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Entry>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>): Boolean =
            size > MAX_ENTRIES
    }

    /** Clock seam for deterministic JVM unit tests. */
    internal var clock: () -> Long = SystemClock::elapsedRealtime

    /** Returns the cached stream link for [linkKey] if still inside [TTL_MS], else null. */
    fun get(linkKey: String): SourceStream? = synchronized(lock) {
        val entry = entries[linkKey] ?: return null
        if (clock() - entry.storedAtMs < TTL_MS) {
            entry.stream
        } else {
            entries.remove(linkKey)
            null
        }
    }

    /** Remembers [stream] for [linkKey] with the current timestamp. */
    fun put(linkKey: String, stream: SourceStream) {
        synchronized(lock) {
            entries[linkKey] = Entry(stream, clock())
        }
    }

    /** Removes [linkKey]; returns true if an entry was actually present. */
    fun remove(linkKey: String): Boolean = synchronized(lock) {
        entries.remove(linkKey) != null
    }

    /** Drops every cached link (on quality/source change, sign-out, session forget, or shutdown). */
    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    /** Current number of cached links, for unit tests. */
    internal fun size(): Int = synchronized(lock) { entries.size }

    /**
     * Whether the source behind [config] can still serve: present, switched on, and
     * for built-in lossless providers still holding a verified session.
     */
    internal fun sourceStillServes(
        config: SourceConfig?,
        isLosslessVerified: (SourceKind) -> Boolean,
    ): Boolean {
        if (config == null || !config.enabled) return false
        if (config.kind.isLossless) return isLosslessVerified(config.kind)
        return true
    }
}
