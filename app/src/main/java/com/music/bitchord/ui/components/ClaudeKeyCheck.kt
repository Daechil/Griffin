package com.music.bitchord.ui.components

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.data.lyrics.GeminiClient
import com.music.bitchord.data.lyrics.LyricsTranslation

/**
 * KO: API key validation and one-shot rejection/model-gone notices for both
 * Claude and Gemini. Keys are checked locally before anything is sent, and
 * cross-provider paste mistakes (e.g. a Gemini `AIza...` key pasted into the
 * Claude box, or vice versa) are flagged specifically.
 */
internal object ClaudeKeyCheck {
    private const val PREFS = "ko_claude_key_notice"
    private const val TOLD = "rejected_told"
    private const val MODEL_TOLD = "model_gone_told"
    private const val GEMINI_TOLD = "gemini_rejected_told"
    private const val GEMINI_MODEL_TOLD = "gemini_model_gone_told"

    private val PASTE_NOISE = setOf('\u200B', '\u200C', '\u200D', '\uFEFF')

    enum class Validation {
        VALID,
        WRONG_PROVIDER_GEMINI,
        WRONG_PROVIDER_CLAUDE,
        INVALID,
    }

    /** Trims surrounding whitespace and common zero-width paste artifacts without silently dropping non-ASCII typos. */
    fun cleanPasted(key: String): String =
        key.trim().filterNot { it in PASTE_NOISE }

    /** "sk-ant-" and printable ASCII, 30..512 chars. */
    fun looksLikeClaudeKey(key: String): Boolean {
        val cleaned = cleanPasted(key)
        return cleaned.startsWith("sk-ant-") &&
            cleaned.length in 30..512 &&
            cleaned.all { it in '!'..'~' }
    }

    /**
     * Accepts both legacy standard Google API keys (`AIza...`, 30..128 chars) and
     * Google AI Studio auth keys issued since 2026-05-28 (`AQ....`, 30..512 chars),
     * printable ASCII only.
     */
    fun looksLikeGeminiKey(key: String): Boolean {
        val cleaned = cleanPasted(key)
        if (!cleaned.all { it in '!'..'~' }) return false
        return (cleaned.startsWith("AIza") && cleaned.length in 30..128) ||
            (cleaned.startsWith("AQ.") && cleaned.length in 30..512)
    }

    /** Validates [key] for [provider] and detects cross-provider key paste mistakes. */
    fun validate(provider: AiProviderId, key: String): Validation = when (provider) {
        AiProviderId.CLAUDE -> when {
            looksLikeClaudeKey(key) -> Validation.VALID
            looksLikeGeminiKey(key) -> Validation.WRONG_PROVIDER_GEMINI
            else -> Validation.INVALID
        }
        AiProviderId.GEMINI -> when {
            looksLikeGeminiKey(key) -> Validation.VALID
            looksLikeClaudeKey(key) -> Validation.WRONG_PROVIDER_CLAUDE
            else -> Validation.INVALID
        }
    }

    /**
     * Says once per key that Claude refused it. A hash of the key is kept, never the key:
     * the same key refused again after a restart is not told twice.
     */
    fun onRejected(context: Context) {
        val key = LyricsTranslation.claudeApiKey
        if (key.isBlank()) return
        val mark = key.hashCode().toString()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(TOLD, null) == mark) return
        prefs.edit().putString(TOLD, mark).apply()
        KoNotice.show(context.getString(R.string.claude_key_rejected_notice))
    }

    /** Says once per key that Gemini refused it, independently of Claude's notice state. */
    fun onGeminiRejected(context: Context) {
        val key = GeminiClient.apiKey
        if (key.isBlank()) return
        val mark = key.hashCode().toString()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(GEMINI_TOLD, null) == mark) return
        prefs.edit().putString(GEMINI_TOLD, mark).apply()
        KoNotice.show(context.getString(R.string.gemini_key_rejected_notice))
    }

    /**
     * Says once per app version that the Claude model this build asks for is gone: no key
     * or setting can fix that, only an update with a current model.
     */
    fun onModelGone(context: Context) {
        val mark = com.music.bitchord.BuildConfig.VERSION_NAME + "|" + LyricsTranslation.claudeModel
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(MODEL_TOLD, null) == mark) return
        prefs.edit().putString(MODEL_TOLD, mark).apply()
        KoNotice.show(context.getString(R.string.claude_model_gone_notice))
    }

    fun onGeminiModelGone(context: Context) {
        val mark = com.music.bitchord.BuildConfig.VERSION_NAME + "|" + LyricsTranslation.geminiModel
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(GEMINI_MODEL_TOLD, null) == mark) return
        prefs.edit().putString(GEMINI_MODEL_TOLD, mark).apply()
        KoNotice.show(context.getString(R.string.gemini_model_gone_notice))
    }

    /** "Check the key again": a refusal after it is news again. */
    fun forget(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(TOLD).apply()
    }

    fun forgetGemini(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(GEMINI_TOLD).apply()
    }

    fun forgetModelGone(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(MODEL_TOLD).apply()
    }

    fun forgetGeminiModelGone(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(GEMINI_MODEL_TOLD).apply()
    }
}

/** Watches for Claude or Gemini refusing the key or the model. Hosted in [KoHealthAlerts]. */
@Composable
internal fun ClaudeKeyRejectionWatch() {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(Unit) {
        LyricsTranslation.claudeKeyRejected.collect { rejected ->
            if (rejected) ClaudeKeyCheck.onRejected(context)
        }
    }
    LaunchedEffect(Unit) {
        LyricsTranslation.claudeModelGone.collect { gone ->
            if (gone) ClaudeKeyCheck.onModelGone(context)
        }
    }
    LaunchedEffect(Unit) {
        GeminiClient.keyRejected.collect { rejected ->
            if (rejected) ClaudeKeyCheck.onGeminiRejected(context)
        }
    }
    LaunchedEffect(Unit) {
        GeminiClient.modelGone.collect { gone ->
            if (gone) ClaudeKeyCheck.onGeminiModelGone(context)
        }
    }
}
