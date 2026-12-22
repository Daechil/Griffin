package com.music.bitchord.data.sources

import android.net.Uri
import android.util.Log
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.lyrics.OriginalNames
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.TrackMatcher.ScoredMatch
import com.music.bitchord.data.sources.lossless.LosslessPriority
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.DownloadQuality
import com.music.bitchord.playback.StreamContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Turns a queued track into an openable stream, using whichever source can
 * best serve it.
 *
 * Two things happen here that don't happen in any single [MusicSource]:
 *
 *  1. **The quality question is answered once**, from the connection in hand
 *     and the user's ceiling for it — see [requestForNow], or
 *     [requestForDownload] for the one caller whose answer becomes a file
 *     rather than a stream. Sources are told what to serve; they don't each
 *     re-derive it.
 *
 *  2. **The order is applied.** A track is pinned to the source that produced
 *     it, but a pin is a starting point, not a cage: with lossless on, a
 *     higher-priority source that can serve the same recording bit-exact gets
 *     asked first, and a source that fails gets stepped over rather than
 *     failing the track.
 *
 * Whether another source *has* the same recording is [TrackMatcher]'s question,
 * not this one's. Everything here does with a candidate list is ask that, and
 * everything a source is asked for comes from the same place — so the library,
 * a playlist, radio, search and the home feed all substitute on identical
 * terms, whichever of them a track was queued from.
 */
object SourceResolver {

    private const val TAG = "BitChord"

    /** Automatic lossless substitution cutoff: tracks longer than 15 minutes (900s) stay on YouTube. */
    const val MAX_SUBSTITUTE_DURATION_SEC = 900

    /** Maximum number of tracks remembered in session-scoped playback failure memory. */
    internal const val MAX_UNPLAYABLE_TRACKS = 256

