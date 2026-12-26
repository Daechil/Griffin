package com.music.bitchord.ui.components

import android.content.SharedPreferences
import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.data.lyrics.GeminiClient
import com.music.bitchord.data.lyrics.LyricsTranslation
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.download.DownloadTranslations
import com.music.bitchord.download.TranslateAhead
import com.music.bitchord.download.TranslationStatus
import com.music.bitchord.lockscreen.AutoLyricsTranslation
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiKeyCheckTest {
    private val validClaudeKey = "sk-ant-api03-" + "a".repeat(40)
    private val validGeminiKey = "AIzaSy" + "B".repeat(33)
    private val validGeminiAuthKey = "AQ.Ab8RN6" + "C".repeat(44)

    @After
    fun tearDown() {
        AppSettings.setAiProvider(AiProviderId.CLAUDE)
        AppSettings.setGeminiModel(GeminiClient.DEFAULT_MODEL)
        AppSettings.setGeminiFreeTier(true)
        AppSettings.claudeMonthlyCap.value = 0.0
        AppSettings.claudeDailyCap.value = 0.0
        AppSettings.claudeTranslation.value = false
        AppSettings.geminiQuotaClock = Clock.systemUTC()
        AppSettings.resetGeminiUsage()
        LyricsTranslation.claudeApiKey = ""
        LyricsTranslation.claudeEnabled = false
        LyricsTranslation.clearClaudeKeyRejection()
        GeminiClient.apiKey = ""
        GeminiClient.clearKeyRejection()
    }

    @Test
    fun `P1-01 valid and invalid Gemini keys support both AIza and AQ auth key formats`() {
        // Legacy AIza format (30..128)
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey(validGeminiKey))
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey(" $validGeminiKey\u200B\n"))
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey("AIza" + "1".repeat(26))) // exact 30
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey("AIza" + "1".repeat(124))) // exact 128
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AIza" + "1".repeat(25))) // 29 (too short)
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AIza" + "1".repeat(125))) // 129 (too long)

        // New Google AI Studio AQ. auth key format (30..512)
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey(validGeminiAuthKey))
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey("\uFEFF$validGeminiAuthKey\u200B "))
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey("AQ." + "1".repeat(27))) // exact 30
        assertTrue(ClaudeKeyCheck.looksLikeGeminiKey("AQ." + "1".repeat(509))) // exact 512
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AQ." + "1".repeat(26))) // 29 (too short)
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AQ." + "1".repeat(510))) // 513 (too long)
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AQ" + "1".repeat(40))) // missing dot
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AQ." + "가".repeat(35))) // non-ASCII
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("AQ." + "a".repeat(15) + " " + "b".repeat(20))) // inner space

        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey(validClaudeKey))
        assertFalse(ClaudeKeyCheck.looksLikeGeminiKey("not-a-key"))
    }

    @Test
    fun `P1-01 cross-provider paste mistakes detect both AIza and AQ keys in Claude box`() {
        assertEquals(ClaudeKeyCheck.Validation.VALID, ClaudeKeyCheck.validate(AiProviderId.CLAUDE, validClaudeKey))
        assertEquals(ClaudeKeyCheck.Validation.VALID, ClaudeKeyCheck.validate(AiProviderId.GEMINI, validGeminiKey))
        assertEquals(ClaudeKeyCheck.Validation.VALID, ClaudeKeyCheck.validate(AiProviderId.GEMINI, validGeminiAuthKey))
        assertEquals(
            ClaudeKeyCheck.Validation.WRONG_PROVIDER_GEMINI,
            ClaudeKeyCheck.validate(AiProviderId.CLAUDE, validGeminiKey),
        )
        assertEquals(
            ClaudeKeyCheck.Validation.WRONG_PROVIDER_GEMINI,
            ClaudeKeyCheck.validate(AiProviderId.CLAUDE, validGeminiAuthKey),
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
    fun `P1-03 and P1-04 automatic downloads are deferred when batch is unavailable instead of flooding immediate queue`() {
        // Automatic downloads with batch unavailable (e.g. Gemini selected) -> DEFER_AUTO (never IMMEDIATE_QUEUE).
        assertEquals(
            DownloadTranslations.DownloadRoute.DEFER_AUTO,
            DownloadTranslations.routeDownload(keepEnabled = true, auto = true, batchSetting = true, batchAvailable = false),
        )
        assertEquals(
            DownloadTranslations.DownloadRoute.DEFER_AUTO,
            DownloadTranslations.routeDownload(keepEnabled = true, auto = true, batchSetting = false, batchAvailable = false),
        )
        // Automatic downloads with Claude Batch available -> BATCH_GATHER (subject to 30/day cap).
        assertEquals(
            DownloadTranslations.DownloadRoute.BATCH_GATHER,
            DownloadTranslations.routeDownload(keepEnabled = true, auto = true, batchSetting = false, batchAvailable = true),
        )
        // Manual downloads with Gemini (batch unavailable) -> IMMEDIATE_QUEUE.
        assertEquals(
            DownloadTranslations.DownloadRoute.IMMEDIATE_QUEUE,
            DownloadTranslations.routeDownload(keepEnabled = true, auto = false, batchSetting = true, batchAvailable = false),
        )
        // Feature off -> SKIP.
        assertEquals(
            DownloadTranslations.DownloadRoute.SKIP,
            DownloadTranslations.routeDownload(keepEnabled = false, auto = true, batchSetting = true, batchAvailable = true),
        )

        // TranslateAhead.available() is false whenever Gemini is active even if Claude key is usable.
        AppSettings.claudeTranslation.value = true
        LyricsTranslation.claudeApiKey = validClaudeKey
        AppSettings.setAiProvider(AiProviderId.CLAUDE)
        assertTrue(TranslateAhead.available())
        AppSettings.setAiProvider(AiProviderId.GEMINI)
        assertFalse(TranslateAhead.available())
    }

    @Test
    fun `P2-02 TranslationStatus and aheadPlan separate active provider cache from other provider archive`() {
        val geminiTranslation = LyricsTranslation.StoredAnswer(
            key = "k-gem",
            trackId = "t1",
            kind = LyricsTranslation.KIND_TRANSLATION,
            engine = "gemini",
            model = GeminiClient.GEMINI_35_FLASH_LITE,
            target = "ko",
            speech = LyricsTranslation.SPEECH_AUTO,
            mode = LyricsTranslation.MODE_NATURAL,
            at = 100L,
        )
        val geminiReading = LyricsTranslation.StoredAnswer(
            key = "k-gem-read",
            trackId = "t1",
            kind = LyricsTranslation.KIND_READING,
            engine = "gemini",
            model = GeminiClient.GEMINI_35_FLASH_LITE,
            target = "ko",
            at = 100L,
        )

        // Under Gemini + matching model -> State.GEMINI (covered = true, reading present).
        val asGemini = TranslationStatus.statusOf(
            "t1",
            listOf(geminiTranslation, geminiReading),
            "ko",
            provider = AiProviderId.GEMINI,
            geminiModel = GeminiClient.GEMINI_35_FLASH_LITE,
        )
        assertEquals(TranslationStatus.State.GEMINI, asGemini.state)
        assertTrue(asGemini.covered)
        assertEquals(geminiReading, asGemini.reading)

        // Under Gemini + different model -> CLAUDE_OTHER_STYLE (covered = false).
        val asOtherGeminiModel = TranslationStatus.statusOf(
            "t1",
            listOf(geminiTranslation, geminiReading),
            "ko",
            provider = AiProviderId.GEMINI,
            geminiModel = GeminiClient.GEMINI_FLASH_LITE,
        )
        assertEquals(TranslationStatus.State.CLAUDE_OTHER_STYLE, asOtherGeminiModel.state)
        assertFalse(asOtherGeminiModel.covered)
        assertNull(asOtherGeminiModel.reading)

        // Under Claude (and for Claude Batch planning) -> CLAUDE_OTHER_STYLE (covered = false, reading null).
        val asClaude = TranslationStatus.statusOf(
            "t1",
            listOf(geminiTranslation, geminiReading),
            "ko",
            provider = AiProviderId.CLAUDE,
        )
        assertEquals(TranslationStatus.State.CLAUDE_OTHER_STYLE, asClaude.state)
        assertFalse(asClaude.covered)
        assertNull(asClaude.reading)

        // Batch plan must count both translation and reading as needed (2 requests, not 0).
        val plan = aheadPlan(mapOf("t1" to asClaude), listOf("t1"), reading = true)
        assertEquals(1, plan.send)
        assertEquals(2, plan.requests)
        assertEquals(0, plan.already)
    }

    @Test
    fun `P2-05 and P2-06 free-tier usage never blocks paid caps, searches excluded from inputTokens, and model pricing is exact`() {
        AppSettings.resetGeminiUsage()
        AppSettings.claudeMonthlyCap.value = 0.05
        AppSettings.claudeDailyCap.value = 0.05

        // Record heavy free-tier usage first.
        AppSettings.setGeminiFreeTier(true)
        AppSettings.recordGeminiUsage(
            model = GeminiClient.GEMINI_35_FLASH_LITE,
            inputTokens = 500_000,
            outputTokens = 100_000,
            thoughtsTokens = 0,
            cachedTokens = 100_000,
            searches = 5,
            freeTier = true,
        )
        assertEquals(1, AppSettings.geminiRequestsToday())
        assertEquals(0.0, AppSettings.geminiEstimatedUsdThisMonth(), 1e-9)
        assertEquals(0.0, AppSettings.geminiSpentTodayUsd(), 1e-9)
        // Search count (5) and cached tokens must NOT be added into regular inputTokens!
        assertEquals(500_000L, AppSettings.geminiUsage.value.inputTokens)

        // Switching to paid tier must NOT immediately count past free-tier usage or trip the cap!
        AppSettings.setGeminiFreeTier(false)
        assertEquals(0.0, AppSettings.geminiEstimatedUsdThisMonth(), 1e-9)
        assertEquals(0.0, AppSettings.geminiSpentTodayUsd(), 1e-9)
        assertFalse(AppSettings.geminiOverBudget())
        assertFalse(AppSettings.geminiOverDailyBudget())

        // Exact pricing check: 2.5 Flash-Lite ($0.10/1M in, $0.40/1M out, $0.01/1M cached, $35/1k grounded prompt).
        AppSettings.recordGeminiUsage(
            model = GeminiClient.GEMINI_FLASH_LITE,
            inputTokens = 100_000, // $0.01
            outputTokens = 25_000, // $0.01
            thoughtsTokens = 0,
            cachedTokens = 100_000, // $0.001
            searches = 1, // $0.035
            freeTier = false,
        )
        val expected25Cost = 0.01 + 0.01 + 0.001 + 0.035 // $0.056
        assertEquals(expected25Cost, AppSettings.geminiEstimatedUsdThisMonth(), 1e-9)
        assertEquals(expected25Cost, AppSettings.geminiSpentTodayUsd(), 1e-9)
        assertEquals(100_000L, AppSettings.geminiPaidUsage.value.inputTokens) // search excluded
        assertTrue(AppSettings.geminiOverBudget())
        assertTrue(AppSettings.geminiOverDailyBudget())

        // Exact pricing check for 3.5 Flash-Lite search ($14/1k queries) & cached ($0.03/1M).
        val cost35 = AppSettings.geminiRequestCostUsd(
            model = GeminiClient.GEMINI_35_FLASH_LITE,
            inputTokens = 1_000_000, // $0.30
            billedOutputTokens = 1_000_000, // $2.50
            cachedTokens = 1_000_000, // $0.03
            searches = 1, // $0.014
        )
        assertEquals(2.844, cost35, 1e-9)
    }

    @Test
    fun `P2-07 Gemini free-tier RPD counter resets at Pacific Time midnight`() {
        AppSettings.resetGeminiUsage()
        // 2026-12-19 07:59:59 UTC == 2026-12-18 23:59:59 PST (America/Los_Angeles) == 16:59:59 KST
        AppSettings.geminiQuotaClock = Clock.fixed(Instant.parse("2026-12-19T07:59:59Z"), ZoneOffset.UTC)
        assertEquals("2026-12-18", AppSettings.geminiQuotaDay())
        AppSettings.recordGeminiUsage(GeminiClient.GEMINI_35_FLASH_LITE, 100, 50, 0, 0, 0, freeTier = true)
        assertEquals(1, AppSettings.geminiRequestsToday())

        // 1 second later: 2026-12-19 08:00:00 UTC == 2026-12-19 00:00:00 PST (midnight PT!) -> resets to 0.
        AppSettings.geminiQuotaClock = Clock.fixed(Instant.parse("2026-12-19T08:00:00Z"), ZoneOffset.UTC)
        assertEquals("2026-12-19", AppSettings.geminiQuotaDay())
        assertEquals(0, AppSettings.geminiRequestsToday())
    }

    @Test
    fun `P2-11 AutoLyricsTranslation dedupKey tracks provider and model and skips Claude batch wait on Gemini`() {
        val k1 = AutoLyricsTranslation.dedupKey("v1", "ko", AiProviderId.CLAUDE, LyricsTranslation.CLAUDE_HAIKU)
        val k2 = AutoLyricsTranslation.dedupKey("v1", "ko", AiProviderId.GEMINI, GeminiClient.GEMINI_35_FLASH_LITE)
        val k3 = AutoLyricsTranslation.dedupKey("v1", "ko", AiProviderId.GEMINI, GeminiClient.GEMINI_FLASH_LITE)
        assertNotEquals(k1, k2)
        assertNotEquals(k2, k3)

        assertTrue(AutoLyricsTranslation.shouldWaitForClaudeBatch(AiProviderId.CLAUDE, aiLive = true))
        assertFalse(AutoLyricsTranslation.shouldWaitForClaudeBatch(AiProviderId.GEMINI, aiLive = true))
    }

    @Test
    fun `P2-12 reconcileClaudeKeyStores keeps bitchord_secrets authoritative and prevents deleted key resurrection`() {
        val oldKey = "sk-ant-api03-" + "x".repeat(40)
        val newKey = "sk-ant-api03-" + "y".repeat(40)

        // Case 1: User deleted Claude key ("" in legacySecrets) while secureSecrets was closed and still holds oldKey.
        val legacyDeleted = FakeSharedPreferences(mutableMapOf(AppSettings.KEY_CLAUDE_API_KEY to ""))
        val secureStale = FakeSharedPreferences(mutableMapOf(AppSettings.KEY_CLAUDE_API_KEY to oldKey))
        val afterDelete = AppSettings.reconcileClaudeKeyStores(legacyDeleted, secureStale)
        assertEquals("", afterDelete)
        assertFalse(secureStale.contains(AppSettings.KEY_CLAUDE_API_KEY))

        // Case 2: User replaced Claude key with newKey in legacySecrets while secureSecrets still holds oldKey.
        val legacyReplaced = FakeSharedPreferences(mutableMapOf(AppSettings.KEY_CLAUDE_API_KEY to newKey))
        val secureOld = FakeSharedPreferences(mutableMapOf(AppSettings.KEY_CLAUDE_API_KEY to oldKey))
        val afterReplace = AppSettings.reconcileClaudeKeyStores(legacyReplaced, secureOld)
        assertEquals(newKey, afterReplace)
        assertFalse(secureOld.contains(AppSettings.KEY_CLAUDE_API_KEY))

        // Case 3: legacySecrets has no entry at all, secureSecrets has a key -> rescued once and removed from secure.
        val legacyEmpty = FakeSharedPreferences()
        val secureOnly = FakeSharedPreferences(mutableMapOf(AppSettings.KEY_CLAUDE_API_KEY to newKey))
        val afterRescue = AppSettings.reconcileClaudeKeyStores(legacyEmpty, secureOnly)
        assertEquals(newKey, afterRescue)
        assertEquals(newKey, legacyEmpty.getString(AppSettings.KEY_CLAUDE_API_KEY, ""))
        assertFalse(secureOnly.contains(AppSettings.KEY_CLAUDE_API_KEY))
    }

    @Test
    fun `exportPrefs permanently excludes Claude and Gemini API keys`() {
        assertTrue(AppSettings.isSecretPrefKey(AppSettings.KEY_CLAUDE_API_KEY))
        assertTrue(AppSettings.isSecretPrefKey(AppSettings.KEY_GEMINI_API_KEY))

        val exported = AppSettings.filterExportablePrefs(
            mapOf(
                AppSettings.KEY_CLAUDE_API_KEY to validClaudeKey,
                AppSettings.KEY_GEMINI_API_KEY to validGeminiAuthKey,
                "ko_ai_provider" to "gemini",
                "ko_gemini_model" to GeminiClient.GEMINI_35_FLASH_LITE,
                "ko_gemini_free_tier" to true,
            ),
        )
        assertFalse(exported.containsKey(AppSettings.KEY_CLAUDE_API_KEY))
        assertFalse(exported.containsKey(AppSettings.KEY_GEMINI_API_KEY))
        assertEquals("gemini", exported["ko_ai_provider"])
        assertEquals(GeminiClient.GEMINI_35_FLASH_LITE, exported["ko_gemini_model"])
    }

    @Test
    fun `switching single-choice provider preserves both provider keys independently`() {
        LyricsTranslation.claudeApiKey = validClaudeKey
        GeminiClient.apiKey = validGeminiAuthKey

        AppSettings.setAiProvider(AiProviderId.GEMINI)
        assertEquals(AiProviderId.GEMINI, LyricsTranslation.activeProvider)
        assertEquals(validClaudeKey, LyricsTranslation.claudeApiKey)
        assertEquals(validGeminiAuthKey, GeminiClient.apiKey)

        AppSettings.setAiProvider(AiProviderId.CLAUDE)
        assertEquals(AiProviderId.CLAUDE, LyricsTranslation.activeProvider)
        assertEquals(validClaudeKey, LyricsTranslation.claudeApiKey)
        assertEquals(validGeminiAuthKey, GeminiClient.apiKey)
    }

    @Test
    fun `GeminiKeyGuide has 3 steps pointing to Google AI Studio`() {
        assertEquals(3, GeminiKeyGuide.steps.size)
        assertEquals(listOf(GeminiKeyGuide.KEYS_URL), GeminiKeyGuide.steps.mapNotNull { it.actionUrl })
    }

    @Test
    fun `songBackgroundGeminiDetailRes shows free 3-5 unavailable notice only on free tier 3-5`() {
        assertEquals(
            com.music.bitchord.R.string.song_background_gemini_free35_unavailable,
            songBackgroundGeminiDetailRes(GeminiClient.GEMINI_35_FLASH_LITE, geminiFreeTier = true),
        )
        assertEquals(
            com.music.bitchord.R.string.song_background_gemini_free35_unavailable,
            songBackgroundGeminiDetailRes(GeminiClient.GEMINI_FLASH, geminiFreeTier = true),
        )
        assertEquals(
            com.music.bitchord.R.string.song_background_cost_gemini_paid,
            songBackgroundGeminiDetailRes(GeminiClient.GEMINI_35_FLASH_LITE, geminiFreeTier = false),
        )
        assertEquals(
            com.music.bitchord.R.string.song_background_cost_gemini_free,
            songBackgroundGeminiDetailRes(GeminiClient.GEMINI_FLASH_LITE, geminiFreeTier = true),
        )
        assertEquals(
            com.music.bitchord.R.string.song_background_cost_gemini_paid,
            songBackgroundGeminiDetailRes(GeminiClient.GEMINI_FLASH_LITE, geminiFreeTier = false),
        )
    }

    @Test
    fun `Gemini 4 cost uses list prices, 5 percent cached input and per-query search`() {
        fun cost(model: String, input: Long = 0, output: Long = 0, cached: Long = 0, searches: Int = 0) =
            AppSettings.geminiRequestCostUsd(model, input, output, cached, searches)
        val million = 1_000_000L

        assertEquals(1.50, cost("gemini-helium", input = million), 1e-9)
        assertEquals(7.50, cost("gemini-helium", output = million), 1e-9)
        assertEquals(0.075, cost("gemini-helium", cached = million), 1e-9)
        assertEquals(0.028, cost("gemini-helium", searches = 2), 1e-9)

        assertEquals(3.00, cost("gemini-4-neon", input = million), 1e-9)
        assertEquals(15.00, cost("gemini-4-neon", output = million), 1e-9)
        assertEquals(0.15, cost("gemini-4-neon", cached = million), 1e-9)
        assertEquals(0.028, cost("gemini-4-neon", searches = 2), 1e-9)

        // 3.5 and 2.5 keep their 10 percent cached price and search rates.
        assertEquals(0.03, cost("gemini-3.5-flash-lite", cached = million), 1e-9)
        assertEquals(0.01, cost("gemini-2.5-flash-lite", cached = million), 1e-9)
        assertEquals(0.014, cost("gemini-3.5-flash-lite", searches = 1), 1e-9)
        assertEquals(0.035, cost("gemini-2.5-flash-lite", searches = 1), 1e-9)
    }

    @Test
    fun `Gemini 4 usage bills thoughts as output and adds up the same today and this month`() {
        AppSettings.resetGeminiUsage()
        AppSettings.setGeminiFreeTier(false)
        AppSettings.recordGeminiUsage("gemini-4-neon", 100_000, 10_000, 10_000, 200_000, 3, freeTier = false)
        // $0.30 input + $0.30 output and thoughts + $0.03 cached + $0.042 searches
        assertEquals(0.672, AppSettings.geminiSpentTodayUsd(), 1e-9)
        assertEquals(0.672, AppSettings.geminiEstimatedUsdThisMonth(), 1e-9)
        assertEquals(100_000L, AppSettings.geminiPaidUsage.value.inputTokens)

        // The free tier covers Helium: counted as a request, never as money.
        AppSettings.recordGeminiUsage("gemini-helium", 100_000, 10_000, 0, 0, 0, freeTier = true)
        assertEquals(0.672, AppSettings.geminiPaidUsdThisMonth(), 1e-9)
        assertEquals(2, AppSettings.geminiRequestsToday())
    }

    @Test
    fun `free tier and paid-only Neon can never be set together`() {
        fun state() = Triple(AppSettings.geminiModel.value, LyricsTranslation.geminiModel, AppSettings.geminiFreeTier.value)

        // Picking Neon on the free tier leaves the current choice alone.
        AppSettings.setGeminiFreeTier(true)
        AppSettings.setGeminiModel("gemini-2.5-flash-lite")
        AppSettings.setGeminiModel("gemini-4-neon")
        assertEquals(Triple("gemini-2.5-flash-lite", "gemini-2.5-flash-lite", true), state())

        // On the paid tier it can be picked.
        AppSettings.setGeminiFreeTier(false)
        AppSettings.setGeminiModel("gemini-4-neon")
        assertEquals(Triple("gemini-4-neon", "gemini-4-neon", false), state())

        // Going back to the free tier moves Neon to the default model, and it does not come back by itself.
        AppSettings.setGeminiFreeTier(true)
        assertEquals(Triple("gemini-3.5-flash-lite", "gemini-3.5-flash-lite", true), state())
        AppSettings.setGeminiFreeTier(false)
        assertEquals(Triple("gemini-3.5-flash-lite", "gemini-3.5-flash-lite", false), state())

        // Helium works on both tiers.
        AppSettings.setGeminiModel("gemini-helium")
        AppSettings.setGeminiFreeTier(true)
        assertEquals(Triple("gemini-helium", "gemini-helium", true), state())
    }

    @Test
    fun `saved or imported settings load into a valid Gemini tier and model`() {
        fun loaded(vararg saved: Pair<String, Any?>): Pair<String, String?> {
            val prefs = FakeSharedPreferences(mutableMapOf(*saved))
            AppSettings.attachPrefsForTest(prefs, FakeSharedPreferences())
            assertEquals(AppSettings.geminiModel.value, LyricsTranslation.geminiModel)
            return AppSettings.geminiModel.value to prefs.getString("ko_gemini_model", null)
        }
        val default = "gemini-3.5-flash-lite"
        assertEquals(default to null, loaded())
        assertEquals("gemini-4-neon" to "gemini-4-neon", loaded("ko_gemini_model" to "gemini-4-neon", "ko_gemini_free_tier" to false))
        assertEquals(default to default, loaded("ko_gemini_model" to "gemini-4-neon", "ko_gemini_free_tier" to true))
        // No saved tier means the free tier.
        assertEquals(default to default, loaded("ko_gemini_model" to "gemini-4-neon"))
        assertEquals("gemini-helium" to "gemini-helium", loaded("ko_gemini_model" to "gemini-helium"))
        assertEquals(default to default, loaded("ko_gemini_model" to "gemini-2.5-flash", "ko_gemini_free_tier" to false))
    }

    @Test
    fun `every selectable Gemini model has its own label and description, and Helium search follows the tier`() {
        val models = GeminiClient.ALLOWED_MODELS
        assertTrue(models.containsAll(listOf("gemini-helium", "gemini-4-neon")))
        assertEquals(models.size, models.map { com.music.bitchord.ui.screens.geminiModelLabelRes(it) }.toSet().size)
        assertEquals(models.size, models.map { com.music.bitchord.ui.screens.geminiModelDetailRes(it) }.toSet().size)

        assertEquals(
            com.music.bitchord.R.string.song_background_gemini_free35_unavailable,
            songBackgroundGeminiDetailRes("gemini-helium", geminiFreeTier = true),
        )
        assertEquals(
            com.music.bitchord.R.string.song_background_cost_gemini_paid,
            songBackgroundGeminiDetailRes("gemini-helium", geminiFreeTier = false),
        )
    }

    private class FakeSharedPreferences(
        private val map: MutableMap<String, Any?> = LinkedHashMap(),
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? =
            if (map.containsKey(key)) map[key] as? String else defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removed = LinkedHashSet<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) { removed += key; pending.remove(key) } }
            override fun clear() = apply { clearAll = true; pending.clear(); removed.clear() }
            override fun commit(): Boolean {
                if (clearAll) map.clear()
                removed.forEach { map.remove(it) }
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                return true
            }
            override fun apply() {
                commit()
            }
        }
    }
}
