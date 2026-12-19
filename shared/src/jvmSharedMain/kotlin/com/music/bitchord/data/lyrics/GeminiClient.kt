package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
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
 * - API key material is redacted before recording diagnostics or details.
 */
object GeminiClient {
    const val GEMINI_FLASH = "gemini-2.5-flash"
    const val GEMINI_FLASH_LITE = "gemini-2.5-flash-lite"

    /** Strict allowlist of fixed, validated Gemini model IDs. */
    val ALLOWED_MODELS: Set<String> = linkedSetOf(GEMINI_FLASH, GEMINI_FLASH_LITE)

    internal const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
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
    private const val MIN_RETRY_DELAY_MS = 1_000L
    private const val MAX_RETRY_DELAY_MS = 300_000L

    private val RETRY_DURATION_REGEX = Regex("""(\d+(?:\.\d+)?)s""")
    private val MESSAGE_RETRY_REGEX = Regex("""retry\s+in\s+(\d+(?:\.\d+)?)s""", RegexOption.IGNORE_CASE)

    /** Overridable base URL for deterministic MockWebServer tests; production is strictly HTTPS. */
    @Volatile
    internal var baseUrl: String = DEFAULT_BASE_URL

    /** Clock provider for deterministic cooldown tests. */
    @Volatile
    internal var clock: () -> Long = System::currentTimeMillis

