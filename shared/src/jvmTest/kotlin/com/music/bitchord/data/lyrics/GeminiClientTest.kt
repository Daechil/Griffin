package com.music.bitchord.data.lyrics

import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.QueueDuplicates
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy

class GeminiClientTest {
    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true }
    private val geminiKey = "AIzaSy" + "T".repeat(33)
    private val geminiAuthKey = "AQ." + "A".repeat(48)
    private val claudeKey = "sk-ant-api03-" + "C".repeat(40)

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.start()
        GeminiClient.testBaseUrlOverride = server.url("").toString().trimEnd('/')
        GeminiClient.testHttpClient = null
        GeminiClient.totalCallTimeoutMs = 90_000L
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
        LyricsTranslation.geminiModel = GeminiClient.DEFAULT_MODEL
        LyricsTranslation.geminiFreeTier = true
        LyricsTranslation.translationSpeech = LyricsTranslation.SPEECH_AUTO
        LyricsTranslation.translationMode = LyricsTranslation.MODE_NATURAL
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
        GeminiClient.testBaseUrlOverride = null
        GeminiClient.testHttpClient = null
        GeminiClient.totalCallTimeoutMs = 90_000L
        GeminiClient.clock = System::currentTimeMillis
        GeminiClient.apiKey = ""
        GeminiClient.clearKeyRejection()
        GeminiClient.resetTransientState()
        GeminiClient.usageSink = null
        LyricsTranslation.activeProvider = AiProviderId.CLAUDE
        LyricsTranslation.claudeEnabled = false
        LyricsTranslation.claudeApiKey = ""
        LyricsTranslation.clearClaudeKeyRejection()
        LyricsTranslation.geminiModel = GeminiClient.DEFAULT_MODEL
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
        promptTokens: Long = 320,
        cachedTokens: Long = 0,
        modelVersion: String? = GeminiClient.GEMINI_35_FLASH_LITE,
    ): String {
        val parts = buildList {
            if (thoughtText != null) {
                add("""{"thought":true,"text":${kotlinx.serialization.json.JsonPrimitive(thoughtText)}}""")
            }
            add("""{"text":${kotlinx.serialization.json.JsonPrimitive(textJson)}}""")
        }.joinToString(",")
        val grounding = if (groundingJson != null) ""","groundingMetadata":$groundingJson""" else ""
        val versionField = if (modelVersion != null) ""","modelVersion":"$modelVersion"""" else ""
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
                "promptTokenCount": $promptTokens,
                "candidatesTokenCount": 140,
                "thoughtsTokenCount": 50,
                "cachedContentTokenCount": $cachedTokens
              }
              $versionField
            }
        """.trimIndent()
    }

    @Test
    fun `request contract sends x-goog-api-key header only, no query key, strips additionalProperties, enforces allowlist, HTTPS and disables redirects`() = runBlocking {
        // Redirects must be disabled on the Gemini HTTP client.
        assertFalse(GeminiClient.httpClient.followRedirects)
        assertFalse(GeminiClient.httpClient.followSslRedirects)

        // Allowlist and Dec-2026 migration validation ([P2-08]).
        assertEquals(GeminiClient.GEMINI_35_FLASH_LITE, GeminiClient.sanitizeModel(GeminiClient.GEMINI_35_FLASH_LITE))
        assertEquals(GeminiClient.GEMINI_FLASH_LITE, GeminiClient.sanitizeModel(GeminiClient.GEMINI_FLASH_LITE))
        assertEquals(GeminiClient.GEMINI_35_FLASH_LITE, GeminiClient.sanitizeModel(GeminiClient.GEMINI_FLASH))
        assertEquals(GeminiClient.GEMINI_35_FLASH_LITE, GeminiClient.sanitizeModel("../evil-model"))
        assertEquals(GeminiClient.GEMINI_35_FLASH_LITE, GeminiClient.sanitizeModel("gemini-1.5-pro"))
        assertFailsWith<IllegalArgumentException> { GeminiClient.endpointUrl("../evil-model") }

        // HTTPS transport hardening: production path is fixed HTTPS; non-loopback HTTP is rejected.
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent",
            GeminiClient.endpointUrl(GeminiClient.GEMINI_35_FLASH_LITE, baseOverride = null),
        )
        assertFailsWith<IllegalArgumentException> {
            GeminiClient.endpointUrl(GeminiClient.GEMINI_35_FLASH_LITE, baseOverride = "http://generativelanguage.googleapis.com")
        }
        assertFailsWith<IllegalArgumentException> {
            GeminiClient.endpointUrl(GeminiClient.GEMINI_35_FLASH_LITE, baseOverride = "http://example.com")
        }

        // Schema conversion strips additionalProperties recursively.
        val converted = GeminiClient.toGeminiResponseSchema(simpleSchema())
        assertFalse(converted.toString().contains("additionalProperties"))
        assertNotNull(converted["properties"]?.jsonObject?.get("items"))

        // Gemini 3.5 Flash-Lite uses thinkingLevel; Gemini 2.5 Flash-Lite uses thinkingBudget.
        val body35 = GeminiClient.buildRequestBody(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            model = GeminiClient.GEMINI_35_FLASH_LITE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
            maxTokens = 1000,
            useGoogleSearch = false,
            includeResponseSchema = true,
        )
        val thinking35 = body35["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject
        assertEquals("LOW", thinking35["thinkingLevel"]?.jsonPrimitive?.content)
        assertNull(thinking35["thinkingBudget"])

        val body25 = GeminiClient.buildRequestBody(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            model = GeminiClient.GEMINI_FLASH_LITE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
            maxTokens = 1000,
            useGoogleSearch = false,
            includeResponseSchema = true,
        )
        val thinking25 = body25["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject
        assertEquals("512", thinking25["thinkingBudget"]?.jsonPrimitive?.content)
        assertNull(thinking25["thinkingLevel"])

        // Perform a real call against MockWebServer and inspect raw HTTP request.
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse("""{"answer":"ok"}""")))
        val res = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "Translate lyrics",
            model = GeminiClient.GEMINI_35_FLASH_LITE,
            input = """{"lines":[]}""",
            schema = simpleSchema(),
        ) { text, _ ->
            val v = json.parseToJsonElement(text).jsonObject["answer"]?.jsonPrimitive?.content
            LyricsTranslation.Parsed(v)
        }
        assertEquals("ok", res.value)
        assertNull(res.failure)

        val recorded = server.takeRequest()
        assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", recorded.path)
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
    fun `P1-02 disconnect after headers and body read timeout complete without hanging`() = runBlocking {
        // 1. Immediate disconnect while reading body after HTTP 200 headers.
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"partial")
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        val disconnectRes = withTimeout(5_000L) {
            GeminiClient.ask(
                purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
                system = "sys",
                input = "in",
                schema = simpleSchema(),
            ) { text, _ -> LyricsTranslation.Parsed(text) }
        }
        assertNull(disconnectRes.value)
        assertEquals(ClaudeFailure.NETWORK, disconnectRes.failure)

        // 2. Body read timeout after headers arrive cleanly.
        GeminiClient.testHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .readTimeout(150, TimeUnit.MILLISECONDS)
            .callTimeout(500, TimeUnit.MILLISECONDS)
            .build()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"candidates":[]}""")
                .throttleBody(1, 300, TimeUnit.MILLISECONDS),
        )
        val timeoutRes = withTimeout(5_000L) {
            GeminiClient.ask(
                purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
                system = "sys",
                input = "in",
                schema = simpleSchema(),
            ) { text, _ -> LyricsTranslation.Parsed(text) }
        }
        assertNull(timeoutRes.value)
        assertEquals(ClaudeFailure.TIMEOUT, timeoutRes.failure)

        // 3. SongBackgrounds.ensure with concurrent waiter does not hang when body disconnects.
        GeminiClient.testHttpClient = null
        LyricsTranslation.activeProvider = AiProviderId.GEMINI
        LyricsTranslation.geminiFreeTier = false
        SongBackgrounds.enabled = true
        val bgServer = MockWebServer()
        bgServer.start()
        try {
            GeminiClient.testBaseUrlOverride = bgServer.url("").toString().trimEnd('/')
            repeat(2) {
                bgServer.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"partial")
                        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
                )
            }
            val song = SongBackgrounds.SongName("HangCheck", "Artist")
            val (firstBg, secondBg) = withTimeout(5_000L) {
                val d1 = async(Dispatchers.IO) { SongBackgrounds.ensure(song, "ko", listOf("line one")) }
                val d2 = async(Dispatchers.IO) { SongBackgrounds.ensure(song, "ko", listOf("line one")) }
                d1.await() to d2.await()
            }
            assertNull(firstBg)
            assertNull(secondBg)
        } finally {
            bgServer.shutdown()
            GeminiClient.testBaseUrlOverride = server.url("").toString().trimEnd('/')
        }
    }

    @Test
    fun `P1-03 submitAhead refuses to send Claude batch when Gemini is active`() = runBlocking {
        LyricsTranslation.activeProvider = AiProviderId.GEMINI
        val req = buildJsonObject { put("model", LyricsTranslation.CLAUDE_HAIKU) }
        val submitted = LyricsTranslation.submitAhead(listOf("t0" to req), LyricsTranslation.CLAUDE_HAIKU)
        assertNull(submitted.batchId)
        assertEquals(ClaudeFailure.BAD_REQUEST, submitted.failure)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `P1-05 diagnostics file and copy text never leak boundary-cut keys or lyric sentinels`() = runBlocking {
        val dir = Files.createTempDirectory("gemini-diag-test").toFile()
        LyricsTranslation.cacheDir = dir
        LyricsTranslation.keepDir = dir
        ClaudeDiagnostics.clear()

        val lyricSentinel = "LYRIC_SENTINEL_DO_NOT_LEAK_9981"
        val boundaryBody = "x".repeat(190) + geminiAuthKey + " " + lyricSentinel + " " + geminiKey

        // 1. Non-JSON error body with key straddling 200-char boundary + lyric sentinel.
        server.enqueue(MockResponse().setResponseCode(500).setBody(boundaryBody))
        GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }

        // 2. JSON error body reflecting key and lyric sentinel in error.message.
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"Invalid key $geminiAuthKey near $lyricSentinel"}}""",
            ),
        )
        GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }

        // 3. Parse exception containing lyric sentinel and key in exception message.
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse("""{"answer":"ok"}""")))
        GeminiClient.ask<String>(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { _, _ -> throw IllegalStateException("failed parsing $lyricSentinel with $geminiKey") }

        // 4. declined_reason quoting lyrics.
        val declinedJson = """{"source_language":"en","declined_reason":"Cannot translate copyrighted line: $lyricSentinel","translations":[]}"""
        val parsedDecline = LyricsTranslation.parseTranslation(declinedJson, listOf(lyricSentinel), LyricsTranslation.AnswerShape.INDEXED)
        assertEquals(ClaudeFailure.REFUSAL, parsedDecline.failure)
        assertFalse(parsedDecline.detail.orEmpty().contains(lyricSentinel))

        // 5. sanitizeDetail masks BEFORE truncating even if caller passes a 400-char string with key at boundary.
        val masked = ClaudeDiagnostics.sanitizeDetail("a".repeat(295) + geminiAuthKey + "z", geminiAuthKey)!!
        assertFalse(masked.contains("AQ."))
        assertFalse(masked.contains(geminiAuthKey.take(10)))

        // Inspect memory entries, persisted JSON file, and clipboard copy text.
        val copyText = ClaudeDiagnostics.formatCopyText("2.1.0", ClaudeDiagnostics.entries.value)
        val diagFile = File(dir, "claude_diagnostics_v1.json")
        assertTrue(diagFile.isFile)
        val fileText = diagFile.readText()

        for (surface in listOf(copyText, fileText)) {
            assertFalse(surface.contains(lyricSentinel), "lyric sentinel leaked in diagnostics")
            assertFalse(surface.contains(geminiKey.take(12)), "AIza key fragment leaked in diagnostics")
            assertFalse(surface.contains(geminiAuthKey.take(12)), "AQ. key fragment leaked in diagnostics")
        }
        assertTrue(copyText.startsWith("Griffin 2.1.0 · AI log ("))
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
    fun `thought parts are filtered out and modelVersion is recorded`() = runBlocking {
        ClaudeDiagnostics.clear()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                geminiOkResponse(
                    textJson = """{"answer":"clean-json"}""",
                    thoughtText = "Let me think step by step: { broken json }",
                    modelVersion = "gemini-3.5-flash-lite-001",
                ),
            ),
        )
        val res = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            model = GeminiClient.GEMINI_35_FLASH_LITE,
            input = "in",
            schema = simpleSchema(),
        ) { text, meta ->
            assertEquals("gemini-3.5-flash-lite-001", meta.modelVersion)
            val ans = json.parseToJsonElement(text).jsonObject["answer"]?.jsonPrimitive?.content
            LyricsTranslation.Parsed(ans)
        }
        assertEquals("clean-json", res.value)
        assertNull(res.failure)
        val entry = ClaudeDiagnostics.entries.value.first()
        assertEquals("gemini-3.5-flash-lite-001", entry.responseModel)
        assertTrue(ClaudeDiagnostics.formatCopyText("2.1.0", listOf(entry)).contains("-> gemini-3.5-flash-lite-001"))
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
    fun `P2-05 cached tokens are subtracted from promptTokenCount and search units follow model pricing`() = runBlocking {
        var capturedIn = -1L
        var capturedCached = -1L
        var capturedSearches = -1
        var capturedFreeTier: Boolean? = null
        GeminiClient.usageSink = { _, inTok, _, _, cachedTok, searches, freeTier ->
            capturedIn = inTok
            capturedCached = cachedTok
            capturedSearches = searches
            capturedFreeTier = freeTier
        }

        val grounding3Queries = """
            {
              "webSearchQueries": ["q1", "q2", "q3"],
              "groundingChunks": [{"web": {"uri": "https://namu.wiki/w/test", "title": "namu.wiki"}}]
            }
        """.trimIndent()

        // 1. Gemini 3.5 Flash-Lite: 1000 total prompt - 400 cached = 600 regular input, 3 search queries.
        LyricsTranslation.geminiFreeTier = false
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                geminiOkResponse(
                    textJson = """{"answer":"ok"}""",
                    groundingJson = grounding3Queries,
                    promptTokens = 1000,
                    cachedTokens = 400,
                    modelVersion = GeminiClient.GEMINI_35_FLASH_LITE,
                ),
            ),
        )
        GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
            model = GeminiClient.GEMINI_35_FLASH_LITE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
            useGoogleSearch = true,
        ) { text, _ -> LyricsTranslation.Parsed(text) }

        assertEquals(600L, capturedIn)
        assertEquals(400L, capturedCached)
        assertEquals(3, capturedSearches)
        assertEquals(false, capturedFreeTier)

        // 2. Gemini 2.5 Flash-Lite: billed per grounded prompt (1 even for 3 webSearchQueries).
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                geminiOkResponse(
                    textJson = """{"answer":"ok"}""",
                    groundingJson = grounding3Queries,
                    promptTokens = 500,
                    cachedTokens = 600, // clamped to promptTokens
                    modelVersion = GeminiClient.GEMINI_FLASH_LITE,
                ),
            ),
        )
        GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
            model = GeminiClient.GEMINI_FLASH_LITE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
            useGoogleSearch = true,
        ) { text, _ -> LyricsTranslation.Parsed(text) }

        assertEquals(0L, capturedIn)
        assertEquals(500L, capturedCached)
        assertEquals(1, capturedSearches)
    }

    @Test
    fun `P2-09 grounding rejects non-host sentences, cleans quoted titles and sources, limits 400 retry and shares timeout`() = runBlocking {
        LyricsTranslation.geminiFreeTier = false
        // 1. Grounding chunks with sentence title + vertex redirect must be rejected; valid hosts accepted.
        server.enqueue(
            MockResponse().setResponseCode(400).setBody("""{"error":{"status":"INVALID_ARGUMENT","message":"responseSchema not supported with tool"}}"""),
        )
        val grounding = """
            {
              "webSearchQueries": ["YOASOBI Idol song background"],
              "groundingChunks": [
                {"web": {"uri": "https://vertexaisearch.cloud.google.com/grounding-api-redirect/abc", "title": "namu.wiki"}},
                {"web": {"uri": "https://vertexaisearch.cloud.google.com/grounding-api-redirect/def", "title": "Not a host sentence with lyric words"}},
                {"web": {"uri": "https://vertexaisearch.cloud.google.com/grounding-api-redirect/ghi", "title": "bad.sentence with spaces"}},
                {"web": {"uri": "https://en.wikipedia.org/wiki/Idol_(Yoasobi_song)", "title": "Wikipedia Article"}}
              ]
            }
        """.trimIndent()
        val lyricLine = "무적의 미소로 세상을 사로잡는 아이돌의 노래"
        val fencedAnswer = "```json\n{\"found\":true,\"background\":\"애니메이션 오프닝 곡이에요.\",\"notes\":[],\"title\":\"$lyricLine\",\"confidence\":\"high\",\"sources\":[\"$lyricLine\",\"vocadb.net\",\"not a domain\"]}\n```"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(geminiOkResponse(textJson = fencedAnswer, groundingJson = grounding)),
        )

        val res = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
            system = "research song",
            input = """{"title":"Idol","artist":"YOASOBI"}""",
            schema = simpleSchema(),
            useGoogleSearch = true,
        ) { text, meta ->
            val parsed = SongBackgrounds.parse(text, "ko", listOf(lyricLine))!!
            val cleaned = SongBackgrounds.clean(
                parsed.copy(sources = SongBackgrounds.sanitizeGeminiSources(meta.groundingDomains)),
                listOf(lyricLine),
            )
            LyricsTranslation.Parsed(cleaned)
        }

        assertNull(res.failure)
        val bg = assertNotNull(res.value)
        assertTrue(bg.found)
        assertEquals("", bg.title) // quoted lyric title dropped
        assertEquals(listOf("namu.wiki", "en.wikipedia.org"), bg.sources)
        assertEquals(2, server.requestCount)

        // 2. Non-schema HTTP 400 (e.g. invalid contents) must NOT trigger a second request.
        server.enqueue(
            MockResponse().setResponseCode(400).setBody("""{"error":{"status":"INVALID_ARGUMENT","message":"Invalid value at contents"}}"""),
        )
        val badReq = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
            system = "research song",
            input = "bad",
            schema = simpleSchema(),
            useGoogleSearch = true,
        ) { text, _ -> LyricsTranslation.Parsed(text) }
        assertEquals(ClaudeFailure.BAD_REQUEST, badReq.failure)
        assertEquals(3, server.requestCount) // only +1, no retry

        // 3. Shared total timeout budget: if first attempt consumes totalCallTimeoutMs, retry does not run past it.
        GeminiClient.totalCallTimeoutMs = 200L
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBodyDelay(180, TimeUnit.MILLISECONDS)
                .setBody("""{"error":{"status":"INVALID_ARGUMENT","message":"responseSchema not supported with tool"}}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(500, TimeUnit.MILLISECONDS)
                .setBody(geminiOkResponse("""{"answer":"too-late"}""")),
        )
        val timedOut = withTimeout(5_000L) {
            GeminiClient.ask(
                purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
                system = "research song",
                input = "in",
                schema = simpleSchema(),
                useGoogleSearch = true,
            ) { text, _ -> LyricsTranslation.Parsed(text) }
        }
        assertNull(timedOut.value)
        assertEquals(ClaudeFailure.TIMEOUT, timedOut.failure)
    }

    @Test
    fun `P2-10 Retry-After ignores negative or signed values and prevents Long overflow`() = runBlocking {
        var now = 1_000_000L
        GeminiClient.clock = { now }

        val jsonWith12s = """{"error":{"status":"RESOURCE_EXHAUSTED","message":"quota","details":[{"retryDelay":"12s"}]}}"""

        // Negative and leading-sign headers are ignored -> fall through to JSON retryDelay (12s) or backoff (15s).
        assertEquals(12_000L, GeminiClient.parseRetryDelayMs("-1", jsonWith12s, consecutiveCount = 1, nowMs = now))
        assertEquals(15_000L, GeminiClient.parseRetryDelayMs("-1", "{}", consecutiveCount = 1, nowMs = now))
        assertEquals(30_000L, GeminiClient.parseRetryDelayMs("-60", "{}", consecutiveCount = 2, nowMs = now))
        assertEquals(12_000L, GeminiClient.parseRetryDelayMs("+5", jsonWith12s, consecutiveCount = 1, nowMs = now))
        assertEquals(12_000L, GeminiClient.parseRetryDelayMs("not-a-number", jsonWith12s, consecutiveCount = 1, nowMs = now))

        // Long.MAX_VALUE and arbitrarily huge positive integers clamp in seconds first -> 300s (never overflow to 1s).
        assertEquals(300_000L, GeminiClient.parseRetryDelayMs(Long.MAX_VALUE.toString(), "{}", consecutiveCount = 1, nowMs = now))
        assertEquals(300_000L, GeminiClient.parseRetryDelayMs("9".repeat(30), "{}", consecutiveCount = 1, nowMs = now))
        assertEquals(45_000L, GeminiClient.parseRetryDelayMs("45", "{}", consecutiveCount = 1, nowMs = now))

        // 429 integration check with Retry-After header & cooldown enforcement.
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "45").setBody("{}"))
        val r1 = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }
        assertEquals(ClaudeFailure.RATE_LIMIT, r1.failure)
        assertEquals(now + 45_000L, GeminiClient.cooldownUntil)

        val during = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            input = "in",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }
        assertEquals(ClaudeFailure.COOLDOWN, during.failure)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `P2-04 late 401 or 404 from old key or old model does not pollute new key or model`() = runBlocking {
        val requestStarted = CountDownLatch(1)
        val releaseResponse = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestStarted.countDown()
                releaseResponse.await(5, TimeUnit.SECONDS)
                return when {
                    request.path.orEmpty().contains("gemini-2.5-flash-lite") ->
                        MockResponse().setResponseCode(404).setBody("""{"error":{"status":"NOT_FOUND","message":"models/gemini-2.5-flash-lite not found"}}""")
                    else ->
                        MockResponse().setResponseCode(401).setBody("""{"error":{"status":"UNAUTHENTICATED","message":"old key invalid"}}""")
                }
            }
        }

        // 1. Old key fires request, then user replaces key BEFORE 401 returns.
        val oldKey = geminiKey
        val newKey = "AQ." + "Z".repeat(48)
        GeminiClient.apiKey = oldKey
        val inFlight = async(Dispatchers.IO) {
            GeminiClient.ask(
                purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
                model = GeminiClient.GEMINI_35_FLASH_LITE,
                system = "sys",
                input = "in",
                schema = simpleSchema(),
            ) { text, _ -> LyricsTranslation.Parsed(text) }
        }
        assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
        GeminiClient.apiKey = newKey // bumps key generation
        releaseResponse.countDown()

        val result = inFlight.await()
        assertEquals(ClaudeFailure.KEY_REJECTED, result.failure)
        // New key MUST remain usable and not rejected!
        assertFalse(GeminiClient.keyRejected.value)
        assertTrue(GeminiClient.keyUsable)

        // 2. Old model fires request, then user switches model BEFORE 404 returns.
        val req2Started = CountDownLatch(1)
        val release2 = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                req2Started.countDown()
                release2.await(5, TimeUnit.SECONDS)
                return MockResponse().setResponseCode(404).setBody("""{"error":{"status":"NOT_FOUND","message":"model retired"}}""")
            }
        }
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_FLASH_LITE
        val inFlight404 = async(Dispatchers.IO) {
            GeminiClient.ask(
                purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
                model = GeminiClient.GEMINI_FLASH_LITE,
                system = "sys",
                input = "in",
                schema = simpleSchema(),
            ) { text, _ -> LyricsTranslation.Parsed(text) }
        }
        assertTrue(req2Started.await(5, TimeUnit.SECONDS))
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_35_FLASH_LITE // bumps model generation & clears modelGone
        release2.countDown()

        val res404 = inFlight404.await()
        assertEquals(ClaudeFailure.MODEL_GONE, res404.failure)
        assertFalse(GeminiClient.modelGone.value)
    }

    @Test
    fun `P2-03 explain snapshots provider and model and aborts unsent follow-up when switched mid-flight`() = runBlocking {
        val dir = Files.createTempDirectory("gemini-snapshot-test").toFile()
        LyricsTranslation.cacheDir = dir
        LyricsTranslation.keepDir = dir
        LyricsTranslation.activeProvider = AiProviderId.GEMINI
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_35_FLASH_LITE
        LyricsTranslation.geminiFreeTier = false
        SongBackgrounds.enabled = true

        val bgStarted = CountDownLatch(1)
        val releaseBg = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                bgStarted.countDown()
                releaseBg.await(5, TimeUnit.SECONDS)
                val bgJson = """{"found":true,"background":"배경 설명이에요.","notes":[],"title":"","confidence":"high","sources":["namu.wiki"]}"""
                return MockResponse().setResponseCode(200).setBody(geminiOkResponse(bgJson))
            }
        }

        val explainTask = async(Dispatchers.IO) {
            LyricsTranslation.explain(
                trackId = "snap-1",
                title = "SnapSong",
                artist = "SnapArtist",
                lines = listOf(LyricLine(0, "Hello world")),
                targetLanguageTag = "ko",
            )
        }
        assertTrue(bgStarted.await(5, TimeUnit.SECONDS))
        // User switches model while background request is still in flight.
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_FLASH_LITE
        releaseBg.countDown()

        val meaningResult = explainTask.await()
        // Unsent follow-up explanation request must be aborted -> only 1 HTTP call (background), not 2.
        assertEquals(LyricsTranslation.MeaningResult.Unavailable, meaningResult)
        assertEquals(1, server.requestCount)
        // Background result must be stored under the ORIGINAL snapshotted model, NOT the newly switched model!
        assertNotNull(SongBackgrounds.stored("SnapSong", "SnapArtist", provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_35_FLASH_LITE))
        assertNull(SongBackgrounds.stored("SnapSong", "SnapArtist", provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_FLASH_LITE))
    }

    @Test
    fun `P2-01 QueueDuplicates and OriginalNames use aiKeyUsable for Gemini-only and rejected-Claude setups`() = runBlocking {
        // 1. Gemini-only (no Claude key)
        LyricsTranslation.activeProvider = AiProviderId.GEMINI
        LyricsTranslation.claudeEnabled = true
        LyricsTranslation.claudeApiKey = ""
        GeminiClient.apiKey = geminiKey
        assertTrue(LyricsTranslation.aiKeyUsable)
        assertFalse(LyricsTranslation.claudeKeyUsable)

        val stagesGeminiOnly = OriginalNames.crossCatalogueStages(
            videoId = null,
            title = "발묘",
            artist = "나나호시 관현악단",
            durationSec = 200,
            allowClaude = true,
        )
        // Apple Music + YouTube Music + AI stage = 3 stages
        assertEquals(3, stagesGeminiOnly.size)

        // QueueDuplicates calls Gemini when only Gemini key is configured.
        val queueJson = """{"groups":[{"items":[0,1],"titles":"same words","reason":"같은 음원이에요."}]}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse(queueJson)))
        val songs = listOf(
            Song(videoId = "v1", title = "Song A", artist = "Artist X", thumbnailUrl = null, durationText = "3:20"),
            Song(videoId = "v2", title = "Song A (Official MV)", artist = "Artist X Channel", thumbnailUrl = null, durationText = "3:25", isVideo = true),
        )
        val groups = QueueDuplicates.find(songs, protectedCount = 1, useClaude = true)
        assertEquals(1, server.requestCount)
        assertEquals(1, groups.size)
        assertTrue(groups.first().byClaude)

        // 2. Claude key set & rejected while Gemini is active -> AI stage still runs!
        LyricsTranslation.claudeApiKey = claudeKey
        LyricsTranslation.rejectKey(claudeKey)
        assertFalse(LyricsTranslation.claudeKeyUsable)
        assertTrue(LyricsTranslation.aiKeyUsable)
        assertEquals(
            3,
            OriginalNames.crossCatalogueStages(null, "발묘", "나나호시 관현악단", 200, allowClaude = true).size,
        )

        // 3. Active provider is Claude with rejected Claude key (Gemini key valid) -> AI stage skipped!
        LyricsTranslation.activeProvider = AiProviderId.CLAUDE
        assertFalse(LyricsTranslation.aiKeyUsable)
        assertEquals(
            2,
            OriginalNames.crossCatalogueStages(null, "발묘", "나나호시 관현악단", 200, allowClaude = true).size,
        )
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
        assertEquals("gemini\u0000gemini-3.5-flash-lite\u0000auto\u0000natural\u0000track-1", LyricsTranslation.geminiTranslationCachePrefix("track-1"))
        assertEquals("gemini_reading\u0000gemini-3.5-flash-lite\u0000track-1", LyricsTranslation.geminiReadingCachePrefix("track-1"))
        assertEquals("gemini_furigana\u0000gemini-3.5-flash-lite\u0000track-1", LyricsTranslation.geminiFuriganaCachePrefix("track-1"))
        assertEquals("gemini_meaning\u0000gemini-3.5-flash-lite\u0000track-1", LyricsTranslation.geminiMeaningCachePrefix("track-1"))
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

    @Test
    fun `free tier gemini-3-5-flash-lite skips new Google Search without HTTP calls or negative cache`() = runBlocking {
        val dir = Files.createTempDirectory("gemini-free35-skip-test").toFile()
        LyricsTranslation.cacheDir = dir
        LyricsTranslation.keepDir = dir
        LyricsTranslation.activeProvider = AiProviderId.GEMINI
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_35_FLASH_LITE
        LyricsTranslation.geminiFreeTier = true
        SongBackgrounds.enabled = true
        ClaudeDiagnostics.clear()

        // 1. supportsGoogleSearch contract across tiers & models
        assertFalse(GeminiClient.supportsGoogleSearch(GeminiClient.GEMINI_35_FLASH_LITE, freeTier = true))
        assertFalse(GeminiClient.supportsGoogleSearch(GeminiClient.GEMINI_FLASH, freeTier = true))
        assertTrue(GeminiClient.supportsGoogleSearch(GeminiClient.GEMINI_35_FLASH_LITE, freeTier = false))
        assertTrue(GeminiClient.supportsGoogleSearch(GeminiClient.GEMINI_FLASH_LITE, freeTier = true))
        assertTrue(GeminiClient.supportsGoogleSearch(GeminiClient.GEMINI_FLASH_LITE, freeTier = false))

        // 2. toLookUp, ensure, and direct ask(useGoogleSearch = true) send 0 HTTP requests and write no negative cache.
        SongBackgrounds.noteSong("free35-track", "FreeSong", "FreeArtist")
        assertNull(SongBackgrounds.toLookUp("free35-track", provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_35_FLASH_LITE))

        val ensured = SongBackgrounds.ensure(
            SongBackgrounds.SongName("FreeSong", "FreeArtist"),
            "ko",
            listOf("가사 첫 줄"),
            provider = AiProviderId.GEMINI,
            geminiModel = GeminiClient.GEMINI_35_FLASH_LITE,
        )
        assertNull(ensured)
        assertNull(SongBackgrounds.stored("FreeSong", "FreeArtist", provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_35_FLASH_LITE))
        val bgDir = File(dir, SongBackgrounds.DIRECTORY)
        assertTrue(!bgDir.exists() || bgDir.listFiles().orEmpty().isEmpty(), "must not persist negative cache on free 3.5 skip")

        val directSearch = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
            system = "research song",
            model = GeminiClient.GEMINI_35_FLASH_LITE,
            input = """{"title":"SECRET_LYRIC_LINE"}""",
            schema = simpleSchema(),
            useGoogleSearch = true,
        ) { text, _ -> LyricsTranslation.Parsed(text) }
        assertNull(directSearch.value)
        assertEquals(ClaudeFailure.BAD_REQUEST, directSearch.failure)
        assertEquals(0, server.requestCount)
        val diagEntry = ClaudeDiagnostics.entries.value.firstOrNull()
        assertNotNull(diagEntry)
        assertFalse(diagEntry.detail.orEmpty().contains("SECRET_LYRIC_LINE"))
        assertFalse(diagEntry.detail.orEmpty().contains(geminiKey))
    }

    @Test
    fun `free tier gemini-3-5-flash-lite still returns existing stored background cache and context`() = runBlocking {
        val dir = Files.createTempDirectory("gemini-free35-cached-test").toFile()
        LyricsTranslation.cacheDir = dir
        LyricsTranslation.keepDir = dir
        LyricsTranslation.activeProvider = AiProviderId.GEMINI
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_35_FLASH_LITE
        SongBackgrounds.enabled = true

        // Pre-seed a valid cached Gemini background on disk (e.g. saved while on paid tier).
        val key = SongBackgrounds.geminiKeyOf("CachedSong", "CachedArtist", GeminiClient.GEMINI_35_FLASH_LITE)
        val bgDir = File(dir, SongBackgrounds.DIRECTORY).apply { mkdirs() }
        File(bgDir, "$key.json").writeText(
            """{"found":true,"background":"이미 저장된 곡 배경이에요.","notes":[{"phrase":"빛","meaning":"희망"}],"confidence":"high","sources":["namu.wiki"],"at":${System.currentTimeMillis()},"searches":1,"language":"ko","title":"캐시곡"}""",
        )

        LyricsTranslation.geminiFreeTier = true
        SongBackgrounds.noteSong("cached-track", "CachedSong", "CachedArtist")

        val stored = assertNotNull(SongBackgrounds.stored("CachedSong", "CachedArtist", provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_35_FLASH_LITE))
        assertTrue(stored.found)
        assertEquals("이미 저장된 곡 배경이에요.", stored.background)
        assertEquals(listOf("namu.wiki"), stored.sources)

        val ctx = assertNotNull(SongBackgrounds.context("cached-track", provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_35_FLASH_LITE))
        assertEquals("이미 저장된 곡 배경이에요.", ctx["background"]?.jsonPrimitive?.content)

        val ensured = assertNotNull(
            SongBackgrounds.ensure(
                SongBackgrounds.SongName("CachedSong", "CachedArtist"),
                "ko",
                listOf("다른 가사"),
                provider = AiProviderId.GEMINI,
                geminiModel = GeminiClient.GEMINI_35_FLASH_LITE,
            ),
        )
        assertEquals("이미 저장된 곡 배경이에요.", ensured.background)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `paid gemini-3-5-flash-lite and free or paid gemini-2-5-flash-lite allow Google Search`() = runBlocking {
        val dir = Files.createTempDirectory("gemini-search-allowed-test").toFile()
        LyricsTranslation.cacheDir = dir
        LyricsTranslation.keepDir = dir
        LyricsTranslation.activeProvider = AiProviderId.GEMINI
        SongBackgrounds.enabled = true

        val grounding = """{"webSearchQueries":["q"],"groundingChunks":[{"web":{"uri":"https://namu.wiki/w/song","title":"namu.wiki"}}]}"""
        val okBg = """{"found":true,"background":"검색된 배경이에요.","notes":[],"title":"","confidence":"high","sources":["namu.wiki"]}"""

        // 1. Paid 3.5 Flash-Lite
        LyricsTranslation.geminiFreeTier = false
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_35_FLASH_LITE
        SongBackgrounds.noteSong("paid-35", "Paid35", "Artist")
        assertNotNull(SongBackgrounds.toLookUp("paid-35", provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_35_FLASH_LITE))
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse(okBg, groundingJson = grounding, modelVersion = GeminiClient.GEMINI_35_FLASH_LITE)))
        val paid35Bg = assertNotNull(
            SongBackgrounds.ensure(SongBackgrounds.SongName("Paid35", "Artist"), "ko", listOf("line"), provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_35_FLASH_LITE),
        )
        assertEquals(listOf("namu.wiki"), paid35Bg.sources)
        assertEquals(1, server.requestCount)

        // 2. Free 2.5 Flash-Lite
        LyricsTranslation.geminiFreeTier = true
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_FLASH_LITE
        SongBackgrounds.noteSong("free-25", "Free25", "Artist")
        assertNotNull(SongBackgrounds.toLookUp("free-25", provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_FLASH_LITE))
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse(okBg, groundingJson = grounding, modelVersion = GeminiClient.GEMINI_FLASH_LITE)))
        val free25Bg = assertNotNull(
            SongBackgrounds.ensure(SongBackgrounds.SongName("Free25", "Artist"), "ko", listOf("line"), provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_FLASH_LITE),
        )
        assertEquals(listOf("namu.wiki"), free25Bg.sources)
        assertEquals(2, server.requestCount)

        // 3. Paid 2.5 Flash-Lite
        LyricsTranslation.geminiFreeTier = false
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_FLASH_LITE
        SongBackgrounds.noteSong("paid-25", "Paid25", "Artist")
        assertNotNull(SongBackgrounds.toLookUp("paid-25", provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_FLASH_LITE))
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse(okBg, groundingJson = grounding, modelVersion = GeminiClient.GEMINI_FLASH_LITE)))
        val paid25Bg = assertNotNull(
            SongBackgrounds.ensure(SongBackgrounds.SongName("Paid25", "Artist"), "ko", listOf("line"), provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_FLASH_LITE),
        )
        assertEquals(listOf("namu.wiki"), paid25Bg.sources)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `P1-08 researchGemini accepts only groundingDomains and ignores model-generated sources`() = runBlocking {
        val dir = Files.createTempDirectory("gemini-p108-research-test").toFile()
        LyricsTranslation.cacheDir = dir
        LyricsTranslation.keepDir = dir
        LyricsTranslation.activeProvider = AiProviderId.GEMINI
        LyricsTranslation.geminiModel = GeminiClient.GEMINI_35_FLASH_LITE
        LyricsTranslation.geminiFreeTier = false
        SongBackgrounds.enabled = true

        // Case 1: Model injects arbitrary valid domains & freeform text into parsed.sources; only grounding chunk hosts survive.
        val grounding = """
            {
              "webSearchQueries": ["test"],
              "groundingChunks": [
                {"web": {"uri": "https://vertexaisearch.cloud.google.com/grounding-api-redirect/1", "title": "www.namu.wiki"}},
                {"web": {"uri": "https://en.wikipedia.org/wiki/Test_Song", "title": "spoofed.example.com"}},
                {"web": {"uri": "http://insecure.example.com/page", "title": "insecure.example.com"}}
              ]
            }
        """.trimIndent()
        val modelAnswer = """{"found":true,"background":"배경 요약이에요.","notes":[],"title":"","confidence":"high","sources":["vocadb.net","fake.example.org","이건 모델이 지어낸 문장이에요"]}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse(modelAnswer, groundingJson = grounding)))

        val bgWithChunks = assertNotNull(
            SongBackgrounds.ensure(SongBackgrounds.SongName("StrictSong", "Artist"), "ko", listOf("line"), provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_35_FLASH_LITE),
        )
        assertEquals(listOf("namu.wiki", "en.wikipedia.org"), bgWithChunks.sources)

        // Case 2: No groundingChunks returned -> sources MUST be emptyList() even if model returned valid-looking domains.
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse(modelAnswer, groundingJson = null)))
        val bgWithoutChunks = assertNotNull(
            SongBackgrounds.ensure(SongBackgrounds.SongName("NoChunkSong", "Artist"), "ko", listOf("line"), provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_35_FLASH_LITE),
        )
        assertEquals(emptyList(), bgWithoutChunks.sources)
    }

    @Test
    fun `P1-08 stored filters legacy Gemini cache sources strictly while leaving Claude cache unchanged`() {
        val dir = Files.createTempDirectory("gemini-p108-stored-test").toFile()
        LyricsTranslation.cacheDir = dir
        LyricsTranslation.keepDir = dir
        val bgDir = File(dir, SongBackgrounds.DIRECTORY).apply { mkdirs() }
        val now = System.currentTimeMillis()
        val overLongHost = "a".repeat(55) + ".example.com"

        val legacyJson = """
            {
              "found": true,
              "background": "저장된 배경이에요.",
              "notes": [],
              "confidence": "medium",
              "sources": [
                "  WWW.Namu.Wiki/ ",
                "Wikipedia",
                "모델이 작성한 임의 문장",
                "bad host.com",
                "vertexaisearch.cloud.google.com",
                "localhost",
                "internal.local",
                "$overLongHost",
                "en.wikipedia.org",
                "namu.wiki"
              ],
              "at": $now,
              "searches": 1,
              "language": "ko",
              "title": ""
            }
        """.trimIndent()

        // Gemini disk cache must filter out freeform sentences, invalid/non-public hosts, whitespace, and overly long hosts.
        val geminiKey = SongBackgrounds.geminiKeyOf("LegacySong", "LegacyArtist", GeminiClient.GEMINI_35_FLASH_LITE)
        File(bgDir, "$geminiKey.json").writeText(legacyJson)
        val geminiStored = assertNotNull(
            SongBackgrounds.stored("LegacySong", "LegacyArtist", now = now, provider = AiProviderId.GEMINI, geminiModel = GeminiClient.GEMINI_35_FLASH_LITE),
        )
        assertEquals(listOf("namu.wiki", "en.wikipedia.org"), geminiStored.sources)

        // Claude disk cache keeps existing behavior untouched.
        val claudeKey = SongBackgrounds.keyOf("LegacySong", "LegacyArtist")
        File(bgDir, "$claudeKey.json").writeText(
            """{"found":true,"background":"클로드 배경이에요.","notes":[],"confidence":"medium","sources":["namu.wiki","Wikipedia","나무위키"],"at":$now,"searches":1,"language":"ko","title":""}""",
        )
        val claudeStored = assertNotNull(
            SongBackgrounds.stored("LegacySong", "LegacyArtist", now = now, provider = AiProviderId.CLAUDE),
        )
        assertEquals(listOf("namu.wiki", "Wikipedia", "나무위키"), claudeStored.sources)
    }

    @Test
    fun `Gemini 4 models join the allowlist while default, migration and rejection stay the same`() {
        assertEquals("gemini-helium", GeminiClient.sanitizeModel("gemini-helium"))
        assertEquals("gemini-4-neon", GeminiClient.sanitizeModel(" gemini-4-neon "))
        assertEquals(
            setOf("gemini-3.5-flash-lite", "gemini-2.5-flash-lite", "gemini-helium", "gemini-4-neon"),
            GeminiClient.ALLOWED_MODELS,
        )
        assertEquals("gemini-3.5-flash-lite", GeminiClient.DEFAULT_MODEL)
        assertEquals("gemini-3.5-flash-lite", GeminiClient.sanitizeModel("gemini-2.5-flash"))
        for (bad in listOf(null, "", "gemini-4-helium", "gemini-4-neon/../x", "gemini-4-neon?key=1", "GEMINI-HELIUM")) {
            assertEquals("gemini-3.5-flash-lite", GeminiClient.sanitizeModel(bad), "must fall back for $bad")
        }

        for (model in listOf("gemini-helium", "gemini-4-neon")) {
            assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
                GeminiClient.endpointUrl(model, baseOverride = null),
            )
            assertFailsWith<IllegalArgumentException> { GeminiClient.endpointUrl(model, baseOverride = "http://example.com") }
        }
        assertFailsWith<IllegalArgumentException> { GeminiClient.endpointUrl("gemini-4-neon/../x") }
    }

    @Test
    fun `every allowed Gemini model has its own translation, reading, furigana, meaning and background cache`() {
        val models = listOf("gemini-3.5-flash-lite", "gemini-2.5-flash-lite", "gemini-helium", "gemini-4-neon")
        val keysOf = listOf<(String) -> String>(
            { LyricsTranslation.geminiTranslationCachePrefix("t", it) },
            { LyricsTranslation.geminiReadingCachePrefix("t", it) },
            { LyricsTranslation.geminiFuriganaCachePrefix("t", it) },
            { LyricsTranslation.geminiMeaningCachePrefix("t", it) },
            { SongBackgrounds.geminiKeyOf("Song", "Artist", it) },
        )
        for (keyOf in keysOf) assertEquals(models.size, models.map(keyOf).toSet().size)
        assertEquals("gemini\u0000gemini-helium\u0000auto\u0000natural\u0000t", LyricsTranslation.geminiTranslationCachePrefix("t", "gemini-helium"))
    }

    /** Sends one real request to the MockWebServer and returns the JSON body that went out. */
    private suspend fun sentBody(model: String, purpose: String, search: Boolean = false): JsonObject {
        server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse("""{"answer":"ok"}""", modelVersion = model)))
        val res = GeminiClient.ask(
            purpose = purpose,
            system = "sys",
            model = model,
            input = "in",
            schema = simpleSchema(),
            maxTokens = 4_000,
            useGoogleSearch = search,
        ) { text, _ -> LyricsTranslation.Parsed(text) }
        assertNull(res.failure, "$model/$purpose")
        val request = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS), "$model/$purpose was not sent")
        assertEquals("/v1beta/models/$model:generateContent", request.path)
        assertEquals(geminiKey, request.getHeader("x-goog-api-key"))
        return json.parseToJsonElement(request.body.readUtf8()).jsonObject
    }

    @Test
    fun `Gemini 4 requests use a supported thinkingLevel, the full output cap and no sampling parameters`() = runBlocking {
        val quick = listOf(
            ClaudeDiagnostics.PURPOSE_ORIGINAL_NAME,
            ClaudeDiagnostics.PURPOSE_SPOTIFY,
            ClaudeDiagnostics.PURPOSE_READING,
        )
        val careful = listOf(
            ClaudeDiagnostics.PURPOSE_TRANSLATE,
            ClaudeDiagnostics.PURPOSE_FURIGANA,
            ClaudeDiagnostics.PURPOSE_MEANING,
            ClaudeDiagnostics.PURPOSE_BACKGROUND,
            ClaudeDiagnostics.PURPOSE_QUEUE,
        )
        for ((model, freeTier) in listOf("gemini-helium" to true, "gemini-helium" to false, "gemini-4-neon" to false)) {
            LyricsTranslation.geminiFreeTier = freeTier
            for (purpose in quick + careful) {
                val config = sentBody(model, purpose)["generationConfig"]!!.jsonObject
                val label = "$model/$purpose/free=$freeTier"
                val expected = if (model == "gemini-helium" && purpose in quick) "MINIMAL" else "LOW"
                assertEquals("""{"thinkingLevel":"$expected"}""", config["thinkingConfig"].toString(), label)
                assertEquals("65536", config["maxOutputTokens"]?.jsonPrimitive?.content, label)
                for (sampling in listOf("temperature", "topP", "topK")) assertNull(config[sampling], "$label sent $sampling")
                assertEquals("application/json", config["responseMimeType"]?.jsonPrimitive?.content, label)
                assertNotNull(config["responseSchema"], label)
            }
        }
    }

    @Test
    fun `Gemini 3-5 and 2-5 request settings are unchanged`() = runBlocking {
        for (freeTier in listOf(true, false)) {
            LyricsTranslation.geminiFreeTier = freeTier
            suspend fun config(model: String, purpose: String): JsonObject {
                val config = sentBody(model, purpose)["generationConfig"]!!.jsonObject
                return JsonObject(config.filterKeys { it in setOf("maxOutputTokens", "temperature", "thinkingConfig") })
            }
            assertEquals(
                """{"maxOutputTokens":5024,"temperature":0.3,"thinkingConfig":{"thinkingLevel":"LOW"}}""",
                config("gemini-3.5-flash-lite", ClaudeDiagnostics.PURPOSE_TRANSLATE).toString(),
            )
            assertEquals(
                """{"maxOutputTokens":4000,"temperature":0.1,"thinkingConfig":{"thinkingLevel":"MINIMAL"}}""",
                config("gemini-3.5-flash-lite", ClaudeDiagnostics.PURPOSE_READING).toString(),
            )
            assertEquals(
                """{"maxOutputTokens":4512,"temperature":0.3,"thinkingConfig":{"thinkingBudget":512}}""",
                config("gemini-2.5-flash-lite", ClaudeDiagnostics.PURPOSE_TRANSLATE).toString(),
            )
            assertEquals(
                """{"maxOutputTokens":4000,"temperature":0.1,"thinkingConfig":{"thinkingBudget":0}}""",
                config("gemini-2.5-flash-lite", ClaudeDiagnostics.PURPOSE_READING).toString(),
            )
        }
    }

    @Test
    fun `Gemini 4 grounds with Google Search on the paid tier only`() = runBlocking {
        for (model in listOf("gemini-helium", "gemini-4-neon")) {
            assertFalse(GeminiClient.supportsGoogleSearch(model, freeTier = true), model)
            assertTrue(GeminiClient.supportsGoogleSearch(model, freeTier = false), model)

            LyricsTranslation.geminiFreeTier = false
            val tools = sentBody(model, ClaudeDiagnostics.PURPOSE_BACKGROUND, search = true)["tools"]
            assertEquals("""[{"google_search":{}}]""", tools.toString(), model)

            LyricsTranslation.geminiFreeTier = true
            val before = server.requestCount
            val blocked = GeminiClient.ask(
                purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
                system = "sys",
                model = model,
                input = "in",
                schema = simpleSchema(),
                useGoogleSearch = true,
            ) { text, _ -> LyricsTranslation.Parsed(text) }
            assertEquals(ClaudeFailure.BAD_REQUEST, blocked.failure, model)
            assertEquals(before, server.requestCount, "$model must not search on the free tier")
        }
    }

    @Test
    fun `Gemini 4 counts every search query, also when the answer names a dated model version`() = runBlocking {
        val billed = mutableListOf<Pair<String, Int>>()
        GeminiClient.usageSink = { model, _, _, _, _, searches, _ -> billed += model to searches }
        LyricsTranslation.geminiFreeTier = false
        val grounding = """{"webSearchQueries":["q1","q2","q3"],"groundingChunks":[]}"""
        for ((model, version) in listOf("gemini-helium" to "gemini-helium", "gemini-4-neon" to "gemini-4-neon-001")) {
            server.enqueue(MockResponse().setResponseCode(200).setBody(geminiOkResponse("""{"answer":"ok"}""", groundingJson = grounding, modelVersion = version)))
            GeminiClient.ask(
                purpose = ClaudeDiagnostics.PURPOSE_BACKGROUND,
                system = "sys",
                model = model,
                input = "in",
                schema = simpleSchema(),
                useGoogleSearch = true,
            ) { text, _ -> LyricsTranslation.Parsed(text) }
        }
        assertEquals(listOf("gemini-helium" to 3, "gemini-4-neon" to 3), billed)
    }

    @Test
    fun `free tier never sends a paid-only gemini-4-neon request or counts it as usage`() = runBlocking {
        var counted = 0
        GeminiClient.usageSink = { _, _, _, _, _, _, _ -> counted++ }
        ClaudeDiagnostics.clear()
        LyricsTranslation.geminiFreeTier = true
        val res = GeminiClient.ask(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            model = "gemini-4-neon",
            input = "SECRET_LYRIC_LINE",
            schema = simpleSchema(),
        ) { text, _ -> LyricsTranslation.Parsed(text) }
        assertNull(res.value)
        assertEquals(ClaudeFailure.BAD_REQUEST, res.failure)
        assertEquals(0, server.requestCount)
        assertEquals(0, counted)
        assertFalse(GeminiClient.keyRejected.value)
        val entry = ClaudeDiagnostics.entries.value.first()
        assertEquals("gemini-4-neon", entry.model)
        assertEquals("not sent: gemini-4-neon is paid-tier only", entry.detail)
    }
}