    /**
     * Bounded LRU map of per-track external/lossless source config IDs that failed to play
     * during this app session. Lookups are deterministic, so skipping broken sources lets
     * retries advance to the next lossless source (e.g. Muzo -> Tidal -> Qobuz) before YouTube.
     */
    private val unplayable: MutableMap<String, Set<String>> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Set<String>>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Set<String>>) =
                size > MAX_UNPLAYABLE_TRACKS
        },
    )

    private fun unplayableKey(target: TrackMatcher.Target): String? {
        if (target.title.isNotBlank()) {
            return "${target.title.trim()}|${target.artist.trim()}".lowercase(Locale.ROOT)
        }
        return target.videoId?.takeIf { it.isNotBlank() }?.let { "v:$it" }
    }

    /** Records that [configId] failed to play [target] in this session so retries skip it. */
    fun notePlaybackFailed(target: TrackMatcher.Target, configId: String) {
        if (configId.isBlank()) return
        val key = unplayableKey(target) ?: return
        synchronized(unplayable) {
            unplayable[key] = unplayable[key].orEmpty() + configId
        }
        val name = SourceRegistry.config(configId)?.displayName ?: configId
        TrackLog.d(TAG, "not asking $name again for '${target.title}': it failed to play")
    }

    /** External/lossless source config IDs already ruled out for [target] in this session. */
    fun failedSourcesFor(target: TrackMatcher.Target): Set<String> {
        val key = unplayableKey(target) ?: return emptySet()
        return synchronized(unplayable) { unplayable[key].orEmpty() }
    }

    /** Clears recorded playback failures for a source that was edited or removed. */
    fun clearPlaybackFailuresFor(configId: String) {
        if (configId.isBlank()) return
        synchronized(unplayable) {
            val iter = unplayable.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                val remaining = entry.value - configId
                if (remaining.isEmpty()) iter.remove() else entry.setValue(remaining)
            }
        }
    }

    /** Clears all session playback failures (used on session resets and tests). */
    fun clearPlaybackFailures() {
        synchronized(unplayable) { unplayable.clear() }
    }

    /** Whether [target] exceeds [MAX_SUBSTITUTE_DURATION_SEC] (15 min) and is excluded from auto lossless. */
    internal fun skipsLongTrackSubstitution(target: TrackMatcher.Target): Boolean =
        (target.durationSec ?: 0) > MAX_SUBSTITUTE_DURATION_SEC

    /** Whether any enabled source ranked above YouTube has not yet failed for [target] in this session. */
    fun hasRemainingSubstitute(target: TrackMatcher.Target): Boolean {
        val active = SourceRegistry.activeForPlayback()
        val youtube = active.firstOrNull { it.kind == SourceKind.YOUTUBE } ?: return false
        val failed = failedSourcesFor(target)
        return rankedAbove(youtube.configId, active).any { it.configId !in failed }
    }

    /**
     * What to ask a source for, right now, from the connection's ceiling alone
     * — see [AppSettings.effectiveAudioQuality].
     *
     * This only decides the *tier* a source is asked for. Which sources get
     * asked at all is [SourceRegistry.activeForPlayback]'s question, answered
     * off the same ceiling: below Lossless the addons are never reached, so a
     * [StreamRequest.Best] here never lands on one.
     */
    fun requestForNow(): StreamRequest {
        val ceiling = AppSettings.effectiveAudioQuality
        // Always the best the sources can do, bounded only by the connection's
        // own ceiling. There used to be a "Prefer lossless" switch in front of
        // this and it earned its removal: every source already degrades on its
        // own terms — a module hands back its best rendition, an addon its
        // 320kbps AAC, YouTube its Opus — so switching it off asked the module
        // for a *worse* file than it was holding (`StreamRequest.Best` maps to
        // the module's `HIGH` tier) while changing nothing about the two lossy
        // sources. It was a switch whose only real effect was to downgrade the
        // one source that could do better.
        return when {
            ceiling == AudioQuality.LOSSLESS -> StreamRequest.Lossless
            ceiling.maxKbps == Int.MAX_VALUE -> StreamRequest.Best
            else -> StreamRequest.Capped(ceiling.maxKbps)
        }
    }

    /**
     * What to ask a source for on behalf of a file being kept.
     *
     * Reads [AppSettings.downloadQuality] and nothing else — not the ceilings,
     * not the lossless switch. Both of those are about what a *stream* costs on
     * the connection in hand, and this is the one request whose answer outlives
     * the connection: it becomes a file.
     *
     * That independence is the point. The ceilings used to decide this by
     * proxy, so downloading on capped mobile data returned a transcode from
     * YouTube even for someone whose own FLAC server was ranked above it — a
     * setting about data spend silently deciding what a permanent file was made
     * of. Data spend on a download is now [AppSettings.wifiOnlyDownloads]'
     * question, asked once at the point of queueing rather than mixed into
     * this one.
     *
     * @param quality defaults to the setting as it stands, which is what a
     *   caller with no download in flight wants. A caller that is already
     *   fetching one passes the value it started with — a lossless search can
     *   run for twenty seconds (`Downloads.SOURCE_LOOKUP_MS`), which is long
     *   enough for someone to open Settings and change the answer underneath a
     *   file that is half written.
     */
    fun requestForDownload(
        quality: DownloadQuality = AppSettings.downloadQuality.value,
    ): StreamRequest = when {
        quality.keepsLossless -> StreamRequest.Lossless
        quality.maxKbps == Int.MAX_VALUE -> StreamRequest.Best
        else -> StreamRequest.Capped(quality.maxKbps)
    }

    /**
     * @param uri a `bitchord://source?...` URI as built by [SourceRegistry.trackUri].
     * @return the stream, or null when nothing enabled could serve the track.
     */
    suspend fun resolve(uri: Uri): SourceStream? {
        val configId = uri.getQueryParameter("s") ?: return null
        val trackId = uri.getQueryParameter("t") ?: return null
        return resolve(
            configId = configId,
            trackId = trackId,
            target = targetIn(uri),
            pickedMix = uri.getQueryParameter(MIX_PARAM),
        )
    }

    /**
     * `&mix=` on an addon row's playback URI: which mix the row itself was,
     * [MIX_ATMOS] or [MIX_STEREO] as its search answer tagged it, or [MIX_ANY]
     * when it said neither.
     *
     * Present on every addon row and nothing else. Those reach the queue one
     * way — picked by hand from the Addons search, then replayed from history
     * or a playlist — and the marker makes that play strict: the row the
     * listener chose, never its Atmos sibling, another source's better copy,
     * or YouTube's Opus. That last covers Automix too, which would otherwise
     * fetch a YouTube match just to measure the track — see
     * [isPickedAddonRow]. Absent, nothing changes.
     */
    const val MIX_PARAM = "mix"
    const val MIX_STEREO = "stereo"
    const val MIX_ATMOS = "atmos"
    const val MIX_ANY = "any"

    /** Whether [uri] is an addon row played as itself — see [MIX_PARAM]. */
    fun isPickedAddonRow(uri: Uri): Boolean =
        uri.authority == "source" && uri.getQueryParameter(MIX_PARAM) != null

    /** The [MIX_PARAM] value for an addon row whose search answer tagged it [sourceQuality]. */
    fun mixOf(sourceQuality: String?): String = when (sourceQuality) {
        null -> MIX_ANY
        ModuleSource.DOLBY -> MIX_ATMOS
        else -> MIX_STEREO
    }

    /**
     * The stream for downloading a source row as itself — a track picked from
     * the Addons search, or one queued from such a pick — or null when its
     * source can't serve it now.
     *
     * [forDownload] matches a recording by title across every source, which is
     * the right question for a YouTube track and the wrong one for a row the
     * listener chose from a particular addon: it could come back as another source's
     * copy, or as the Atmos mix of a stereo pick. Same rules as [resolve]'s
     * pinned play, minus a source whose manifest forbids downloads.
     */
    suspend fun forDownloadOfRow(
        configId: String,
        trackId: String,
        sourceQuality: String?,
        request: StreamRequest = requestForDownload(),
    ): SourceStream? {
        val source = SourceRegistry.activeForDownload().firstOrNull { it.configId == configId } ?: return null
        return attempt(source) {
            if (source is AddonSource) {
                source.stream(trackId, request, stereoOnly = mixOf(sourceQuality) == MIX_STEREO)
            } else {
                source.stream(trackId, request)
            }
        }?.copy(sourceConfigId = source.configId)
    }

    /**
     * The recording a playback URI describes, for matching it elsewhere.
     *
     * Title, artist and runtime ride in the URI because they are what a
     * cross-source match is made on, and the resolver runs on ExoPlayer's
     * loader thread with nothing but a DataSpec in hand — see
     * [toMediaItem][com.music.bitchord.playback.toMediaItem].
     */
    fun targetIn(uri: Uri) = targetFromParams { uri.getQueryParameter(it) }

    /** [targetIn] without the framework's Uri, so it can be tested. */
    internal fun targetFromParams(param: (String) -> String?) = TrackMatcher.Target(
        title = param("n").orEmpty(),
        artist = param("a").orEmpty(),
        durationSec = param("d")?.toIntOrNull(),
        album = param("l"),
        isExplicit = param("e")?.let { it == "1" },
        isVideo = param("m") == "1",
        videoId = param("v")?.takeIf { it.isNotBlank() },
    )

    /**
     * @param target is what a cross-source match is made on. Without it the
     *   only possible behaviour is "the pinned source or nothing", which is
     *   still a correct outcome — just a worse one.
     */
    suspend fun resolve(
        configId: String,
        trackId: String,
        target: TrackMatcher.Target,
        pickedMix: String? = null,
    ): SourceStream? {
        val request = requestForNow()
        val active = SourceRegistry.activeForPlayback()
        // A pin identifies where the row originally came from; it does not
        // override the source switch. Looking the instance up directly used to
        // reopen disabled addon tracks already sitting in the queue.
        // Resolve the pin only from the enabled list so Off means off for both
        // newly matched tracks and source-backed rows queued earlier.
        val failed = failedSourcesFor(target)
        val pinned = active.firstOrNull { it.configId == configId }
            ?.takeUnless { it.configId in failed }

        // The upgrade path: with lossless asked for and the pinned source
        // unable to serve it, anything ranked above it that can is worth
        // asking first. This is the whole reason the list is ordered — it is
        // what makes "my own FLAC of this, if I have one, else stream it"
        // expressible.
        // A row picked by hand is not up for substitution — see [MIX_PARAM].
        val picked = pickedMix != null && pinned is AddonSource
        if (!picked && request is StreamRequest.Lossless && pinned?.kind?.canServeLossless != true) {
            if (skipsLongTrackSubstitution(target)) {
                TrackLog.d(TAG, "skipping lossless upgrade for '${target.title}' (${target.durationSec}s > ${MAX_SUBSTITUTE_DURATION_SEC}s)")
                NerdStats.noteDurationTooLong(target.videoId, target.durationSec)
            } else {
                for (source in rankedAbove(configId, active)) {
                    if (!source.kind.canServeLossless || source.configId in failed) continue
                    val upgraded = matchAndStream(source, target, request, allowClaude = false)?.stream ?: continue
                    if (upgraded.format.isLossless != true) continue
                    TrackLog.d(TAG, "lossless upgrade: '${target.title}' served by ${source.displayName}")
                    NerdStats.clearUpgradeMiss(target.videoId)
                    return upgraded
                }
            }
        }

        if (pinned != null) {
            attempt(pinned) {
                if (picked) {
                    (pinned as AddonSource).stream(trackId, request, stereoOnly = pickedMix == MIX_STEREO)
                } else {
                    pinned.stream(trackId, request)
                }
            }
                ?.let { return it.copy(sourceConfigId = pinned.configId) }
        }

        // Last resort. A track whose own source is down is still a track the
        // user asked for, and another source having it is not unlikely — this
        // is the difference between a dead server skipping the queue forward
        // and a dead server being invisible.
        //
        // Not YouTube, though, for a row picked from the Addons search: its
        // Opus is a lesser copy of a different upload, and the listener chose
        // this addon's precisely to not be hearing it — see [MIX_PARAM].
        val fallbacks = active.filterNot {
            it.configId == configId || (pickedMix != null && it.kind == SourceKind.YOUTUBE)
        }
        val (fallbackSource, stream) = bestAcross(fallbacks, target, request, allowClaude = false) ?: return null
        TrackLog.d(TAG, "fallback: '${target.title}' served by ${fallbackSource.displayName}")
        return stream
    }

    /**
     * The stream for a YouTube track from a source the user ranked above
     * YouTube, or null when none of them has the recording.
     *
     * A YouTube track keeps its bare video id rather than a
     * [SourceRegistry.trackKey] — see [YouTubeSource] for why — so it reaches
     * playback as `bitchord://watch?v=…` and never passes through [resolve].
     * Without this, ordering a source above YouTube did nothing for anything
     * *queued* from YouTube: the library, a playlist, radio, the home feed —
     * which is very nearly everything. The list said "prefer my server" and
     * only search results honoured it.
     *
     * The match is the same strict one [resolve] uses, for the same reason:
     * this substitutes something else for the track the user picked, and a
     * loose match plays the wrong song under the right title.
     *
     * Every ranked source is asked at once and the first playable answer is
     * taken — see [bestAcross]. This is the latency-critical half of the pair:
     * it is racing YouTube's own walk, and a stream that arrives after that race
     * is lost cannot start a track. The unhurried half is [upgradeFor], which
     * runs with sound already playing and is where a slow source's better answer
     * gets its hearing.
     */
    /**
     * Outcome of a live [substituteForYouTubeWithOutcome] lookup, carrying which built-in lossless
     * providers completed a clean miss (no error, timeout, cancellation, or unverified state) so
     * [QualityUpgrade][com.music.bitchord.playback.QualityUpgrade] can avoid repeating them.
     */
    data class LiveLookupResult(
        val stream: SourceStream?,
        val timedOut: Boolean = false,
        val checkedLosslessIds: Set<String> = emptySet(),
        val targetDurationSec: Int? = null,
    )

    suspend fun substituteForYouTube(target: TrackMatcher.Target): SourceStream? =
        substituteForYouTubeWithOutcome(target).stream

    internal suspend fun substituteForYouTubeWithOutcome(target: TrackMatcher.Target): LiveLookupResult {
        // Video rows always use YouTube's own stream unless the listener
        // explicitly converts the current item in the player. A module match
        // is another recording and can be a wrong song altogether.
        if (target.title.isBlank() || TrackMatcher.isUnnamed(target.artist) || target.isVideo) {
            return LiveLookupResult(stream = null, targetDurationSec = target.durationSec)
        }
        if (skipsLongTrackSubstitution(target)) {
            TrackLog.d(TAG, "skipping lossless lookup for '${target.title}' (${target.durationSec}s > ${MAX_SUBSTITUTE_DURATION_SEC}s)")
            NerdStats.noteDurationTooLong(target.videoId, target.durationSec)
            return LiveLookupResult(stream = null, targetDurationSec = target.durationSec)
        }
        val active = SourceRegistry.activeForPlayback()
        val youtube = active.firstOrNull { it.kind == SourceKind.YOUTUBE }
            ?: return LiveLookupResult(stream = null, targetDurationSec = target.durationSec)
        val request = requestForNow()
        val cleanMisses = Collections.synchronizedSet(mutableSetOf<String>())
        val found = bestAcross(
            rankedAbove(youtube.configId, active),
            target,
            request,
            requireSharedArtist = true,
            allowClaude = false,
            cleanMissIds = cleanMisses,
        )
        val checked = synchronized(cleanMisses) { cleanMisses.toSet() }
        val (source, stream) = found ?: return LiveLookupResult(
            stream = null,
            timedOut = false,
            checkedLosslessIds = checked,
            targetDurationSec = target.durationSec,
        )
        // Says what was found, not what the caller will do with it. This
        // line used to read "substituted" unconditionally, including for
        // streams the caller went on to refuse — which made a log of a
        // track that played on YouTube look like a track that hadn't.
        TrackLog.d(
            TAG,
            "substituted: '${target.title}' served by ${source.displayName} over YouTube" +
                " at ${stream.format.summary}" + if (stream.belowRequest) " (below request)" else "",
        )
        NerdStats.clearUpgradeMiss(target.videoId)
        return LiveLookupResult(
            stream = stream,
            timedOut = false,
            checkedLosslessIds = checked,
            targetDurationSec = target.durationSec,
        )
    }

    /**
     * The audio row an enabled addon holds for [target], for "Replace music
     * videos with tracks", or null when no addon has it.
     *
     * A row, not a stream: the caller is replacing a music-video queue entry
     * with the catalogue track, and the ordinary playback path resolves and
     * upgrades the stream from it later. Nothing is length-checked here beyond
     * [TrackMatcher]'s own comparison, so the same file checks that guard every
     * other addon stream still run when this row actually plays.
     *
     * Every addon is asked at once, so two catalogues cost the quicker one's
     * round trip rather than the sum. A video target is matched with
     * [TrackMatcher.bestOfficialAudioForVideo] after the ordinary matcher,
     * because a music video can legitimately run longer than its audio release.
     */
    suspend fun addonAudioFor(target: TrackMatcher.Target): Song? {
        if (target.title.isBlank() || TrackMatcher.isUnnamed(target.artist)) return null
        val addons = SourceRegistry.activeForPlayback().filter { it.kind == SourceKind.ADDON }
        if (addons.isEmpty()) return null
        return audioTrackAcross(addons, target)
    }

    /**
     * The same lookup as [addonAudioFor], over [sources] rather than the
     * registry. Kept separate so the race can be tested without a configured
     * source list.
     */
    internal suspend fun audioTrackAcross(
        sources: List<MusicSource>,
        target: TrackMatcher.Target,
    ): Song? = coroutineScope {
        if (TrackMatcher.isUnnamed(target.artist)) return@coroutineScope null
        val queries = TrackMatcher.queries(target)
        if (queries.isEmpty()) return@coroutineScope null
        val rank = sources.withIndex().associate { (index, source) -> source to index }
        val request = requestForNow()
        val running: MutableList<Deferred<Pair<MusicSource, Song?>>> = sources.map { source ->
            async {
                source to searchAudioTrack(source, queries, target, request)
            }
        }.toMutableList()
        try {
            while (running.isNotEmpty()) {
                val first = select<Deferred<Pair<MusicSource, Song?>>> {
                    running.forEach { candidate -> candidate.onAwait { candidate } }
                }
                // Fold in anything that crossed the line while that one was
                // awaited, so registry order still decides between answers
                // that arrived together.
                val ready = listOf(first) + running.filter { it !== first && it.isCompleted }
                running.removeAll(ready.toSet())
                val winner = ready
                    .map { it.await() }
                    .filter { it.second != null }
                    .minByOrNull { rank.getValue(it.first) }
                if (winner != null) return@coroutineScope winner.second
            }
            null
        } finally {
            running.forEach { it.cancel() }
        }
    }

    private suspend fun searchAudioTrack(
        source: MusicSource,
        queries: List<String>,
        target: TrackMatcher.Target,
        request: StreamRequest,
    ): Song? {
        for (query in queries) {
            val candidates = attempt(source) {
                source.search(
                    query,
                    limit = MATCH_CANDIDATES,
                    request = request,
                    target = target,
                )
            } ?: return null
            TrackMatcher.audioReplacement(candidates, target)?.let { return it }
        }
        return null
    }

    /**
     * The addons Direct Source Stream plays from: enabled, inside the
     * connection's ceiling, and ranked above YouTube — in rank order.
     *
     * Ranked above, not merely enabled, because that is what keys a YouTube
     * id's cache entry apart from YouTube's own Opus (`#alt` — see
     * [canSubstituteForYouTube]). An addon below YouTube writing into the
     * plain entry is the mixed-file corruption [StreamChoice][com.music.bitchord.playback.StreamChoice]
     * exists to prevent.
     */
    fun directAddons(): List<MusicSource> {
        val active = SourceRegistry.activeForPlayback()
        val youtube = active.firstOrNull { it.kind == SourceKind.YOUTUBE } ?: return emptyList()
        return rankedAbove(youtube.configId, active).filter { it.kind == SourceKind.ADDON }
    }

    /**
     * The addon copy of a YouTube-queued track, for Direct Source Stream — or
     * null when no addon has it.
     *
     * [substituteForYouTube] without the race: only addons are asked, and the
     * caller waits for them instead of starting on YouTube and swapping up.
     * The first acceptable answer still wins (see [bestAcross]), so two addons
     * cost the quicker one's time, not the slower one's.
     *
     * ### Held to the upgrade path's bar
     *
     * With Direct Source Stream off, an addon copy only ever reaches the
     * listener through [upgradeFor] and the audition after it: same runtime
     * within the "Track length tolerance" setting, a shared artist, and a file
     * that decodes to that runtime. This path plays its answer from the first
     * note with no audition behind it, so it has to make the same checks up
     * front. Without them it played a different song whenever the titles
     * agreed and nothing agreed on length ([preferred] lets the title decide
     * alone then), and played an addon's 30-second preview in full whenever
     * the addon handed one back under a full-length row.
     *
     * @param lengthOf YouTube's runtime for the track, asked only when the
     *   queue row never carried one. Started here, *beside* the addon search
     *   rather than ahead of it, and awaited only once a search has answered
     *   and its rows are about to be filtered — so the search's seconds cover
     *   the lookup's fraction of one. Null back means it could not be had, and
     *   the match falls back to title and artist alone.
     */
    suspend fun directStream(
        target: TrackMatcher.Target,
        lengthOf: (suspend () -> Int?)? = null,
    ): SourceStream? = coroutineScope {
        if (target.title.isBlank() || TrackMatcher.isUnnamed(target.artist) || target.isVideo) return@coroutineScope null
        if (skipsLongTrackSubstitution(target)) {
            TrackLog.d(TAG, "skipping direct lossless lookup for '${target.title}' (${target.durationSec}s > ${MAX_SUBSTITUTE_DURATION_SEC}s)")
            NerdStats.noteDurationTooLong(target.videoId, target.durationSec)
            return@coroutineScope null
        }
        val addons = directAddons()
        if (addons.isEmpty()) return@coroutineScope null
        // Never allowed to fail: a child of this scope that throws takes the
        // addon search down with it, and a missing runtime is not worth that.
        val length = lengthOf?.takeIf { target.durationSec == null }?.let { fetch ->
            async {
                try {
                    fetch()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }
        }
        val found = try {
            bestAcross(
                addons,
                target,
                requestForNow(),
                // Strict whenever a runtime is known, by the time the rows are
                // filtered — see [matchAndStream]'s `lengthLater`.
                strictLength = true,
                requireSharedArtist = true,
                driftSec = upgradeSlackSec(),
                lengthLater = length?.let { pending -> { pending.await() } },
                checkFileLength = true,
                allowClaude = false,
            )
        } finally {
            length?.cancel()
        }
        val (source, stream) = found ?: return@coroutineScope null
        TrackLog.d(
            TAG,
            "direct: '${target.title}' from ${source.displayName} at ${stream.format.summary}" +
                if (stream.belowRequest) " (below request)" else "",
        )
        stream
    }

    /**
     * The reliable last rung for a source-backed queue item whose chosen stream
     * failed in the player.
     *
     * Unlike [resolve], this asks only YouTube. The failed external source
     * must not get another chance to return the identical URL, and unlike
     * [substituteForYouTube] this starts with metadata rather than an existing
     * YouTube video id, so it first finds the matching YouTube Music row.
     */
    suspend fun youtubeFallback(target: TrackMatcher.Target): SourceStream? {
        if (target.title.isBlank() || target.isVideo) return null
        val youtube = SourceRegistry.activeForPlayback()
            .firstOrNull { it.kind == SourceKind.YOUTUBE }
            ?: return null
        return matchAndStream(
            source = youtube,
            target = target,
            request = StreamRequest.Best,
            strictLength = target.durationSec != null,
            requireSharedArtist = true,
        )?.stream?.also {
            TrackLog.d(TAG, "YouTube fallback matched '${target.title}' after its higher-quality source failed")
        }
    }

    /**
     * The copy of [target] held by a source quick enough to ask about *before*
     * the track is played — or null when no such source is enabled, or none of
     * them has it.
     *
     * This is the same substitution [substituteForYouTube] makes, moved earlier.
     * The difference is only which sources are asked: [SourceKind.worthPrefetching]
     * narrows it to the ones that answer in a round trip rather than in ten
     * seconds, because this runs speculatively for a track nobody has reached
     * yet and a slow lookup would still be going when they did.
     *
     * ### What the caller must do with the answer
     *
     * Pin it. A returned stream is only useful if the *same* stream is what
     * playback goes on to open, and the caller is expected to record it with
     * [StreamChoice][com.music.bitchord.playback.StreamChoice] before caching a
     * byte of it. Without that, playback re-runs the race, may land on a
     * different source, and writes a second file into the cache entry the warm
     * one already half-filled — which is the exact corruption
     * [StreamChoice] exists to prevent, arrived at from a new direction.
     *
     * Returning null is not a failure and needs no handling beyond falling back
     * to YouTube, which is what the caller would have done anyway: nothing has
     * been pinned, so the ordinary resolve at playback time is untouched.
     */
    suspend fun prefetchSubstitute(target: TrackMatcher.Target): SourceStream? =
        // GRIFFIN: speculative prefetch runs as non-foreground so long broker cooldowns Fail-Fast.
        withContext(LosslessPriority(foreground = false)) {
            if (target.title.isBlank() || TrackMatcher.isUnnamed(target.artist) || target.isVideo) return@withContext null
            if (skipsLongTrackSubstitution(target)) {
                NerdStats.noteDurationTooLong(target.videoId, target.durationSec)
                return@withContext null
            }
            val active = SourceRegistry.activeForPlayback()
            val youtube = active.firstOrNull { it.kind == SourceKind.YOUTUBE } ?: return@withContext null
            val quick = rankedAbove(youtube.configId, active).filter { it.kind.worthPrefetching }
            if (quick.isEmpty()) return@withContext null
            // Every quick source's answer, not the first: a quick 320kbps answer would
            // otherwise cancel the lossless lookup that is the point. Nobody is waiting here.
            val (source, stream) = bestAcross(quick, target, requestForNow(), waitForAll = true) ?: return@withContext null
            TrackLog.d(
                TAG,
                "warmed: '${target.title}' from ${source.displayName} at ${stream.format.summary}",
            )
            stream
        }

    /**
     * A stream that genuinely satisfies the current request, for a track that
     * is already playing on one that doesn't — or null if there isn't one.
     *
     * The same search as [substituteForYouTube] with two differences, both of
     * which are only affordable because sound is already coming out:
     *
     *  - Every module *within* a source is waited for, including the one the
     *    live path gave up on to get playback started (`waitForAll`). That
     *    module is frequently the point: dropping it is what left the listener
     *    on a stream from whoever happened to be quick.
     *  - A result that isn't lossless is still worth having when it is
     *    audibly better than what is playing — see [worthSwapping]. Refusing
     *    those outright is what left a track on YouTube's 160kbps Opus while
     *    a 320kbps AAC from a module sat in hand, unused, because it wasn't
     *    the FLAC that had been asked for.
     *  - Every source is asked, not only the ones that can serve lossless. That
     *    follows from the bullet above: once a lossy stream can win, a lossy
     *    *source* has to be allowed to offer one.
     *
     * Where it matches [substituteForYouTube] exactly is in taking the first
     * answer that clears the bar rather than the best of all of them — see
     * [bestAcross]. The bar here is [worthSwapping] rather than "satisfies the
     * request", and it is a high one: anything clearing it is lossless, or a
     * gain of [UPGRADE_MIN_GAIN_KBPS] over what the listener is hearing. Holding
     * such a stream back to see whether a slower source can do better trades a
     * certain improvement now for a possible improvement later, and "later" here
     * was measured at thirteen seconds.
     *
     * The cost of that choice is real and worth naming: a slow source holding a
     * FLAC can lose to a fast one holding a 320kbps AAC, and the track then
     * plays lossy for the rest of its length, because [QualityUpgrade][com.music.bitchord.playback.QualityUpgrade]
     * marks a track asked once the answer is yes. It is the same trade the live
     * path makes, made for the same reason.
     *
     * [target] must carry the runtime of the track *actually playing* — see
     * [matchAndStream]'s use of it. Swapping the audio under a listener is
     * only defensible when the replacement is the same recording, and length
     * is the check that a title cannot fake.
     *
     * @param playing what the listener is hearing now, so a lossy candidate
     *   can be judged against it rather than against the request. Null means
     *   unknown, and an unknown floor is treated as one nothing lossy clears:
     *   a swap that might be a downgrade is worse than no swap at all.
     * @param servedBy the [MusicSource.configId] already serving the track, if
     *   known. Asking it again is wasted: the same source, asked the same
     *   query at the same tier, is deterministic and can only reproduce the
     *   stream already playing — which [worthSwapping] would reject anyway,
     *   but not before spending a search and a stream call on it. See the
     *   'isn't worth swapping ... off' log line this was written to stop.
     */
    suspend fun upgradeFor(
        target: TrackMatcher.Target,
        playing: StreamFormat? = null,
        servedBy: String? = null,
        byHand: Boolean = false,
        excludeIds: Set<String> = emptySet(),
    ): SourceStream? {
        if (target.title.isBlank() || target.durationSec == null || target.isVideo ||
            TrackMatcher.isUnnamed(target.artist)
        ) return null
        if (!byHand && skipsLongTrackSubstitution(target)) {
            TrackLog.d(TAG, "skipping lossless upgrade for '${target.title}' (${target.durationSec}s > ${MAX_SUBSTITUTE_DURATION_SEC}s)")
            NerdStats.noteDurationTooLong(target.videoId, target.durationSec)
            return null
        }
        val request = requestForNow()
        val active = SourceRegistry.activeForPlayback()
        val youtube = active.firstOrNull { it.kind == SourceKind.YOUTUBE } ?: return null
        val ranked = rankedAbove(youtube.configId, active).filterNot { it.configId == servedBy }
        val eligible = ranked.filterNot { it.configId in excludeIds }
        if (eligible.isEmpty()) {
            if (ranked.isNotEmpty() && NerdStats.upgradeMisses.value[target.videoId] == null) {
                NerdStats.noteNotFound(target.videoId)
            }
            return null
        }
        val found = bestAcross(
            eligible,
            target,
            request,
            waitForAll = true,
            strictLength = true,
            requireSharedArtist = true,
            driftSec = upgradeSlackSec(),
        ) { candidate, stream ->
            worthSwapping(stream.format, playing).also { worth ->
                if (!worth) {
                    TrackLog.d(
                        TAG,
                        "${candidate.displayName}'s ${stream.format.summary} isn't worth swapping " +
                            "'${target.title}' off ${playing?.summary ?: "an unmeasured stream"}",
                    )
                }
            }
        }
        if (found == null) {
            if (eligible.isNotEmpty() && NerdStats.upgradeMisses.value[target.videoId] == null) {
                NerdStats.noteNotFound(target.videoId)
            }
            return null
        }
        val (source, chosen) = found
        NerdStats.clearUpgradeMiss(target.videoId)
        TrackLog.d(TAG, "upgrade found: '${target.title}' at ${chosen.format.summary} from ${source.displayName}")
        return chosen
    }

    /**
     * The copy of a track about to be downloaded that is worth keeping over
     * YouTube's, or null when nothing configured has one.
     *
     * The download path has never come through here. It resolves YouTube
     * directly — see
     * [resolveForDownload][com.music.bitchord.data.innertube.StreamResolver.resolveForDownload]
     * — so someone with a FLAC server ranked above YouTube was *streaming* the
     * FLAC and *downloading* a transcode of the same recording. This closes that
     * gap, and it is the only search in this class whose result becomes a file.
     *
     * ### The order it asks in
     *
     *  1. **Bit-exact, in rank order** — on the Lossless rung only, since that
     *     is the only rung asking for it. The first source that hands back a
     *     genuinely lossless file wins outright and nothing else is asked: it is
     *     the whole point of the setting and no bitrate competes with it.
     *  2. **The best lossy copy otherwise.** A lossless source that settled for
     *     a transcode is not thereby wasted — its offer is kept and weighed
     *     against what the lossy sources hold, and the better rendition wins on
     *     [isBetter]. This is where a 320kbps AAC source comes in: it outranks
     *     YouTube for playback and used to be skipped entirely here, so a track
     *     streamed at 320 was filed at whatever YouTube's ladder gave.
     *  3. **YouTube**, by this returning null. Which is not a failure — see the
     *     floor below for when it is deliberately preferred.
     *
     * Steps 1 and 2 are started together rather than in sequence. A module
     * search runs to twenty seconds and a quick source answers in about four tenths of
     * one, and the whole lookup is bounded by `Downloads.SOURCE_LOOKUP_MS` —
     * queued behind the modules, the fast source would routinely have the
     * timeout land on it and the download would fall to YouTube holding a 320
     * it never got to hear about. Same reasoning as [bestAcross], for the same
     * measured reason.
     *
     * On the **High** rung step 1 is empty and every ranked source goes into
     * step 2's race, asked for [StreamRequest.Best]. A bit-exact answer to that
     * loses to any lossy copy that clears the floor below — someone who chose
     * High over Lossless chose the smaller file — but is kept over YouTube's
     * Opus when nothing lossy does: a FLAC from the user's own addon is a better
     * answer to "best audio on offer" than a transcode from somewhere else.
     *
     * ### The floor, and why a lossy answer can still lose to YouTube
     *
     * A lossy candidate is only kept if it beats [YOUTUBE_BEST_AAC_KBPS] — the
     * top of YouTube's own AAC ladder. Anything at or under that is trading one
     * lossy copy for another and giving up the more reliable fetch to do it,
     * which is what the old blanket refusal of settle-fors was really protecting
     * against. So a 320 wins and a module's 128kbps MP3 does not, and neither
     * does a format that never stated a bitrate: a download has to *name the
     * file* before the first byte lands, and an unstated rendition is nothing to
     * judge. That last part is stricter than [streamBest]'s
     * [statesNothingLossy] allowance, deliberately — playback can hand an
     * undescribed URL to the decoder and let it work the codec out.
     *
     * ### Which settings get this far
     *
     * [DownloadQuality.LOSSLESS][com.music.bitchord.data.settings.DownloadQuality.LOSSLESS]
     * and [DownloadQuality.HIGH][com.music.bitchord.data.settings.DownloadQuality.HIGH];
     * not [DownloadQuality.STANDARD][com.music.bitchord.data.settings.DownloadQuality.STANDARD].
     * Standard is a 128kbps ceiling chosen to fit more on the device, and a
     * source cannot be asked for *that* rung — only for the best it has, which
     * is a bigger file than the setting exists to avoid. YouTube's ladder is the
     * only one that can be capped, so Standard stays entirely YouTube's.
     *
     * Note which setting decides this, since it used to be the wrong one: the
     * connection's ceiling ended this here instead, which meant a download on
     * mobile data took a transcode of a recording the user owns losslessly. That
     * was a data-plan setting deciding what a permanent file was made of, and
     * [AppSettings.wifiOnlyDownloads] does the data-plan job properly now —
     * before a byte is fetched rather than by quietly downgrading the result.
     *
     * @param target the recording to look for, off the row being downloaded. A
     *   blank title can only produce a wrong match; a null runtime is allowed
     *   and costs the length check rather than the search.
     * @param request what the download is for, pinned by the caller for the
     *   duration of one file — see [requestForDownload].
     * @param keep the caller's word on whether a candidate can become a file,
     *   asked of *every* candidate before it may win: a winner thrown away
     *   afterwards sends the download to YouTube past a runner-up that could
     *   have been kept. It may also return the stream better described — see
     *   `Downloads.keepable`, which reads the bytes for the codec a source
     *   left unstated.
     * @param budgetMs when to stop and decide on whatever has answered. Bounded
     *   from outside instead, a slow addon used to take every answer with it —
     *   faster sources included — and the download went to YouTube.
     */
    suspend fun forDownload(
        target: TrackMatcher.Target,
        request: StreamRequest = requestForDownload(),
        keep: suspend (SourceStream) -> SourceStream? = { it },
        budgetMs: Long? = null,
    ): SourceStream? = coroutineScope {
        val until = budgetMs?.let { System.nanoTime() + it * 1_000_000 }
        if (target.title.isBlank() || TrackMatcher.isUnnamed(target.artist)) return@coroutineScope null
        val wantsLossless = when (request) {
            is StreamRequest.Lossless -> true
            is StreamRequest.Best -> false
            // Standard, and the one rung the sources are no use for: it is a
            // ceiling of 128kbps chosen to fit more on the device, and a source
            // has no way to be asked for *that* rung rather than for the best it
            // has. A 320kbps transcode is not a better answer to it, it is the wrong
            // answer to it. YouTube's ladder is the only one that can be capped.
            is StreamRequest.Capped -> return@coroutineScope null
        }
        // [SourceRegistry.active] rather than the playback list: a download is
        // not budgeted by the connection's streaming ceiling. What it keeps is
        // [DownloadQuality]'s answer and what it may spend is
        // [AppSettings.wifiOnlyDownloads]'s, and a mobile-data rung of Medium
        // has no business deciding that a file saved over Wi-Fi later is a
        // YouTube one. Minus any addon whose manifest says `allowDownloads: 0`:
        // that one plays, but the file comes from whoever is next in line.
        val active = SourceRegistry.activeForDownload()
        // YouTube can be switched off, and a download still goes to it when
        // nothing here answers — the download path never consults this list. So
        // an absent YouTube means everything enabled outranks it, which is
        // already what [rankedAbove] says about a config that isn't in the list.
        val youtubeId = active.firstOrNull { it.kind == SourceKind.YOUTUBE }?.configId
        val ranked = rankedAbove(youtubeId.orEmpty(), active)
        val strictLength = target.durationSec != null

        // Who is in the bit-exact walk, and who is left to the race below it.
        //
        // On the High rung nobody is: there is no lossless answer to look for,
        // so every ranked source goes into the race and competes on rendition
        // alone. That is what puts a 320kbps source in front of YouTube's AAC for
        // a setting whose own description is "best AAC on offer".
        val bitExact = if (wantsLossless) ranked.filter { it.kind.canServeLossless } else emptyList()
        val elsewhere = ranked - bitExact.toSet()

        // Asked now, read at the end — and raced rather than walked, because
        // these differ in speed by two orders of magnitude and the whole lookup
        // is on a clock. See [bestAcross], which takes the first answer that
        // clears the bar rather than the best of all of them: a four tenths of a
        // second lossy answer is what that rule is tuned for, and a module that
        // beats it to the line with something thin is a case the floor below
        // catches by sending the download to YouTube.
        // On the High rung a bit-exact answer is held back rather than thrown
        // away: someone who picked High picked the ~8MB file, so any lossy copy
        // that beats YouTube's AAC still wins, but a FLAC from their own addon
        // is a better answer than YouTube's Opus when nothing lossy is on offer.
        var losslessOverBudget: Pair<MusicSource, SourceStream>? = null
        val elsewhereBest = async {
            bestAcross(
                elsewhere,
                target,
                // Their best lossy rendition, whichever rung is being served.
                // Putting the lossless request to a source that cannot meet it
                // would only come back marked [SourceStream.belowRequest] to
                // say so.
                StreamRequest.Best,
                waitForAll = true,
                strictLength = strictLength,
                refine = { _, stream -> keep(stream) },
                timeoutMs = budgetMs,
            ) { source, stream ->
                val ok = wantsLossless || stream.format.isLossless != true
                if (!ok) {
                    TrackLog.d(
                        TAG,
                        "${source.displayName} offered ${stream.format.summary}; " +
                            "more than this download asked for, kept in reserve",
                    )
                    if (losslessOverBudget == null) losslessOverBudget = source to stream
                }
                ok
            }
        }

        // Non-Zarz bit-exact sources run upfront in parallel, then read in rank
        // order so a slow first addon doesn't spend the whole budget.
        // GRIFFIN: built-in Zarz lossless sources (Tidal/Qobuz) run sequentially in
        // priority order instead of concurrent async fan-out against api.zarz.moe.
        val bitExactOutcome = resolveBitExactForDownload(
            bitExact = bitExact,
            target = target,
            request = request,
            strictLength = strictLength,
            keep = keep,
            until = until,
        )
        bitExactOutcome.premium?.let { (source, stream) ->
            TrackLog.d(
                TAG,
                "download: '${target.title}' from ${source.displayName} at ${stream.format.summary}",
            )
            // Nothing is waiting on it any more, and leaving it running
            // would hold this whole call open on a source whose answer has
            // just been beaten by the requested premium rendition.
            elsewhereBest.cancel()
            return@coroutineScope stream
        }
        // The best lossy copy seen so far and who offered it — carried together
        // so the log line at the end can say where the file came from, which is
        // the only record of it there will be once it is on disk.
        var best: Pair<MusicSource, SourceStream>? = bitExactOutcome.bestLossy

        // Nothing bit-exact anywhere — or nothing was being looked for.
        // Whatever is left competes on rendition alone, wherever it came from.
        // Only a strictly better copy displaces one already held: every source
        // in the bit-exact walk is ranked above every source in this race.
        elsewhereBest.await()?.let { (source, stream) ->
            if (isBetter(stream.format, best?.second?.format)) best = source to stream
        }
        val lossy = best?.takeIf { beatsYouTubeAac(it.second.format) }
        if (lossy == null) {
            losslessOverBudget?.let { (source, stream) ->
                TrackLog.d(
                    TAG,
                    "download: nothing lossy for '${target.title}' beats YouTube's AAC; " +
                        "keeping ${source.displayName}'s ${stream.format.summary} instead",
                )
                return@coroutineScope stream
            }
        }
        val (winner, chosen) = lossy ?: run {
            best?.let { (source, stream) ->
                TrackLog.d(
                    TAG,
                    "best offered for '${target.title}' is ${source.displayName}'s " +
                        "${stream.format.summary}; taking YouTube's AAC over that",
                )
            }
            return@coroutineScope null
        }
        TrackLog.d(
            TAG,
            "download: '${target.title}' from ${winner.displayName} at ${chosen.format.summary}, " +
                "over YouTube's AAC",
        )
        chosen
    }

    internal data class BitExactOutcome(
        val premium: Pair<MusicSource, SourceStream>? = null,
        val bestLossy: Pair<MusicSource, SourceStream>? = null,
    )

    // GRIFFIN: non-Zarz bit-exact sources run concurrently upfront, while built-in Zarz
    // lossless sources (Tidal/Qobuz) run sequentially in priority order to prevent
    // simultaneous duplicate calls and double 429 hits against api.zarz.moe.
    internal suspend fun resolveBitExactForDownload(
        bitExact: List<MusicSource>,
        target: TrackMatcher.Target,
        request: StreamRequest,
        strictLength: Boolean,
        keep: suspend (SourceStream) -> SourceStream? = { it },
        until: Long? = null,
    ): BitExactOutcome = coroutineScope {
        val failed = failedSourcesFor(target)
        val eligible = bitExact.filterNot { it.configId in failed }
        val parallelRuns = eligible
            .filterNot { it.kind.isLossless }
            .associateWith { source ->
                async {
                    matchAndStream(
                        source,
                        target,
                        request,
                        waitForAll = true,
                        strictLength = strictLength,
                    )?.let { keep(it.stream) }
                }
            }
        var bestLossy: Pair<MusicSource, SourceStream>? = null
        try {
            for (source in eligible) {
                val stream = if (source.kind.isLossless) {
                    val fetch: suspend () -> SourceStream? = {
                        matchAndStream(
                            source,
                            target,
                            request,
                            waitForAll = true,
                            strictLength = strictLength,
                        )?.let { keep(it.stream) }
                    }
                    if (until == null) {
                        fetch()
                    } else {
                        val rem = remainingMs(until)
                        if (rem <= 0L) {
                            TrackLog.w(TAG, "${source.displayName} ran out of download lookup time")
                            null
                        } else {
                            withTimeoutOrNull(rem) { fetch() }.also {
                                if (it == null && remainingMs(until) <= 0L) {
                                    TrackLog.w(TAG, "${source.displayName} ran out of download lookup time")
                                }
                            }
                        }
                    }
                } else {
                    val run = parallelRuns.getValue(source)
                    when {
                        run.isCompleted || until == null -> run.await()
                        else -> withTimeoutOrNull(remainingMs(until)) { run.await() }.also {
                            if (it == null && !run.isCompleted) {
                                TrackLog.w(TAG, "${source.displayName} ran out of download lookup time")
                            }
                        }
                    }
                } ?: continue
                if (stream.format.isLossless == true || stream.format.isDolbyAtmos) {
                    return@coroutineScope BitExactOutcome(premium = source to stream, bestLossy = bestLossy)
                }
                TrackLog.d(
                    TAG,
                    "${source.displayName} offered ${stream.format.summary} to download; not lossless or Dolby",
                )
                if (isBetter(stream.format, bestLossy?.second?.format)) bestLossy = source to stream
            }
        } finally {
            parallelRuns.values.forEach { it.cancel() }
        }
        BitExactOutcome(bestLossy = bestLossy)
    }

    /**
     * Whether a lossy [candidate] is worth keeping as a file over whatever
     * YouTube's own AAC ladder would have given for the same track.
     *
     * The floor under [forDownload]'s step 2, and deliberately a floor rather
     * than a comparison: see [YOUTUBE_BEST_AAC_KBPS] for why the rung YouTube
     * actually holds is not worth the walk it would take to find out.
     *
     * An unstated bitrate is a no. A download has to name the file before the
     * first byte lands, and a rendition that described itself as nothing is
     * nothing to weigh against the alternative — which is stricter than
     * [streamBest]'s [statesNothingLossy] allowance, deliberately: playback can
     * hand an undescribed URL to the decoder and let it work the codec out.
     */
    internal fun beatsYouTubeAac(candidate: StreamFormat): Boolean =
        (candidate.kbps ?: 0) > YOUTUBE_BEST_AAC_KBPS

    /**
     * Whether [candidate] is enough better than [playing] to be worth the
     * break in the audio that swapping to it costs.
     *
     * Lossless always is: it is what was asked for, and the whole point.
     *
     * A lossy candidate has to clear [UPGRADE_MIN_GAIN_KBPS] over what is
     * already playing, which is deliberately a wide gap rather than a strict
     * improvement. Bitrate compares poorly across codecs — Opus at 160kbps
     * and AAC at 256kbps are much the same thing to listen to — so a margin
     * narrow enough to be codec-sensitive would be a margin that buys a seam
     * in the audio for nothing. 160 to 320 clears it; 128 to 192 does not.
     */
    internal fun worthSwapping(candidate: StreamFormat, playing: StreamFormat?): Boolean {
        // Never away from an immersive mix. A FLAC is a better *copy* and a
        // worse *mix* once Atmos is what the listener chose, and cutting one in
        // over the other mid-song is a downgrade dressed as an upgrade.
        // [QualityUpgrade.needsLosslessFollowUp] already treats Atmos as final,
        // so this is the belt to that braces — it also covers the late answer
        // that arrives from a pass started before the Atmos stream landed.
        if (playing?.isDolbyAtmos == true && !candidate.isDolbyAtmos) return false
        if (candidate.isLossless == true || candidate.isDolbyAtmos) return true
        val gain = (candidate.kbps ?: return false) - (playing?.kbps ?: return false)
        return gain >= UPGRADE_MIN_GAIN_KBPS
    }

    /**
     * Whether two runtimes are close enough to be the same recording, for a
     * swap into a track that is already playing.
     *
     * The same [UPGRADE_DRIFT_SEC] bar [matchAndStream] applies to the
     * candidates it finds itself, exposed for the one candidate it doesn't:
     * the live lookup [QualityUpgrade][com.music.bitchord.playback.QualityUpgrade]
     * inherits when the fallback wins the race.
     *
     * Either side being unknown is a no. An unverifiable length is not a
     * length that agrees, and the cost of being wrong here is a listener's
     * song replaced mid-play by a different cut of it.
     *
     * @param slackSec the listener's own tolerance when it is a swap being
     *   decided — see [upgradeSlackSec].
     */
    fun sameRecordingAs(candidateSec: Int?, playingSec: Int?, slackSec: Int = UPGRADE_DRIFT_SEC): Boolean {
        if (candidateSec == null || playingSec == null) return false
        return kotlin.math.abs(candidateSec - playingSec) <= slackSec
    }

    /**
     * How far a replacement's runtime may sit from the playing track's for a
     * mid-song swap: Settings' "Track length tolerance".
     *
     * The setting used to reach only the audition and the check after the
     * swap, both of which run on a stream already chosen. Choosing it ran on
     * [UPGRADE_DRIFT_SEC] alone, so every candidate between two seconds and
     * the setting was thrown out before the setting was ever consulted — the
     * slider could tighten the bar and never loosen it. Measured on 'Take on
     * Me': a 24-bit/192 kHz remaster at 3:48 against YouTube's 3:45, refused
     * three seconds out under a tolerance set to five, and the upgrade landed
     * on the 16-bit album cut instead.
     */
    fun upgradeSlackSec(): Int = AppSettings.upgradeLengthSlackSeconds.value

    /**
     * Whether anything outranks YouTube right now — i.e. whether a YouTube
     * track is worth offering around before it is resolved.
     *
     * Answerable from the source list alone, without a search, which is what
     * lets the cache and the read-ahead in
     * [AudioCache][com.music.bitchord.playback.AudioCache] decide how to treat
     * a YouTube id before anyone has asked a source for it.
     */
    fun canSubstituteForYouTube(): Boolean =
        SourceRegistry.activeForPlayback().indexOfFirst { it.kind == SourceKind.YOUTUBE } > 0

    /**
     * The sources ranked above [configId], in order.
     *
     * A config that isn't in [active] ranks last: it is disabled or incomplete,
     * and everything that *is* enabled is worth trying ahead of it.
     */
    private fun rankedAbove(configId: String, active: List<MusicSource>): List<MusicSource> =
        active.indexOfFirst { it.configId == configId }
            .let { if (it < 0) active.size else it }
            .let { active.take(it) }

    /**
     * The best stream the configured [sources] can serve for [target] — **all
     * of them asked at once** — or null if none of them has the recording.
     *
     * ### Why they race rather than queue
     *
     * Asking them in rank order is the obvious reading of an ordered list, and
     * it is wrong here, because the sources differ in speed by nearly two orders
     * of magnitude. Measured on '9:45':
     *
     * ```
     *   FastSource      search 245ms + stream 131ms   ≈ 0.4s
     *   Ricky's Addon   search → settled stream       ≈ 13.5s
     * ```
     *
     * Queued behind the module, the fast source's answer arrives at ~14s. Nobody is
     * waiting that long for a song to start, so YouTube wins the race in
     * [PlaybackService][com.music.bitchord.playback.PlaybackService]'s
     * `resolveWithModulePriority` every single time and the listener gets
     * 160kbps Opus — while a 320kbps copy sat four tenths of a second away.
     * Raced, the same answer arrives before YouTube's own walk finishes and the
     * track starts on it.
     *
     * ### What rank still decides, and what it no longer does
     *
     * Rank decides who is *asked* — [rankedAbove] is still what builds this list
     * — and it breaks ties between answers that arrive together, since each
     * sweep folds in everything that has already crossed the line and picks the
     * best of them with [isBetter]. What it no longer does is let a slow
     * favourite hold up a fast alternative.
     *
     * **A slow source is not thereby lost.** Whatever is returned here starts
     * playing; if it is [SourceStream.belowRequest] the track is marked for a
     * second look, and [upgradeFor] then asks *every* source again with no time
     * limit and swaps up only if what comes back genuinely beats what is playing
     * — see [worthSwapping]. So a module that needed thirteen seconds to find a
     * FLAC still gets to serve it, mid-track, and one that needed thirteen
     * seconds to find a 128kbps MP3 is correctly ignored. That is the trade this
     * whole path exists to make: sound now, quality shortly after.
     *
     * On the latency-critical path, sources still running when an answer is
     * taken are cancelled — the second look re-asks them properly, and leaving
     * them running would spend a listener's radio on a result nothing is waiting
     * for. The background-upgrade path passes [waitForAll], however: it already
     * chose to wait for every source's patient search window, so it must also
     * collect the resulting streams before choosing. Previously that flag only
     * reached each source's search call; this loop still returned the first
     * usable stream and cancelled the rest, which could discard an exact Tidal
     * FLAC or higher-ranked result during an upgrade.
     *
     * Two answers of equal quality go to the higher-ranked source, whenever
     * each arrived. Arrival order used to decide that, which handed every tie
     * to a fast 0.4s answer over an addon the user had ranked
     * first.
     *
     * @param refine runs on each source's answer inside that source's own
     *   lookup, so its cost is paid in parallel. It may rewrite the stream
     *   (with what its bytes turned out to be) or refuse it with null.
     * @param timeoutMs ends the race at that point with whatever has already
     *   answered, rather than losing those answers along with the slow ones.
     * @param driftSec the [strictLength] bar — see [matchAndStream].
     * @param lengthLater, [checkFileLength] — see [matchAndStream]. Shared by
     *   every source's lookup, so it must be safe to call from each of them.
     * @return the winning source alongside its stream, so callers can name it in
     *   a log line without searching the list again.
     */
    internal suspend fun bestAcross(
        sources: List<MusicSource>,
        target: TrackMatcher.Target,
        request: StreamRequest,
        waitForAll: Boolean = false,
        strictLength: Boolean = false,
        requireSharedArtist: Boolean = false,
        driftSec: Int = UPGRADE_DRIFT_SEC,
        lengthLater: (suspend () -> Int?)? = null,
        checkFileLength: Boolean = false,
        refine: suspend (MusicSource, SourceStream) -> SourceStream? = { _, stream -> stream },
        timeoutMs: Long? = null,
        /** False on a live-playback path: Claude's name answer can take a minute and a half. */
        allowClaude: Boolean = true,
        cleanMissIds: MutableSet<String>? = null,
        accept: (MusicSource, SourceStream) -> Boolean = { _, _ -> true },
    ): Pair<MusicSource, SourceStream>? = coroutineScope {
        val failed = failedSourcesFor(target)
        val candidates = sources.filterNot { it.configId in failed }
        if (candidates.isEmpty()) {
            if (sources.isNotEmpty() && failed.isNotEmpty()) {
                val skippedNames = sources.filter { it.configId in failed }.joinToString(", ") { it.displayName }
                NerdStats.noteSourceSkipped(target.videoId, skippedNames)
            }
            return@coroutineScope null
        }
        val until = timeoutMs?.let { System.nanoTime() + it * 1_000_000 }
        val rank = candidates.withIndex().associate { (index, source) -> source to index }
        // GRIFFIN: keep built-in Zarz lossless sources (Tidal/Qobuz) sequential in priority order
        // so they never fan out concurrently against api.zarz.moe, while other sources still race.
        val (zarzSources, parallelSources) = candidates.partition { it.kind.isLossless }
        val firstZarzRank = zarzSources.minOfOrNull { rank.getValue(it) }
        val muzoBeforeZarz = parallelSources
            .filter { it.isKeyedAddon && firstZarzRank != null && rank.getValue(it) < firstZarzRank }
            .toSet()
        val muzoAccepted = Collections.synchronizedList(mutableListOf<Pair<MusicSource, MatchedStream>>())
        val muzoSettled = CompletableDeferred<Unit>()
        val muzoRemaining = AtomicInteger(muzoBeforeZarz.size)
        val zarzAccepted = Collections.synchronizedList(mutableListOf<Pair<MusicSource, MatchedStream>>())
        val running: MutableList<Deferred<Pair<MusicSource, MatchedStream?>?>> = parallelSources
            .map { source ->
                async {
                    try {
                        val matched = matchAndStream(
                            source,
                            target,
                            request,
                            waitForAll,
                            strictLength,
                            requireSharedArtist,
                            driftSec,
                            lengthLater,
                            checkFileLength,
                            allowClaude,
                        )?.let { m ->
                            refine(source, m.stream)?.let { m.copy(stream = it) }
                        }
                        if (source in muzoBeforeZarz && matched != null && accept(source, matched.stream)) {
                            muzoAccepted += source to matched
                            muzoSettled.complete(Unit)
                        }
                        source to matched
                    } finally {
                        if (source in muzoBeforeZarz && muzoRemaining.decrementAndGet() == 0) {
                            muzoSettled.complete(Unit)
                        }
                    }
                }
            }
            .toMutableList()
        var zarzJob: Deferred<Pair<MusicSource, MatchedStream?>?>? = null
        if (zarzSources.isNotEmpty()) {
            zarzJob = async {
                if (muzoBeforeZarz.isNotEmpty()) {
                    val hedgeMs = until?.let { minOf(MUZO_HEDGE_DELAY_MS, remainingMs(it)) } ?: MUZO_HEDGE_DELAY_MS
                    if (hedgeMs > 0L) {
                        withTimeoutOrNull(hedgeMs) { muzoSettled.await() }
                    }
                    // A higher-ranked keyed addon (Muzo) produces a keyedMatch whose confidence
                    // dominates all catalogue matches in bestAcross today, so no built-in source
                    // can beat an accepted Muzo stream under either waitForAll mode.
                    if (synchronized(muzoAccepted) { muzoAccepted.isNotEmpty() }) {
                        return@async null
                    }
                }
                var currentBest: MatchedStream? = null
                for (source in zarzSources) {
                    if (synchronized(muzoAccepted) { muzoAccepted.isNotEmpty() }) break
                    val baseline = currentBest?.takeIf { waitForAll }
                    if (baseline != null && !providerCanPotentiallyBeat(source, baseline, target)) {
                        continue
                    }
                    val matched = matchAndStream(
                        source,
                        target,
                        request,
                        waitForAll,
                        strictLength,
                        requireSharedArtist,
                        driftSec,
                        lengthLater,
                        checkFileLength,
                        allowClaude,
                        cleanMissIds,
                        baseline = baseline,
                    )?.let { candidate ->
                        refine(source, candidate.stream)?.let { candidate.copy(stream = it) }
                    }
                    if (matched != null && accept(source, matched.stream)) {
                        zarzAccepted += source to matched
                        if (!waitForAll) break
                        currentBest = pickBetterMatched(currentBest, matched)
                    }
                }
                null
            }
            running += zarzJob
        }
        val accepted = mutableListOf<Pair<MusicSource, MatchedStream>>()
        try {
            while (running.isNotEmpty()) {
                val awaiting = suspend {
                    select {
                        running.forEach { candidate -> candidate.onAwait { candidate } }
                    }
                }
                val first = if (until == null) {
                    awaiting()
                } else {
                    withTimeoutOrNull(remainingMs(until)) { awaiting() } ?: break
                }
                // Anything that crossed the line while that one was being waited
                // on is already sitting there. Folding those in costs no time at
                // all and is what lets rank break a tie between two sources that
                // both answered quickly.
                val ready = listOf(first) + running.filter { it !== first && it.isCompleted }
                running -= ready.toSet()
                var muzoWon = false
                for (done in ready) {
                    val result = done.await() ?: continue
                    val (source, matched) = result
                    if (matched != null && accept(source, matched.stream)) {
                        accepted += source to matched
                        if (source in muzoBeforeZarz) muzoWon = true
                    }
                }
                if (muzoWon && zarzJob != null && zarzJob.isActive) {
                    zarzJob.cancel()
                    running.remove(zarzJob)
                }
                // Playback needs the first usable answer so sound can start.
                // An upgrade is different: it runs while audio is already
                // playing, and its caller explicitly requested every source's
                // patient result. Let every source finish so a fast lower tier
                // cannot cancel a later, better rendition.
                val hasAny = accepted.isNotEmpty() || synchronized(zarzAccepted) { zarzAccepted.isNotEmpty() }
                if (hasAny && !waitForAll) break
            }
        } finally {
            running.forEach { it.cancel() }
        }
        synchronized(zarzAccepted) { accepted += zarzAccepted }
        // Anchor the pool once. A succession of near-ties must not move it away from the best row.
        val ordered = accepted.sortedBy { rank.getValue(it.first) }
        val top = ordered.map { it.second.match }.minWithOrNull(TrackMatcher.confidence)
            ?: return@coroutineScope null
        var best: Pair<MusicSource, SourceStream>? = null
        for ((source, matched) in ordered) {
            if (!matched.match.canCompareQualityWith(top)) continue
            if (isBetter(matched.stream.format, best?.second?.format)) best = source to matched.stream
        }
        best
    }

    private data class MatchedStream(val match: ScoredMatch, val stream: SourceStream)

    /**
     * Searches [source] for the recording in [target] and streams it if one of
     * the answers really is that recording — see [TrackMatcher].
     *
     * Each query the matcher offers is tried in turn, because the first one
     * failing is usually the catalogue disagreeing about how a track is
     * *filed*, not about whether it holds it. Stopping at the first empty
     * answer is what made a source look like it was missing half of what it
     * had. A source that *throws* still gets no second chance: that is its
     * server having a problem, and asking it again differently won't fix it.
     *
     * @param waitForAll holds a multi-backend search open for every backend
     *   instead of answering from whichever of them are quick — affordable only
     *   when nobody is waiting on the first note.
     * @param strictLength requires a candidate's runtime to agree with
     *   [target]'s to within [driftSec]. Kept apart from [waitForAll]
     *   because it is only meaningful when the target *has* a runtime:
     *   [TrackMatcher.withinSeconds] answers false for every candidate against a
     *   null one, so asking for this against a target that never carried a
     *   duration is not a strict search but an empty one.
     * @param driftSec [UPGRADE_DRIFT_SEC] unless the caller is deciding a
     *   mid-song swap, which answers to the listener's tolerance instead — see
     *   [upgradeSlackSec]. A download and the YouTube fallback keep the fixed
     *   bar: neither cuts into audio already playing, which is what the setting
     *   is about.
     * @param lengthLater the runtime for a [target] that has none, already
     *   being fetched by the caller. Awaited after the first search answers,
     *   and the rows are then ranked and length-checked against it.
     * @param checkFileLength measures each opened stream's file before
     *   accepting it — see [cutShort]. Only for a caller with no audition
     *   behind it.
     *
     * A catalogue that answered and had nothing is asked again under the song's
     * other-language names — see [OriginalNames.forCrossCatalogue]. Those
     * retries are always length-checked when a runtime is known, and without
     * one must share an artist. [allowClaude] false keeps them to the free
     * lookups, for a listener waiting on the first note. An unverified
     * Tidal/Qobuz is not asked again under other names.
     */
    private suspend fun matchAndStream(
        source: MusicSource,
        target: TrackMatcher.Target,
        request: StreamRequest,
        waitForAll: Boolean = false,
        strictLength: Boolean = false,
        requireSharedArtist: Boolean = false,
        driftSec: Int = UPGRADE_DRIFT_SEC,
        lengthLater: (suspend () -> Int?)? = null,
        checkFileLength: Boolean = false,
        allowClaude: Boolean = true,
        cleanMissIds: MutableSet<String>? = null,
        baseline: MatchedStream? = null,
    ): MatchedStream? {
        // ID-keyed addons (e.g. Muzo) look up directly by YouTube videoId with no text search.
        if (source.isKeyedAddon) {
            val id = target.videoId?.takeIf { it.isNotBlank() } ?: return null
            val stream = attempt(source) { source.stream(id, request) } ?: return null
            val wanted = target.durationSec ?: lengthLater?.invoke()
            val got = stream.durationSec
            val drift = if (strictLength) driftSec else KEYED_DRIFT_SEC
            if (wanted != null && got != null && abs(got - wanted) > drift) {
                TrackLog.d(
                    TAG,
                    "${source.displayName}'s copy of '${target.title}' is ${got}s against ${wanted}s; a different cut",
                )
                NerdStats.noteDurationMiss(target.videoId, source.displayName, got, wanted)
                return null
            }
            NerdStats.clearUpgradeMiss(target.videoId)
            return MatchedStream(
                match = keyedMatch(target, id, got ?: wanted),
                stream = stream.copy(sourceConfigId = source.configId),
            )
        }
        // Do not search or try alternate names for an unidentified external substitution.
        if (source.kind != SourceKind.YOUTUBE && TrackMatcher.isUnnamed(target.artist)) return null
        // An unverified Tidal/Qobuz answers nothing and must not count as a clean miss.
        if (source is LosslessSource && !source.provider.session.verified.value) return null
        return coroutineScope {
            // Kept across attempts: a runtime looked up for the first one holds for the rest.
            var matchOn = target
            suspend fun attemptAs(
                asked: TrackMatcher.Target,
                strict: Boolean,
                drift: Int,
                sharedArtist: Boolean = requireSharedArtist,
            ): Attempt = matchTarget(
                source,
                asked,
                request,
                waitForAll,
                strict,
                sharedArtist,
                drift,
                lengthLater?.let { later -> suspend { later().also { matchOn = matchOn.copy(durationSec = it) } } },
                checkFileLength,
                baseline,
            )

            // Overlap only YouTube Music `hl=en` (Tier 1, 0 broker calls) with localized primary
            // search. Evaluation order and results stay identical; cancelled with the lookup.
            val videoId = target.videoId
            val canPrefetchEnglish = source.kind != SourceKind.YOUTUBE &&
                videoId != null &&
                (otherNames === defaultOtherNames || prefetchEnglishName !== defaultPrefetchEnglishName) &&
                shouldPrefetchEnglishName(target)
            val englishPrefetch: Deferred<OriginalNames.Name?>? = if (canPrefetchEnglish) {
                async {
                    try {
                        prefetchEnglishName(videoId, target.title, target.artist)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            } else {
                null
            }

            try {
                val shared = requireSharedArtist || source.kind != SourceKind.YOUTUBE
                when (val first = attemptAs(target, strictLength, driftSec, sharedArtist = shared)) {
                    is Attempt.Found -> return@coroutineScope first.stream
                    Attempt.Failed -> return@coroutineScope null
                    Attempt.Missed -> Unit
                }
                // YouTube files the track under the names it was queued with.
                if (source.kind == SourceKind.YOUTUBE) return@coroutineScope null
                // An unverified Tidal/Qobuz answers nothing worth asking again under other names.
                if (source is LosslessSource && !source.provider.session.verified.value) return@coroutineScope null
                var found: MatchedStream? = null
                var retryFailed = false
                otherNames(matchOn, allowClaude) { alt ->
                    if (TrackMatcher.isUnnamed(alt.artist)) return@otherNames false
                    val renamed = matchOn.copy(title = alt.title, artist = alt.artist)
                    // A name from elsewhere is only as good as the runtime agreeing with it,
                    // and must still credit the resolved artist so missing tracks never hijack onto another artist.
                    val drift = if (strictLength) driftSec else SAME_RECORDING_SEC
                    val retry = attemptAs(
                        renamed,
                        strict = true,
                        drift = drift,
                        sharedArtist = true,
                    )
                    when (retry) {
                        is Attempt.Found -> {
                            found = retry.stream
                            TrackLog.d(
                                TAG,
                                "${source.displayName}: 영문명 폴백 매칭 '${matchOn.title}' -> '${alt.title}' / '${alt.artist}'",
                            )
                            true
                        }
                        // A server in trouble is not asked under yet another name.
                        Attempt.Failed -> {
                            retryFailed = true
                            true
                        }
                        Attempt.Missed -> false
                    }
                }
                if (found == null && !retryFailed && source.kind.isLossless &&
                    (source !is LosslessSource || source.provider.session.verified.value)
                ) {
                    cleanMissIds?.add(source.configId)
                }
                found
            } finally {
                englishPrefetch?.cancel()
            }
        }
    }

    private val defaultOtherNames: suspend (TrackMatcher.Target, Boolean, suspend (OriginalNames.Name) -> Boolean) -> Unit =
        { target, allowClaude, onCandidate ->
            OriginalNames.forCrossCatalogue(
                target.videoId,
                target.title,
                target.artist,
                target.durationSec,
                allowClaude = allowClaude,
                onCandidate = onCandidate,
            )
        }

    /** Where a missed song's other-language names come from; replaced in tests. */
    @Volatile
    internal var otherNames: suspend (TrackMatcher.Target, Boolean, suspend (OriginalNames.Name) -> Boolean) -> Unit =
        defaultOtherNames

    private val defaultPrefetchEnglishName: suspend (String, String, String) -> OriginalNames.Name? =
        { videoId, title, artist ->
            OriginalNames.fromYouTubeMusicInEnglish(videoId, title, artist)
        }

    /** Pre-warms YouTube Music `hl=en` (Tier 1 only) alongside localized primary search; replaced in tests. */
    @Volatile
    internal var prefetchEnglishName: suspend (String, String, String) -> OriginalNames.Name? =
        defaultPrefetchEnglishName

    /** Whether [prefetchEnglishName] should overlap with primary search for [target]; replaced in tests. */
    @Volatile
    internal var shouldPrefetchEnglishName: (TrackMatcher.Target) -> Boolean = { target ->
        val id = target.videoId
        !id.isNullOrBlank() &&
            OriginalNames.worthTrying(target.title, target.artist) &&
            OriginalNames.englishWorthTrying(id)
    }

    /** What one source answered for one set of names. */
    private sealed interface Attempt {
        data class Found(val stream: MatchedStream) : Attempt
        /** It answered, and nothing it holds is the recording. */
        data object Missed : Attempt
        /** Its search or its stream threw. */
        data object Failed : Attempt
    }

    /** [matchAndStream] for one set of names. */
    private suspend fun matchTarget(
        source: MusicSource,
        target: TrackMatcher.Target,
        request: StreamRequest,
        waitForAll: Boolean,
        strictLength: Boolean,
        requireSharedArtist: Boolean,
        driftSec: Int,
        lengthLater: (suspend () -> Int?)?,
        checkFileLength: Boolean,
        baseline: MatchedStream? = null,
    ): Attempt {
        var matchOn = target
        for (query in TrackMatcher.queries(target)) {
            val candidates = attempt(source) {
                source.search(
                    query,
                    limit = MATCH_CANDIDATES,
                    waitForAll = waitForAll,
                    // The search and the stream are one question here: a
                    // catalogue that files its rows by tier should describe
                    // them at the tier this is about to ask for.
                    request = request,
                    target = target,
                )
            } ?: return Attempt.Failed
            // A runtime the queue row never carried, looked up beside the
            // search by the caller and asked for only now that the search has
            // answered — so waiting on it costs the difference, if any, and
            // only the first query ever waits.
            if (matchOn.durationSec == null && lengthLater != null) {
                lengthLater()?.let { matchOn = matchOn.copy(durationSec = it) }
            }
            // A strict search against no runtime at all is an empty one — see
            // [strictLength] — so with nothing to measure by, it is not strict.
            val strict = strictLength && matchOn.durationSec != null
            var matches = when {
                !requireSharedArtist -> TrackMatcher.rankedScored(candidates, matchOn)
                source.kind == SourceKind.YOUTUBE && TrackMatcher.isUnnamed(matchOn.artist) ->
                    TrackMatcher.rankedScored(candidates, matchOn.copy(artist = ""))
                else -> TrackMatcher.rankedForSource(candidates, matchOn)
            }
            // The extra bar for standing in for one specific recording: the
            // replacement has to be the same *length*, to the second or so. A
            // title and an artist can agree across two different edits of a
            // song; a runtime that agrees this closely is one recording, and
            // nothing else is worth cutting a listener's audio for — or filing
            // on their device under the name of the track they asked for.
            if (strict) {
                val (sameLength, otherLength) = matches.partition {
                    TrackMatcher.withinSeconds(it.song, matchOn, driftSec)
                }
                // Named rather than dropped silently: a copy refused for its
                // length reads in the log exactly like a source that never had
                // it, and the two have opposite fixes.
                if (otherLength.isNotEmpty()) {
                    TrackLog.d(
                        TAG,
                        "${source.displayName}: ${otherLength.size} match(es) for '${matchOn.title}' outside " +
                            "±${driftSec}s of ${matchOn.durationSec}s: " +
                            otherLength.joinToString { "'${it.song.title}' ${it.song.durationText ?: "?"}" },
                    )
                    if (sameLength.isEmpty()) {
                        val copySec = TrackMatcher.secondsOf(otherLength.first().song.durationText)
                        val wantedSec = matchOn.durationSec
                        if (copySec != null && wantedSec != null) {
                            NerdStats.noteDurationMiss(matchOn.videoId, source.displayName, copySec, wantedSec)
                        }
                    }
                }
                matches = sameLength
            }
            if (matches.isEmpty()) continue
            val stream = streamBest(
                source,
                matches,
                matchOn,
                request,
                // The listener's tolerance already decided which runtimes are
                // the same recording here; narrowing again to a fixed three
                // seconds would quietly undo a setting of five.
                sameLengthSec = if (strict) maxOf(SAME_RECORDING_SEC, driftSec) else SAME_RECORDING_SEC,
                // Only the patient lookups can afford to open more than one row.
                compareRows = waitForAll,
                checkFileLength = checkFileLength,
                baseline = baseline,
            )
            // The recording was found, so another name would only find it again.
            return stream?.let { Attempt.Found(it) } ?: Attempt.Failed
        }
        return Attempt.Missed
    }

    /** Runtime eligibility first, then recording confidence, then advertised quality. */
    internal fun preferred(
        matches: List<Song>,
        target: TrackMatcher.Target,
        wantsLossless: Boolean,
        sameLengthSec: Int = SAME_RECORDING_SEC,
    ): List<Song> = preferredScored(
        TrackMatcher.rankedForSource(matches, target), target, wantsLossless, sameLengthSec,
    ).map { it.song }

    private fun preferredScored(
        matches: List<ScoredMatch>,
        target: TrackMatcher.Target,
        wantsLossless: Boolean,
        sameLengthSec: Int,
        source: MusicSource? = null,
    ): List<ScoredMatch> {
        val eligible = TrackMatcher.eligibleRows(matches, target, sameLengthSec)
        val immersive = atmosWanted()
        return TrackMatcher.preferredRows(eligible) { song ->
            when {
                immersive && song.sourceQuality == ModuleSource.DOLBY -> Int.MAX_VALUE
                !wantsLossless || song.sourceQuality != ModuleSource.LOSSLESS -> 0
                else -> {
                    val trackId = SourceRegistry.parseTrackKey(song.videoId)?.second ?: song.videoId
                    val advertised = source?.advertisedLosslessFormat(trackId)
                    when {
                        advertised != null && (advertised.bitDepth != null || advertised.sampleRateHz != null) ->
                            (advertised.bitDepth ?: 0) * 1_000_000 + (advertised.sampleRateHz ?: 0)
                        song.sourceHiRes -> 2
                        else -> 1
                    }
                }
            }
        }
    }

    /**
     * Whether an immersive mix is worth preferring right now — the same two
     * gates the playback side enforces in [ModuleSource.unplayable] and the
     * addon path sends its `?atmos=` hint on, asked in the one place that
     * chooses between rows.
     */
    private fun atmosWanted(): Boolean = DeviceCodecs.atmosWanted

    /**
     * @param compareRows keeps opening the remaining lossless rows after one
     *   has answered, and returns the best of them by [isBetter], rather than
     *   the first. Only for a caller that is not holding up a first note: each
     *   row is another stream call. Row tags say lossless or not, and a hi-res
     *   hint only where the catalogue gave one — the stream's own format is
     *   the only place the bit depth and rate are certain.
     */
    private suspend fun streamBest(
        source: MusicSource,
        matches: List<ScoredMatch>,
        target: TrackMatcher.Target,
        request: StreamRequest,
        sameLengthSec: Int = SAME_RECORDING_SEC,
        compareRows: Boolean = false,
        checkFileLength: Boolean = false,
        baseline: MatchedStream? = null,
    ): MatchedStream? {
        val wantsLossless = request is StreamRequest.Lossless
        val ordered = preferredScored(matches, target, wantsLossless, sameLengthSec, source)
        val top = ordered.minWithOrNull(TrackMatcher.confidence) ?: return null
        var settleFor: MatchedStream? = null
        var best: MatchedStream? = null
        val attempts = ordered.take(STREAM_ATTEMPTS)
        for (index in attempts.indices) {
            val row = attempts[index]
            val match = row.song
            // Lower-confidence rows are fallbacks only when the stronger recording failed to open.
            if (best != null || settleFor != null) {
                if (!row.canCompareQualityWith(top)) break
                if (best != null && (best.stream.format.isDolbyAtmos || match.sourceQuality != ModuleSource.LOSSLESS)) break
            }
            if (baseline != null && wantsLossless && !rowCanBeatBaseline(source, row, baseline)) {
                continue
            }
            val trackId = SourceRegistry.parseTrackKey(match.videoId)?.second ?: match.videoId
            val opened = attempt(source) { source.stream(trackId, request) } ?: continue
            // The row this URL came from knows how long the recording is; the
            // URL itself doesn't. Carried along so a caller swapping this into
            // a track already playing can check it — see [SourceStream.durationSec].
            val stream = opened.copy(
                durationSec = TrackMatcher.secondsOf(match.durationText),
                sourceConfigId = source.configId,
            )
            // Dropped outright, not kept as a floor: a clip is not a lesser
            // copy of the recording, it is not the recording.
            if (checkFileLength && cutShort(source, match, stream, target)) continue
            val served = stream.format
            if (!wantsLossless || served.isLossless == true || served.isDolbyAtmos || served.statesNothingLossy) {
                TrackLog.d(
                    TAG,
                    "${source.displayName} matched '${match.title}' by '${match.artist}' " +
                        "id='${match.videoId}' album='${match.albumName ?: "?"}' " +
                        "duration=${match.durationText ?: "?"} explicit=${match.isExplicit ?: "?"} " +
                        "→ ${served.summary}",
                )
                val result = MatchedStream(row, stream)
                if (!compareRows) return result
                if (isBetter(stream.format, best?.stream?.format)) best = result
                val currentBest = best?.stream?.format
                if (wantsLossless && currentBest != null &&
                    canStopComparingRows(source, top, currentBest, attempts, index + 1)
                ) {
                    break
                }
                continue
            }
            TrackLog.d(
                TAG,
                "${source.displayName} offered ${served.summary} for '${match.title}' " +
                    "by '${match.artist}' id='${match.videoId}' album='${match.albumName ?: "?"}' " +
                    "duration=${match.durationText ?: "?"} explicit=${match.isExplicit ?: "?"}; looking further",
            )
            // The floor is the *best* of what was refused, not the first of
            // it. These arrive in match order, which has nothing to do with
            // quality: a 320kbps AAC and a 128kbps MP3 are both rejections,
            // and which one the listener ends up on if nothing better exists
            // should not come down to which catalogue happened to be asked
            // first.
            if (isBetter(stream.format, settleFor?.stream?.format)) {
                settleFor = MatchedStream(row, stream.copy(belowRequest = true))
            }
        }
        return best ?: settleFor
    }

    /**
     * Whether the file behind [stream] is too small to hold the recording —
     * an addon's 30-second preview, or a cut-off upload, under a row that
     * claims the full runtime.
     *
     * The row cannot say so: it is the row that is wrong. The size of the file
     * can, at the cost of one header-only request — see [StreamLengthProbe].
     * Measured against YouTube's runtime when the queue carried one, the row's
     * otherwise, and with the listener's "Track length tolerance" as the bar.
     *
     * Answers no whenever it cannot measure — a manifest, a server that will
     * not say how big the file is — and leaves the rest to the decoded-length
     * check playback makes once the track is open.
     */
    private suspend fun cutShort(
        source: MusicSource,
        match: Song,
        stream: SourceStream,
        target: TrackMatcher.Target,
    ): Boolean {
        val expectedSec = target.durationSec ?: TrackMatcher.secondsOf(match.durationText) ?: return false
        if (StreamContainer.isManifest(stream.url)) return false
        val bytes = StreamLengthProbe.bytesOf(stream) ?: return false
        if (!StreamLengthProbe.tooShort(bytes, stream.format, expectedSec, upgradeSlackSec())) return false
        TrackLog.w(
            TAG,
            "${source.displayName} served ${bytes / 1024}kB of ${stream.format.summary} for " +
                "'${match.title}', too little to hold ${expectedSec}s — a preview or a cut-off file; looking further",
        )
        return true
    }

    /**
     * Whether a lossless peer advertising [advertised] could beat [current] under [isBetter].
     * Unknown bit depth or sample rate on either side is treated conservatively as "could beat".
     */
    internal fun advertisedCouldBeat(advertised: StreamFormat?, current: StreamFormat): Boolean {
        if (current.isDolbyAtmos) return false
        if (current.isLossless != true) return true
        if (current.bitDepth == null || current.sampleRateHz == null) return true
        if (advertised == null || advertised.bitDepth == null || advertised.sampleRateHz == null) return true
        return isBetter(advertised, current)
    }

    private fun canStopComparingRows(
        source: MusicSource,
        top: ScoredMatch,
        currentBest: StreamFormat,
        attempts: List<ScoredMatch>,
        nextIndex: Int,
    ): Boolean {
        if (currentBest.isDolbyAtmos) return true
        if (currentBest.isLossless != true) return false
        if (source.fixedLosslessCeiling) {
            return !isBetter(TIDAL_CEILING_FORMAT, currentBest)
        }
        for (i in nextIndex until attempts.size) {
            val next = attempts[i]
            if (!next.canCompareQualityWith(top) || next.song.sourceQuality != ModuleSource.LOSSLESS) break
            val trackId = SourceRegistry.parseTrackKey(next.song.videoId)?.second ?: next.song.videoId
            if (advertisedCouldBeat(source.advertisedLosslessFormat(trackId), currentBest)) return false
        }
        return true
    }

    internal val TIDAL_CEILING_FORMAT = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100)

    /** Maximum time to hold built-in lossless lookups behind a higher-ranked keyed addon (Muzo). */
    internal const val MUZO_HEDGE_DELAY_MS = 1_500L

    /** Picks the winning [MatchedStream] between a higher-ranked [current] and a later [candidate]. */
    private fun pickBetterMatched(current: MatchedStream?, candidate: MatchedStream): MatchedStream {
        if (current == null) return candidate
        val cmp = TrackMatcher.confidence.compare(candidate.match, current.match)
        return when {
            cmp < 0 -> {
                if (current.match.canCompareQualityWith(candidate.match) &&
                    !isBetter(candidate.stream.format, current.stream.format)
                ) {
                    current
                } else {
                    candidate
                }
            }
            candidate.match.canCompareQualityWith(current.match) &&
                isBetter(candidate.stream.format, current.stream.format) -> candidate
            else -> current
        }
    }

    /**
     * True only when no catalogue row from a later provider can strictly beat [current] under
     * [TrackMatcher.confidence]. Conservative: returns false if an alternate-name retry could
     * add a context bonus or if the synthetic ceiling could not be scored.
     */
    private fun cannotBeBeatenOnConfidence(current: ScoredMatch, target: TrackMatcher.Target): Boolean {
        if (current.score >= Int.MAX_VALUE / 4) return true
        if (OriginalNames.worthTrying(target.title, target.artist)) return false
        val perfect = Song(
            videoId = "",
            title = target.title,
            artist = target.artist,
            thumbnailUrl = null,
            durationText = target.durationSec?.let { "${it / 60}:${"%02d".format(Locale.ROOT, it % 60)}" },
            albumName = target.album,
            isExplicit = target.isExplicit,
        )
        val ceiling = TrackMatcher.rankedScored(listOf(perfect), target).firstOrNull() ?: return false
        return TrackMatcher.confidence.compare(current, ceiling) <= 0
    }

    /**
     * Whether a later provider [source] should be searched at all when a higher-ranked [baseline]
     * is already in hand. Skips [source] outright only when [baseline] cannot be beaten on
     * match confidence AND [source]'s ceiling cannot beat [baseline]'s format via [isBetter].
     */
    private fun providerCanPotentiallyBeat(
        source: MusicSource,
        baseline: MatchedStream,
        target: TrackMatcher.Target,
    ): Boolean {
        if (!cannotBeBeatenOnConfidence(baseline.match, target)) return true
        val currentFormat = baseline.stream.format
        if (currentFormat.isDolbyAtmos) return false
        if (source.fixedLosslessCeiling) {
            return isBetter(TIDAL_CEILING_FORMAT, currentFormat)
        }
        return true
    }

    /**
     * Option A + confidence gate: whether opening [row] from a lower-ranked [source] could
     * displace or beat the already-accepted higher-ranked [baseline] in [bestAcross].
     */
    private fun rowCanBeatBaseline(
        source: MusicSource,
        row: ScoredMatch,
        baseline: MatchedStream,
    ): Boolean {
        val currentFormat = baseline.stream.format
        val cmp = TrackMatcher.confidence.compare(row, baseline.match)
        if (cmp < 0) {
            // Strictly higher match confidence that excludes baseline from quality comparison
            // wins outright even at lower quality.
            if (!baseline.match.canCompareQualityWith(row)) return true
        } else {
            if (!row.canCompareQualityWith(baseline.match)) return false
        }
        if (currentFormat.isDolbyAtmos) return false
        if (source.fixedLosslessCeiling) {
            return isBetter(TIDAL_CEILING_FORMAT, currentFormat)
        }
        val trackId = SourceRegistry.parseTrackKey(row.song.videoId)?.second ?: row.song.videoId
        return advertisedCouldBeat(source.advertisedLosslessFormat(trackId), currentFormat)
    }

    /**
     * Whether [candidate] is a better rendition than [current], by codec first
     * and bitrate second. A null [current] is beaten by anything.
     *
     * The one rule for ranking two copies of the same recording, kept in one
     * place because three different walks now need it: [streamBest] choosing
     * between rows inside a source, [bestAcross] choosing between sources, and
     * [upgradeFor] choosing what to cut into a track that is already playing.
     *
     * Note that this is *not* [worthSwapping]. This asks which of two streams is
     * better; that one asks whether the difference is worth a break in the
     * audio, which is a much higher bar and only meaningful mid-playback.
     */
    internal fun isBetter(candidate: StreamFormat, current: StreamFormat?): Boolean {
        if (current == null) return true
        // Immersive first, and ahead of lossless rather than behind it. This
        // used to sit *after* the lossless test, which made it unreachable in
        // the only comparison it exists for: an Atmos stream is E-AC-3 and so
        // answers `isLossless == false`, so a FLAC won on the line above and
        // the Atmos line below never ran. A track offered as both then played
        // as the FLAC no matter what the Atmos setting said — and worse, a
        // mid-playback upgrade would cut the FLAC in over an Atmos stream
        // already playing. Anything immersive that reaches here has already
        // cleared [ModuleSource.unplayable], so it is a mix this device and
        // this listener both want.
        if (candidate.isDolbyAtmos != current.isDolbyAtmos) return candidate.isDolbyAtmos
        if (candidate.isLossless != current.isLossless) return candidate.isLossless == true
        // Between two lossless copies, depth then rate. Bitrate is the wrong
        // measure for those: a FLAC's states how compressible the recording
        // was, and most lossless streams state none at all — so a 24/192 and a
        // 16/44.1 used to tie, and the tie went to whoever ranked first.
        if (candidate.isLossless == true) {
            val depth = (candidate.bitDepth ?: 0).compareTo(current.bitDepth ?: 0)
            if (depth != 0) return depth > 0
            val rate = (candidate.sampleRateHz ?: 0).compareTo(current.sampleRateHz ?: 0)
            if (rate != 0) return rate > 0
        }
        return (candidate.kbps ?: 0) > (current.kbps ?: 0)
    }

    /**
     * Whether a format has said nothing that rules lossless out.
     *
     * Unknown is not the same as lossy, and a source that reports neither a
     * codec nor a bitrate has not failed the request — it has declined to
     * describe it, and the decoder will say soon enough. A stated bitrate is
     * different: nothing states a bitrate for a FLAC.
     */
    private val StreamFormat.statesNothingLossy: Boolean
        get() = isLossless == null && kbps == null

    /**
     * Runs [block], turning any failure into null and a log line.
     *
     * Every call into a source is a call to somebody else's server, and a
     * source that throws must cost the *source* its turn, not the track its
     * playback. Cancellation is re-thrown: that is the caller giving up, and
     * swallowing it would keep walking sources for a track nobody is waiting
     * for any more.
     */
    /** Milliseconds left before [until], a [System.nanoTime] instant; never negative. */
    private fun remainingMs(until: Long): Long =
        ((until - System.nanoTime()) / 1_000_000).coerceAtLeast(0)

    private suspend fun <T> attempt(source: MusicSource, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        TrackLog.w(TAG, "${source.displayName} failed: ${e.javaClass.simpleName}: ${e.message}")
        null
    }

    /**
     * How many answers per query are worth weighing.
     *
     * Wider than it needs to be for a well-behaved catalogue, because
     * [TrackMatcher.best] scores the whole list rather than taking the first
     * acceptable row: a backend that ranks the karaoke version, three covers
     * and a sped-up edit above the album cut still has the album cut in here
     * somewhere, and the extra rows cost one response body, not one request.
     */
    private const val MATCH_CANDIDATES = 15

    /**
     * How many of the matching rows are worth actually opening.
     *
     * Each one is a round trip to a stream endpoint, so this is the budget for
     * "the first copy wasn't the quality asked for" — enough to get past a
     * module whose lossless backend is down, not enough to spend a listener's
     * patience walking a whole result list.
     */
    private const val STREAM_ATTEMPTS = 3

    /**
     * How far a stand-in's runtime may sit from the recording asked for, for
     * the strict matches that are not a mid-song swap — a download, the
     * YouTube fallback for a failed source. A swap answers to the listener's
     * own tolerance instead; see [upgradeSlackSec].
     *
     * Far tighter than [TrackMatcher]'s own tolerance, and deliberately: two
     * seconds allows for a service rounding a runtime differently and nothing
     * else.
     */
    /** Synthesizes an exact-identity match for a keyed addon that resolved by YouTube videoId. */
    private fun keyedMatch(target: TrackMatcher.Target, videoId: String, durationSec: Int?): ScoredMatch {
        val song = Song(
            videoId = videoId,
            title = target.title,
            artist = target.artist,
            thumbnailUrl = null,
            durationText = durationSec?.let { "${it / 60}:${"%02d".format(Locale.ROOT, it % 60)}" },
            albumName = target.album,
            isExplicit = target.isExplicit,
        )
        return ScoredMatch(
            song = song,
            score = Int.MAX_VALUE / 2,
            identityTier = TrackMatcher.IdentityTier.EXACT_ALL,
            albumEligible = true,
            closeDuration = true,
            metadataBonus = 0,
        )
    }

    private const val UPGRADE_DRIFT_SEC = 2

    /** A keyed addon's copy of a video may run this far from it and still be the same cut. */
    private const val KEYED_DRIFT_SEC = 5

    /**
     * How close two runtimes have to be to be the same cut of a song.
     *
     * Wide enough for a catalogue rounding, or a second of lead-in trimmed
     * differently. Narrow enough to separate the album track from the DJ edit
     * sitting next to it in the same search results under the same name.
     */
    private const val SAME_RECORDING_SEC = 3

    /**
     * The top of YouTube's own AAC ladder, and so the bar a lossy source has to
     * clear to be worth keeping as a file — see [forDownload].
     *
     * Not a measurement of any one track. Most of the catalogue offers itag 140
     * at 128kbps and a signed-in account reaches itag 141 at 256, and which of
     * those a given track has cannot be known without resolving it — a full
     * player walk, spent to answer a question about a stream we may then not
     * use. So the bar is the *best* YouTube could turn out to have: clearing it
     * means the source's copy wins whichever rung was waiting, and failing it
     * means YouTube might well be better and is certainly the more reliable
     * fetch. A 320kbps source clears it; 160kbps does not, and neither does a
     * module's 128kbps MP3 settle-for.
     */
    private const val YOUTUBE_BEST_AAC_KBPS = 256

    /**
     * How many kbps a lossy stream has to gain before it earns a seam in the
     * audio — see [worthSwapping].
     *
     * Sized off the two rates this actually decides between: YouTube's Opus,
     * which lands around 160, and a lossy module tier, which is 320. Anything
     * much smaller would start firing on differences no one can hear.
     */
    private const val UPGRADE_MIN_GAIN_KBPS = 96
}
