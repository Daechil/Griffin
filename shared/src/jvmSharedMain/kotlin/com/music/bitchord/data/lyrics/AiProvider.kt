package com.music.bitchord.data.lyrics

/**
 * AI provider chosen by the listener for lyrics translation, readings,
 * furigana, song explanations, song backgrounds and original-name lookups.
 *
 * Single-choice (Claude or Gemini): one active provider handles all AI
 * features while each provider keeps its API key, cooldown, rejection flag
 * and cache entries independently.
 */
enum class AiProviderId(val wireName: String, val displayName: String) {
    CLAUDE("claude", "Claude"),
    GEMINI("gemini", "Gemini"),
    ;

    companion object {
        fun fromWireName(raw: String?): AiProviderId =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: CLAUDE
    }
}

/** Provider-agnostic metadata captured from a completed AI response. */
internal data class AiResponseMeta(
    val provider: AiProviderId,
    val modelVersion: String? = null,
    val stopReason: String? = null,
    val refusalCategory: String? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val thoughtsTokens: Long? = null,
    val searches: Int? = null,
    val cacheRead: Long? = null,
    val cacheWrite: Long? = null,
    val groundingDomains: List<String> = emptyList(),
)

/** Provider-agnostic outcome of a structured AI call. */
internal data class AiCallResult<T : Any>(
    val value: T?,
    val failure: ClaudeFailure?,
    val provider: AiProviderId,
    val groundingDomains: List<String> = emptyList(),
)
