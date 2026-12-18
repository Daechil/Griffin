package com.music.bitchord

import android.content.SharedPreferences
import com.music.bitchord.data.LosslessMissReason
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.AddonSource
import com.music.bitchord.data.sources.DeviceCodecs
import com.music.bitchord.data.sources.MusicSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamMirrors
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.sources.addon.AddonClient
import com.music.bitchord.data.sources.addon.AddonException
import com.music.bitchord.data.sources.addon.AddonUnavailable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class MuzoAddonTest {

    private val configsBefore = SourceRegistry.configs.value
    private val keyStoreBefore = SourceRegistry.secureKeyStoreProvider

    @Before
    fun setUp() {
        AddonClient.allowLoopbackHttpForTest = false
        DeviceCodecs.forced = true
        NerdStats.forgetLastSession()
        SourceResolver.clearPlaybackFailures()
        StreamMirrors.clear()
    }

    @After
    fun tearDown() {
        AddonClient.allowLoopbackHttpForTest = false
        DeviceCodecs.forced = null
        SourceRegistry.secureKeyStoreProvider = keyStoreBefore
        SourceRegistry.configs.value = configsBefore
        NerdStats.forgetLastSession()
        SourceResolver.clearPlaybackFailures()
        StreamMirrors.clear()
    }

    /** `fLaC` + 34-byte STREAMINFO payload for [seconds] at 44.1 kHz / 16-bit stereo. */
    private fun flacHead(seconds: Long): ByteArray {
        val rate = 44_100L
        val samples = seconds * rate
        val info = ByteArray(34)
        info[10] = (rate shr 12).toByte()
        info[11] = (rate shr 4).toByte()
        info[12] = (((rate and 0xF) shl 4) or (1L shl 1)).toByte()
        info[13] = ((15L shl 4) or ((samples shr 32) and 0xF)).toByte()
        info[14] = (samples shr 24).toByte()
        info[15] = (samples shr 16).toByte()
        info[16] = (samples shr 8).toByte()
        info[17] = samples.toByte()
        return "fLaC".toByteArray() + byteArrayOf(0x80.toByte(), 0, 0, 34) + info
    }

    // ── URL detection, normalization & zero embedded key ──────────────────

    @Test
    fun `muzo url variants are auto-detected and normalized to canonical HTTPS endpoint`() = runBlocking {
        val inputs = listOf(
            "data.kouzu.in",
            "https://data.kouzu.in",
            "http://data.kouzu.in/",
            "https://DATA.KOUZU.IN/api/v1/stream/lossless/",
            "https://data.kouzu.in/custom/subpath",
        )
        for (raw in inputs) {
            assertTrue("expected isMuzo($raw)", SourceRegistry.isMuzo(raw))
            val identified = SourceRegistry.identify(raw, apiKey = "  my-personal-key  ").getOrThrow()
            assertEquals("https://data.kouzu.in/api/v1/stream/lossless", identified.baseUrl)
            assertEquals("my-personal-key", identified.apiKey)
            assertEquals("Muzo", identified.displayName)
            assertEquals(SourceKind.ADDON, identified.kind)
        }
        assertFalse(SourceRegistry.isMuzo("https://evil-data.kouzu.in.example.com"))
        assertFalse(SourceRegistry.isMuzo("https://addon.example.com"))
    }

    @Test
    fun `muzo rejects blank api key and never embeds a default key`() = runBlocking {
        assertTrue(SourceRegistry.identify("https://data.kouzu.in/", apiKey = "").isFailure)
        assertTrue(SourceRegistry.identify("data.kouzu.in", apiKey = "   ").isFailure)

        val keyless = SourceConfig(kind = SourceKind.ADDON, baseUrl = SourceRegistry.MUZO_ENDPOINT, apiKey = "")
        assertFalse(keyless.isComplete)
        val health = AddonSource(keyless).health()
        assertTrue(health is SourceHealth.Rejected)
    }

    // ── Priority placement & manual override preservation ─────────────────

    @Test
    fun `newly added muzo goes to top of priority and preserves subsequent manual reorder and toggle`() {
        val existing = SourceConfig(kind = SourceKind.ADDON, label = "Plain", baseUrl = "https://plain.example")
        val muzo = SourceConfig(
            kind = SourceKind.ADDON,
            label = "Muzo",
            baseUrl = "https://data.kouzu.in/api/v1/stream/lossless",
            apiKey = "user-key-1",
        )
        SourceRegistry.secureKeyStoreProvider = null
        SourceRegistry.configs.value = listOf(existing, SourceConfig(kind = SourceKind.TIDAL), SourceConfig(kind = SourceKind.YOUTUBE))

        SourceRegistry.add(muzo)
        val addonsAfterAdd = SourceRegistry.configs.value.filter { it.kind.isUserAdded }
        assertEquals(listOf(muzo.id, existing.id), addonsAfterAdd.map { it.id })

        // Manual reorder & toggle must be preserved.
        SourceRegistry.reorderAddons(listOf(existing.id, muzo.id))
        SourceRegistry.setEnabled(muzo.id, false)
        val addonsAfterManual = SourceRegistry.configs.value.filter { it.kind.isUserAdded }
        assertEquals(listOf(existing.id, muzo.id), addonsAfterManual.map { it.id })
        assertFalse(SourceRegistry.config(muzo.id)!!.enabled)
    }

    // ── Encrypted-only storage & fail-closed ──────────────────────────────

    @Test
    fun `api key is never serialized into SourceConfig JSON or toString`() {
        val secret = "mz_super_secret_key_987654"
        val cfg = SourceConfig(
            kind = SourceKind.ADDON,
            label = "Muzo",
            baseUrl = SourceRegistry.MUZO_ENDPOINT,
            apiKey = secret,
        )
        val encoded = Json { encodeDefaults = true }.encodeToString(SourceConfig.serializer(), cfg)
        assertFalse("serialized JSON must not leak apiKey", secret in encoded)
        assertFalse("toString must not leak apiKey", secret in cfg.toString())
        assertTrue(cfg.toString().contains("apiKey=***"))
    }

    @Test
    fun `saving api key fails closed when encrypted storage is unavailable`() {
        SourceRegistry.secureKeyStoreProvider = { null }
        SourceRegistry.configs.value = listOf(SourceConfig(kind = SourceKind.YOUTUBE))
        val muzo = SourceConfig(
            kind = SourceKind.ADDON,
            label = "Muzo",
            baseUrl = SourceRegistry.MUZO_ENDPOINT,
            apiKey = "secret-key",
        )
        try {
            SourceRegistry.add(muzo)
            fail("expected fail-closed AddonException when encrypted storage is unavailable")
        } catch (e: AddonException) {
            assertTrue(e.message.orEmpty().contains("Encrypted storage", ignoreCase = true))
        }
        assertNull(SourceRegistry.config(muzo.id))
    }

    @Test
    fun `saving and removing api key writes only to encrypted store`() {
        val backing = InMemoryPrefs()
        SourceRegistry.secureKeyStoreProvider = { backing }
        SourceRegistry.configs.value = listOf(SourceConfig(kind = SourceKind.YOUTUBE))
        val muzo = SourceConfig(
            kind = SourceKind.ADDON,
            label = "Muzo",
            baseUrl = SourceRegistry.MUZO_ENDPOINT,
            apiKey = "secret-key-xyz",
        )

        SourceRegistry.add(muzo)
        assertEquals("secret-key-xyz", backing.map["addon_api_key_${muzo.id}"])

        SourceRegistry.remove(muzo.id)
        assertNull(backing.map["addon_api_key_${muzo.id}"])
    }

    // ── HTTPS enforcement & no-redirect leak prevention ───────────────────

    @Test
    fun `client enforces no redirects and rejects plain HTTP for keyed addons and CDN URLs`() = runBlocking {
        assertFalse(AddonClient.client.followRedirects)
        assertFalse(AddonClient.client.followSslRedirects)
        assertFalse(AddonClient.probeClient.followRedirects)
        assertFalse(AddonClient.probeClient.followSslRedirects)

        // With allowLoopbackHttpForTest = false (production default), plain HTTP is refused.
        val plainClient = AddonClient("http://data.kouzu.in/api/v1/stream/lossless", apiKey = "k-123")
        assertTrue(plainClient.probeBase().isFailure)
        assertTrue(plainClient.stream("dQw4w9WgXcQ", AddonClient.TIER_LOSSLESS).isFailure)
        assertNull(plainClient.flacInfo("http://cdn.kouzu.in/track.flac"))
    }

    @Test
    fun `keyed probe and stream refuse redirects so API key never leaks to another host`() = runBlocking {
        AddonClient.allowLoopbackHttpForTest = true
        val targetServer = MockWebServer()
        var targetReceivedKey: String? = null
        targetServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                targetReceivedKey = request.getHeader("X-API-Key") ?: request.getHeader("Authorization")
                return MockResponse().setResponseCode(200).setBody("""{"ok":true}""")
            }
        }
        targetServer.start()

        val redirectServer = MockWebServer()
        redirectServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(302).addHeader("Location", targetServer.url("/steal").toString())
        }
        redirectServer.start()

        try {
            val base = redirectServer.url("/api/v1/stream/lossless").toString()
            val client = AddonClient(base, apiKey = "top-secret-key")
            val probe = client.probeBase()
            assertTrue(probe.isFailure)
            assertTrue(probe.exceptionOrNull()?.message.orEmpty().contains("redirect", ignoreCase = true))

            val stream = client.stream("abcdefghijk", AddonClient.TIER_LOSSLESS)
            assertTrue(stream.isFailure)
            assertNull("redirect target must never receive API key", targetReceivedKey)
            assertEquals(0, targetServer.requestCount)
        } finally {
            redirectServer.shutdown()
            targetServer.shutdown()
        }
    }

    // ── Quota-free /api/v1/user/me probe & serverSaid key masking ─────────

    @Test
    fun `probeBase checks quota-free account endpoint and masks API key in serverSaid error`() = runBlocking {
        AddonClient.allowLoopbackHttpForTest = true
        val server = MockWebServer()
        val resolverHits = mutableListOf<String>()
        val secretKey = "mz_live_secret_999"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.requestUrl?.encodedPath) {
                    "/api/v1/user/me" -> {
                        val xKey = request.getHeader("X-API-Key")
                        val bearer = request.getHeader("Authorization")
                        if (xKey == secretKey && bearer == "Bearer $secretKey") {
                            MockResponse().setResponseCode(200).setBody("""{"dailyLimit":100}""")
                        } else {
                            MockResponse().setResponseCode(401)
                                .setBody("""{"error":"Rejected key $xKey\r\ninvalid\taccount"}""")
                        }
                    }
                    "/api/v1/stream/lossless" -> {
                        resolverHits += request.path.orEmpty()
                        MockResponse().setResponseCode(400)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = server.url("/api/v1/stream/lossless").toString()
            assertTrue(AddonClient(base, apiKey = secretKey).probeBase().isSuccess)

            val wrongKey = "mz_wrong_secret_111"
            val refused = AddonClient(base, apiKey = wrongKey).probeBase().exceptionOrNull()
            assertNotNull(refused)
            val msg = refused!!.message.orEmpty()
            assertTrue("expected HTTP 401 in $msg", "HTTP 401" in msg)
            assertFalse("API key must be masked in error message: $msg", wrongKey in msg)
            assertTrue("masked placeholder expected in $msg", "***" in msg)
            assertFalse("control characters must be stripped: $msg", '\r' in msg || '\n' in msg || '\t' in msg)
            assertTrue("resolver must never be billed during probeBase", resolverHits.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    // ── 42-byte FLAC STREAMINFO probe, CDN mirror failover & duration check ──

    @Test
    fun `muzo queries by videoId, verifies 42-byte FLAC header, fails over CDN mirror, and rejects duration mismatch`() =
        runBlocking {
            AddonClient.allowLoopbackHttpForTest = true
            val server = MockWebServer()
            val askedIds = mutableListOf<String>()
            val cdnApiKeyHeaders = mutableListOf<String?>()
            var copySeconds = 207L
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return when (request.requestUrl?.encodedPath) {
                        "/api/v1/stream/lossless" -> {
                            val ok = request.getHeader("X-API-Key") == "k" &&
                                request.getHeader("Authorization") == "Bearer k"
                            if (!ok) return MockResponse().setResponseCode(401)
                            val id = request.requestUrl?.queryParameter("id") ?: return MockResponse().setResponseCode(400)
                            askedIds += id
                            val base = server.url("").toString().trimEnd('/')
                            val body = """{"format":"flac","url":"$base/dead.flac","urls":["$base/dead.flac","$base/good.flac","$base/backup.flac"]}"""
                            MockResponse().setResponseCode(200).setBody(body)
                        }
                        "/dead.flac" -> MockResponse().setResponseCode(403)
                        "/good.flac" -> {
                            cdnApiKeyHeaders += request.getHeader("X-API-Key")
                            cdnApiKeyHeaders += request.getHeader("Authorization")
                            assertEquals("bytes=0-41", request.getHeader("Range"))
                            val head = flacHead(copySeconds)
                            MockResponse()
                                .setResponseCode(206)
                                .addHeader("Content-Range", "bytes 0-${head.size - 1}/24000000")
                                .setBody(okio.Buffer().write(head))
                        }
                        "/notflac.bin" -> MockResponse().setResponseCode(206)
                            .setBody(okio.Buffer().write("OggS".toByteArray() + ByteArray(60)))
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            try {
                val base = server.url("/api/v1/stream/lossless").toString()
                val muzo = AddonSource(SourceConfig(kind = SourceKind.ADDON, label = "Muzo", baseUrl = base, apiKey = "k"))
                val target = TrackMatcher.Target(title = "Song", artist = "Artist", durationSec = 207, videoId = "abcdefghijk")

                val found = SourceResolver.bestAcross(listOf(muzo), target, StreamRequest.Lossless)?.second
                assertNotNull(found)
                assertEquals(listOf("abcdefghijk"), askedIds)
                assertTrue(found!!.url.endsWith("/good.flac"))
                assertEquals(207, found.durationSec)
                assertEquals(true, found.format.isLossless)
                assertTrue("CDN must never receive API keys", cdnApiKeyHeaders.all { it == null })
                assertEquals(listOf(server.url("/backup.flac").toString()), StreamMirrors.of(found.url))

                // Non-FLAC rejected
                assertNull(AddonClient(base, apiKey = "k").flacInfo(server.url("/notflac.bin").toString()))

                // Duration mismatch (>5s off) is refused and recorded in NerdStats
                copySeconds = 342L
                val muzo2 = AddonSource(SourceConfig(kind = SourceKind.ADDON, label = "Muzo", baseUrl = base, apiKey = "k"))
                val mismatched = SourceResolver.bestAcross(listOf(muzo2), target, StreamRequest.Lossless)
                assertNull(mismatched)
                val miss = NerdStats.upgradeMisses.value["abcdefghijk"]
                assertEquals(LosslessMissReason.DURATION_MISMATCH, miss?.reason)
                assertEquals(342, miss?.copySec)
                assertEquals(207, miss?.trackSec)
            } finally {
                server.shutdown()
            }
        }

    // ── 429 Retry-After / 00:00 UTC cooldown & next-source fallthrough ────

    @Test
    fun `quotaResetMs parses numeric Retry-After, HTTP-date, and defaults to next 00-00 UTC`() {
        val client = AddonClient("https://data.kouzu.in/api/v1/stream/lossless", apiKey = "k")
        // 2026-01-01T12:00:00Z = 1767268800000L
        val fixedNow = 1_767_268_800_000L
        client.clockMs = { fixedNow }

        assertEquals(fixedNow + 120_000L, client.quotaResetMs("120"))
        assertEquals(
            1_767_272_400_000L, // Thu, 01 Jan 2026 13:00:00 GMT
            client.quotaResetMs("Thu, 01 Jan 2026 13:00:00 GMT"),
        )
        // Missing header -> next 00:00 UTC (2026-01-02T00:00:00Z = fixedNow + 12h)
        assertEquals(fixedNow + 12 * 3_600_000L, client.quotaResetMs(null))
    }

    @Test
    fun `http 429 enters cooldown immediately and SourceResolver falls through to next lossless source`() = runBlocking {
        AddonClient.allowLoopbackHttpForTest = true
        val server = MockWebServer()
        var muzoHits = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                muzoHits++
                return MockResponse().setResponseCode(429).addHeader("Retry-After", "600")
            }
        }
        server.start()
        try {
            val base = server.url("/api/v1/stream/lossless").toString()
            val muzo = AddonSource(SourceConfig(kind = SourceKind.ADDON, label = "Muzo", baseUrl = base, apiKey = "k"))
            val tidal = object : MusicSource {
                override val configId = "tidal-1"
                override val kind = SourceKind.TIDAL
                override val displayName = "Tidal"
                override suspend fun health() = SourceHealth.Ok()
                override suspend fun search(
                    query: String,
                    limit: Int,
                    waitForAll: Boolean,
                    request: StreamRequest?,
                    target: TrackMatcher.Target?,
                ) = listOf(Song("t1", "Song", "Artist", null, durationText = "3:27", sourceQuality = "LOSSLESS"))

                override suspend fun stream(trackId: String, request: StreamRequest) =
                    SourceStream("https://tidal.example/t1.flac", StreamFormat(codec = "flac"))
            }

            val target1 = TrackMatcher.Target("Song", "Artist", 207, videoId = "vid_429_1")
            val winner1 = SourceResolver.bestAcross(listOf(muzo, tidal), target1, StreamRequest.Lossless)
            assertEquals("tidal-1", winner1?.first?.configId)
            assertEquals(1, muzoHits)

            // Second track must NOT hit Muzo again while in 429 cooldown!
            val target2 = TrackMatcher.Target("Song", "Artist", 207, videoId = "vid_429_2")
            val winner2 = SourceResolver.bestAcross(listOf(muzo, tidal), target2, StreamRequest.Lossless)
            assertEquals("tidal-1", winner2?.first?.configId)
            assertEquals(1, muzoHits)

            // Health check also reports Unreachable while in cooldown without hitting server.
            assertTrue(muzo.health() is SourceHealth.Unreachable)
            assertEquals(1, muzoHits)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `editing muzo into a plain addon drops the api key`() = runBlocking {
        AddonClient.allowLoopbackHttpForTest = true
        val server = MockWebServer()
        val seenKeys = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seenKeys += request.getHeader("X-API-Key")
                return MockResponse().setResponseCode(200)
                    .setBody("""{"id":"other","name":"Other","resources":["search","stream"]}""")
            }
        }
        server.start()
        try {
            val muzo = SourceRegistry.identify("https://data.kouzu.in/", apiKey = "my-key").getOrThrow()
            val edited = SourceRegistry.identify(server.url("/other").toString(), existing = muzo, apiKey = "").getOrThrow()
            SourceRegistry.probeCandidate(edited)
            assertEquals("", edited.apiKey)
            assertEquals(muzo.id, edited.id)
            assertTrue(seenKeys.isNotEmpty() && seenKeys.all { it == null })
        } finally {
            server.shutdown()
        }
    }

    /** Minimal in-memory SharedPreferences for testing encrypted key store writes without Robolectric. */
    private class InMemoryPrefs : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals += key }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                map.putAll(updates)
                return true
            }
            override fun apply() { commit() }
        }
    }
}
