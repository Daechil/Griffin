package com.music.bitchord

import com.music.bitchord.data.YtMusicRepository.SongPage
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.ui.JustSavedPlaylists
import com.music.bitchord.ui.listingOfSaved
import com.music.bitchord.ui.takesListing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** KO: a playlist opened as soon as it is saved, while YouTube Music still answers it as empty. */
@OptIn(ExperimentalCoroutinesApi::class)
class JustSavedPlaylistsTest {

    private val id = "VLPLmade"
    private val waits = longArrayOf(1_000L, 2_000L, 5_000L)
    private fun song(n: Int, entry: String? = null) =
        Song(videoId = "v$n", title = "Title$n", artist = "Artist$n", thumbnailUrl = null, setVideoId = entry)
    private val saved = (1..9).map { song(it) }
    private val listed = (1..9).map { song(it, entry = "e$it") }
    private val empty = Result.success(SongPage(emptyList(), continuation = null))
    private fun page(songs: List<Song>, more: String? = null) = Result.success(SongPage(songs, continuation = more))
    private val nothing = UiState.Error("No tracks here")

    /** What the page showed, one entry a change, as openDetail puts it up; each browse takes the next of [answers]. */
    private suspend fun TestScope.open(
        playlists: JustSavedPlaylists,
        answers: List<Result<SongPage>>,
        wanted: () -> Boolean = { true },
    ): Opened {
        var asked = 0
        val copy = playlists.songsOf(id)
        var shown: UiState<List<Song>> = if (copy.isEmpty()) UiState.Loading else UiState.Success(copy)
        val states = mutableListOf(shown)
        val listing = listingOfSaved(copy.size, waits, wanted) { answers[minOf(asked++, answers.size - 1)] }
            .fold({ if (it.songs.isEmpty()) nothing else UiState.Success(it.songs) }, { UiState.Error("offline") })
        if (takesListing(shown, copy.isNotEmpty(), listing)) {
            shown = listing
            states += shown
        }
        return Opened(states, asked, currentTime)
    }

    private class Opened(val states: List<UiState<List<Song>>>, val asked: Int, val tookMs: Long)

    private fun justSaved(songs: List<Song> = saved, clock: () -> Long = { 0L }) =
        JustSavedPlaylists(clock).apply { saved(id, songs) }

    @Test
    fun `the saved songs are there at once and stay while YouTube answers with nothing`() = runTest {
        val opened = open(justSaved(), listOf(empty))
        assertEquals(listOf(UiState.Success(saved)), opened.states)
        assertEquals(1 + waits.size, opened.asked)
    }

    @Test
    fun `YouTube's own listing takes over once it has the songs`() = runTest {
        val opened = open(justSaved(), listOf(empty, empty, page(listed)))
        // With its per-entry ids, which taking a song out of the playlist needs.
        assertEquals(listOf(UiState.Success(saved), UiState.Success(listed)), opened.states)
        assertEquals(3_000L, opened.tookMs)
    }

    @Test
    fun `a listing still short of the saved songs is asked for again`() = runTest {
        assertEquals(UiState.Success(listed), open(justSaved(), listOf(page(listed.take(5)), page(listed))).states.last())
        // A long playlist's first page is short too, and says there is more.
        val long = (1..150).map { song(it) }
        val opened = open(justSaved(long), listOf(page(long.take(100), more = "token")))
        assertEquals(1, opened.asked)
    }

    @Test
    fun `a listing that stays short is YouTube's answer in the end`() = runTest {
        // A song YouTube would not take leaves it a row short for good; a later failure does not undo it.
        val opened = open(justSaved(), listOf(page(listed.take(8)), Result.failure(IOException("offline"))))
        assertEquals(UiState.Success(listed.take(8)), opened.states.last())
    }

    @Test
    fun `a dropped connection leaves the saved songs up`() = runTest {
        assertEquals(listOf(UiState.Success(saved)), open(justSaved(), listOf(Result.failure(IOException("offline")))).states)
    }

    @Test
    fun `a page that was left is not asked for again`() = runTest {
        assertEquals(1, open(justSaved(), listOf(empty), wanted = { false }).asked)
    }

    @Test
    fun `any other empty playlist is empty, and asked for once`() = runTest {
        val opened = open(JustSavedPlaylists { 0L }, listOf(empty))
        assertEquals(listOf(UiState.Loading, nothing), opened.states)
        assertEquals(1 to 0L, opened.asked to opened.tookMs)
    }

    @Test
    fun `a saved playlist cleared later is empty`() = runTest {
        // Once YouTube has listed it, its word is taken, whatever it says.
        val known = justSaved()
        known.listed(id)
        assertEquals(nothing, open(known, listOf(empty)).states.last())
        // And never listed, a minute on.
        var now = 0L
        val old = justSaved { now }
        now = 59_000_000_000L
        assertTrue(old.songsOf(id).isNotEmpty())
        now = 60_000_000_000L
        assertEquals(nothing, open(old, listOf(empty)).states.last())
    }
}
