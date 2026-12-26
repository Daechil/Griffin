package com.music.bitchord.lyricsync

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.sync.AppliedLyricsSync
import com.music.bitchord.data.lyrics.sync.SongSyncRecord
import com.music.bitchord.data.lyrics.sync.SyncNow
import com.music.bitchord.data.lyrics.sync.lyricsIdOf
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.lockscreen.NowPlayingLyrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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

    private data class Playing(
        val trackKey: String? = null,
        val audioKey: String? = null,
        /** The lyrics last put up, and their song: they can arrive on either side of the song itself. */
        val shownFor: String? = null,
        val lyricsId: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = SyncStore()
    private val playing = MutableStateFlow(Playing())
    private var prefs: SharedPreferences? = null

    private val _autoEnabled = MutableStateFlow(false)

    /** Whether songs may be moved by what the app measured itself. Nothing measures yet. */
    val autoEnabled: StateFlow<Boolean> = _autoEnabled.asStateFlow()

    /** The songs' own values, for whoever has to look again when one changes. */
    val records: StateFlow<Map<String, SongSyncRecord>> get() = store.records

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

    internal fun open(kept: SharedPreferences, folder: File, disk: CoroutineScope) {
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

    /** The service moved to [trackKey]. Its sound is not known until [soundChanged] says. */
    fun trackChanged(trackKey: String?) = playing.update {
        if (it.trackKey == trackKey) it else it.copy(trackKey = trackKey, audioKey = null)
    }

    /** The song playing now comes from another sound. Nothing tells sounds apart yet, so nothing calls this. */
    fun soundChanged(audioKey: String?) = playing.update { it.copy(audioKey = audioKey) }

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
