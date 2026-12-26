package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Google Gemini REST client (`generateContent`) for structured JSON lyrics
 * features and `google_search` Grounding.
 *
 * Security invariants:
 * - API key is sent strictly via the `x-goog-api-key` HTTP header, never `?key=`.
 * - Uses [Http.transportClient] with `followRedirects(false)` and
 *   `followSslRedirects(false)` so an API key is never forwarded on redirects.
 * - Strict model allowlist ([ALLOWED_MODELS]) prevents URL path injection.
 * - Production endpoint is fixed to HTTPS ([PRODUCTION_BASE_URL]); HTTP is
 *   rejected unless an explicit loopback [testBaseUrlOverride] is injected.
 * - API key material and raw response snippets are never recorded in diagnostics.
 */
object GeminiClient {
    /** Current default Gemini model (replaces deprecated `gemini-2.5-flash` from Dec 2026). */
    const val GEMINI_35_FLASH_LITE = "gemini-3.5-flash-lite"

    /** Lightweight 2.5 model (available for accounts with prior 2.5 access). */
    const val GEMINI_FLASH_LITE = "gemini-2.5-flash-lite"

    /** Legacy 2.5 Flash model id; [sanitizeModel] migrates saved values to [GEMINI_35_FLASH_LITE]. */
    const val GEMINI_FLASH = "gemini-2.5-flash"

    /** Gemini 4 model on the free and paid tiers. */
    const val GEMINI_HELIUM = "gemini-helium"

    /** Gemini 4 model on the paid tier only; see [isPaidOnly]. */
    const val GEMINI_4_NEON = "gemini-4-neon"

    /** Default model selected for new and migrated configurations. */
    const val DEFAULT_MODEL = GEMINI_35_FLASH_LITE

    /** Strict allowlist of fixed, validated Gemini model IDs. */
    val ALLOWED_MODELS: Set<String> = linkedSetOf(GEMINI_35_FLASH_LITE, GEMINI_FLASH_LITE, GEMINI_HELIUM, GEMINI_4_NEON)

    /** Fixed production HTTPS endpoint; never mutated by tests. */
    private const val PRODUCTION_BASE_URL = "https://generativelanguage.googleapis.com"
    internal const val DEFAULT_BASE_URL = PRODUCTION_BASE_URL

    /** Gemini 4's single-request output cap. Thinking counts toward it, so Google advises against lower limits. */
    private const val GEMINI_4_MAX_OUTPUT_TOKENS = 65_536

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val json = Json { ignoreUnknownKeys = true }

    private val SAFETY_CATEGORIES = listOf(
        "HARM_CATEGORY_HARASSMENT",
        "HARM_CATEGORY_HATE_SPEECH",
        "HARM_CATEGORY_SEXUALLY_EXPLICIT",
        "HARM_CATEGORY_DANGEROUS_CONTENT",
    )

    private val REFUSAL_FINISH_REASONS = setOf(
        "RECITATION",
        "SAFETY",
        "PROHIBITED_CONTENT",
        "BLOCKLIST",
        "SPII",
        "IMAGE_SAFETY",
    )

    private val BACKOFF_MS = longArrayOf(15_000L, 30_000L, 60_000L)
    private const val MIN_RETRY_DELAY_SEC = 1L
    private const val MAX_RETRY_DELAY_SEC = 300L
    private const val MIN_RETRY_DELAY_MS = MIN_RETRY_DELAY_SEC * 1_000L
    private const val MAX_RETRY_DELAY_MS = MAX_RETRY_DELAY_SEC * 1_000L

    private val RETRY_DURATION_REGEX = Regex("""(\d+(?:\.\d+)?)s""")
    private val MESSAGE_RETRY_REGEX = Regex("""retry\s+in\s+(\d+(?:\.\d+)?)s""", RegexOption.IGNORE_CASE)
    private val SAFE_STATUS_REGEX = Regex("""[A-Za-z0-9_]{1,64}""")
    private val SAFE_MODEL_VERSION_REGEX = Regex("""[A-Za-z0-9._-]{1,64}""")
    private val DOMAIN_LABEL_REGEX = Regex("""^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$""")
    private val TLD_ALPHA_REGEX = Regex("""^[a-z]{2,24}$""")
    private val TLD_PUNYCODE_REGEX = Regex("""^xn--[a-z0-9-]{2,59}$""")

    /**
     * Test-only base URL injection point for deterministic MockWebServer tests.
     * Production code leaves this null so [PRODUCTION_BASE_URL] (HTTPS) is always enforced.
     */
    @Volatile
    internal var testBaseUrlOverride: String? = null

