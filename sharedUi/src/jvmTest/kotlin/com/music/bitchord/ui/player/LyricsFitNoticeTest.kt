package com.music.bitchord.ui.player

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.lyrics.sync.LyricsFit
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.lyrics_fit_picked
import com.music.bitchord.sharedui.resources.lyrics_fit_untimed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which notice stands over the lyric sheet, read from the very lines it draws. */
class LyricsFitNoticeTest {

    private val lines = listOf(LyricLine(1_000L, "a"), LyricLine(300_000L, "b"))
    private val doubted = LyricsRepository.Result(LyricsSource.LRCLIB, lines, timingSuspect = true)

    @Test
    fun `doubtful lyrics say why they have no times, or that a picked source's may be off`() {
        assertEquals(Res.string.lyrics_fit_untimed, fitNoticeOf(LyricsFit.forDisplay(doubted).lines))
        assertEquals(Res.string.lyrics_fit_picked, fitNoticeOf(LyricsFit.asPicked(doubted).lines))
    }

    @Test
    fun `other lyrics have no notice`() {
        assertNull(fitNoticeOf(lines))
        assertNull(fitNoticeOf(LyricsFit.forDisplay(doubted.copy(timingSuspect = false)).lines))
    }
}
