package com.music.bitchord

import android.content.SharedPreferences
import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.data.lyrics.LyricsTranslation
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.download.TranslateAhead
import com.music.bitchord.download.TranslationStatus
import com.music.bitchord.ui.screens.claudeModelDetailRes
import com.music.bitchord.ui.screens.claudeModelLabelRes
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeSonnet56AppTest {
    @After
    fun tearDown() {
        AppSettings.attachPrefsForTest(FakeSharedPreferences(), FakeSharedPreferences())
        AppSettings.setClaudeModel(LyricsTranslation.CLAUDE_HAIKU)
        AppSettings.setTranslateAheadChoice(LyricsTranslation.CLAUDE_HAIKU, false)
    }

    @Test
    fun `stored claude-sonnet-5-5 loads into memory as 5-6 without rewriting prefs until user saves`() {
        val prefs = FakeSharedPreferences(
            mutableMapOf(
                "claude_model" to "claude-sonnet-5-5",
                "ko_translate_ahead_model" to "claude-sonnet-5-5",
            ),
        )
        // Real load path: reload() -> readAll()
        AppSettings.attachPrefsForTest(prefs, FakeSharedPreferences())
        assertEquals("claude-sonnet-5-6", AppSettings.claudeModel.value)
        assertEquals("claude-sonnet-5-6", LyricsTranslation.claudeModel)
        assertEquals("claude-sonnet-5-6", AppSettings.translateAheadModel.value)
        // Stored prefs must NOT be rewritten on load (keeps downgrade compatibility)
        assertEquals("claude-sonnet-5-5", prefs.getString("claude_model", null))
        assertEquals("claude-sonnet-5-5", prefs.getString("ko_translate_ahead_model", null))

        // Real importPrefs() -> reload() -> readAll() path also keeps stored 5-5 untouched
        AppSettings.importPrefs(
            mapOf(
                "claude_model" to "claude-sonnet-5-5",
                "ko_translate_ahead_model" to "claude-sonnet-5-5",
            ),
        )
        assertEquals("claude-sonnet-5-6", AppSettings.claudeModel.value)
        assertEquals("claude-sonnet-5-6", LyricsTranslation.claudeModel)
        assertEquals("claude-sonnet-5-6", AppSettings.translateAheadModel.value)
        assertEquals("claude-sonnet-5-5", prefs.getString("claude_model", null))
        assertEquals("claude-sonnet-5-5", prefs.getString("ko_translate_ahead_model", null))

        // Choosing Sonnet in the app writes claude-sonnet-5-6
        AppSettings.setClaudeModel(LyricsTranslation.CLAUDE_SONNET)
        assertEquals("claude-sonnet-5-6", AppSettings.claudeModel.value)
        assertEquals("claude-sonnet-5-6", LyricsTranslation.claudeModel)
        assertEquals("claude-sonnet-5-6", prefs.getString("claude_model", null))

        AppSettings.setTranslateAheadChoice(LyricsTranslation.CLAUDE_SONNET, reading = true)
        assertEquals("claude-sonnet-5-6", AppSettings.translateAheadModel.value)
        assertEquals("claude-sonnet-5-6", prefs.getString("ko_translate_ahead_model", null))
    }

    @Test
    fun `pricing and month usage total stay identical for past claude-sonnet-5-5 and new claude-sonnet-5-6 records`() {
        val legacy = LyricsTranslation.CLAUDE_SONNET_LEGACY
        val current = LyricsTranslation.CLAUDE_SONNET

        // Direct, batch, cache_read, cache_write, and combined batch+cache suffixes
        val suffixes = listOf(
            "",
            LyricsTranslation.BATCH_MODEL_SUFFIX,
            LyricsTranslation.CACHE_READ_SUFFIX,
            LyricsTranslation.CACHE_WRITE_SUFFIX,
            LyricsTranslation.CACHE_READ_SUFFIX + LyricsTranslation.BATCH_MODEL_SUFFIX,
            LyricsTranslation.CACHE_WRITE_SUFFIX + LyricsTranslation.BATCH_MODEL_SUFFIX,
        )
        for (suffix in suffixes) {
            val oldRate = AppSettings.claudePricePerMillion(legacy + suffix)
            val newRate = AppSettings.claudePricePerMillion(current + suffix)
            assertEquals("input rate mismatch for suffix '$suffix'", newRate.first, oldRate.first, 1e-9)
            assertEquals("output rate mismatch for suffix '$suffix'", newRate.second, oldRate.second, 1e-9)
        }

        // Exact price assertions: $2/$10, cache_read $0.10, cache_write $2.50, batch half
        assertEquals(2.0 to 10.0, AppSettings.claudePricePerMillion(legacy))
        assertEquals(1.0 to 5.0, AppSettings.claudePricePerMillion("$legacy:batch"))
        assertEquals(0.10, AppSettings.claudePricePerMillion("$legacy:cache_read").first, 1e-9)
        assertEquals(2.50, AppSettings.claudePricePerMillion("$legacy:cache_write").first, 1e-9)
        assertEquals(0.05, AppSettings.claudePricePerMillion("$legacy:cache_read:batch").first, 1e-9)
        assertEquals(1.25, AppSettings.claudePricePerMillion("$legacy:cache_write:batch").first, 1e-9)

        // Month total with mixed 5.5 + 5.6 + Haiku records
        val inputByModel = mapOf(
            legacy to 100_000L, // $0.20
            "$legacy:batch" to 200_000L, // $0.20
            "$legacy:cache_read" to 1_000_000L, // $0.10
            "$legacy:cache_write" to 200_000L, // $0.50
            current to 100_000L, // $0.20
            LyricsTranslation.CLAUDE_HAIKU to 1_000_000L, // $0.10
        )
        val outputByModel = mapOf(
            legacy to 50_000L, // $0.50
            "$legacy:batch" to 100_000L, // $0.50
            current to 50_000L, // $0.50
        )
        val usage = AppSettings.ClaudeUsage(month = "2026-12", inputByModel = inputByModel, outputByModel = outputByModel)
        // Sonnet 5.5: 0.20 + 0.20 + 0.10 + 0.50 + 0.50 + 0.50 = $2.00; Sonnet 5.6: 0.20 + 0.50 = $0.70; Haiku: $0.10 -> Total $2.80
        assertEquals(2.80, usage.estimatedUsd(), 1e-9)
        // inputTokens counts base + batch base, excludes cache_read / cache_write (100k + 200k + 100k + 1M = 1.4M)
        assertEquals(1_400_000L, usage.inputTokens)

        val monthUsage = AppSettings.MonthUsage("2026-12", inputByModel, outputByModel)
        assertEquals(2.80, monthUsage.usd(), 1e-9)
        // Sonnet share includes both 5.5 and 5.6 ($2.70 / $2.80)
        assertEquals(2.70 / 2.80, monthUsage.sonnetShare(), 1e-9)
    }

    @Test
    fun `TranslateAhead migrates unsent preparing 5-5 job to 5-6 while keeping waiting 5-5 batch pricing and identity`() {
        val preparingJob = TranslateAhead.Job(
            id = "prep1",
            title = "Playlist",
            createdAt = 1L,
            model = "claude-sonnet-5-5",
            reading = false,
            state = TranslateAhead.State.PREPARING,
        )
        assertEquals("claude-sonnet-5-6", TranslateAhead.migrated(preparingJob).model)

        val waitingJob = TranslateAhead.Job(
            id = "wait1",
            title = "Old Batch",
            createdAt = 1L,
            model = "claude-sonnet-5-5",
            reading = false,
            state = TranslateAhead.State.WAITING,
            chunks = listOf(TranslateAhead.Chunk(index = 0, batchId = "batch_old_55")),
            inputTokens = 1_000_000L,
            outputTokens = 100_000L,
        )
        val migratedWaiting = TranslateAhead.migrated(waitingJob)
        assertEquals("claude-sonnet-5-5", migratedWaiting.model)
        // Batch half price: $1/1M in + $5/1M out -> $1.00 + $0.50 = $1.50
        assertEquals(1.50, migratedWaiting.costUsd(), 1e-9)
        assertEquals(
            TranslateAhead.estimateFuriganaUsd(3, "claude-sonnet-5-6"),
            TranslateAhead.estimateFuriganaUsd(3, "claude-sonnet-5-5"),
            1e-9,
        )
    }

    @Test
    fun `TranslationStatus treats stored Sonnet 5-5 answers as valid covered Claude translations`() {
        val legacyAnswer = LyricsTranslation.StoredAnswer(
            key = "abc",
            trackId = "v1",
            kind = LyricsTranslation.KIND_TRANSLATION,
            engine = "claude",
            model = "claude-sonnet-5-5",
            target = "ko",
            speech = LyricsTranslation.SPEECH_AUTO,
            mode = LyricsTranslation.MODE_NATURAL,
            kept = true,
            at = 100L,
        )
        val status = TranslationStatus.statusOf(
            videoId = "v1",
            answers = listOf(legacyAnswer),
            target = "ko",
            provider = AiProviderId.CLAUDE,
        )
        assertEquals(TranslationStatus.State.CLAUDE, status.state)
        assertTrue(status.covered)
        assertEquals("claude-sonnet-5-5", status.translation?.model)
    }

    @Test
    fun `UI label helpers and ko and en string resources show Sonnet 5-6`() {
        assertEquals(R.string.claude_model_sonnet, claudeModelLabelRes("claude-sonnet-5-6"))
        assertEquals(R.string.claude_model_sonnet, claudeModelLabelRes("claude-sonnet-5-5"))
        assertEquals(R.string.claude_model_sonnet_detail, claudeModelDetailRes("claude-sonnet-5-6"))
        assertEquals(R.string.claude_model_sonnet_detail, claudeModelDetailRes("claude-sonnet-5-5"))
        assertEquals(R.string.claude_model_haiku, claudeModelLabelRes("claude-haiku-5-5"))

        val koStrings = File("src/main/res/values-ko/strings_ko.xml").readText()
        val enStrings = File("src/main/res/values/strings_ko.xml").readText()
        assertTrue(koStrings.contains("""<string name="claude_model_sonnet">Sonnet 5.6</string>"""))
        assertTrue(enStrings.contains("""<string name="claude_model_sonnet">Sonnet 5.6</string>"""))
        assertTrue(koStrings.contains("""<string name="claude_stop_schema_enforcement_failed">"""))
        assertTrue(enStrings.contains("""<string name="claude_stop_schema_enforcement_failed">"""))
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
