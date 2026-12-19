package com.music.bitchord.ui.components

import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.data.lyrics.GeminiClient
import com.music.bitchord.data.lyrics.LyricsTranslation
import com.music.bitchord.data.settings.AppSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiKeyCheckTest {
    private val validClaudeKey = "sk-ant-api03-" + "a".repeat(40)
    private val validGeminiKey = "AIzaSy" + "B".repeat(33)

    @After
    fun tearDown() {
        AppSettings.setAiProvider(AiProviderId.CLAUDE)
        AppSettings.setGeminiFreeTier(true)
        AppSettings.resetGeminiUsage()
        LyricsTranslation.claudeApiKey = ""
        GeminiClient.apiKey = ""
    }

    @Test
    fun `valid and invalid Gemini keys respect AIza prefix, ASCII and 30 to 128 length bounds`() {
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey(validGeminiKey))
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey(" $validGeminiKey\u200B\n"))
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey("AIza" + "1".repeat(26))) // exact 30
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey("AIza" + "1".repeat(124))) // exact 128

        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AIza" + "1".repeat(25))) // 29 (too short)
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AIza" + "1".repeat(125))) // 129 (too long)
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AIza" + "가".repeat(35))) // non-ASCII
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AIza" + "a".repeat(15) + " " + "b".repeat(20))) // inner space
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey(validClaudeKey))
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("not-a-key"))
    }

    @Test
    fun `cross-provider paste mistakes are detected specifically`() {
        assertEquals(ClaudeKeyCheck.Validation.VALID, ClaudeKeyCheck.validate(AiProviderId.CLAUDE, validClaudeKey))
        assertEquals(ClaudeKeyCheck.Validation.VALID, ClaudeKeyCheck.validate(AiProviderId.GEMINI, validGeminiKey))
        assertEquals(
            ClaudeKeyCheck.Validation.WRONG_PROVIDER_GEMINI,
            ClaudeKeyCheck.validate(AiProviderId.CLAUDE, validGeminiKey),
        )
        assertEquals(
            ClaudeKeyCheck.Validation.WRONG_PROVIDER_CLAUDE,
            ClaudeKeyCheck.validate(AiProviderId.GEMINI, validClaudeKey),
        )
        assertEquals(
            ClaudeKeyCheck.Validation.INVALID,
            ClaudeKeyCheck.validate(AiProviderId.GEMINI, "sk-proj-" + "a".repeat(40)),
        )
    }

    @Test
    fun `exportPrefs permanently excludes Claude and Gemini API keys`() {
        assertTrue(AppSettings.isSecretPrefKey(AppSettings.KEY_CLAUDE_API_KEY))
        assertTrue(AppSettings.isSecretPrefKey(AppSettings.KEY_GEMINI_API_KEY))

        val exported = AppSettings.filterExportablePrefs(
            mapOf(
                AppSettings.KEY_CLAUDE_API_KEY to validClaudeKey,
                AppSettings.KEY_GEMINI_API_KEY to validGeminiKey,
                "ko_ai_provider" to "gemini",
                "ko_gemini_model" to GeminiClient.GEMINI_FLASH,
                "ko_gemini_free_tier" to true,
            ),
        )
        assertFalse(exported.containsKey(AppSettings.KEY_CLAUDE_API_KEY))
        assertFalse(exported.containsKey(AppSettings.KEY_GEMINI_API_KEY))
        assertEquals("gemini", exported["ko_ai_provider"])
        assertEquals(GeminiClient.GEMINI_FLASH, exported["ko_gemini_model"])
    }

    @Test
    fun `Gemini free tier reports zero USD while counting daily requests, paid tier computes USD`() {
        AppSettings.resetGeminiUsage()
        AppSettings.setGeminiFreeTier(true)
        AppSettings.recordGeminiUsage(
            model = GeminiClient.GEMINI_FLASH,
            inputTokens = 10_000,
            outputTokens = 4_000,
            thoughtsTokens = 1_000,
            cachedTokens = 0,
            searches = 0,
        )
        assertEquals(1, AppSettings.geminiRequestsToday())
        assertEquals(0.0, AppSettings.geminiEstimatedUsdThisMonth(), 1e-9)
        assertEquals(0.0, AppSettings.geminiSpentTodayUsd(), 1e-9)

        AppSettings.setGeminiFreeTier(false)
        assertTrue(AppSettings.geminiEstimatedUsdThisMonth() > 0.0)
        AppSettings.recordGeminiUsage(
            model = GeminiClient.GEMINI_FLASH_LITE,
            inputTokens = 10_000,
            outputTokens = 2_000,
            thoughtsTokens = 0,
            cachedTokens = 0,
            searches = 1,
        )
        assertEquals(2, AppSettings.geminiRequestsToday())
        assertTrue(AppSettings.geminiSpentTodayUsd() > 0.0)
    }

    @Test
    fun `switching single-choice provider preserves both provider keys independently`() {
        LyricsTranslation.claudeApiKey = validClaudeKey
        GeminiClient.apiKey = validGeminiKey

        AppSettings.setAiProvider(AiProviderId.GEMINI)
        assertEquals(AiProviderId.GEMINI, LyricsTranslation.activeProvider)
        assertEquals(validClaudeKey, LyricsTranslation.claudeApiKey)
        assertEquals(validGeminiKey, GeminiClient.apiKey)

        AppSettings.setAiProvider(AiProviderId.CLAUDE)
        assertEquals(AiProviderId.CLAUDE, LyricsTranslation.activeProvider)
        assertEquals(validClaudeKey, LyricsTranslation.claudeApiKey)
        assertEquals(validGeminiKey, GeminiClient.apiKey)
    }

    @Test
    fun `GeminiKeyGuide has 3 steps pointing to Google AI Studio`() {
        assertEquals(3, GeminiKeyGuide.steps.size)
        assertEquals(listOf(GeminiKeyGuide.KEYS_URL), GeminiKeyGuide.steps.mapNotNull { it.actionUrl })
    }
}