    /** Test-only OkHttpClient injection point for deterministic timeout/disconnect tests. */
    @Volatile
    internal var testHttpClient: OkHttpClient? = null

    /** Overall deadline shared across an initial call and any 400 retry. */
    @Volatile
    internal var totalCallTimeoutMs: Long = 90_000L

    /** Clock provider for deterministic cooldown tests. */
    @Volatile
    internal var clock: () -> Long = System::currentTimeMillis

    private val keyGeneration = AtomicLong(0L)
    private val modelGeneration = AtomicLong(0L)

    /** The Gemini API key from Google AI Studio. Stored in fail-closed EncryptedPrefs by the app. */
    @Volatile
    var apiKey: String = ""
        set(value) {
            field = value
            keyGeneration.incrementAndGet()
            rejectedKey = null
            keyRejected.value = false
            consecutive429s = 0
            cooldownUntil = 0L
        }

    /** True once Gemini refused the current key (401/403), independent of Claude's rejection state. */
    val keyRejected = MutableStateFlow(false)

    /** True once Gemini reported 404 for the configured model. */
    val modelGone = MutableStateFlow(false)

    @Volatile
    private var rejectedKey: String? = null

    /** Independent Gemini cooldown timestamp after HTTP 429 / 503. */
    @Volatile
    internal var cooldownUntil: Long = 0L

    @Volatile
    private var consecutive429s: Int = 0

    /** Budget hooks evaluated only when Gemini is used in paid (non-free-tier) mode. */
    @Volatile
    var overBudget: () -> Boolean = { false }

    @Volatile
    var overDailyBudget: () -> Boolean = { false }

    /**
     * Notified after every successful Gemini HTTP 2xx answer with non-cached input tokens,
     * output tokens, thoughts tokens, cached tokens, grounding search count, and whether
     * the request was made in free-tier mode.
     */
    @Volatile
    var usageSink: ((
        model: String,
        inputTokens: Long,
        outputTokens: Long,
        thoughtsTokens: Long,
        cachedTokens: Long,
        searches: Int,
        freeTier: Boolean,
    ) -> Unit)? = null

