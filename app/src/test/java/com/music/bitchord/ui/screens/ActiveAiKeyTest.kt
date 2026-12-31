package com.music.bitchord.ui.screens

import com.music.bitchord.data.lyrics.AiProviderId
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Spotify 곡 찾기에 AI 쓰기" and "라디오 곡 자동 정리" are listed only while [activeAiKey] is not blank. */
class ActiveAiKeyTest {
    private fun rowsShown(provider: AiProviderId, claude: Boolean, gemini: Boolean): Boolean =
        activeAiKey(provider, if (claude) "claude-key" else "", if (gemini) "gemini-key" else "").isNotBlank()

    @Test
    fun `no key hides the rows whichever AI is chosen`() {
        assertEquals(false, rowsShown(AiProviderId.CLAUDE, claude = false, gemini = false))
        assertEquals(false, rowsShown(AiProviderId.GEMINI, claude = false, gemini = false))
    }

    @Test
    fun `a Claude key alone shows the rows only while Claude is chosen`() {
        assertEquals(true, rowsShown(AiProviderId.CLAUDE, claude = true, gemini = false))
        assertEquals(false, rowsShown(AiProviderId.GEMINI, claude = true, gemini = false))
    }

    @Test
    fun `a Gemini key alone shows the rows only while Gemini is chosen`() {
        assertEquals(false, rowsShown(AiProviderId.CLAUDE, claude = false, gemini = true))
        assertEquals(true, rowsShown(AiProviderId.GEMINI, claude = false, gemini = true))
    }

    @Test
    fun `both keys show the rows whichever AI is chosen`() {
        assertEquals(true, rowsShown(AiProviderId.CLAUDE, claude = true, gemini = true))
        assertEquals(true, rowsShown(AiProviderId.GEMINI, claude = true, gemini = true))
    }
}
