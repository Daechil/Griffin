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
 *
 * Each entry explicitly tracks whether the link actually succeeded in opening ([opened])
 * and whether a later reopen was actually served from cache ([reused]). That lets
 * recovery distinguish a freshly resolved link that failed on first open (mark the
 * source failed right away) from a link that really was reused on reopen (drop the
 * stale link and allow one fresh retry from the same source).
 */
object SourceLinkCache {

    /** How long a source track's stream link is reused on reopen; past it the source is asked again. */
    const val TTL_MS = 30 * 60_000L

    /** Bound on remembered links: a queue's worth, evicted least-recently-used. */
    const val MAX_ENTRIES = 32

    private class Entry(
        val stream: SourceStream,
        val storedAtMs: Long,
        var opened: Boolean = false,
        var reused: Boolean = false,
    )

    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Entry>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>): Boolean =
            size > MAX_ENTRIES
    }

    /** Clock seam for deterministic JVM unit tests. */
    internal var clock: () -> Long = SystemClock::elapsedRealtime

    /**
     * Returns the cached stream link for [linkKey] if still inside [TTL_MS], else null.
     *
     * Marks the entry [reused] only when the link has already been proven opened
     * ([markOpened]): a Media3 loader retry of an initial open that threw before
     * opening still avoids burning a duplicate broker ticket, without being mistaken
     * for a mid-track reopen of a previously working link.
     */
    fun get(linkKey: String): SourceStream? = synchronized(lock) {
        val entry = entries[linkKey] ?: return null
        if (clock() - entry.storedAtMs < TTL_MS) {
            if (entry.opened) entry.reused = true
            entry.stream
        } else {
            entries.remove(linkKey)
            null
        }
    }

    /** Remembers a freshly resolved [stream] for [linkKey] with [reused] initially false. */
    fun put(linkKey: String, stream: SourceStream) {
        synchronized(lock) {
            entries[linkKey] = Entry(stream, clock(), opened = false, reused = false)
        }
    }

    /**
     * Records that [linkKey]'s cached stream opened cleanly on the data source.
     * When [expectedUrl] is provided, ignores stale callbacks whose URL no longer
     * matches the current entry.
     */
    fun markOpened(linkKey: String, expectedUrl: String? = null) {
        synchronized(lock) {
            val entry = entries[linkKey] ?: return
            if (expectedUrl == null || entry.stream.url == expectedUrl) {
                entry.opened = true
            }
        }
    }

    /**
     * Drops [linkKey] after a playback failure and returns whether that entry had
     * actually been served from cache on a reopen (true) or was freshly resolved
     * and never reused (false).
     */
    fun removeOnFailure(linkKey: String): Boolean = synchronized(lock) {
        entries.remove(linkKey)?.reused == true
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

/** Pure decision for how [PlaybackService.recoverFrom] handles a failed `bitchord://source` URI. */
internal data class SourceRecoveryDecision(
    /** True when the source can no longer serve and playback should fall back to YouTube. */
    val fallbackToYouTube: Boolean,
    /** True when [com.music.bitchord.data.sources.SourceResolver.notePlaybackFailed] must record this source as broken. */
    val markSourceFailed: Boolean,
    /** True when this failure consumes the single allowed fresh-link retry for a reused cached link. */
    val consumeReusedLinkRetry: Boolean,
    /** True when recovery should retry from the current position within [maxRecoveries]. */
    val shouldRetry: Boolean,
)

/**
 * Pure recovery policy for a non-`direct_youtube` `bitchord://source` failure:
 * 1. If the source can no longer serve (disabled or lossless verification expired),
 *    fall back to YouTube at the current position instead of retrying a dead source.
 * 2. If the failure hit a link that was genuinely reused from [SourceLinkCache], we have
 *    not already spent a reused-link retry for this track, and retrying still leaves at
 *    least one attempt inside [maxRecoveries] for the next source ([attempts] < [maxRecoveries]),
 *    drop the stale link without marking the source failed and retry once with a fresh link.
 * 3. Otherwise (fresh link failed, reused-link retry already spent, or final recovery attempt),
 *    mark the source failed and retry the next source if [attempts] <= [maxRecoveries].
 */
internal fun decideSourceRecovery(
    sourceStillServes: Boolean,
    wasReusedFromCache: Boolean,
    alreadyRetriedReusedLink: Boolean,
    attempts: Int,
    maxRecoveries: Int = 2,
    permanentVerdict: Boolean = false,
): SourceRecoveryDecision {
    if (!sourceStillServes) {
        return SourceRecoveryDecision(
            fallbackToYouTube = true,
            markSourceFailed = true,
            consumeReusedLinkRetry = false,
            shouldRetry = false,
        )
    }
    val canRetry = !permanentVerdict && attempts <= maxRecoveries
    val retrySameSourceFresh = canRetry &&
        wasReusedFromCache &&
        !alreadyRetriedReusedLink &&
        attempts < maxRecoveries
    if (retrySameSourceFresh) {
        return SourceRecoveryDecision(
            fallbackToYouTube = false,
            markSourceFailed = false,
            consumeReusedLinkRetry = true,
            shouldRetry = true,
        )
    }
    return SourceRecoveryDecision(
        fallbackToYouTube = false,
        markSourceFailed = true,
        consumeReusedLinkRetry = false,
        shouldRetry = canRetry,
    )
}

/**
 * Wraps a resolving [androidx.media3.datasource.DataSource] to invoke [onOpened] once [open]
 * succeeds while explicitly forwarding every [androidx.media3.datasource.DataSource] method —
 * including the Java `default` method [getResponseHeaders], which Kotlin `by` delegation omits
 * (causing callers above to observe an empty header map for Content-Type / ICY detection).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class SourceOpenTrackingDataSource(
    private val delegate: androidx.media3.datasource.DataSource,
    private val onOpened: (androidx.media3.datasource.DataSpec) -> Unit,
) : androidx.media3.datasource.DataSource {
    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
        val bytes = delegate.open(dataSpec)
        onOpened(dataSpec)
        return bytes
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate.read(buffer, offset, length)

    override fun getUri(): android.net.Uri? = delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

    override fun close() {
        delegate.close()
    }
}
