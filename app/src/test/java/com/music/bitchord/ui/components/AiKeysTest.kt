package com.music.bitchord.ui.components

import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.data.lyrics.AiProviderId.CLAUDE
import com.music.bitchord.data.lyrics.AiProviderId.GEMINI
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.testing.MapPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** KO: choosing an AI in the guide: what a saved key changes, and that nothing else does. */
class AiKeysTest {
    // Made-up keys of the right shape.
    private val claudeKey = "sk-ant-" + "a".repeat(40)
    private val geminiKey = "AIza" + "b".repeat(35)

    private val settings = MapPreferences()
    private val secrets = MapPreferences()
    private val secure = MapPreferences()

    @Before
    fun fresh() = AppSettings.attachPrefsForTest(settings, secrets, secure)

    @After
    fun tidy() {
        AppSettings.setClaudeApiKey("")
        AppSettings.setGeminiApiKey("")
        AppSettings.attachPrefsForTest(MapPreferences(), MapPreferences(), null)
    }

    private fun state() = listOf(
        AppSettings.aiProvider.value, AppSettings.claudeTranslation.value, AppSettings.geminiFreeTier.value,
        AppSettings.claudeApiKey.value, AppSettings.geminiApiKey.value,
    )

    @Test
    fun `a Claude key also makes Claude the AI in use, and turns AI on`() {
        AppSettings.setAiProvider(GEMINI)
        assertEquals(AiKeySave.SAVED, saveAiKey(CLAUDE, " $claudeKey\n", freeTier = true))
        assertEquals(listOf(CLAUDE, true, true, claudeKey, ""), state())
    }

    @Test
    fun `a Gemini key is kept with free or paid as chosen`() {
        assertEquals(AiKeySave.SAVED, saveAiKey(GEMINI, geminiKey, freeTier = false))
        assertEquals(listOf(GEMINI, true, false, "", geminiKey), state())
        assertEquals(AiKeySave.SAVED, saveAiKey(GEMINI, geminiKey, freeTier = true))
        assertTrue(AppSettings.geminiFreeTier.value)
        // Only in the encrypted store, never beside the settings.
        assertTrue(settings.map.values.none { it == geminiKey } && secrets.map.values.none { it == geminiKey })
    }

    @Test
    fun `saving one AI's key leaves the other's alone`() {
        saveAiKey(GEMINI, geminiKey, freeTier = true)
        saveAiKey(CLAUDE, claudeKey, freeTier = false)
        assertEquals(listOf(CLAUDE, true, true, claudeKey, geminiKey), state())
    }

    @Test
    fun `a key that cannot be used changes nothing`() {
        val before = state()
        assertEquals(AiKeySave.FORMAT, saveAiKey(CLAUDE, "hello", freeTier = false))
        assertEquals(AiKeySave.FORMAT, saveAiKey(GEMINI, "AIza-short", freeTier = false))
        assertEquals(AiKeySave.OTHER_AI, saveAiKey(CLAUDE, geminiKey, freeTier = false))
        assertEquals(AiKeySave.OTHER_AI, saveAiKey(GEMINI, claudeKey, freeTier = false))
        assertEquals(before, state())
    }

    @Test
    fun `with no secure storage a Gemini key is refused and every setting stays`() {
        AppSettings.attachPrefsForTest(settings, secrets, null)
        val before = state()
        assertEquals(AiKeySave.STORAGE, saveAiKey(GEMINI, geminiKey, freeTier = false))
        assertEquals(before, state())
    }

    @Test
    fun `deleting the key in use turns AI off, the other one's does not`() {
        saveAiKey(GEMINI, geminiKey, freeTier = true)
        saveAiKey(CLAUDE, claudeKey, freeTier = true)
        removeAiKey(GEMINI)
        assertEquals(listOf(CLAUDE, true, true, claudeKey, ""), state())
        removeAiKey(CLAUDE)
        assertEquals(listOf(CLAUDE, false, true, "", ""), state())
    }

    @Test
    fun `a saved key ends the word about choosing an AI`() {
        AppSettings.setGuideAiUnset(true)
        saveAiKey(CLAUDE, claudeKey, freeTier = true)
        assertFalse(AppSettings.guideAiUnset.value)
    }

    @Test
    fun `the card that is open first is the one with a key`() {
        fun open(active: AiProviderId, claude: Boolean, gemini: Boolean) = firstOpenCard(active, hasClaude = claude, hasGemini = gemini)
        assertNull(open(CLAUDE, claude = false, gemini = false))
        assertEquals(GEMINI, open(CLAUDE, claude = false, gemini = true))
        assertEquals(CLAUDE, open(GEMINI, claude = true, gemini = false))
        assertEquals(GEMINI, open(GEMINI, claude = true, gemini = true))
        assertEquals(CLAUDE, open(CLAUDE, claude = true, gemini = true))
    }
}
