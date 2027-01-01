package com.music.bitchord.ui

import com.music.bitchord.data.YtMusicRepository.SongPage
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import kotlinx.coroutines.delay

/**
 * KO: the songs of the playlists this app has just made on YouTube Music, by page id.
 *
 * YouTube answers a page opened right after the save with nothing in it, which read as an import
 * that had failed. Such a page goes up on these songs, until YouTube's own listing has them
 * ([listed]) or [KEPT_NS] have passed: from then on an empty playlist is an empty playlist.
 */
internal class JustSavedPlaylists(private val nanoTime: () -> Long = System::nanoTime) {
    private class Saved(val songs: List<Song>, val at: Long)

    private val playlists = HashMap<String, Saved>()

    fun saved(browseId: String, songs: List<Song>) {
        playlists[browseId] = Saved(songs, nanoTime())
    }

    fun songsOf(browseId: String): List<Song> {
        playlists.values.removeAll { nanoTime() - it.at >= KEPT_NS }
        return playlists[browseId]?.songs.orEmpty()
    }

    fun listed(browseId: String) {
        playlists -= browseId
    }

    private companion object {
        const val KEPT_NS = 60_000_000_000L
    }
}

/** Whether YouTube's listing holds the [expected] songs just saved: all of them, or a first page with more behind it. */
internal fun SongPage.holds(expected: Int): Boolean = songs.size >= expected || continuation != null

/**
 * KO: what [browse] answers for a playlist just saved with [expected] songs: asked again after each of
 * [waitsMs] until it [holds] them, or the page is no longer [wanted]. Failing that, the last listing
 * that had any songs. With nothing [expected] — any other page — it is asked once.
 */
internal suspend fun listingOfSaved(
    expected: Int,
    waitsMs: LongArray,
    wanted: () -> Boolean,
    browse: suspend () -> Result<SongPage>,
): Result<SongPage> {
    var listing = browse()
    if (expected == 0) return listing
    for (wait in waitsMs) {
        if (listing.getOrNull()?.holds(expected) == true) break
        delay(wait)
        if (!wanted()) break
        browse().takeIf { !it.getOrNull()?.songs.isNullOrEmpty() }?.let { listing = it }
    }
    return listing
}

/**
 * Whether a page takes [listing] in place of what is [shown]. One showing a copy the app had of its
 * songs takes only a real listing: a failed or empty fetch leaves the copy up.
 */
internal fun takesListing(shown: UiState<List<Song>>, hasCopy: Boolean, listing: UiState<List<Song>>): Boolean =
    shown is UiState.Loading || (hasCopy && listing is UiState.Success)
