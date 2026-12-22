package com.music.bitchord.playback

import androidx.media3.common.Player
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.QueueCoordinator.asQueueEntry
import kotlinx.coroutines.CancellationException

/** Most AutoPlay-suggested tracks kept queued ahead of the current one at once. */
const val MAX_QUEUED_AUTOPLAY = 10

/** How long AutoPlay stops re-asking for a seed whose radio came back empty from both sources. */
const val EMPTY_SEED_COOLDOWN_MS = 10 * 60_000L

/** Base and maximum wait between retries after a network failure. */
private const val AUTOPLAY_FAILURE_BASE_DELAY_MS = 15_000L
private const val AUTOPLAY_FAILURE_MAX_DELAY_MS = 300_000L

/**
 * Growing pause between AutoPlay retries after a transport/network failure:
 * 15s, 30s, 60s, 120s, 240s, capped at 5 minutes.
 */
fun autoplayFailureDelayMs(consecutiveFailures: Int): Long {
    val shift = (consecutiveFailures - 1).coerceIn(0, 5)
    return (AUTOPLAY_FAILURE_BASE_DELAY_MS shl shift).coerceAtMost(AUTOPLAY_FAILURE_MAX_DELAY_MS)
}

/**
 * Per-seed cooldown after an empty radio response so the AutoPlay watchdog
 * stops hammering YouTube every 15 seconds for a track that has no suggestions.
 * Cleared on expiry, explicit radio start, or toggling AutoPlay back on.
 */
class EmptySeedCooldown(private val cooldownMs: Long = EMPTY_SEED_COOLDOWN_MS) {
    private val pausedUntil = HashMap<String, Long>()

    @Synchronized
    fun isCoolingDown(seedId: String, nowMs: Long): Boolean {
        val until = pausedUntil[seedId] ?: return false
        if (nowMs >= until) {
            pausedUntil.remove(seedId)
            return false
        }
        return true
    }

    @Synchronized
    fun markEmpty(seedId: String, nowMs: Long) {
        pausedUntil[seedId] = nowMs + cooldownMs
    }

    @Synchronized
    fun clear(seedId: String) {
        pausedUntil.remove(seedId)
    }

    @Synchronized
    fun clearAll() {
        pausedUntil.clear()
    }
}

/**
 * Whether AutoPlay is on for the music this device is playing.
 *
 * In a party it is the party's setting and not this phone's: AutoPlay is shared
 * there, so one member's preference cannot be what decides. [localPreference] is
 * `AppSettings.autoplay` and applies everywhere else.
 *
 * Shared by the playback service and by every surface that draws the toggle,
 * because they went their own ways once and the result was a button that lied:
 * the player read the local preference while the service obeyed the party's, so
 * a listener could sit under "AutoPlay on" getting no suggestions at all, press
 * it, and watch the label stay exactly as it was.
 */
fun autoplayEnabledFor(party: ListenTogether.State, localPreference: Boolean): Boolean =
    if (party.inParty) party.playback.autoplayEnabled else localPreference

/**
 * The one device in a party that tops the queue up, or null if there is none.
 *
 * Everybody runs this over the same membership and gets the same answer, which
 * is what stops five phones appending five different sets of suggestions to one
 * queue. The host supplies while it is connected; otherwise the lowest member id
 * takes over, chosen for being stable rather than for meaning anything.
 *
 * Except in a party locked to its host, where there is no stand-in. The server
 * refuses a `queueAdd` from a listener outright — `host_only`, whatever the
 * listener believes it is doing — so electing one produced a control that was
 * always refused, an error on that listener's phone and suggestions for nobody.
 * Returning null instead lets AutoPlay wait for the host, which is what the
 * party's own policy already says should happen.
 */
fun autoplaySupplierId(party: ListenTogether.State): String? {
    if (!party.inParty) return null
    val host = party.members.firstOrNull { it.isHost && it.connected }?.memberId
    if (party.hostOnlyControl) return host
    return host ?: party.members.asSequence()
        .filter { it.connected }
        .minByOrNull { it.memberId }
        ?.memberId
}

/**
 * Whether AutoPlay should forget its last seed and try the current track again.
 *
 * A completed load normally leaves its seed behind to de-duplicate the several
 * player callbacks caused by one queue edit. If that edit leaves the current
 * track with nothing after it, however, the seed is no longer useful: keeping
 * it would make an enabled AutoPlay queue stay empty forever.
 */
fun autoplayQueueNeedsRefresh(
    enabled: Boolean,
    repeatAll: Boolean,
    currentIndex: Int,
    itemCount: Int,
    loadInProgress: Boolean,
): Boolean = enabled &&
    !repeatAll &&
    !loadInProgress &&
    currentIndex >= 0 &&
    currentIndex == itemCount - 1

/**
 * Whether [repeatMode] suspends AutoPlay. Both repeat-all and repeat-one loop
 * instead of advancing into AutoPlay suggestions.
 */
fun isAutoplayPausedByRepeat(repeatMode: Int): Boolean =
    repeatMode != Player.REPEAT_MODE_OFF

/** Transition action for stashing/restoring AutoPlay tracks when repeat mode changes. */
enum class RepeatAutoplayAction {
    STASH,
    RESTORE,
    NONE,
}

