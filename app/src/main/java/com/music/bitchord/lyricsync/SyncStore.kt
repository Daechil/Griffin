package com.music.bitchord.lyricsync

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.lyrics.sync.AudioDelta
import com.music.bitchord.data.lyrics.sync.SongSyncRecord
import com.music.bitchord.data.lyrics.sync.SyncNow
import com.music.bitchord.data.lyrics.sync.SyncOffsets
import com.music.bitchord.data.lyrics.sync.sha256Hex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.abs

/**
 * KO: the per-song sync records: on disk as one small JSON file a song, and
 * whole in memory, where the service and the screens read them without waiting.
 * Numbers and ids only, and only on this phone (the backup rules leave the
 * folder out). With no readable files every song's value is 0, as before there
 * were any.
 */
class SyncStore {

    private val _records = MutableStateFlow<Map<String, SongSyncRecord>>(emptyMap())

    /** Keyed by [SongSyncRecord.trackKey], which for a song in a file is not its address; see [keyOf]. */
    val records: StateFlow<Map<String, SongSyncRecord>> = _records.asStateFlow()

    private var directory: File? = null

    /** Read by [record] without the lock, on whichever thread draws. */
    @Volatile
    private var salt = ""
    private var scope: CoroutineScope? = null

    /** Changes made before the disk answered, applied again on what it held. Null once it has. */
    private var early: MutableList<Pair<String, (SongSyncRecord?) -> SongSyncRecord?>>? = mutableListOf()

    /** Songs whose file is behind memory. */
    private val unsaved = mutableSetOf<String>()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    /**
     * Reads what is kept in [directory], on [scope], which must run one job at
     * a time: it also writes, and the last value set has to be the last one
     * written. [salt] is this install's own, for [keyOf].
     */
    @Synchronized
    fun open(directory: File, salt: String, scope: CoroutineScope) {
        if (this.scope != null) return
        this.directory = directory
        this.salt = salt
        this.scope = scope
        scope.launch { load(directory) }
    }

    fun record(trackKey: String?): SongSyncRecord? = trackKey?.let { _records.value[keyOf(it)] }

    /** Puts the song's whole value at [songMs] by hand. 0 is a value too: it is not the same as having none. */
    fun setManual(trackKey: String, songMs: Int, now: SyncNow, setAt: Long = System.currentTimeMillis()) =
        update(trackKey) { key, record ->
            val kept = record?.manual
            val manual = SyncOffsets.editedManual(kept, songMs, now, setAt)
            // A finger resting on the slider sets the same value over and over.
            if (kept == manual.copy(setAt = kept?.setAt ?: 0L)) record else (record ?: SongSyncRecord(trackKey = key)).copy(manual = manual)
        }

    /** Takes the manual value away, which leaves the song to its automatic value, or to none. */
    fun clearManual(trackKey: String) = update(trackKey) { _, record ->
        record?.copy(manual = null)?.orNothing()
    }

    private fun SongSyncRecord.orNothing(): SongSyncRecord? =
        takeIf { it.manual != null || it.auto != null || it.autoOff || it.rejects.isNotEmpty() || it.deltas.isNotEmpty() }

    /**
     * Keeps what was [measured] between YouTube's sound and another. Every call is
     * another play's: a second one that agrees proves the first. One that does not
     * takes its place, and two of those in a row leave the difference unknown.
     */
    fun setDelta(trackKey: String, measured: AudioDelta) = update(trackKey) { key, record ->
        val kept = record?.deltas.orEmpty()
        val before = kept.find { SyncOffsets.sameAudioKey(it.toAudio, measured.toAudio) }
        val others = kept - setOfNotNull(before)
        val same = before?.takeIf { it.algo == measured.algo }
        val now = when {
            same == null -> measured
            abs(same.ms - measured.ms) <= SAME_DELTA_MS -> same.copy(at = measured.at, verified = true, misses = 0)
            same.misses > 0 -> null
            else -> measured.copy(misses = 1)
        }
        (record ?: SongSyncRecord(trackKey = key)).copy(deltas = (others + listOfNotNull(now)).sortedBy { it.at }.takeLast(MAX_DELTAS)).orNothing()
    }