    /** The Gemini API key from Google AI Studio. Stored in fail-closed EncryptedPrefs by the app. */
    @Volatile
    var apiKey: String = ""
        set(value) {
            field = value
            rejectedKey = null
            keyRejected.value = false
            consecutive429s = 0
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
     * Notified after every successful Gemini HTTP 2xx answer with token counts,
     * grounding search count, and model id so the app can tally RPD + cost.
     */
    @Volatile
    var usageSink: ((
        model: String,
        inputTokens: Long,
        outputTokens: Long,
        thoughtsTokens: Long,
        cachedTokens: Long,
        searches: Int,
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

    internal fun rejectKey(key: String) {
        rejectedKey = key
        keyRejected.value = true
    }

    fun clearKeyRejection() {
        rejectedKey = null
        keyRejected.value = false
    }

    /** Resets cooldown and transient test state. */
    internal fun resetTransientState() {
        cooldownUntil = 0L
        consecutive429s = 0
        modelGone.value = false
    }

    /** Returns [model] if it is in [ALLOWED_MODELS], otherwise falls back to [GEMINI_FLASH]. */
    fun sanitizeModel(model: String?): String =
        model?.trim()?.takeIf { it in ALLOWED_MODELS } ?: GEMINI_FLASH

    /** Validates [model] against [ALLOWED_MODELS] and builds the generateContent endpoint URL without `?key=`. */
    internal fun endpointUrl(model: String, base: String = baseUrl): String {
        require(model in ALLOWED_MODELS) { "Unsupported Gemini model: $model" }
        val normalizedBase = base.trimEnd('/')
        if (normalizedBase == DEFAULT_BASE_URL) {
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

    internal fun thinkingBudgetFor(purpose: String, model: String): Int = when (purpose) {
        ClaudeDiagnostics.PURPOSE_ORIGINAL_NAME,
        ClaudeDiagnostics.PURPOSE_SPOTIFY,
        -> 0
        ClaudeDiagnostics.PURPOSE_READING -> if (model == GEMINI_FLASH_LITE) 0 else 512
        else -> if (model == GEMINI_FLASH_LITE) 512 else 1_024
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
        val thinkingBudget = thinkingBudgetFor(purpose, model)
        // Reserve output headroom on top of the thinking budget so JSON is not cut off.
        val effectiveMaxTokens = (maxTokens + thinkingBudget).coerceAtLeast(maxTokens)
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
                put("temperature", temperatureFor(purpose))
                putJsonObject("thinkingConfig") {
                    put("thinkingBudget", thinkingBudget)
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

    internal fun parseResponseMeta(response: String): AiResponseMeta = runCatching {
        val root = json.parseToJsonElement(response).jsonObject
        val promptBlockReason = root["promptFeedback"]?.jsonObject
            ?.get("blockReason")?.jsonPrimitive?.contentOrNull
        val candidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
        val finishReason = candidate?.get("finishReason")?.jsonPrimitive?.contentOrNull
        val usage = root["usageMetadata"] as? JsonObject
        val grounding = candidate?.get("groundingMetadata") as? JsonObject
        val domains = parseGroundingDomains(grounding)
        val queryCount = (grounding?.get("webSearchQueries") as? JsonArray)?.size ?: 0
        val searches = when {
            queryCount > 0 -> queryCount
            domains.isNotEmpty() -> 1
            else -> null
        }
        AiResponseMeta(
            provider = AiProviderId.GEMINI,
            stopReason = promptBlockReason ?: finishReason,
            refusalCategory = when {
                promptBlockReason != null -> "prompt_blocked: $promptBlockReason"
                finishReason in REFUSAL_FINISH_REASONS -> finishReason
                else -> null
            },
            inputTokens = usage?.get("promptTokenCount")?.jsonPrimitive?.longOrNull,
            outputTokens = usage?.get("candidatesTokenCount")?.jsonPrimitive?.longOrNull,
            thoughtsTokens = usage?.get("thoughtsTokenCount")?.jsonPrimitive?.longOrNull,
            searches = searches,
            cacheRead = usage?.get("cachedContentTokenCount")?.jsonPrimitive?.longOrNull,
            groundingDomains = domains,
        )
    }.getOrElse { AiResponseMeta(provider = AiProviderId.GEMINI) }

    /** Extracts clean, deduplicated source domains from `groundingMetadata.groundingChunks`. */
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
        // Gemini grounding often puts the real domain in `web.title` while `web.uri`
        // points to `vertexaisearch.cloud.google.com/grounding-api-redirect/...`.
        if (title.isNotBlank() && '.' in title && !title.any { it.isWhitespace() }) {
            return normalizeHost(title)
        }
        val uriHost = runCatching { URI(uri).host }.getOrNull()?.takeIf { it.isNotBlank() }
        if (uriHost != null && !uriHost.equals("vertexaisearch.cloud.google.com", ignoreCase = true)) {
            return normalizeHost(uriHost)
        }
        return title.takeIf { it.isNotBlank() && it.length <= 60 }
    }

    private fun normalizeHost(host: String): String =
        host.trim().lowercase(Locale.ROOT).removePrefix("www.").trimEnd('/')

    /**
     * Computes cooldown duration after HTTP 429:
     * 1. `Retry-After` header (seconds or HTTP-date)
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
            header.toLongOrNull()?.let { seconds ->
                return (seconds * 1_000L).coerceIn(MIN_RETRY_DELAY_MS, MAX_RETRY_DELAY_MS)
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
        val details = error["details"] as? JsonArray
        details?.forEach { item ->
            val raw = (item as? JsonObject)?.get("retryDelay")?.jsonPrimitive?.contentOrNull ?: return@forEach
            val seconds = RETRY_DURATION_REGEX.matchEntire(raw.trim())?.groupValues?.get(1)?.toDoubleOrNull()
            if (seconds != null && seconds > 0.0) return@runCatching (seconds * 1_000.0).toLong()
        }
        val message = error["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
        MESSAGE_RETRY_REGEX.find(message)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let {
            return@runCatching (it * 1_000.0).toLong()
        }
        null
    }.getOrNull()

    internal fun apiErrorMessage(response: String, keyToRedact: String = ""): String {
        val raw = runCatching {
            val error = json.parseToJsonElement(response).jsonObject["error"]?.jsonObject
            listOfNotNull(
                error?.get("status")?.jsonPrimitive?.contentOrNull,
                error?.get("message")?.jsonPrimitive?.contentOrNull,
            ).joinToString(": ").ifBlank { null }
        }.getOrNull() ?: response.take(200)
        return redactKey(raw, keyToRedact)
    }

    internal fun redactKey(text: String, key: String): String {
        var clean = text
        if (key.isNotEmpty()) clean = clean.replace(key, "[REDACTED]")
        val active = cleanKey()
        if (active.isNotEmpty()) clean = clean.replace(active, "[REDACTED]")
        return clean
    }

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
                response.use {
                    val body = it.body.string()
                    val retryAfter = it.header("Retry-After")
                    if (continuation.isActive) continuation.resume(HttpResult(it.code, body, retryAfter))
                }
            }
        })
    }

    internal suspend fun <T : Any> ask(
        purpose: String,
        system: String,
        model: String = GEMINI_FLASH,
        input: String,
        schema: JsonObject,
        maxTokens: Int = 16_000,
        linesAsked: Int? = null,
        useGoogleSearch: Boolean = false,
        parse: (String, AiResponseMeta) -> LyricsTranslation.Parsed<T>,
    ): AiCallResult<T> {
        val key = cleanKey()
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
                    detail = detail?.let { redactKey(it, key) },
                ),
            )
            return AiCallResult(value, failure, AiProviderId.GEMINI, groundingDomains)
        }

        if (key.isEmpty()) return AiCallResult(null, ClaudeFailure.KEY_REJECTED, AiProviderId.GEMINI)
        if (key == rejectedKey) {
            return done(ClaudeFailure.KEY_REJECTED, detail = "not sent: Gemini key was refused earlier", sent = false)
        }
        if (overBudget()) {
            return done(ClaudeFailure.BUDGET, detail = "not sent: monthly limit reached", sent = false)
        }
        if (overDailyBudget()) {
            return done(ClaudeFailure.DAILY_BUDGET, detail = "not sent: daily limit reached", sent = false)
        }
        val now = clock()
        if (now < cooldownUntil) {
            val seconds = (cooldownUntil - now + 999) / 1000
            return done(ClaudeFailure.COOLDOWN, detail = "not sent: Gemini resting ${seconds}s after rate limit", sent = false)
        }

        val url = endpointUrl(safeModel)

        suspend fun execute(includeSchema: Boolean, systemText: String): Pair<HttpResult?, ClaudeFailure?> {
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
                httpClient.newCall(request).awaitHttpResult() to null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                val failure = if (error is java.io.InterruptedIOException) ClaudeFailure.TIMEOUT else ClaudeFailure.NETWORK
                null to failure
            }
        }

        var (http, ioFailure) = execute(includeSchema = true, systemText = system)
        if (ioFailure != null || http == null) {
            return done(ioFailure ?: ClaudeFailure.NETWORK, detail = "Gemini request transport error")
        }

        // If google_search + responseSchema returns 400 INVALID_ARGUMENT, retry once
        // without responseSchema and instruct the model to return raw JSON only.
        if (useGoogleSearch && http.code == 400) {
            val retrySystem = system + "\n\nRespond ONLY with a valid JSON object matching the required fields. Do not add markdown commentary outside the JSON."
            val (retryHttp, retryIoFailure) = execute(includeSchema = false, systemText = retrySystem)
            if (retryIoFailure != null || retryHttp == null) {
                return done(retryIoFailure ?: ClaudeFailure.NETWORK, detail = "Gemini search retry transport error")
            }
            http = retryHttp
        }

        val code = http.code
        val text = http.body

        if (code in 200..299) {
            consecutive429s = 0
            val meta = parseResponseMeta(text)
            lastMeta = meta
            val inTok = meta.inputTokens ?: 0L
            val outTok = meta.outputTokens ?: 0L
            val thoughtTok = meta.thoughtsTokens ?: 0L
            val cachedTok = meta.cacheRead ?: 0L
            val searches = meta.searches ?: 0
            usageSink?.invoke(safeModel, inTok, outTok, thoughtTok, cachedTok, searches)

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
                LyricsTranslation.Parsed<T>(null, ClaudeFailure.BAD_ANSWER, detail = redactKey(error.toString(), key))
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
                rejectKey(key)
                ClaudeFailure.KEY_REJECTED
            }
            code == 429 -> {
                consecutive429s = (consecutive429s + 1).coerceAtMost(10)
                val delayMs = parseRetryDelayMs(http.retryAfter, text, consecutive429s, now)
                cooldownUntil = clock() + delayMs
                ClaudeFailure.RATE_LIMIT
            }
            code == 503 -> {
                cooldownUntil = clock() + BACKOFF_MS[0]
                ClaudeFailure.OVERLOADED
            }
            code >= 500 -> ClaudeFailure.SERVER_ERROR
            isModelGone(code, text) -> {
                modelGone.value = true
                ClaudeFailure.MODEL_GONE
            }
            code in 400..499 -> ClaudeFailure.BAD_REQUEST
            else -> ClaudeFailure.ERROR
        }
        return done(failure, httpCode = code, detail = apiErrorMessage(text, key))
    }
}
