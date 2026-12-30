package com.music.bitchord.lyricsync

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.media3.common.MediaItem
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.sync.AppliedLyricsSync
import com.music.bitchord.data.lyrics.sync.AudioDelta
import com.music.bitchord.data.lyrics.sync.SyncNow
import com.music.bitchord.data.lyrics.sync.SyncOffsets
import com.music.bitchord.data.lyrics.sync.lyricsIdOf
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.lockscreen.NowPlayingLyrics
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.QualityUpgrade
import com.music.bitchord.playback.StreamChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * KO: the lyrics' sync for the song playing. The playback service tells it of
 * three things — the song changed, the sound changed, lyrics came up — and
 * everything that draws lyrics takes its value from here: the global value, and
 * the song's own on top.
 */
object LyricsSync {
    /** Left out of backups, with the folder of the same name; see res/xml. */
    private const val PREFS = "lyrics_sync"
    private const val FOLDER = "lyrics_sync"
    private const val KEY_AUTO = "auto_enabled"
    private const val KEY_SALT = "salt"

    /** The longest an automatic value stays on a sound nobody has compared yet. */
    internal const val MAX_HOLD_MS = 20_000L

    private data class Playing(
        val trackKey: String? = null,
        val sounds: TrackSounds = TrackSounds(),
        /** Set while the sound's difference is being measured and the last automatic value may stay. */
        val hold: Hold? = null,
        /** The sounds this play has measured already. */
        val measured: Set<String> = emptySet(),
        /** The lyrics last put up, and their song: they can arrive on either side of the song itself. */
        val shownFor: String? = null,
        val lyricsId: String? = null,
        /** Set while the cache is asked whose sound an item just put in or started holds. */
        val asked: Asked? = null,
    ) {
        val audioKey: String? get() = sounds.of(trackKey)

        fun movedTo(next: String?): Playing =
            if (trackKey == next) this else copy(trackKey = next, sounds = sounds.without(trackKey), hold = null, measured = emptySet(), asked = null)
    }

    /** Not a data class: each is told from the next by being itself. */
    private class Hold(val audioKey: String)

