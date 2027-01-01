package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.SpotifyImportTrack
import com.music.bitchord.data.spotify.SpotifyMatchReport
import com.music.bitchord.data.spotify.SpotifyMatchReport.Row
import com.music.bitchord.data.spotify.SpotifyMatchReport.Stop
import com.music.bitchord.ui.addPlaylistBatches
import com.music.bitchord.ui.components.SpotifyImportStep
import com.music.bitchord.ui.components.spotifyImportStep
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** KO: an import saves by itself only when nothing was left unchecked or unread. */
class SpotifyImportStepTest {
    private val track = SpotifyImportTrack("T", "A")
    private val found = Row(track, Song(videoId = "v", title = "T", artist = "A", thumbnailUrl = null), settled = true)
    private val notFound = Row(track, null, settled = true)
    private val unsettled = Row(track, null, settled = false)

    private fun step(vararg rows: Row, partial: Boolean = false) =
        spotifyImportStep(SpotifyMatchReport(rows.toList(), if (unsettled in rows) Stop.BLOCKED else Stop.NONE), partial)

    @Test
    fun `everything checked is saved`() {
        assertEquals(SpotifyImportStep.SAVE, step(found, found))
        assertEquals(SpotifyImportStep.SAVE, step(found, notFound))
        assertEquals(SpotifyImportStep.NOTHING_FOUND, step(notFound, notFound))
    }

    @Test
    fun `an unchecked song is never saved over or called missing`() {
        assertEquals(SpotifyImportStep.ASK, step(found, unsettled))
        assertEquals(SpotifyImportStep.ASK, step(unsettled, unsettled))
        assertEquals(SpotifyImportStep.ASK, step(notFound, unsettled))
    }

    @Test
    fun `a list cut short is asked about first`() {
        assertEquals(SpotifyImportStep.ASK, step(found, notFound, partial = true))
        assertEquals(SpotifyImportStep.NOTHING_FOUND, step(notFound, partial = true))
    }

    private val batches = listOf((1..50).map { "a$it" }, (1..50).map { "b$it" }, (1..20).map { "c$it" })

    @Test
    fun `a batch that fails is counted and the rest still go in`() = runBlocking {
        val added = mutableListOf<String>()
        val failed = addPlaylistBatches(batches, retryMs = 0, onAdded = { added += it }) { it.first() != "b1" }
        assertEquals(50, failed)
        assertEquals(batches[0] + batches[2], added)
    }

    @Test
    fun `a batch that goes in on the second try is not counted`() = runBlocking {
        var tries = 0
        assertEquals(0, addPlaylistBatches(batches, retryMs = 0) { it.first() != "b1" || ++tries == 2 })
        assertEquals(2, tries)
    }
}
