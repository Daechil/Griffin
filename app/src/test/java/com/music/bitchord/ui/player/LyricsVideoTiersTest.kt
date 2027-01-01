package com.music.bitchord.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** BitChord #2746: a phone that can't encode 1080p60 still gets its video, with the song in it. */
class LyricsVideoTiersTest {

    private val tiers = LyricsVideoProfileSelector.buildFallbackLadder(1080, 1920)
    private val tried = mutableListOf<Pair<Boolean, Int>>()

    private fun export(hasAudio: Boolean = true, attempt: suspend (Boolean, LyricsVideoExportProfile) -> Boolean) =
        runBlocking {
            firstTierToExport(tiers, hasAudio) { withAudio, tier ->
                tried += withAudio to tiers.indexOf(tier)
                attempt(withAudio, tier)
            }
        }

    @Test
    fun `a phone capped at 30 fps gets the next tier, song and all`() {
        assertTrue(export { withAudio, tier -> withAudio && tier.frameRate == 30 })
        assertEquals(listOf(true to 0, true to 1), tried)
    }

    @Test
    fun `it goes silent only after every tier failed with the song`() {
        assertTrue(export { withAudio, _ -> !withAudio })
        assertEquals(listOf(true to 0, true to 1, true to 2, false to 0), tried)
    }

    @Test
    fun `without the song only silent tiers are tried, and failing them all is a failure`() {
        assertFalse(export(hasAudio = false) { _, _ -> false })
        assertEquals(listOf(false to 0, false to 1, false to 2), tried)
    }

    @Test
    fun `running out of memory, or an encoder that won't start, moves on to a smaller video`() {
        assertTrue(
            export { _, tier ->
                when (tiers.indexOf(tier)) {
                    0 -> throw OutOfMemoryError("frame")
                    1 -> throw IllegalStateException("codec")
                    else -> true
                }
            },
        )
        assertEquals(listOf(true to 0, true to 1, true to 2), tried)
    }

    @Test
    fun `closing the sheet stops the export instead of starting the next one`() = runBlocking {
        lateinit var sheet: Job
        sheet = launch {
            firstTierToExport(tiers, hasAudio = true) { withAudio, tier ->
                tried += withAudio to tiers.indexOf(tier)
                // The encoder answers "failed" on its way out, as it may.
                sheet.cancel()
                false
            }
        }
        sheet.join()
        assertEquals(listOf(true to 0), tried)
    }

    @Test
    fun `a cancellation is passed on, not taken for a failed tier`() {
        assertThrows(CancellationException::class.java) { export { _, _ -> throw CancellationException("closed") } }
        assertEquals(listOf(true to 0), tried)
    }
}