    /** Told apart the same way. */
    private class Asked(val trackKey: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = SyncStore()
    private val playing = MutableStateFlow(Playing())
    private var prefs: SharedPreferences? = null

    private val _autoEnabled = MutableStateFlow(false)

    /** Whether songs may be moved by what the app measured itself. Nothing measures yet. */
    val autoEnabled: StateFlow<Boolean> = _autoEnabled.asStateFlow()

    /** The value in force for the song playing and the lyrics shown for it. */
    val applied: StateFlow<AppliedLyricsSync> =
        combine(playing, store.records, AppSettings.lyricsOffsetMs, _autoEnabled) { _, _, _, _ -> current() }
            .stateIn(scope, SharingStarted.Eagerly, current())

    /** Once, as the app starts. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun open(context: Context): LyricsSync = apply {
        val kept = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        open(kept, File(context.filesDir, FOLDER), CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1)))
    }

    /** Does nothing the second time, so the lyrics on screen are followed once. */
    @Synchronized
    internal fun open(kept: SharedPreferences, folder: File, disk: CoroutineScope) {
        if (prefs != null) return
        prefs = kept
        _autoEnabled.value = kept.getBoolean(KEY_AUTO, false)
        val salt = kept.getString(KEY_SALT, null)
            ?: UUID.randomUUID().toString().also { kept.edit().putString(KEY_SALT, it).apply() }
        store.open(folder, salt, disk)
        scope.launch { NowPlayingLyrics.current.collect { lyricsShown(it?.videoId, it?.lyricsId) } }
    }

    fun setAutoEnabled(on: Boolean) {
        _autoEnabled.value = on
        prefs?.edit()?.putBoolean(KEY_AUTO, on)?.apply()
    }

    /** The service moved to [item], or started the same song anew from it. Said more than once a start. */
    fun trackStarted(item: MediaItem) {
        val uri = item.localConfiguration?.uri ?: return trackChanged(item.mediaId)
        trackChanged(item.mediaId, uri.toString(), QualityUpgrade.forcedStream(uri)) { AudioCache.heldByYouTube(AudioCache.cacheKeyOf(uri)) }
    }

    /** The service moved to [trackKey]. Its sound is what [soundChanged] said as it was opened, if it was. */
    fun trackChanged(trackKey: String?) = playing.update { it.movedTo(trackKey) }

    /**
     * As [trackChanged], from the item at [uri]. A song read from the cache alone is
     * never opened, so the cache is asked where nothing else has said whose sound it
     * is; the job is that asking. Another copy of the song playing is that song
     * started anew, while the same one is only on repeat and keeps all there is.
     */
    internal fun trackChanged(trackKey: String, uri: String, forced: SourceStream? = null, heldByYouTube: () -> Boolean): Job? {
        var askCache = false
        // Not the stream chosen for the track before: whether it filled the cached bytes too is not known.
        val settled = TrackSounds.keyOfRendition(trackKey, uri, forced, chosen = null, substitute = false) {
            askCache = true
            false
        }
        val asked = Asked(trackKey)
        // All in one step: the loader names the sound from its own thread, and must not be able to between the look and the asking.
        val now = playing.updateAndGet {
            val moved = it.movedTo(trackKey)
            val sounds = moved.sounds.started(trackKey, uri, settled)
            val started = if (moved.sounds.isCopy(trackKey, uri)) moved.copy(sounds = sounds) else moved.copy(sounds = sounds, hold = null, measured = emptySet(), asked = null)
            if (askCache && started.audioKey == null && started.asked?.trackKey != trackKey) started.copy(asked = asked) else started
        }
        return if (now.asked === asked) answer(asked, uri, heldByYouTube) else null
    }

    /** [uri] of [trackKey] was opened and [stream] came, or YouTube's own without one. Said by the loader, for the next song too. */
    fun soundChanged(trackKey: String, uri: Uri, stream: SourceStream?) =
        soundChanged(trackKey, uri.toString(), TrackSounds.audioKeyOf(trackKey, stream))

    /** [item] took the place of the one playing: a swap, a way back, or a recovery whose sound may not be settled yet. */
    fun renditionChanged(item: MediaItem) {
        val uri = item.localConfiguration?.uri ?: return
        val trackKey = item.mediaId
        var askCache = false
        val audioKey = TrackSounds.keyOfRendition(
            trackKey, uri.toString(), QualityUpgrade.forcedStream(uri), StreamChoice.of(trackKey), StreamChoice.isSubstitute(trackKey),
        ) {
            askCache = true
            false
        }
        soundChanged(trackKey, uri.toString(), audioKey, installed = true)
        if (askCache) askWhose(trackKey, uri.toString()) { AudioCache.heldByYouTube(AudioCache.cacheKeyOf(uri)) }
    }

    /**
     * The sound at [uri] is YouTube's if [heldByYouTube] says so. That waits for the
     * cache's lock, so it is asked off the main thread; whatever is said of the track
     * meanwhile, by the open itself or by another swap, counts instead.
     */
    internal fun askWhose(trackKey: String, uri: String, heldByYouTube: () -> Boolean): Job {
        val asked = Asked(trackKey)
        playing.update { it.copy(asked = asked) }
        return answer(asked, uri, heldByYouTube)
    }

    /** Asks the cache for [asked], which counts only while it is still the one set. */
    private fun answer(asked: Asked, uri: String, heldByYouTube: () -> Boolean): Job = scope.launch(Dispatchers.IO) {
        val held = runCatching(heldByYouTube).getOrDefault(false)
        playing.update {
            when {
                it.asked !== asked -> it
                held -> it.copy(sounds = it.sounds.installed(asked.trackKey, uri, TrackSounds.audioKeyOf(asked.trackKey, null)), asked = null)
                else -> it.copy(asked = null)
            }
        }
    }

    internal fun soundChanged(trackKey: String, uri: String, audioKey: String?, installed: Boolean = false) = playing.update {
        val sounds = if (installed) it.sounds.installed(trackKey, uri, audioKey) else it.sounds.served(trackKey, uri, audioKey)
        it.copy(sounds = sounds, hold = it.hold?.takeIf { hold -> sounds.of(it.trackKey) == hold.audioKey }, asked = it.asked?.takeIf { asked -> asked.trackKey != trackKey })
    }

    /** Returns once [trackKey] is not the song playing. */
    internal suspend fun untilLeft(trackKey: String) {
        playing.first { it.trackKey != trackKey }
    }

    internal fun isPlaying(trackKey: String, audioKey: String): Boolean = playing.value.let { it.trackKey == trackKey && it.audioKey == audioKey }

    /**
     * [audioKey]'s difference to YouTube's sound is about to be measured; false when
     * there is nothing to find out, or not in this play. Until it ends, and for
     * [holdMs] at most, an automatic value stays as it was if the two are of the
     * [sameLength]: the words would otherwise jump twice at every swap.
     */
    internal fun measurementBegins(trackKey: String, audioKey: String, sameLength: Boolean, holdMs: Long = MAX_HOLD_MS): Boolean {
        val known = store.record(trackKey)?.deltas.orEmpty().find { SyncOffsets.sameAudioKey(it.toAudio, audioKey) }
        if (!isPlaying(trackKey, audioKey) || audioKey in playing.value.measured || (known?.verified == true && known.algo == SourceDelta.ALGO)) return false
        if (sameLength) {
            val hold = Hold(audioKey)
            playing.update { if (it.trackKey == trackKey && it.audioKey == audioKey) it.copy(hold = hold) else it }
            scope.launch {
                delay(holdMs)
                playing.update { if (it.hold === hold) it.copy(hold = null) else it }
            }
        }
        return true
    }

    /** The sounds turned out not to be equally long. */
    internal fun holdNoLonger(trackKey: String, audioKey: String) =
        playing.update { if (it.trackKey == trackKey && it.hold?.audioKey == audioKey) it.copy(hold = null) else it }

    /** The measurement [found] a difference, or none. Measured again in the same play, the same bytes prove nothing. */
    internal fun measurementEnds(trackKey: String, audioKey: String, found: AudioDelta?) {
        val again = playing.value.let { it.trackKey == trackKey && audioKey in it.measured }
        // Before the hold ends, so that there is no moment with neither.
        if (found != null && !again) store.setDelta(trackKey, found)
        playing.update {
            when {
                it.trackKey != trackKey -> it
                else -> it.copy(
                    measured = if (found != null) it.measured + audioKey else it.measured,
                    hold = it.hold?.takeIf { hold -> hold.audioKey != audioKey },
                )
            }
        }
    }

    /** The lyrics [lyricsId] went up for [trackKey]. */
    fun lyricsShown(trackKey: String?, lyricsId: String?) = playing.update { it.copy(shownFor = trackKey, lyricsId = lyricsId) }

    /** [applied] as of this instant. */
    fun current(): AppliedLyricsSync = playing.value.let {
        AppliedLyricsSync(
            trackKey = it.trackKey,
            globalMs = AppSettings.lyricsOffsetMs.value,
            record = store.record(it.trackKey),
            now = SyncNow(
                audioKey = it.audioKey,
                lyricsId = it.lyricsId.takeIf { _ -> it.shownFor == it.trackKey },
                autoEnabled = _autoEnabled.value,
                measuring = it.hold != null,
            ),
        )
    }

    /**
     * The value for [lines] of [trackKey] as of this instant, for the surfaces
     * the service moves by itself. Theirs can be other lyrics than the player's.
     */
    fun offsetMs(trackKey: String?, lines: List<LyricLine>?): Int {
        val now = playing.value
        val record = store.record(trackKey)
        val shown = NowPlayingLyrics.current.value
        return AppliedLyricsSync(
            trackKey = trackKey,
            globalMs = AppSettings.lyricsOffsetMs.value,
            record = record,
            now = SyncNow(
                audioKey = now.audioKey.takeIf { now.trackKey == trackKey },
                lyricsId = when {
                    record == null || lines == null -> null
                    shown?.lines === lines -> shown.lyricsId
                    else -> lyricsIdOf(lines)
                },
                autoEnabled = _autoEnabled.value,
                measuring = now.hold != null && now.trackKey == trackKey,
            ),
        ).appliedMs
    }

    /** Puts [trackKey]'s own value at [songMs], whatever the global one is; null takes it away. */
    fun setSongMs(trackKey: String, songMs: Int?) {
        if (songMs == null) return store.clearManual(trackKey)
        val now = current()
        store.setManual(trackKey, songMs, if (now.trackKey == trackKey) now.now else SyncNow())
    }
}
