package com.music.bitchord.data.spotify

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.StoreGate
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicLong

data class LocalPlaylist(
    val id: String,
    val title: String,
    val songs: List<Song>,
) {
    val browseId: String get() = "local:playlist:$id"
}

object LocalPlaylistStore {
    private const val PREF_NAME = "bitchord_local_playlists"
    private const val KEY_PLAYLISTS = "playlists_json"

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _playlists = MutableStateFlow<List<LocalPlaylist>>(emptyList())
    val playlists = _playlists.asStateFlow()

    private val idSequence = AtomicLong(0L)
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistLock = Any()
    private var persistPending = false
    private var persistJob: Job? = null

    /** Read in the background; an edit or a look-up made before it is in waits for it, so none is made to an empty list. */
    private val gate = StoreGate()

    fun init(context: Context) {
        val app = context.applicationContext
        open { app.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE) }
    }

    internal fun open(store: () -> SharedPreferences) = gate.load("local-playlists") {
        prefs = store()
        load()
    }

    internal fun initForTest(testPrefs: SharedPreferences?) {
        prefs = testPrefs
        if (testPrefs != null) {
            load()
        } else {
            _playlists.value = emptyList()
        }
    }

    private fun load() {
        val currentPrefs = prefs ?: return
        val raw = currentPrefs.getString(KEY_PLAYLISTS, null) ?: return
        runCatching {
            _playlists.value = parsePlaylists(raw)
        }
    }

    internal fun parsePlaylists(raw: String): List<LocalPlaylist> {
        val list = mutableListOf<LocalPlaylist>()
        val jsonArray = Json.parseToJsonElement(raw).jsonArray
        for (element in jsonArray) {
            val obj = element.jsonObject
            val id = obj["id"]?.jsonPrimitive?.takeIf { it.isString }?.content ?: continue
            val title = obj["title"]?.jsonPrimitive?.takeIf { it.isString }?.content ?: continue
            val songsArray = obj["songs"] as? JsonArray ?: continue
            val songs = ArrayList<Song>(songsArray.size)
            for (songElement in songsArray) {
                val sObj = songElement.jsonObject
                songs.add(
                    Song(
                        videoId = sObj.optString("videoId"),
                        title = sObj.optString("title"),
                        artist = sObj.optString("artist"),
                        thumbnailUrl = sObj.optNullableString("thumbnailUrl"),
                        durationText = sObj.optNullableString("durationText"),
                        artistId = sObj.optNullableString("artistId"),
                        albumId = sObj.optNullableString("albumId"),
                        albumName = sObj.optNullableString("albumName"),
                        isVideo = sObj.optBoolean("isVideo"),
                        isExplicit = (sObj["isExplicit"] as? JsonPrimitive)?.booleanOrNull,
                    ),
                )
            }
            list.add(LocalPlaylist(id, title, songs))
        }
        return list
    }

    internal fun serializePlaylists(list: List<LocalPlaylist>): String =
        buildJsonArray {
            for (playlist in list) {
                add(
                    buildJsonObject {
                        put("id", playlist.id)
                        put("title", playlist.title)
                        put(
                            "songs",
                            buildJsonArray {
                                for (song in playlist.songs) {
                                    add(
                                        buildJsonObject {
                                            put("videoId", song.videoId)
                                            put("title", song.title)
                                            put("artist", song.artist)
                                            song.thumbnailUrl?.let { put("thumbnailUrl", it) }
                                            song.durationText?.let { put("durationText", it) }
                                            song.artistId?.let { put("artistId", it) }
                                            song.albumId?.let { put("albumId", it) }
                                            song.albumName?.let { put("albumName", it) }
                                            put("isVideo", song.isVideo)
                                            song.isExplicit?.let { put("isExplicit", it) }
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            }
        }.toString()

    private fun JsonObject.optString(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.optNullableString(key: String): String? =
        (this[key] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.contentOrNull
            ?.takeIf { it.isNotBlank() && it != "null" }

    private fun JsonObject.optBoolean(key: String): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: false

    private fun nextPlaylistId(): String {
        val now = System.currentTimeMillis()
        val unique = idSequence.updateAndGet { last -> if (now > last) now else last + 1 }
        return "sp_local_$unique"
    }

    fun savePlaylist(title: String, songs: List<Song>): LocalPlaylist {
        val id = nextPlaylistId()
        val playlist = LocalPlaylist(id = id, title = title, songs = songs)
        gate.await()
        _playlists.update { current -> listOf(playlist) + current.filterNot { it.id == id } }
        schedulePersist()
        return playlist
    }

    fun deletePlaylist(id: String) {
        val cleanId = id.removePrefix("local:playlist:")
        gate.await()
        _playlists.update { current ->
            current.filterNot { it.id == id || it.browseId == id || it.id == cleanId }
        }
        schedulePersist()
    }

    fun renamePlaylist(id: String, newTitle: String) {
        val cleanId = id.removePrefix("local:playlist:").removePrefix("VL")
        gate.await()
        _playlists.update { current ->
            current.map {
                if (it.id == cleanId || it.id == id || it.browseId == id) {
                    it.copy(title = newTitle)
                } else {
                    it
                }
            }
        }
        schedulePersist()
    }

    /**
     * Takes one row of [song] out of the playlist at [browseId]. The first
     * copy, when the playlist holds it twice: rows here carry no per-row id
     * to say which copy was picked, and they play the same either way.
     */
    fun removeSong(browseId: String, song: Song) {
        gate.await()
        _playlists.update { current ->
            current.map { playlist ->
                if (playlist.browseId != browseId) return@map playlist
                val index = playlist.songs.indexOfFirst { it.videoId == song.videoId }
                if (index < 0) playlist else playlist.copy(songs = playlist.songs.filterIndexed { i, _ -> i != index })
            }
        }
        schedulePersist()
    }

    /** Puts [song] at the end of the playlist at [browseId], unless it is there already. */
    fun addSong(browseId: String, song: Song) {
        val target = getPlaylist(browseId)?.id ?: return
        gate.await()
        _playlists.update { current ->
            current.map { playlist ->
                if (playlist.id != target || playlist.songs.any { it.videoId == song.videoId }) {
                    playlist
                } else {
                    playlist.copy(songs = playlist.songs + song)
                }
            }
        }
        schedulePersist()
    }

    fun getPlaylist(id: String): LocalPlaylist? {
        gate.await()
        val cleanId = id.removePrefix("local:playlist:").removePrefix("VL")
        return _playlists.value.firstOrNull { it.id == cleanId || it.id == id || it.browseId == id }
    }

    private fun schedulePersist() {
        if (prefs == null) return
        synchronized(persistLock) {
            persistPending = true
            if (persistJob?.isActive != true) {
                val job = persistScope.launch(start = CoroutineStart.LAZY) { drainPersistLoop() }
                persistJob = job
                job.start()
            }
        }
    }

    private fun drainPersistLoop() {
        while (true) {
            val shouldWrite = synchronized(persistLock) {
                if (!persistPending) {
                    persistJob = null
                    false
                } else {
                    persistPending = false
                    true
                }
            }
            if (!shouldWrite) return
            val targetPrefs = prefs ?: continue
            val snapshot = _playlists.value
            runCatchingCancellable {
                targetPrefs.edit().putString(KEY_PLAYLISTS, serializePlaylists(snapshot)).apply()
            }
        }
    }

    internal suspend fun flushForTest() {
        while (true) {
            val activeJob = synchronized(persistLock) { persistJob }
            if (activeJob != null) {
                activeJob.join()
            } else {
                val pending = synchronized(persistLock) { persistPending }
                if (!pending) break
            }
        }
    }
}