    /** Dedicated OkHttp client derived from [Http.transportClient] with redirects disabled. */
    internal val httpClient: OkHttpClient by lazy {
        Http.transportClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(90, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .build()
    }

    internal fun cleanKey(raw: String = apiKey): String = raw.filter { it in '!'..'~' }

    /** True while a Gemini key is configured and has not been refused by Gemini. */
    val keyUsable: Boolean
        get() {
            val key = cleanKey()
            return key.isNotEmpty() && key != rejectedKey
        }

    internal fun rejectKeyIfCurrent(key: String, generation: Long) {
        if (keyGeneration.get() == generation && cleanKey() == key) {
            rejectedKey = key
            keyRejected.value = true
        }
    }

    internal fun rejectKey(key: String) {
        rejectKeyIfCurrent(key, keyGeneration.get())
    }

    fun clearKeyRejection() {
        keyGeneration.incrementAndGet()
        rejectedKey = null
        keyRejected.value = false
    }

    /** Called when the selected Gemini model changes so stale 404 flags cannot pollute the new model. */
    fun onModelChanged() {
        modelGeneration.incrementAndGet()
        modelGone.value = false
    }

    /** Resets cooldown and transient test state. */
    internal fun resetTransientState() {
        cooldownUntil = 0L
        consecutive429s = 0
        modelGeneration.incrementAndGet()
        modelGone.value = false
    }

    /**
     * Returns [model] if it is in [ALLOWED_MODELS].
     * Legacy saved `gemini-2.5-flash` (auto-routed by Google since Dec 2026) and unknown values
     * migrate safely to [GEMINI_35_FLASH_LITE].
     */
    fun sanitizeModel(model: String?): String {
        val trimmed = model?.trim() ?: return DEFAULT_MODEL
        if (trimmed == GEMINI_FLASH) return GEMINI_35_FLASH_LITE
        return trimmed.takeIf { it in ALLOWED_MODELS } ?: DEFAULT_MODEL
    }

    fun isGemini35Model(model: String): Boolean = model == GEMINI_35_FLASH_LITE

    fun isGemini4Model(model: String): Boolean = model == GEMINI_HELIUM || model == GEMINI_4_NEON

    /** True for models Google does not offer on the free tier. */
    fun isPaidOnly(model: String): Boolean = model == GEMINI_4_NEON

    /** [sanitizeModel], with a paid-only model replaced by [DEFAULT_MODEL] on the free tier. */
    fun modelForTier(model: String?, freeTier: Boolean): String =
        sanitizeModel(model).let { if (freeTier && isPaidOnly(it)) DEFAULT_MODEL else it }

    /**
     * Google Search Grounding is available to every model on the paid tier,
     * and on the free tier only to 2.5 Flash-Lite.
     */
    fun supportsGoogleSearch(model: String, freeTier: Boolean): Boolean =
        !freeTier || sanitizeModel(model) == GEMINI_FLASH_LITE

    private fun isLoopbackHttp(url: String): Boolean {
        if (!url.startsWith("http://", ignoreCase = true)) return false
        val host = runCatching { URI(url).host }.getOrNull()?.lowercase(Locale.ROOT) ?: return false
        return host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
    }

    /**
     * Validates [model] against [ALLOWED_MODELS] and builds the generateContent endpoint URL
     * without `?key=`. Enforces HTTPS unconditionally on the production path and on any
     * non-loopback base URL; HTTP is permitted only for an explicit loopback [testBaseUrlOverride].
     */
    internal fun endpointUrl(model: String, baseOverride: String? = testBaseUrlOverride): String {
        require(model in ALLOWED_MODELS) { "Unsupported Gemini model: $model" }
        val normalizedBase = (baseOverride ?: PRODUCTION_BASE_URL).trimEnd('/')
        val allowLoopbackTest = baseOverride != null && isLoopbackHttp(normalizedBase)
        if (!allowLoopbackTest) {
            require(normalizedBase.startsWith("https://")) { "Gemini endpoint must use HTTPS" }
        }
        val encodedModel = URLEncoder.encode(model, "UTF-8")
        return "$normalizedBase/v1beta/models/$encodedModel:generateContent"
    }

    /**
     * Converts a standard JSON Schema object into a Gemini `responseSchema`
     * by recursively stripping `additionalProperties` keys.
     */
    internal fun toGeminiResponseSchema(schema: JsonObject): JsonObject =
        stripAdditionalProperties(schema) as JsonObject

    private fun stripAdditionalProperties(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> buildJsonObject {
            element.forEach { (k, v) ->
                if (k != "additionalProperties") {
                    put(k, stripAdditionalProperties(v))
                }
            }
        }
        is JsonArray -> buildJsonArray {
            element.forEach { item -> add(stripAdditionalProperties(item)) }
        }
        else -> element
    }

    /** Thinking budget for Gemini 2.5 models (`thinkingBudget`). */
    internal fun thinkingBudgetFor(purpose: String, model: String): Int = when (purpose) {
        ClaudeDiagnostics.PURPOSE_ORIGINAL_NAME,
        ClaudeDiagnostics.PURPOSE_SPOTIFY,
        -> 0
        ClaudeDiagnostics.PURPOSE_READING -> if (model == GEMINI_FLASH_LITE) 0 else 512
        else -> if (model == GEMINI_FLASH_LITE) 512 else 1_024
    }

    /** Thinking level for Gemini 3.5 and 4 models (`thinkingLevel`). [GEMINI_4_NEON] refuses `MINIMAL`. */
    internal fun thinkingLevelFor(purpose: String, model: String): String = when (purpose) {
        ClaudeDiagnostics.PURPOSE_ORIGINAL_NAME,
        ClaudeDiagnostics.PURPOSE_SPOTIFY,
        ClaudeDiagnostics.PURPOSE_READING,
        -> if (model == GEMINI_4_NEON) "LOW" else "MINIMAL"
        else -> "LOW"
    }

    internal fun temperatureFor(purpose: String): Double = when (purpose) {
        ClaudeDiagnostics.PURPOSE_ORIGINAL_NAME,
        ClaudeDiagnostics.PURPOSE_SPOTIFY,
        -> 0.0
        ClaudeDiagnostics.PURPOSE_FURIGANA,
        ClaudeDiagnostics.PURPOSE_READING,
        -> 0.1
        ClaudeDiagnostics.PURPOSE_BACKGROUND,
        ClaudeDiagnostics.PURPOSE_QUEUE,
        -> 0.2
        ClaudeDiagnostics.PURPOSE_MEANING -> 0.4
        else -> 0.3
    }

    internal fun buildRequestBody(
        purpose: String,
        model: String,
        system: String,
        input: String,
        schema: JsonObject?,
        maxTokens: Int,
        useGoogleSearch: Boolean,
        includeResponseSchema: Boolean,
    ): JsonObject {
        val is4 = isGemini4Model(model)
        val usesThinkingLevel = is4 || isGemini35Model(model)
        val thinkingHeadroom = if (usesThinkingLevel) {
            if (thinkingLevelFor(purpose, model) == "MINIMAL") 0 else 1_024
        } else {
            thinkingBudgetFor(purpose, model)
        }
        // Reserve output headroom on top of thinking so structured JSON is not cut off.
        val effectiveMaxTokens = if (is4) GEMINI_4_MAX_OUTPUT_TOKENS else (maxTokens + thinkingHeadroom).coerceAtLeast(maxTokens)
        return buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", system) })
                }
            }
            putJsonArray("contents") {
                add(buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", input) })
                    }
                })
            }
            putJsonArray("safetySettings") {
                SAFETY_CATEGORIES.forEach { category ->
                    add(buildJsonObject {
                        put("category", category)
                        put("threshold", "BLOCK_NONE")
                    })
                }
            }
            if (useGoogleSearch) {
                putJsonArray("tools") {
                    add(buildJsonObject {
                        putJsonObject("google_search") {}
                    })
                }
            }
            putJsonObject("generationConfig") {
                put("maxOutputTokens", effectiveMaxTokens)
                // Gemini 4 takes no sampling parameters.
                if (!is4) put("temperature", temperatureFor(purpose))
                putJsonObject("thinkingConfig") {
                    if (usesThinkingLevel) {
                        put("thinkingLevel", thinkingLevelFor(purpose, model))
                    } else {
                        put("thinkingBudget", thinkingBudgetFor(purpose, model))
                    }
                }
                if (includeResponseSchema && schema != null) {
                    put("responseMimeType", "application/json")
                    put("responseSchema", toGeminiResponseSchema(schema))
                }
            }
        }
    }

    /**
     * Extracts candidate text while filtering out thinking parts (`thought == true`)
     * and stripping surrounding markdown code fences.
     */
    internal fun extractText(response: String): String? = runCatching {
        val root = json.parseToJsonElement(response).jsonObject
        val candidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@runCatching null
        val parts = candidate["content"]?.jsonObject?.get("parts")?.jsonArray ?: return@runCatching null
        val texts = parts.mapNotNull { element ->
            val part = element as? JsonObject ?: return@mapNotNull null
            val isThought = (part["thought"] as? JsonPrimitive)?.booleanOrNull == true
            if (isThought) return@mapNotNull null
            (part["text"] as? JsonPrimitive)?.contentOrNull
        }
        val joined = stripCodeFences(texts.joinToString(""))
        joined.takeIf { it.isNotEmpty() }
    }.getOrNull()

    internal fun stripCodeFences(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val withoutOpen = trimmed.removePrefix("```json").removePrefix("```JSON").removePrefix("```")
        return withoutOpen.removeSuffix("```").trim()
    }

    internal fun parseResponseMeta(response: String, model: String = DEFAULT_MODEL): AiResponseMeta = runCatching {
        val root = json.parseToJsonElement(response).jsonObject
        val rawModelVersion = root["modelVersion"]?.jsonPrimitive?.contentOrNull?.trim()
        val modelVersion = rawModelVersion?.takeIf { SAFE_MODEL_VERSION_REGEX.matches(it) }
        val promptBlockReason = root["promptFeedback"]?.jsonObject
            ?.get("blockReason")?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { SAFE_STATUS_REGEX.matches(it) }
        val candidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
        val finishReason = candidate?.get("finishReason")?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { SAFE_STATUS_REGEX.matches(it) }
        val usage = root["usageMetadata"] as? JsonObject
        val grounding = candidate?.get("groundingMetadata") as? JsonObject
        val domains = parseGroundingDomains(grounding)
        val queryCount = (grounding?.get("webSearchQueries") as? JsonArray)?.size ?: 0
        val effectiveModel = modelVersion ?: model
        // Gemini 3.5 and 4 bill per search query ($14/1,000 queries); Gemini 2.5 bills per grounded prompt ($35/1,000 prompts).
        val searches = when {
            queryCount <= 0 && domains.isEmpty() -> null
            isGemini35Model(effectiveModel) || isGemini4Model(effectiveModel) || isGemini4Model(model) -> if (queryCount > 0) queryCount else 1
            else -> 1
        }
        val totalPromptTokens = usage?.get("promptTokenCount")?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L)
        val rawCachedTokens = usage?.get("cachedContentTokenCount")?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L)
        val validCached = if (totalPromptTokens != null && rawCachedTokens != null) {
            rawCachedTokens.coerceIn(0L, totalPromptTokens)
        } else {
            rawCachedTokens
        }
        val nonCachedInput = if (totalPromptTokens != null) {
            (totalPromptTokens - (validCached ?: 0L)).coerceAtLeast(0L)
        } else {
            null
        }
        AiResponseMeta(
            provider = AiProviderId.GEMINI,
            modelVersion = modelVersion,
            stopReason = promptBlockReason ?: finishReason,
            refusalCategory = when {
                promptBlockReason != null -> "prompt_blocked: $promptBlockReason"
                finishReason in REFUSAL_FINISH_REASONS -> finishReason
                else -> null
            },
            inputTokens = nonCachedInput,
            outputTokens = usage?.get("candidatesTokenCount")?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L),
            thoughtsTokens = usage?.get("thoughtsTokenCount")?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L),
            searches = searches,
            cacheRead = validCached,
            groundingDomains = domains,
        )
    }.getOrElse { AiResponseMeta(provider = AiProviderId.GEMINI) }

    /** Strict domain host validator: accepts only syntactically valid public hostnames, never arbitrary sentences. */
    internal fun isValidDomainHost(raw: String): Boolean {
        val host = normalizeHost(raw)
        if (host.length !in 4..253) return false
        if (host.any { it.isWhitespace() || it.isISOControl() || it in "/?#:@\\" }) return false
        if (
            host == "vertexaisearch.cloud.google.com" ||
            host == "localhost" ||
            host.endsWith(".localhost") ||
            host.endsWith(".local") ||
            host.endsWith(".internal")
        ) {
            return false
        }
        val labels = host.split('.')
        if (labels.size < 2) return false
        if (labels.any { !DOMAIN_LABEL_REGEX.matches(it) }) return false
        val tld = labels.last()
        return TLD_ALPHA_REGEX.matches(tld) || TLD_PUNYCODE_REGEX.matches(tld)
    }

    /** Extracts strictly validated, deduplicated source hostnames from `groundingMetadata.groundingChunks`. */
    internal fun parseGroundingDomains(grounding: JsonObject?): List<String> {
        val chunks = grounding?.get("groundingChunks") as? JsonArray ?: return emptyList()
        val domains = LinkedHashSet<String>()
        chunks.forEach { element ->
            val web = (element as? JsonObject)?.get("web") as? JsonObject ?: return@forEach
            val title = (web["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val uri = (web["uri"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val candidate = extractDomain(title, uri)
            if (!candidate.isNullOrBlank()) domains.add(candidate)
        }
        return domains.take(6)
    }

    private fun extractDomain(title: String, uri: String): String? {
        val trimmedUri = uri.trim()
        if (trimmedUri.isEmpty()) return null
        val parsedUri = runCatching { URI(trimmedUri) }.getOrNull() ?: return null
        if (!parsedUri.scheme.equals("https", ignoreCase = true)) return null
        val uriHost = parsedUri.host?.let(::normalizeHost) ?: return null
        // Real non-redirect HTTPS URL host always takes precedence over `web.title`.
        if (uriHost != "vertexaisearch.cloud.google.com") {
            return uriHost.takeIf(::isValidDomainHost)
        }
        // Gemini grounding redirect URL: accept only a bare valid hostname in `web.title`.
        val titleHost = normalizeHost(title)
        return titleHost.takeIf(::isValidDomainHost)
    }

    internal fun normalizeHost(host: String): String =
        host.trim().lowercase(Locale.ROOT).removePrefix("www.").trimEnd('/')

    /**
     * True only when HTTP 400 indicates a `google_search` + `responseSchema`/`responseMimeType`
     * incompatibility, so unrelated 400 errors (e.g. bad key or invalid payload) are not retried.
     */
    internal fun isSearchSchemaConflict(code: Int, errorBody: String): Boolean {
        if (code != 400) return false
        val error = runCatching { json.parseToJsonElement(errorBody).jsonObject["error"]?.jsonObject }.getOrNull()
        val status = error?.get("status")?.jsonPrimitive?.contentOrNull.orEmpty()
        if (status.isNotEmpty() && !status.equals("INVALID_ARGUMENT", ignoreCase = true)) return false
        val message = error?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty().lowercase(Locale.ROOT)
        if (message.isBlank()) return false
        val mentionsSchema = listOf(
            "responseschema",
            "response_schema",
            "responsemimetype",
            "response_mime_type",
            "controlled generation",
            "structured output",
            "json mode",
            "schema",
        ).any { it in message }
        val mentionsSearchOrTool = listOf(
            "tool",
            "search",
            "grounding",
            "not supported",
            "unsupported",
            "incompatible",
            "cannot be used",
        ).any { it in message }
        return mentionsSchema && mentionsSearchOrTool
    }

    /**
     * Computes cooldown duration after HTTP 429:
     * 1. `Retry-After` header (strictly unsigned integer seconds or future HTTP-date)
     * 2. JSON `error.details[].retryDelay` (e.g. `"12s"`) or `error.message` retry hint
     * 3. Exponential backoff (15s -> 30s -> 60s)
     */
    internal fun parseRetryDelayMs(
        retryAfterHeader: String?,
        errorBody: String,
        consecutiveCount: Int,
        nowMs: Long = clock(),
    ): Long {
        retryAfterHeader?.trim()?.takeIf { it.isNotEmpty() }?.let { header ->
            // RFC 9110 delay-seconds = 1*DIGIT: reject negative or leading-sign headers ("-1", "+5").
            if (header.all { it in '0'..'9' }) {
                val seconds = header.toLongOrNull() ?: MAX_RETRY_DELAY_SEC
                return seconds.coerceIn(MIN_RETRY_DELAY_SEC, MAX_RETRY_DELAY_SEC) * 1_000L
            }
            runCatching {
                val target = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                val diff = target - nowMs
                if (diff > 0L) return diff.coerceIn(MIN_RETRY_DELAY_MS, MAX_RETRY_DELAY_MS)
            }
        }
        parseJsonRetryDelayMs(errorBody)?.let { parsed ->
            return parsed.coerceIn(MIN_RETRY_DELAY_MS, MAX_RETRY_DELAY_MS)
        }
        val idx = (consecutiveCount - 1).coerceIn(0, BACKOFF_MS.lastIndex)
        return BACKOFF_MS[idx]
    }

    private fun parseJsonRetryDelayMs(errorBody: String): Long? = runCatching {
        val error = json.parseToJsonElement(errorBody).jsonObject["error"]?.jsonObject ?: return@runCatching null
        fun safeSecondsToMs(seconds: Double): Long? {
            if (!seconds.isFinite() || seconds <= 0.0) return null
            val clamped = seconds.coerceAtMost(MAX_RETRY_DELAY_SEC.toDouble())
            return (clamped * 1_000.0).toLong().coerceIn(MIN_RETRY_DELAY_MS, MAX_RETRY_DELAY_MS)
        }
        val details = error["details"] as? JsonArray
        details?.forEach { item ->
            val raw = (item as? JsonObject)?.get("retryDelay")?.jsonPrimitive?.contentOrNull ?: return@forEach
            val seconds = RETRY_DURATION_REGEX.matchEntire(raw.trim())?.groupValues?.get(1)?.toDoubleOrNull()
            if (seconds != null) safeSecondsToMs(seconds)?.let { return@runCatching it }
        }
        val message = error["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
        MESSAGE_RETRY_REGEX.find(message)?.groupValues?.get(1)?.toDoubleOrNull()?.let {
            safeSecondsToMs(it)?.let { ms -> return@runCatching ms }
        }
        null
    }.getOrNull()

    /**
     * Returns only allowlisted status/code classification and length for diagnostics;
     * never returns raw response body text or verbatim error messages that could
     * reflect API keys or lyrics.
     */
    internal fun apiErrorMessage(response: String, keyToRedact: String = ""): String {
        val parsed = runCatching {
            val error = json.parseToJsonElement(response).jsonObject["error"]?.jsonObject
            val status = error?.get("status")?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { SAFE_STATUS_REGEX.matches(it) }
            val code = error?.get("code")?.jsonPrimitive?.intOrNull
            when {
                status != null && code != null -> "$status ($code)"
                status != null -> status
                code != null -> "error_code=$code"
                else -> null
            }
        }.getOrNull()
        val safe = parsed ?: "non-JSON error body (${response.length} chars)"
        return redactKey(safe, keyToRedact)
    }

    internal fun redactKey(text: String, key: String): String =
        ClaudeDiagnostics.sanitizeDetail(text, key).orEmpty()

    internal fun isModelGone(code: Int, text: String): Boolean =
        code == 404 && text.contains("model", ignoreCase = true)

    private class HttpResult(val code: Int, val body: String, val retryAfter: String?)

    private suspend fun Call.awaitHttpResult(): HttpResult = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        val body = it.body.string()
                        val retryAfter = it.header("Retry-After")
                        HttpResult(it.code, body, retryAfter)
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    internal suspend fun <T : Any> ask(
        purpose: String,
        system: String,
        model: String = DEFAULT_MODEL,
        input: String,
        schema: JsonObject,
        maxTokens: Int = 16_000,
        linesAsked: Int? = null,
        useGoogleSearch: Boolean = false,
        parse: (String, AiResponseMeta) -> LyricsTranslation.Parsed<T>,
    ): AiCallResult<T> {
        val key = cleanKey()
        val reqKeyGen = keyGeneration.get()
        val reqModelGen = modelGeneration.get()
        val freeTierAtStart = LyricsTranslation.geminiFreeTier
        val safeModel = sanitizeModel(model)
        val started = System.nanoTime()
        var lastMeta: AiResponseMeta? = null

        suspend fun done(
            failure: ClaudeFailure?,
            value: T? = null,
            httpCode: Int? = null,
            stopReason: String? = null,
            linesGot: Int? = null,
            inputTokens: Long? = null,
            outputTokens: Long? = null,
            detail: String? = null,
            sent: Boolean = true,
            searches: Int? = null,
            groundingDomains: List<String> = emptyList(),
        ): AiCallResult<T> {
            ClaudeDiagnostics.record(
                ClaudeDiagnostics.Entry(
                    at = clock(),
                    purpose = purpose,
                    model = safeModel,
                    provider = AiProviderId.GEMINI.wireName,
                    responseModel = lastMeta?.modelVersion,
                    failure = failure?.name,
                    httpCode = httpCode,
                    stopReason = stopReason,
                    elapsedMs = if (sent) (System.nanoTime() - started) / 1_000_000L else 0L,
                    linesAsked = linesAsked,
                    linesGot = linesGot,
                    inputTokens = inputTokens,
                    outputTokens = outputTokens,
                    searches = searches,
                    cacheRead = lastMeta?.cacheRead,
                    detail = detail?.let { ClaudeDiagnostics.sanitizeDetail(it, key) },
                ),
            )
            return AiCallResult(value, failure, AiProviderId.GEMINI, groundingDomains)
        }

        if (key.isEmpty()) return AiCallResult(null, ClaudeFailure.KEY_REJECTED, AiProviderId.GEMINI)
        if (key == rejectedKey) {
            return done(ClaudeFailure.KEY_REJECTED, detail = "not sent: Gemini key was refused earlier", sent = false)
        }
        if (freeTierAtStart && isPaidOnly(safeModel)) {
            return done(ClaudeFailure.BAD_REQUEST, detail = "not sent: $safeModel is paid-tier only", sent = false)
        }
        if (useGoogleSearch && !supportsGoogleSearch(safeModel, freeTierAtStart)) {
            return done(
                ClaudeFailure.BAD_REQUEST,
                detail = "not sent: Google Search grounding unavailable on free-tier $safeModel",
                sent = false,
            )
        }
        if (!freeTierAtStart && overBudget()) {
            return done(ClaudeFailure.BUDGET, detail = "not sent: monthly limit reached", sent = false)
        }
        if (!freeTierAtStart && overDailyBudget()) {
            return done(ClaudeFailure.DAILY_BUDGET, detail = "not sent: daily limit reached", sent = false)
        }
        val now = clock()
        if (now < cooldownUntil) {
            val seconds = (cooldownUntil - now + 999) / 1000
            return done(ClaudeFailure.COOLDOWN, detail = "not sent: Gemini resting ${seconds}s after rate limit", sent = false)
        }

        val url = endpointUrl(safeModel)
        val deadlineNs = started + TimeUnit.MILLISECONDS.toNanos(totalCallTimeoutMs.coerceAtLeast(1L))
        val activeClient = testHttpClient ?: httpClient

        suspend fun execute(includeSchema: Boolean, systemText: String): Triple<HttpResult?, ClaudeFailure?, String?> {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
            if (remainingMs <= 0L) return Triple(null, ClaudeFailure.TIMEOUT, "timeout: call budget exhausted")
            val requestBody = buildRequestBody(
                purpose = purpose,
                model = safeModel,
                system = systemText,
                input = input,
                schema = schema,
                maxTokens = maxTokens,
                useGoogleSearch = useGoogleSearch,
                includeResponseSchema = includeSchema,
            ).toString()
            val request = Request.Builder()
                .url(url)
                .header("x-goog-api-key", key)
                .header("Accept", "application/json")
                .post(requestBody.toRequestBody(JSON_MEDIA))
                .build()
            return try {
                val res = withTimeout(remainingMs) {
                    activeClient.newCall(request).awaitHttpResult()
                }
                Triple(res, null, null)
            } catch (_: TimeoutCancellationException) {
                Triple(null, ClaudeFailure.TIMEOUT, "transport error: TimeoutCancellationException")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                val failure = if (error is InterruptedIOException) ClaudeFailure.TIMEOUT else ClaudeFailure.NETWORK
                Triple(null, failure, "transport error: ${error::class.java.simpleName}")
            } catch (error: Throwable) {
                Triple(null, ClaudeFailure.ERROR, "transport error: ${error::class.java.simpleName}")
            }
        }

        var (http, ioFailure, ioDetail) = execute(includeSchema = true, systemText = system)
        if (ioFailure != null || http == null) {
            return done(ioFailure ?: ClaudeFailure.NETWORK, detail = ioDetail ?: "Gemini request transport error")
        }

        // Retry once without responseSchema ONLY when 400 indicates a search+schema conflict,
        // sharing the remaining overall call timeout budget.
        if (useGoogleSearch && isSearchSchemaConflict(http.code, http.body)) {
            val retrySystem = system + "\n\nRespond ONLY with a valid JSON object matching the required fields. Do not add markdown commentary outside the JSON."
            val (retryHttp, retryIoFailure, retryIoDetail) = execute(includeSchema = false, systemText = retrySystem)
            if (retryIoFailure != null || retryHttp == null) {
                return done(retryIoFailure ?: ClaudeFailure.NETWORK, detail = retryIoDetail ?: "Gemini search retry transport error")
            }
            http = retryHttp
        }

        val code = http.code
        val text = http.body

        if (code in 200..299) {
            if (keyGeneration.get() == reqKeyGen) consecutive429s = 0
            val meta = parseResponseMeta(text, safeModel)
            lastMeta = meta
            val inTok = meta.inputTokens ?: 0L
            val outTok = meta.outputTokens ?: 0L
            val thoughtTok = meta.thoughtsTokens ?: 0L
            val cachedTok = meta.cacheRead ?: 0L
            val searches = meta.searches ?: 0
            val billedModel = meta.modelVersion?.takeIf { it in ALLOWED_MODELS } ?: safeModel
            usageSink?.invoke(billedModel, inTok, outTok, thoughtTok, cachedTok, searches, freeTierAtStart)

            if (meta.refusalCategory != null) {
                return done(
                    ClaudeFailure.REFUSAL,
                    httpCode = code,
                    stopReason = meta.stopReason,
                    inputTokens = meta.inputTokens,
                    outputTokens = meta.outputTokens,
                    detail = meta.refusalCategory,
                    searches = meta.searches,
                    groundingDomains = meta.groundingDomains,
                )
            }
            if (meta.stopReason == "MAX_TOKENS") {
                return done(
                    ClaudeFailure.CUT_OFF,
                    httpCode = code,
                    stopReason = meta.stopReason,
                    inputTokens = meta.inputTokens,
                    outputTokens = meta.outputTokens,
                    searches = meta.searches,
                    groundingDomains = meta.groundingDomains,
                )
            }
            val answer = extractText(text) ?: return done(
                ClaudeFailure.BAD_ANSWER,
                httpCode = code,
                stopReason = meta.stopReason,
                inputTokens = meta.inputTokens,
                outputTokens = meta.outputTokens,
                detail = "no text part in Gemini answer",
                searches = meta.searches,
                groundingDomains = meta.groundingDomains,
            )
            val parsed = try {
                parse(answer, meta)
            } catch (error: Exception) {
                LyricsTranslation.Parsed<T>(null, ClaudeFailure.BAD_ANSWER, detail = "parse error: ${error::class.java.simpleName}")
            }
            val failure = parsed.failure ?: if (parsed.value == null) ClaudeFailure.BAD_ANSWER else null
            return done(
                failure = failure,
                value = parsed.value?.takeIf { failure == null },
                httpCode = code,
                stopReason = meta.stopReason,
                linesGot = parsed.linesGot,
                inputTokens = meta.inputTokens,
                outputTokens = meta.outputTokens,
                detail = parsed.detail,
                searches = meta.searches,
                groundingDomains = meta.groundingDomains,
            )
        }

        val failure = when {
            code in 300..399 -> ClaudeFailure.NETWORK
            code == 401 || code == 403 -> {
                rejectKeyIfCurrent(key, reqKeyGen)
                ClaudeFailure.KEY_REJECTED
            }
            code == 429 -> {
                if (keyGeneration.get() == reqKeyGen) {
                    consecutive429s = (consecutive429s + 1).coerceAtMost(10)
                    val delayMs = parseRetryDelayMs(http.retryAfter, text, consecutive429s, clock())
                    cooldownUntil = clock() + delayMs
                }
                ClaudeFailure.RATE_LIMIT
            }
            code == 503 -> {
                if (keyGeneration.get() == reqKeyGen) {
                    cooldownUntil = clock() + BACKOFF_MS[0]
                }
                ClaudeFailure.OVERLOADED
            }
            code >= 500 -> ClaudeFailure.SERVER_ERROR
            isModelGone(code, text) -> {
                if (modelGeneration.get() == reqModelGen && sanitizeModel(LyricsTranslation.geminiModel) == safeModel) {
                    modelGone.value = true
                }
                ClaudeFailure.MODEL_GONE
            }
            code in 400..499 -> ClaudeFailure.BAD_REQUEST
            else -> ClaudeFailure.ERROR
        }
        return done(failure, httpCode = code, detail = apiErrorMessage(text, key))
    }
}