    /**
     * What a song is kept under. YouTube's ids as they are; anything else (a
     * song in a file goes by its address, which can spell out folders and
     * names) as a hash only this install can make.
     */
    private fun keyOf(trackKey: String): String =
        if (YOUTUBE_ID.matches(trackKey)) trackKey else "local:${sha256Hex(salt + trackKey).take(16)}"

    private fun update(trackKey: String, change: (key: String, SongSyncRecord?) -> SongSyncRecord?) {
        if (trackKey.isBlank()) return
        val key = keyOf(trackKey)
        commit(key) { change(key, it) }
    }

    @Synchronized
    private fun commit(key: String, change: (SongSyncRecord?) -> SongSyncRecord?) {
        val before = _records.value[key]
        val after = change(before)
        early?.add(key to change)
        if (after === before) return
        val next = _records.value.toMutableMap()
        if (after == null) next.remove(key) else next[key] = after
        val dropped = dropOldest(next)
        _records.value = next
        // Nothing is written before the disk has been read, so nothing unread is overwritten.
        if (early == null) save(dropped + key)
    }

    @Synchronized
    private fun loaded(fromDisk: List<SongSyncRecord>) {
        val next = fromDisk.associateByTo(mutableMapOf()) { it.trackKey }
        val changes = early.orEmpty()
        early = null
        for ((key, change) in changes) change(next[key])?.let { next[key] = it } ?: next.remove(key)
        val dropped = dropOldest(next)
        _records.value = next
        save(dropped + changes.map { it.first })
    }

    /** Takes the songs untouched the longest out of [records] until it is within [MAX_SONGS]; returns them. */
    private fun dropOldest(records: MutableMap<String, SongSyncRecord>): Set<String> {
        val over = records.size - MAX_SONGS
        if (over <= 0) return emptySet()
        return records.values.sortedBy(::touchedAt).take(over).map { it.trackKey }.toSet().also { records.keys.removeAll(it) }
    }

    private fun touchedAt(record: SongSyncRecord): Long =
        maxOf(record.manual?.setAt ?: 0L, record.auto?.at ?: 0L, record.deltas.maxOfOrNull { it.at } ?: 0L)

    private fun save(keys: Collection<String>) {
        val directory = directory ?: return
        for (key in keys) {
            // Already waiting to be written: that write takes the newest value.
            if (unsaved.add(key)) scope?.launch { write(directory, key) }
        }
    }

    private fun write(directory: File, key: String) {
        val record = synchronized(this) {
            unsaved.remove(key)
            _records.value[key]
        }
        val file = File(directory, "${sha256Hex(key).take(32)}$SUFFIX")
        val temporary = File(directory, "${file.name}.tmp")
        runCatching {
            if (record == null) {
                file.delete()
                return
            }
            directory.mkdirs()
            // Written aside and moved into place, so a kill mid-write leaves the old record whole.
            temporary.writeText(json.encodeToString(SongSyncRecord.serializer(), record))
            try {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            // The value still holds until the app closes. Nothing about the song goes in the log.
        }.onFailure {
            temporary.delete()
            Log.w(TAG, "lyrics sync: could not save: ${it.javaClass.simpleName}")
        }
    }

    /** A file this version cannot read is left where it is, and its song stays at 0. */
    private fun load(directory: File) {
        val files = runCatching { directory.listFiles { file -> file.name.endsWith(SUFFIX) } }.getOrNull().orEmpty()
        loaded(
            files.mapNotNull { file ->
                runCatching { json.decodeFromString(SongSyncRecord.serializer(), file.readText()) }
                    .getOrNull()?.takeIf { it.v == SongSyncRecord.VERSION }
            },
        )
    }

    companion object {
        const val MAX_SONGS = 2_000
        private const val MAX_DELTAS = 3
        private const val SAME_DELTA_MS = 20
        private const val TAG = "BitChord"
        private const val SUFFIX = ".json"
        private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
