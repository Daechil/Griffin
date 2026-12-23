package com.music.bitchord.data.lyrics

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.SpotifyClaudeMatch
import com.music.bitchord.data.spotify.SpotifyTrack
import com.music.bitchord.playback.QueueDuplicates
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class ClaudeSonnet56Test {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private val json = Json { ignoreUnknownKeys = true }
    private val claudeKey = "sk-ant-api03-" + "S".repeat(40)
    private val sampleLines = listOf(
        LyricLine(0L, "こんにちは世界"),
        LyricLine(1000L, "明日も歌おう"),
    )

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("sonnet56-test").toFile()
        LyricsTranslation.claudeApiBaseUrlOverride = server.url("").toString().trimEnd('/')
        LyricsTranslation.activeProvider = AiProviderId.CLAUDE
        LyricsTranslation.claudeEnabled = true
        LyricsTranslation.claudeApiKey = claudeKey
        LyricsTranslation.clearClaudeKeyRejection()
        LyricsTranslation.claudeModel = LyricsTranslation.CLAUDE_SONNET
        LyricsTranslation.sonnetStandInEnabled = true
        LyricsTranslation.claudeReadingEnabled = true
        LyricsTranslation.translationSpeech = LyricsTranslation.SPEECH_AUTO
        LyricsTranslation.translationMode = LyricsTranslation.MODE_NATURAL
        LyricsTranslation.claudeOverBudget = { false }
        LyricsTranslation.claudeOverDailyBudget = { false }
        LyricsTranslation.usageSink = null
        LyricsTranslation.searchSink = null
        LyricsTranslation.cacheDir = File(tempDir, "cache")
        LyricsTranslation.keepDir = File(tempDir, "keep")
        SongBackgrounds.enabled = true
        SongBackgrounds.widenWhenMissing = false
        SongBackgrounds.researchModel = LyricsTranslation.CLAUDE_SONNET
        SongBackgrounds.clearAll()
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
        LyricsTranslation.claudeApiBaseUrlOverride = null
        LyricsTranslation.googleEndpointOverride = null
        LyricsTranslation.claudeEnabled = false
        LyricsTranslation.claudeApiKey = ""
        LyricsTranslation.clearClaudeKeyRejection()
        LyricsTranslation.claudeModel = LyricsTranslation.CLAUDE_HAIKU
        LyricsTranslation.usageSink = null
        LyricsTranslation.searchSink = null
        LyricsTranslation.cacheDir = null
        LyricsTranslation.keepDir = null
        SongBackgrounds.enabled = false
        SongBackgrounds.researchModel = LyricsTranslation.CLAUDE_HAIKU
        SongBackgrounds.clearAll()
        tempDir.deleteRecursively()
    }

    private fun claudeOk(
        textJson: String,
        stopReason: String = "end_turn",
        stopCategory: String? = null,
        inputTokens: Long = 120,
        outputTokens: Long = 45,
        cacheRead: Long = 0,
        cacheWrite: Long = 0,
        searches: Int = 0,
    ): MockResponse {
        val stopDetails = if (stopCategory != null) ""","stop_details":{"category":$stopCategory}""" else ""
        val serverTool = if (searches > 0) ""","server_tool_use":{"web_search_requests":$searches}""" else ""
        val body = """
            {
              "id": "msg_test",
              "type": "message",
              "role": "assistant",
              "stop_reason": "$stopReason"
              $stopDetails,
              "content": [{"type": "text", "text": ${json.encodeToString(kotlinx.serialization.serializer<String>(), textJson)}}],
              "usage": {
                "input_tokens": $inputTokens,
                "output_tokens": $outputTokens,
                "cache_read_input_tokens": $cacheRead,
                "cache_creation_input_tokens": $cacheWrite
                $serverTool
              }
            }
        """.trimIndent()
        return MockResponse().setResponseCode(200).setBody(body)
    }

    private fun assertValidClaude56RequestBody(body: JsonObject, expectedEffort: String) {
        // Forbidden 5.6 parameters must never be sent
        assertFalse(body.containsKey("thinking"), "thinking must not be sent")
        assertFalse(body.containsKey("tool_choice"), "forced tool_choice must not be sent")
        assertFalse(body.containsKey("temperature"), "temperature must not be sent")
        assertFalse(body.containsKey("top_p"), "top_p must not be sent")
        assertFalse(body.containsKey("top_k"), "top_k must not be sent")

        // No assistant prefill
        val messages = body["messages"]!!.jsonArray
        assertTrue(messages.isNotEmpty())
        assertTrue(messages.none { it.jsonObject["role"]?.jsonPrimitive?.content == "assistant" }, "prefill must not be sent")

        // Explicit effort required on 5.6
        val outputConfig = body["output_config"]!!.jsonObject
        assertEquals(expectedEffort, outputConfig["effort"]?.jsonPrimitive?.content)

        // JSON schema must not contain non-standard keywords like nullable
        val schema = outputConfig["format"]!!.jsonObject["schema"]!!
        assertNoForbiddenSchemaKeywords(schema)
    }

    private fun assertNoForbiddenSchemaKeywords(element: JsonElement) {
        when (element) {
            is JsonObject -> {
                assertFalse(element.containsKey("nullable"), "schema must not use non-standard 'nullable' keyword")
                element.values.forEach(::assertNoForbiddenSchemaKeywords)
            }
            is JsonArray -> element.forEach(::assertNoForbiddenSchemaKeywords)
            else -> Unit
        }
    }

    @Test
    fun `legacy sonnet 5-5 model id normalizes to sonnet 5-6 and never falls back to haiku`() {
        assertEquals("claude-sonnet-5-6", LyricsTranslation.CLAUDE_SONNET)
        assertEquals("claude-sonnet-5-5", LyricsTranslation.CLAUDE_SONNET_LEGACY)
        assertEquals(LyricsTranslation.CLAUDE_SONNET, LyricsTranslation.normalizeClaudeModel("claude-sonnet-5-5"))
        assertEquals(LyricsTranslation.CLAUDE_SONNET, LyricsTranslation.normalizeClaudeModel("claude-sonnet-5-6"))
        assertEquals(LyricsTranslation.CLAUDE_HAIKU, LyricsTranslation.normalizeClaudeModel("claude-haiku-5-5"))
        assertTrue(LyricsTranslation.isClaudeSonnet("claude-sonnet-5-5"))
        assertTrue(LyricsTranslation.isClaudeSonnet("claude-sonnet-5-6"))
        assertFalse(LyricsTranslation.isClaudeSonnet("claude-haiku-5-5"))

        LyricsTranslation.claudeModel = "claude-sonnet-5-5"
        assertEquals("claude-sonnet-5-6", LyricsTranslation.claudeModel)
    }

    @Test
    fun `every Claude request path sets explicit effort and sends no forbidden 5-6 params or schema keywords`() = runBlocking {
        // 1. Translation (effort = medium)
        server.enqueue(
            claudeOk("""{"source_language":"ja","declined_reason":"","translations":[{"i":0,"t":"안녕 세상"},{"i":1,"t":"내일도 노래하자"}]}"""),
        )
        val tr = LyricsTranslation.translate("track-req-1", sampleLines, "ko")
        assertTrue(tr is LyricsTranslation.Result.Translated && tr.engine == LyricsTranslation.Engine.CLAUDE)
        val trBody = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("claude-sonnet-5-6", trBody["model"]?.jsonPrimitive?.content)
        assertValidClaude56RequestBody(trBody, "medium")

        // 2. Reading (effort = medium)
        server.enqueue(
            claudeOk("""{"source_language":"ja","declined_reason":"","translations":[{"i":0,"t":"곤니치와 세카이"},{"i":1,"t":"아시타모 우타오"}]}"""),
        )
        val rd = LyricsTranslation.claudeReading("track-req-2", sampleLines, "ko")
        assertTrue(rd is LyricsTranslation.RomanizationResult.Romanized)
        val rdBody = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("claude-sonnet-5-6", rdBody["model"]?.jsonPrimitive?.content)
        assertValidClaude56RequestBody(rdBody, "medium")

        // 3. Furigana (effort = medium)
        server.enqueue(
            claudeOk("""{"source_language":"ja","declined_reason":"","translations":[{"i":0,"t":"こんにちは{世界|せかい}"},{"i":1,"t":"{明日|あした}も{歌|うた}おう"}]}"""),
        )
        val fu = LyricsTranslation.claudeFurigana("track-req-3", sampleLines, Furigana.Script.HIRAGANA)
        assertNotNull(fu)
        val fuBody = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("claude-sonnet-5-6", fuBody["model"]?.jsonPrimitive?.content)
        assertValidClaude56RequestBody(fuBody, "medium")

        // 4. Song background research (effort = medium, max_tokens = 8000)
        server.enqueue(
            claudeOk("""{"found":true,"background":"배경 설명이에요.","notes":[],"title":"","confidence":"medium","sources":["namu.wiki"]}"""),
        )
        val bg = SongBackgrounds.ensure(SongBackgrounds.SongName("Test Song", "Test Artist"), "ko", listOf("hello"))
        assertNotNull(bg)
        val bgBody = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("claude-sonnet-5-6", bgBody["model"]?.jsonPrimitive?.content)
        assertEquals("8000", bgBody["max_tokens"]?.jsonPrimitive?.content)
        assertValidClaude56RequestBody(bgBody, "medium")

        // 5. Song meaning (effort = medium)
        server.enqueue(
            claudeOk("""{"summary":"노래 요약이에요.","meaning":"노래 해설이에요.","highlights":[]}"""),
        )
        val mn = LyricsTranslation.explain("track-req-5", "Test Song", "Test Artist", sampleLines, "ko")
        assertTrue(mn is LyricsTranslation.MeaningResult.Ready)
        val mnBody = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("claude-sonnet-5-6", mnBody["model"]?.jsonPrimitive?.content)
        assertValidClaude56RequestBody(mnBody, "medium")

        // 6. Native name (effort = low)
        server.enqueue(claudeOk("""{"found":true,"title":"抜錨","artist":"ナナホシ管弦楽団"}"""))
        val nn = LyricsTranslation.nativeName("발묘", "나나호시 관현악단")
        assertTrue(nn is LyricsTranslation.NativeNameResult.Found)
        val nnBody = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("claude-sonnet-5-6", nnBody["model"]?.jsonPrimitive?.content)
        assertValidClaude56RequestBody(nnBody, "low")

        // 7. Queue duplicates (effort = medium)
        server.enqueue(claudeOk("""{"groups":[]}"""))
        QueueDuplicates.find(
            listOf(
                Song("v1", "Song A", "Artist A", null, durationText = "3:00"),
                Song("v2", "Song B", "Artist B", null, durationText = "3:10"),
            ),
            protectedCount = 0,
            useClaude = true,
        )
        val qBody = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertValidClaude56RequestBody(qBody, "medium")

        // 8. Spotify match (effort = low)
        server.enqueue(claudeOk("""{"choice":0,"relation":"same recording","searches":[]}"""))
        SpotifyClaudeMatch.match(
            track = SpotifyTrack(id = "sp1", title = "Unusual Title", artist = "Artist X", album = null, durationMs = 180_000, imageUrl = null),
            useClaude = true,
            search = { listOf(Song("yt1", "Different Script", "Other", null, durationText = "3:00")) },
            searchVideos = { emptyList() },
            searchAlbumTracks = { _, _ -> emptyList() },
        )
        val spBody = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertValidClaude56RequestBody(spBody, "low")

        // 9. Batch aheadRequest (normalizes legacy 5-5 -> 5-6 and sets explicit effort)
        val ahead = LyricsTranslation.aheadRequest(
            customId = "t0",
            trackId = "track-batch-check",
            lines = sampleLines,
            targetLanguageTag = "ko",
            model = LyricsTranslation.CLAUDE_SONNET_LEGACY,
            reading = false,
            research = SongBackgrounds.SongName("Song", "Artist"),
        )
        val aheadParams = assertNotNull(ahead.params)
        assertEquals("claude-sonnet-5-6", aheadParams["model"]?.jsonPrimitive?.content)
        assertEquals("16000", aheadParams["max_tokens"]?.jsonPrimitive?.content)
        assertEquals("claude-sonnet-5-6", ahead.item?.model)
        assertValidClaude56RequestBody(aheadParams, "medium")
    }

    @Test
    fun `HTTP 200 schema_enforcement_failed discards well-formed translate answer, never caches or resends, and still counts usage`() = runBlocking {
        val recordedUsage = mutableListOf<Triple<String, Long, Long>>()
        LyricsTranslation.usageSink = { m, inp, out -> recordedUsage += Triple(m, inp, out) }
        // Route Google Translate fallback to MockWebServer returning 500 so no live network call happens.
        LyricsTranslation.googleEndpointOverride = server.url("/google-fail").toString()

        server.enqueue(
            claudeOk(
                textJson = """{"source_language":"ja","declined_reason":"","translations":[{"i":0,"t":"잘못된 답"},{"i":1,"t":"캐시되면 안 됨"}]}""",
                stopReason = "schema_enforcement_failed",
                inputTokens = 310,
                outputTokens = 88,
            ),
        )
        server.enqueue(MockResponse().setResponseCode(500))

        val result = LyricsTranslation.translate("track-schema-fail", sampleLines, "ko")

        assertEquals(LyricsTranslation.Result.Unavailable, result)
        // Must not resend to Claude (only one /v1/messages call, plus the mocked Google fallback)
        val requestPaths = List(server.requestCount) { server.takeRequest().path.orEmpty() }
        assertEquals(1, requestPaths.count { it == "/v1/messages" })
        // Usage must still be counted
        assertEquals(listOf(Triple("claude-sonnet-5-6", 310L, 88L)), recordedUsage)

        // Diagnostics recorded stop_reason, BAD_ANSWER, and detail
        val lastDiag = ClaudeDiagnostics.entries.value.first()
        assertEquals("schema_enforcement_failed", lastDiag.stopReason)
        assertEquals(ClaudeFailure.BAD_ANSWER.name, lastDiag.failure)
        assertEquals("schema_enforcement_failed", lastDiag.detail)

        // Cache must not hold anything for this track
        val cached = LyricsTranslation.translate("track-schema-fail", sampleLines, "ko", cacheOnly = true)
        assertEquals(LyricsTranslation.Result.Unavailable, cached)
        assertTrue(LyricsTranslation.storedFor(listOf("track-schema-fail"))["track-schema-fail"].orEmpty().isEmpty())
    }

    @Test
    fun `batch schema_enforcement_failed discards answer, never caches, and still counts batch usage and web searches once`() = runBlocking {
        val recordedUsage = mutableListOf<Triple<String, Long, Long>>()
        val recordedSearches = mutableListOf<Int>()
        LyricsTranslation.usageSink = { m, inp, out -> recordedUsage += Triple(m, inp, out) }
        LyricsTranslation.searchSink = { count -> recordedSearches += count }

        val sefReq = LyricsTranslation.aheadRequest(
            customId = "t0",
            trackId = "track-batch-sef",
            lines = sampleLines,
            targetLanguageTag = "ko",
            model = LyricsTranslation.CLAUDE_SONNET,
            reading = false,
            research = SongBackgrounds.SongName("Song SEF", "Artist SEF"),
        )
        val sefItem = assertNotNull(sefReq.item)
        val sefJsonl = """{"custom_id":"t0","result":{"type":"succeeded","message":{"stop_reason":"schema_enforcement_failed","content":[{"type":"text","text":"{\"source_language\":\"ja\",\"declined_reason\":\"\",\"translations\":[{\"i\":0,\"t\":\"버려야 함\"},{\"i\":1,\"t\":\"버려야 함\"}]}"}],"usage":{"input_tokens":500,"output_tokens":90,"server_tool_use":{"web_search_requests":2}}}}}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(sefJsonl))

        val outcomes = assertNotNull(LyricsTranslation.collectAhead("batch_sef", null, listOf(sefItem)))
        assertEquals(1, outcomes.size)
        assertEquals(ClaudeFailure.BAD_ANSWER, outcomes[0].failure)
        assertEquals("schema_enforcement_failed", outcomes[0].detail)
        assertEquals(listOf(Triple("claude-sonnet-5-6:batch", 500L, 90L)), recordedUsage)
        assertEquals(listOf(2), recordedSearches)
        // Answer must NOT be cached
        assertEquals(LyricsTranslation.Result.Unavailable, LyricsTranslation.translate("track-batch-sef", sampleLines, "ko", cacheOnly = true))

        // Normal succeeded batch answer with research and 2 searches also counts searches exactly once (not twice)
        recordedSearches.clear()
        val okReq = LyricsTranslation.aheadRequest(
            customId = "t1",
            trackId = "track-batch-ok-search",
            lines = sampleLines,
            targetLanguageTag = "ko",
            model = LyricsTranslation.CLAUDE_SONNET,
            reading = false,
            research = SongBackgrounds.SongName("Song OK", "Artist OK"),
        )
        val okItem = assertNotNull(okReq.item)
        val okJsonl = """{"custom_id":"t1","result":{"type":"succeeded","message":{"stop_reason":"end_turn","content":[{"type":"text","text":"{\"source_language\":\"ja\",\"declined_reason\":\"\",\"translations\":[{\"i\":0,\"t\":\"안녕 세상\"},{\"i\":1,\"t\":\"내일도 노래하자\"}],\"song_background\":{\"found\":true,\"background\":\"배경\",\"notes\":[],\"title\":\"\",\"confidence\":\"high\",\"sources\":[\"namu.wiki\"]}}"}],"usage":{"input_tokens":600,"output_tokens":120,"server_tool_use":{"web_search_requests":2}}}}}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(okJsonl))

        val okOutcomes = assertNotNull(LyricsTranslation.collectAhead("batch_ok", null, listOf(okItem)))
        assertEquals(1, okOutcomes.size)
        assertNull(okOutcomes[0].failure)
        assertEquals(listOf(2), recordedSearches)
    }

    @Test
    fun `refusal with cryptanalysis and unknown categories parses cleanly without breaking`() = runBlocking {
        // 1. Known new category: cryptanalysis
        server.enqueue(claudeOk("", stopReason = "refusal", stopCategory = "\"cryptanalysis\""))
        val r1 = LyricsTranslation.askClaude(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            model = LyricsTranslation.CLAUDE_SONNET,
            input = "{}",
            schema = JsonObject(emptyMap()),
            effort = "medium",
            forceProvider = AiProviderId.CLAUDE,
        ) { LyricsTranslation.Parsed("unused") }
        assertNull(r1.value)
        assertEquals(ClaudeFailure.REFUSAL, r1.failure)
        assertEquals("cryptanalysis", ClaudeDiagnostics.entries.value.first().detail)

        // 2. Unknown future category string
        server.enqueue(claudeOk("", stopReason = "refusal", stopCategory = "\"novel_future_category\""))
        val r2 = LyricsTranslation.askClaude(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            model = LyricsTranslation.CLAUDE_SONNET,
            input = "{}",
            schema = JsonObject(emptyMap()),
            effort = "medium",
            forceProvider = AiProviderId.CLAUDE,
        ) { LyricsTranslation.Parsed("unused") }
        assertNull(r2.value)
        assertEquals(ClaudeFailure.REFUSAL, r2.failure)
        assertEquals("novel_future_category", ClaudeDiagnostics.entries.value.first().detail)

        // 3. Weird/unsafe category (spaces/long) does not break parsing
        server.enqueue(claudeOk("", stopReason = "refusal", stopCategory = "\"unknown category with spaces!\""))
        val r3 = LyricsTranslation.askClaude(
            purpose = ClaudeDiagnostics.PURPOSE_TRANSLATE,
            system = "sys",
            model = LyricsTranslation.CLAUDE_SONNET,
            input = "{}",
            schema = JsonObject(emptyMap()),
            effort = "medium",
            forceProvider = AiProviderId.CLAUDE,
        ) { LyricsTranslation.Parsed("unused") }
        assertNull(r3.value)
        assertEquals(ClaudeFailure.REFUSAL, r3.failure)
        assertNull(ClaudeDiagnostics.entries.value.first().detail)
    }

    @Test
    fun `Haiku refusal falls back to Sonnet 5-6 stand-in`() = runBlocking {
        LyricsTranslation.claudeModel = LyricsTranslation.CLAUDE_HAIKU
        LyricsTranslation.sonnetStandInEnabled = true

        // First call: Haiku refuses (cryptanalysis)
        server.enqueue(claudeOk("", stopReason = "refusal", stopCategory = "\"cryptanalysis\""))
        // Second call: Sonnet 5.6 succeeds
        server.enqueue(
            claudeOk("""{"source_language":"ja","declined_reason":"","translations":[{"i":0,"t":"안녕 세상"},{"i":1,"t":"내일도 노래하자"}]}"""),
        )

        val result = LyricsTranslation.translate("track-standin", sampleLines, "ko")
        assertTrue(result is LyricsTranslation.Result.Translated)
        assertEquals(LyricsTranslation.Engine.CLAUDE, result.engine)
        assertTrue(result.sonnetStandIn)
        assertEquals(listOf("안녕 세상", "내일도 노래하자"), result.lines.map { it.text })

        assertEquals(2, server.requestCount)
        val firstModel = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["model"]?.jsonPrimitive?.content
        val secondModel = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["model"]?.jsonPrimitive?.content
        assertEquals("claude-haiku-5-5", firstModel)
        assertEquals("claude-sonnet-5-6", secondModel)
    }

    @Test
    fun `pending Sonnet 5-5 batch is still collected and its translation stays valid under Sonnet 5-6 without re-translating`() = runBlocking {
        val recordedUsage = mutableListOf<Triple<String, Long, Long>>()
        LyricsTranslation.usageSink = { m, inp, out -> recordedUsage += Triple(m, inp, out) }

        // Build an AheadItem as if it was submitted before the update under claude-sonnet-5-5
        val baseReq = LyricsTranslation.aheadRequest("t0", "track-legacy-55", sampleLines, "ko", LyricsTranslation.CLAUDE_SONNET, reading = false)
        val legacyItem = assertNotNull(baseReq.item).copy(model = LyricsTranslation.CLAUDE_SONNET_LEGACY)

        val jsonl = """{"custom_id":"t0","result":{"type":"succeeded","message":{"stop_reason":"end_turn","content":[{"type":"text","text":"{\"source_language\":\"ja\",\"declined_reason\":\"\",\"translations\":[{\"i\":0,\"t\":\"이전 5.5 번역 1\"},{\"i\":1,\"t\":\"이전 5.5 번역 2\"}]}"}],"usage":{"input_tokens":1000,"output_tokens":200}}}}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(jsonl))

        val outcomes = assertNotNull(LyricsTranslation.collectAhead("batch_legacy_55", null, listOf(legacyItem)))
        assertEquals(1, outcomes.size)
        assertNull(outcomes[0].failure)
        assertEquals(listOf(Triple("claude-sonnet-5-5:batch", 1000L, 200L)), recordedUsage)
        assertEquals(1, server.requestCount)

        // Now play the same song under Sonnet 5.6: must reuse the kept 5.5 answer with zero API calls
        LyricsTranslation.claudeModel = LyricsTranslation.CLAUDE_SONNET
        val shown = LyricsTranslation.translate("track-legacy-55", sampleLines, "ko")
        assertTrue(shown is LyricsTranslation.Result.Translated)
        assertTrue(shown.fromCache)
        assertEquals(LyricsTranslation.Engine.CLAUDE, shown.engine)
        assertEquals(listOf("이전 5.5 번역 1", "이전 5.5 번역 2"), shown.lines.map { it.text })
        assertEquals(1, server.requestCount, "must not re-translate kept Sonnet 5.5 answer")

        // Stored index keeps truthful provenance: model stays claude-sonnet-5-5
        val stored = LyricsTranslation.storedFor(listOf("track-legacy-55"))["track-legacy-55"].orEmpty()
        assertEquals(1, stored.size)
        assertEquals("claude-sonnet-5-5", stored.first().model)
    }
}
