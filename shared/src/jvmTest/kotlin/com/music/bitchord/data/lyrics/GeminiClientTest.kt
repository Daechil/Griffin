package com.music.bitchord.data.lyrics

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class GeminiClientTest {
    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true }
    private val geminiKey = "AIzaSy" + "T".repeat(33)
    private val claudeKey = "sk-ant-api03-" + "C".repeat(40)

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.start()
        GeminiClient.baseUrl = server.url("").toString().trimEnd('/')
        GeminiClient.clock = System::currentTimeMillis
        GeminiClient.apiKey = geminiKey
        GeminiClient.clearKeyRejection()
        GeminiClient.resetTransientState()
        GeminiClient.usageSink = null
        GeminiClient.overBudget = { false }
        GeminiClient.overDailyBudget = { false }

        LyricsTranslation.activeProvider = AiProviderId.CLAUDE
        LyricsTranslation.claudeEnabled = true
        LyricsTranslation.claudeApiKey = claudeKey
        LyricsTranslation.clearClaudeKeyRejection()
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_FLASH
        LyricsTranslation.geminiFreeTier = true
        LyricsTranslation.translationSpeech = LyricsTranslation.SPEECH_AUTO
        LyricsTranslation.translationMode = LyricsTranslation.MODE_NATURAL
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
        GeminiClient.baseUrl = GeminiClient.DEFAULT_BASE_URL
        GeminiClient.clock = System::currentTimeMillis
        GeminiClient.apiKey = ""
        GeminiClient.clearKeyRejection()
        GeminiClient.resetTransientState()
        GeminiClient.usageSink = null
        LyricsTranslation.activeProvider = AiProviderId.CLAUDE
        LyricsTranslation.claudeEnabled = false
        LyricsTranslation.claudeApiKey = ""
        LyricsTranslation.clearClaudeKeyRejection()
        LyricsTranslation.cacheDir = null
        LyricsTranslation.keepDir = null
        SongBackgrounds.enabled = false
        SongBackgrounds.clearAll()
    }

    private fun simpleSchema(): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("answer") { put("type", "string") }
            putJsonObject("items") {
                put("type", "array")
                putJsonObject("items") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("k") { put("type", "string") }
                    }
                    put("additionalProperties", false)
                }
            }
        }
        putJsonArray("required") { add("answer") }
        put("additionalProperties", false)
    }

    private fun geminiOkResponse(
        textJson: String,
        thoughtText: String? = null,
        finishReason: String = "STOP",
        groundingJson: String? = null,
    ): String {
        val parts = buildList {
            if (thoughtText != null) {
                add("""{"thought":true,"text":${kotlinx.serialization.json.JsonPrimitive(thoughtText)}}""")
            }
            add("""{"text":${kotlinx.serialization.json.JsonPrimitive(textJson)}}""")
        }.joinToString(",")
        val grounding = if (groundingJson != null) ""","groundingMetadata":$groundingJson""" else ""
        return """
            {
              "candidates": [
                {
                  "content": { "role": "model", "parts": [$parts] },
                  "finishReason": "$finishReason"
                  $grounding
                }
              ],
              "usageMetadata": {
                "promptTokenCount": 320,
                "candidatesTokenCount": 140,
                "thoughtsTokenCount": 50,
                "cachedContentTokenCount": 0
              }
            }
        """.trimIndent()
    }

    @Test
    fun `request contract sends x-goog-api-key header only, no query key, strips additionalProperties, enforces model allowlist and disables redirects`() = runBlocking {
        // Redirects must be disabled on the Gemini HTTP client.
        assertFalse(GeminiClient.httpClient.followRedirects)
        assertFalse(GeminiClient.httpClient.followSslRedirects)

        // Allowlist validation.
        assertEquals(GeminiClient.GEMINI_FLASH, GeminiClient.sanitizeModel(GeminiClient.GEMINI_FLASH))
        assertEquals(GeminiClient.GEMINI_FLASH_LITE, GeminiClient.sanitizeModel(GeminiClient.GEMINI_FLASH_LITE))
        assertEquals(GeminiClient.GEMINI_FLASH, GeminiClient.sanitizeModel("../evil-model"))
        assertEquals(GeminiClient.GEMINI_FLASH, GeminiClient.sanitizeModel("gemini-1.5-pro"))
        assertFailsWith<IllegalArgumentException> { GeminiClient.endpointUrl("../evil-model") }

        // Schema conversion strips additionalProperties recursively.
        val converted = GeminiClient.toGeminiResponseSchema(simpleSchema())
        assertFalse(converted.toString().contains("additionalProperties"))
        assertNotNull(converted["properties"]?.jsonObject?.get("items"))

        // Perform a real call against MockWebServer and inspect raw HTTP request.
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse("""{"answer":"ok"}""")))
        val res = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "Translate lyrics",
            model = GeminiClient.GEMINI_FLASH_LITE,
            input = """{"lines":[]}""",
            schema = simpleSchema(),
        ) { text, _ ->
            val v = json.parseToJsonElement(text).jsonObject["answer"]?.jsonPrimitive?.content
            LyricsTranslation.Parsed(v)
        }
        assertEquals("ok", res.value)
        assertNull(res.failure)

        val recorded = server.takeRequest()
        assertEquals("/v1beta/models/gemini-2.5-flash-lite:generateContent", recorded.path)
        assertFalse(recorded.path.orEmpty().contains("key="))
        assertEquals(geminiKey, recorded.getHeader("x-goog-api-key"))

        val reqBody = json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        val genConfig = reqBody["generationConfig"]!!.jsonObject
        assertEquals("application/json", genConfig["responseMimeType"]?.jsonPrimitive?.content)
        assertFalse(genConfig["responseSchema"].toString().contains("additionalProperties"))
        val safety = reqBody["safetySettings"]!!.jsonArray
        assertEquals(4, safety.size)
    }

    @Test
    fun `redirect 302 is never followed and returns NETWORK failure`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", server.url("/leaked").toString()),
        )
        val res = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }

        assertNull(res.value)
        assertEquals(ClaudeFailure.NETWORK, res.failure)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `thought parts are filtered out before JSON parsing`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                geminiOkResponse(
                    textJson = """{"answer":"clean-json"}""",
                    thoughtText = "Let me think step by step: { broken json }",
                ),
            ),
        )
        val res = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ ->
            val ans = json.parseToJsonElement(text).jsonObject["answer"]?.jsonPrimitive?.content
            LyricsTranslation.Parsed(ans)
        }
        assertEquals("clean-json", res.value)
        assertNull(res.failure)
    }

    @Test
    fun `RECITATION, SAFETY and promptFeedback blockReason map to REFUSAL`() = runBlocking {
        for (reason in listOf("RECITATION", "SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST")) {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    geminiOkResponse(textJson = """{"answer":"ignored"}""", finishReason = reason),
                ),
            )
            val res = GeminiClient.ask(
                purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
                system = "sys",
                input = "in",
                schema = simpleSchema(),
            ) { text, _ -> LyricsTranslation.Parsed(text) }
            assertNull(res.value)
            assertEquals(ClaudeFailure.REFUSAL, res.failure, "expected REFUSAL for finishReason=$reason")
        }

        // promptFeedback.blockReason
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"promptFeedback":{"blockReason":"SAFETY"}}"""),
        )
        val blocked = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }
        assertEquals(ClaudeFailure.REFUSAL, blocked.failure)
    }

    @Test
    fun `google_search parses groundingChunks and retries once without responseSchema on HTTP 400`() = runBlocking {
        // First request fails with 400 INVALID_ARGUMENT when responseSchema + google_search are combined.
        server.enqueue(
            MockResponse().setResponseCode(400).setBody("""{"error":{"status":"INVALID_ARGUMENT","message":"responseSchema not supported with tool"}}"""),
        )
        // Second request (without responseSchema) succeeds with fenced JSON + groundingChunks.
        val grounding = """
            {
              "webSearchQueries": ["YOASOBI Idol song background"],
              "groundingChunks": [
                {"web": {"uri": "https://vertexaisearch.cloud.google.com/grounding-api-redirect/abc", "title": "namu.wiki"}},
                {"web": {"uri": "https://en.wikipedia.org/wiki/Idol_(Yoasobi_song)", "title": "Wikipedia Article"}}
              ]
            }
        """.trimIndent()
        val fencedAnswer = "```json\n{\"found\":true,\"background\":\"애니메이션 오프닝 곡이에요.\",\"notes\":[],\"title\":\"아이돌\",\"confidence\":\"high\",\"sources\":[]}\n```"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(geminiOkResponse(textJson = fencedAnswer, groundingJson = grounding)),
        )

        var recordedSearches = 0
        GeminiClient.usageSink = { _, _, _, _, _, searches -> recordedSearches += searches }

        val res = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
            system = "research song",
            input = """{"title":"Idol","artist":"YOASOBI"}""",
            schema = simpleSchema(),
            useGoogleSearch = true,
        ) { text, meta ->
            val parsed = SongBackgrounds.parse(text, "ko", emptyList())!!
            LyricsTranslation.Parsed(parsed.copy(sources = (meta.groundingDomains + parsed.sources).distinct()))
        }

        assertNull(res.failure)
        val bg = assertNotNull(res.value)
        assertTrue(bg.found)
        assertEquals(listOf("namu.wiki", "en.wikipedia.org"), bg.sources)
        assertEquals(1, recordedSearches)
        assertEquals(2, server.requestCount)

        val firstReq = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val secondReq = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertTrue((firstReq["tools"] as JsonArray).toString().contains("google_search"))
        assertNotNull(firstReq["generationConfig"]?.jsonObject?.get("responseSchema"))
        assertNull(secondReq["generationConfig"]?.jsonObject?.get("responseSchema"))
    }

    @Test
    fun `429 Retry-After, JSON retryDelay, and exponential backoff set independent Gemini cooldown`() = runBlocking {
        var now = 1_000_000L
        GeminiClient.clock = { now }

        // 1. Retry-After header (seconds)
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "45").setBody("{}"))
        val r1 = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }
        assertEquals(ClaudeFailure.RATE_LIMIT, r1.failure)
        assertEquals(now + 45_000L, GeminiClient.cooldownUntil)

        // During cooldown, request is not sent and returns COOLDOWN.
        val during = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }
        assertEquals(ClaudeFailure.COOLDOWN, during.failure)
        assertEquals(1, server.requestCount)

        // 2. JSON error.details[].retryDelay
        now += 50_000L
        server.enqueue(
            MockResponse().setResponseCode(429).setBody(
                """{"error":{"status":"RESOURCE_EXHAUSTED","message":"quota","details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"23s"}]}}""",
            ),
        )
        val r2 = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }
        assertEquals(ClaudeFailure.RATE_LIMIT, r2.failure)
        assertEquals(now + 23_000L, GeminiClient.cooldownUntil)

        // 3. Fallback exponential backoff (15s -> 30s -> 60s)
        assertEquals(15_000L, GeminiClient.parseRetryDelayMs(null, "{}", consecutiveCount = 1, nowMs = now))
        assertEquals(30_000L, GeminiClient.parseRetryDelayMs(null, "{}", consecutiveCount = 2, nowMs = now))
        assertEquals(60_000L, GeminiClient.parseRetryDelayMs(null, "{}", consecutiveCount = 3, nowMs = now))
    }

    @Test
    fun `401 and 403 reject Gemini key independently without affecting Claude key state or leaking key`() = runBlocking {
        assertTrue(LyricsTranslation.claudeKeyUsable)
        assertFalse(LyricsTranslation.claudeKeyRejected.value)

        server.enqueue(
            MockResponse().setResponseCode(403).setBody("""{"error":{"status":"PERMISSION_DENIED","message":"API key $geminiKey invalid"}}"""),
        )
        val res = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }

        assertEquals(ClaudeFailure.KEY_REJECTED, res.failure)
        assertTrue(GeminiClient.keyRejected.value)
        assertFalse(GeminiClient.keyUsable)

        // Claude key remains completely unaffected!
        assertTrue(LyricsTranslation.claudeKeyUsable)
        assertFalse(LyricsTranslation.claudeKeyRejected.value)

        // Diagnostics log must never leak the API key.
        val latest = ClaudeDiagnostics.entries.value.firstOrNull()
        assertNotNull(latest)
        assertEquals("gemini", latest.provider)
        assertFalse(latest.detail.orEmpty().contains(geminiKey))
    }

    @Test
    fun `provider switching keeps Claude cache keys intact and separates Gemini cache`() = runBlocking {
        val dir = Files.createTempDirectory("gemini-cache-test").toFile()
        LyricsTranslation.cacheDir = dir
        LyricsTranslation.keepDir = dir

        // Verify exact legacy Claude cache key prefix strings are 100% unchanged.
        assertEquals("claude\u0000auto\u0000natural\u0000track-1", LyricsTranslation.claudeTranslationCachePrefix("track-1"))
        assertEquals("gemini\u0000gemini-2.5-flash\u0000auto\u0000natural\u0000track-1", LyricsTranslation.geminiTranslationCachePrefix("track-1"))
        assertEquals("gemini_reading\u0000gemini-2.5-flash\u0000track-1", LyricsTranslation.geminiReadingCachePrefix("track-1"))
        assertEquals("gemini_furigana\u0000gemini-2.5-flash\u0000track-1", LyricsTranslation.geminiFuriganaCachePrefix("track-1"))
        assertEquals("gemini_meaning\u0000gemini-2.5-flash\u0000track-1", LyricsTranslation.geminiMeaningCachePrefix("track-1"))
        assertNotEquals(
            SongBackgrounds.keyOf("Lemon", "米津玄師"),
            SongBackgrounds.geminiKeyOf("Lemon", "米津玄師"),
        )

        // Run a real Gemini translation through LyricsTranslation.translate.
        LyricsTranslation.activeProvider = AiProviderId.GEMINI
        val lines = listOf(LyricLine(0, "Hello world"), LyricLine(1000, "Good night"))
        val geminiPayload = """{"source_language":"en","declined_reason":"","translations":[{"i":0,"t":"안녕 세상"},{"i":1,"t":"잘 자"}]}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse(geminiPayload)))

        val first = LyricsTranslation.translate("track-1", lines, "ko")
        assertTrue(first is LyricsTranslation.Result.Translated)
        assertEquals(LyricsTranslation.Engine.GEMINI, first.engine)
        assertFalse(first.fromCache)
        assertEquals(listOf("안녕 세상", "잘 자"), first.lines.map { it.text })
        assertEquals(1, server.requestCount)

        // Second call hits Gemini cache with 0 network calls.
        val second = LyricsTranslation.translate("track-1", lines, "ko")
        assertTrue(second is LyricsTranslation.Result.Translated)
        assertEquals(LyricsTranslation.Engine.GEMINI, second.engine)
        assertTrue(second.fromCache)
        assertEquals(1, server.requestCount)

        // Switching to CLAUDE with cacheOnly=true does NOT return Gemini's cache under Claude's key.
        LyricsTranslation.activeProvider = AiProviderId.CLAUDE
        val claudeCacheOnly = LyricsTranslation.translate("track-1", lines, "ko", cacheOnly = true)
        assertEquals(LyricsTranslation.Result.Unavailable, claudeCacheOnly)

        // Switching back to GEMINI still hits Gemini's cache and preserves Claude key.
        LyricsTranslation.activeProvider = AiProviderId.GEMINI
        val geminiAgain = LyricsTranslation.translate("track-1", lines, "ko", cacheOnly = true)
        assertTrue(geminiAgain is LyricsTranslation.Result.Translated)
        assertEquals(LyricsTranslation.Engine.GEMINI, geminiAgain.engine)
        assertEquals(claudeKey, LyricsTranslation.claudeApiKey)
        assertEquals(geminiKey, GeminiClient.apiKey)
    }

    @Test
    fun `Gemini explain tags SongMeaning with gemini provider and caches separately`() = runBlocking {
        val dir = Files.createTempDirectory("gemini-meaning-test").toFile()
        LyricsTranslation.cacheDir = dir
        LyricsTranslation.keepDir = dir
        LyricsTranslation.activeProvider = AiProviderId.GEMINI

        val meaningJson = """{"summary":"희망을 노래하는 곡이에요.","meaning":"어둠 속에서도 빛을 찾는 이야기예요.","highlights":[{"line":"Hello world","note":"세상을 향한 인사예요."}]}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse(meaningJson)))

        val res = LyricsTranslation.explain("track-m1", "Hello", "Artist", listOf(LyricLine(0, "Hello world")), "ko")
        assertTrue(res is LyricsTranslation.MeaningResult.Ready)
        assertEquals("gemini", res.meaning.provider)
        assertEquals("희망을 노래하는 곡이에요.", res.meaning.summary)
    }
}