/**
 * Computes how a repeat-mode transition affects stashed AutoPlay tracks.
 * Moving between [Player.REPEAT_MODE_ALL] and [Player.REPEAT_MODE_ONE] returns
 * [RepeatAutoplayAction.NONE] so the original stash is neither overwritten nor
 * dropped before repeat returns to [Player.REPEAT_MODE_OFF].
 */
fun repeatAutoplayAction(previousMode: Int, newMode: Int): RepeatAutoplayAction {
    val wasPaused = isAutoplayPausedByRepeat(previousMode)
    val nowPaused = isAutoplayPausedByRepeat(newMode)
    return when {
        !wasPaused && nowPaused -> RepeatAutoplayAction.STASH
        wasPaused && !nowPaused -> RepeatAutoplayAction.RESTORE
        else -> RepeatAutoplayAction.NONE
    }
}

/** Outcome of pressing the AutoPlay toggle given the current playback mode. */
data class AutoplayToggleDecision(
    val autoplayEnabled: Boolean,
    val clearRepeat: Boolean,
)

/**
 * Resolves a press of the AutoPlay control. While repeat is suspending AutoPlay,
 * tapping AutoPlay turns repeat off and leaves AutoPlay enabled instead of
 * silently turning off a setting that was only paused.
 */
fun resolveAutoplayToggle(
    currentlyEnabled: Boolean,
    repeatMode: Int,
): AutoplayToggleDecision =
    if (isAutoplayPausedByRepeat(repeatMode)) {
        AutoplayToggleDecision(autoplayEnabled = true, clearRepeat = true)
    } else {
        AutoplayToggleDecision(autoplayEnabled = !currentlyEnabled, clearRepeat = false)
    }

/**
 * Resolves an explicit remote "set AutoPlay to [enabled]" command (e.g. from LAN
 * Connect). Ends with AutoPlay at [enabled] and leaves repeat mode untouched.
 */
fun resolveAutoplaySet(enabled: Boolean): AutoplayToggleDecision =
    AutoplayToggleDecision(autoplayEnabled = enabled, clearRepeat = false)

/**
 * Routes a playback session AutoPlay command ([ACTION_TOGGLE_AUTOPLAY] or
 * [ACTION_SET_AUTOPLAY]) to the exact [AutoplayToggleDecision] that
 * [PlaybackService] applies.
 */
fun resolveAutoplayCommand(
    action: String,
    requestedEnabled: Boolean?,
    currentlyEnabled: Boolean,
    repeatMode: Int,
): AutoplayToggleDecision? = when (action) {
    ACTION_TOGGLE_AUTOPLAY -> resolveAutoplayToggle(currentlyEnabled, repeatMode)
    ACTION_SET_AUTOPLAY -> requestedEnabled?.let(::resolveAutoplaySet)
    else -> null
}

/**
 * Whether a swallowed in-place swap (such as a music-video to audio-only switch)
 * should re-arm AutoPlay for [currentMediaId]. A same-id quality upgrade whose
 * seed already matches keeps its in-flight load; a version swap changes the id
 * and invalidated the old job, so AutoPlay must be re-armed for the new id.
 */
fun shouldRearmAutoplayAfterSwap(
    currentMediaId: String?,
    lastSeed: String?,
): Boolean {
    if (currentMediaId == null) return false
    if (lastSeed == null) return true
    if (currentMediaId != lastSeed) return true
    return false
}

/**
 * Finds the YouTube id that should seed AutoPlay for a song. Module tracks do not
 * carry YouTube ids, so they are matched on YouTube before the radio request.
 */
suspend fun youtubeSeedFor(song: Song): String? {
    if (SourceRegistry.parseTrackKey(song.videoId) == null) return song.videoId
    val target = TrackMatcher.targetOf(song)
    val query = TrackMatcher.queries(target).firstOrNull() ?: return null
    return YtMusicRepository.search(query, SearchFilter.SONGS)
        .getOrNull()
        ?.filterIsInstance<SearchResult.Track>()
        ?.map { it.song }
        ?.let { TrackMatcher.best(it, target) }
        ?.videoId
}

/**
 * Loads, de-duplicates and resolves one AutoPlay batch. The playback service is
 * the only caller for the AutoPlay toggle; the player UI's explicit radio start
 * uses this same helper for its initial station batch.
 */
suspend fun loadAutoplayTracks(
    existing: List<Song>,
    seedSong: Song,
    limit: Int = MAX_QUEUED_AUTOPLAY,
): Result<List<Song>> {
    val seed = youtubeSeedFor(seedSong) ?: return Result.success(emptyList())
    // A music video plays on with music videos, as YouTube Music does — unless
    // they would only be converted again, when the station's songs are the answer.
    val videos = seedSong.isVideo && seed == seedSong.videoId && !MusicOnlyPlayback.isActive()
    val related = YtMusicRepository.radio(seed, preferVideo = videos).getOrElse { return Result.failure(it) }
    // KO: songs heard lately behind the new ones, or out, as Settings says.
    val station = RecentRadio.reorder(related)
    val extra = QueueBuilder.extend(existing, station, limit, preferVideos = videos)
    if (extra.isEmpty()) return Result.success(emptyList())

    return Result.success(extra.map {
        it.copy(
            radioName = seedSong.radioName,
            playbackSource = seedSong.playbackSource,
            playbackSourceType = seedSong.playbackSourceType,
            playbackSourceId = seedSong.playbackSourceId,
        ).asQueueEntry(QueueTier.AUTOPLAY)
    })
}
