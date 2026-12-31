package com.music.bitchord.download

import android.content.SharedPreferences
import com.music.bitchord.data.lyrics.GeminiClient
import com.music.bitchord.data.lyrics.LyricsTranslation
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.download.ClaudeBudget.Alert
import com.music.bitchord.download.ClaudeBudget.Payer
import java.time.LocalDate
import java.time.YearMonth
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ClaudeBudgetTest {
    private val prefs = FakeSharedPreferences()

    @Before
    fun setUp() = reset()

    @After
    fun tearDown() = reset()

    private fun reset() {
        AppSettings.setGeminiFreeTier(true)
        AppSettings.resetGeminiUsage()
        AppSettings.claudeUsage.value = AppSettings.ClaudeUsage()
        AppSettings.claudeToday.value = AppSettings.DayUsage()
        AppSettings.claudeMonthlyCap.value = 0.0
        AppSettings.claudeDailyCap.value = 0.0
        AppSettings.claudeCapWarnPercent.value = 80
    }

    private fun check(): List<Alert> = buildList { ClaudeBudget.check(prefs) { add(it) } }

    /** What was said, without the amounts: the payer and the level, null for the day's limit. */
    private fun said(): List<Pair<Payer, Int?>> = check().map { it.payer to it.level }

    /** Gemini 3.5 Flash-Lite input is $0.30 a million tokens. */
    private fun spendGemini(usd: Double, freeTier: Boolean = AppSettings.geminiFreeTier.value) =
        AppSettings.recordGeminiUsage(
            model = GeminiClient.GEMINI_35_FLASH_LITE,
            inputTokens = Math.round(usd / 0.30 * 1_000_000),
            outputTokens = 0,
            thoughtsTokens = 0,
            cachedTokens = 0,
            searches = 0,
            freeTier = freeTier,
        )

    /** Haiku input is $0.10 a million tokens. */
    private fun claudeSpent(month: Double, today: Double = 0.0) {
        AppSettings.claudeUsage.value = AppSettings.ClaudeUsage(
            inputByModel = mapOf(LyricsTranslation.CLAUDE_HAIKU to Math.round(month / 0.10 * 1_000_000)),
        )
        AppSettings.claudeToday.value = AppSettings.DayUsage(LocalDate.now().toString(), today)
    }

    @Test
    fun `paid Gemini reaching the warning share is told once`() {
        AppSettings.setGeminiFreeTier(false)
        AppSettings.claudeMonthlyCap.value = 1.0
        spendGemini(0.75)
        assertEquals(emptyList<Alert>(), check())

        spendGemini(0.06)
        val alert = check().single()
        assertEquals(Payer.GEMINI, alert.payer)
        assertEquals(80, alert.level)
        assertEquals(1.0, alert.cap, 1e-9)
        assertEquals(0.81, alert.spent, 1e-6)

        spendGemini(0.06)
        assertEquals(emptyList<Alert>(), check())
    }

    @Test
    fun `paid Gemini reaching the monthly limit is told once, after the warning`() {
        AppSettings.setGeminiFreeTier(false)
        AppSettings.claudeMonthlyCap.value = 1.0
        spendGemini(0.90)
        assertEquals(listOf(Payer.GEMINI to 80), said())

        spendGemini(0.20)
        assertTrue(AppSettings.geminiOverBudget())
        assertEquals(listOf(Payer.GEMINI to 100), said())
        spendGemini(0.20)
        assertEquals(emptyList<Alert>(), check())
    }

    @Test
    fun `paid Gemini reaching the daily limit is told once that day`() {
        AppSettings.setGeminiFreeTier(false)
        AppSettings.claudeDailyCap.value = 0.5
        spendGemini(0.4)
        assertEquals(emptyList<Alert>(), check())

        spendGemini(0.2)
        assertTrue(AppSettings.geminiOverDailyBudget())
        val alert = check().single()
        assertEquals(Payer.GEMINI to null, alert.payer to alert.level)
        assertEquals(0.5, alert.cap, 1e-9)
        assertEquals(emptyList<Alert>(), check())

        // Told yesterday: today is another day.
        prefs.edit().putString(Payer.GEMINI.dayWarnedKey, LocalDate.now().minusDays(1).toString()).apply()
        assertEquals(listOf(Payer.GEMINI to null), said())
    }

    @Test
    fun `the free tier is never told of, not even with paid spending from before`() {
        AppSettings.claudeMonthlyCap.value = 0.01
        AppSettings.claudeDailyCap.value = 0.01
        spendGemini(5.0, freeTier = true)
        assertEquals(emptyList<Alert>(), check())

        spendGemini(5.0, freeTier = false)
        assertEquals(emptyList<Alert>(), check())
        assertTrue(prefs.all.none { (key, value) -> key.startsWith("gemini_") && value == 100 })
    }

    @Test
    fun `only what was spent after leaving the free tier counts that month`() {
        AppSettings.claudeMonthlyCap.value = 1.0
        AppSettings.claudeDailyCap.value = 1.0
        spendGemini(5.0)
        AppSettings.setGeminiFreeTier(false)
        assertEquals(emptyList<Alert>(), check())

        spendGemini(0.85)
        assertEquals(listOf(Payer.GEMINI to 80), said())
        spendGemini(0.20)
        assertEquals(listOf(Payer.GEMINI to 100, Payer.GEMINI to null), said())
    }

    @Test
    fun `a trip through the free tier does not repeat what was told`() {
        AppSettings.setGeminiFreeTier(false)
        AppSettings.claudeMonthlyCap.value = 1.0
        AppSettings.claudeDailyCap.value = 1.0
        spendGemini(1.2)
        assertEquals(listOf(Payer.GEMINI to 100, Payer.GEMINI to null), said())

        AppSettings.setGeminiFreeTier(true)
        assertEquals(emptyList<Alert>(), check())
        AppSettings.setGeminiFreeTier(false)
        assertEquals(emptyList<Alert>(), check())
    }

    @Test
    fun `a new month or another limit is told anew`() {
        AppSettings.setGeminiFreeTier(false)
        AppSettings.claudeMonthlyCap.value = 1.0
        prefs.edit()
            .putString(Payer.GEMINI.warnedForKey, "${YearMonth.now().minusMonths(1)}|1.0")
            .putInt(Payer.GEMINI.warnedLevelKey, 100)
            .apply()
        spendGemini(1.7)
        assertEquals(listOf(Payer.GEMINI to 100), said())

        AppSettings.claudeMonthlyCap.value = 2.0
        assertEquals(listOf(Payer.GEMINI to 80), said())
    }

    @Test
    fun `each AI is held to the limit by itself, never by the two together`() {
        AppSettings.setGeminiFreeTier(false)
        AppSettings.claudeMonthlyCap.value = 1.0
        AppSettings.claudeDailyCap.value = 1.0
        claudeSpent(month = 0.6, today = 0.6)
        spendGemini(0.6)
        assertEquals(emptyList<Alert>(), check())
    }

    @Test
    fun `what was told of Claude leaves Gemini to be told, and the other way round`() {
        AppSettings.setGeminiFreeTier(false)
        AppSettings.claudeMonthlyCap.value = 1.0
        AppSettings.claudeDailyCap.value = 1.0
        claudeSpent(month = 1.1, today = 1.1)
        assertEquals(listOf(Payer.CLAUDE to 100, Payer.CLAUDE to null), said())
        spendGemini(1.1)
        assertEquals(listOf(Payer.GEMINI to 100, Payer.GEMINI to null), said())
        assertEquals(emptyList<Alert>(), check())

        val other = FakeSharedPreferences()
        claudeSpent(month = 0.0)
        ClaudeBudget.check(other) {}
        claudeSpent(month = 1.1, today = 1.1)
        assertEquals(
            listOf(Payer.CLAUDE to 100, Payer.CLAUDE to null),
            buildList { ClaudeBudget.check(other) { add(it.payer to it.level) } },
        )
    }

    /** The key names are written out: they are what the version before saved on phones. */
    @Test
    fun `Claude alerts sent before the update are not sent again`() {
        AppSettings.claudeMonthlyCap.value = 1.0
        AppSettings.claudeDailyCap.value = 0.5
        claudeSpent(month = 1.1, today = 0.6)
        prefs.edit()
            .putString("warned_for", "${YearMonth.now()}|1.0")
            .putInt("warned_level", 100)
            .putString("day_warned", LocalDate.now().toString())
            .apply()
        assertEquals(emptyList<Alert>(), check())
    }

    @Test
    fun `Claude is still told of the warning, the month and the day`() {
        AppSettings.claudeMonthlyCap.value = 1.0
        AppSettings.claudeDailyCap.value = 0.5
        claudeSpent(month = 0.85)
        assertEquals(listOf(Payer.CLAUDE to 80), said())
        claudeSpent(month = 1.1, today = 0.6)
        assertEquals(listOf(Payer.CLAUDE to 100, Payer.CLAUDE to null), said())
        assertEquals(emptyList<Alert>(), check())
    }

    @Test
    fun `the two never share a notification or a saved mark`() {
        assertEquals(4, Payer.entries.flatMap { listOf(it.monthId, it.dayId) }.toSet().size)
        assertEquals(6, Payer.entries.flatMap { listOf(it.warnedForKey, it.warnedLevelKey, it.dayWarnedKey) }.toSet().size)
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { map.keys.forEach { pending[it] = null } }
            override fun commit(): Boolean {
                pending.forEach { (key, value) -> if (value == null) map.remove(key) else map[key] = value }
                return true
            }
            override fun apply() {
                commit()
            }
        }
    }
}
