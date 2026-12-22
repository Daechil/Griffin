package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.MusicSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.data.sources.lossless.ZarzSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tests for A3:
 *  - Same final choice as before across the full Tidal / Qobuz / Muzo answer table
 *    (16/44.1, 24/96, unknown quality, missing, error) for both waitForAll values.
 *  - Decision 10: match-confidence override (lower-confidence Qobuz must not skip higher-confidence Tidal).
 *  - Option A on prefetchSubstitute: still chooses Hi-Res Qobuz 24/96 over Tidal 16/44.1,
 *    skips Qobuz stream when Qobuz only advertises 16/44.1.
 *  - Muzo fast, slow, and failing around the 1500 ms hedge constant.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LosslessRankOrderAndMuzoHedgeTest {

    private val store = mutableMapOf<String, String?>()
    private val configsBefore = SourceRegistry.configs.value
    private val wifiBefore = AppSettings.audioQualityWifi.value
    private val cellBefore = AppSettings.audioQualityCellular.value
    private val meteredBefore = AppSettings.meteredConnection.value
    private val overrideBefore = AppSettings.streamCeilingOverride.value
    private val otherNamesBefore = SourceResolver.otherNames

    @Before
    fun setUp() {
        store.clear()
        LosslessStore.read = { store[it] }
        LosslessStore.write = { key, value -> store[key] = value }
        ZarzSession.sharedThrottle.reset()
        LosslessProvider.httpForTest = null
        LosslessProvider.Tidal.session.transportReplyForTest = null
        LosslessProvider.Qobuz.session.transportReplyForTest = null
        LosslessProvider.Tidal.session.forget()
        LosslessProvider.Qobuz.session.forget()
        SourceResolver.clearPlaybackFailures()
        AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
        AppSettings.audioQualityCellular.value = AudioQuality.LOSSLESS
        AppSettings.meteredConnection.value = false
        AppSettings.streamCeilingOverride.value = null
        SourceResolver.otherNames = { _, _, _ -> }
    }

    @After
    fun tearDown() {
        runBlocking { LosslessProvider.Tidal.tokenCache.clear() }
        LosslessProvider.httpForTest = null
        LosslessProvider.Tidal.session.transportReplyForTest = null
        LosslessProvider.Qobuz.session.transportReplyForTest = null
        LosslessProvider.Tidal.session.forget()
        LosslessProvider.Qobuz.session.forget()
        ZarzSession.sharedThrottle.reset()
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
        SourceRegistry.configs.value = configsBefore
        AppSettings.audioQualityWifi.value = wifiBefore
        AppSettings.audioQualityCellular.value = cellBefore
        AppSettings.meteredConnection.value = meteredBefore
        AppSettings.streamCeilingOverride.value = overrideBefore
        SourceResolver.otherNames = otherNamesBefore
        SourceResolver.clearPlaybackFailures()
    }

    private enum class ProviderAnswer {
        CD_16_44,
        HIRES_24_96,
        UNKNOWN_FLAC,
        MISSING,
        ERROR,
    }

    private fun formatFor(answer: ProviderAnswer): StreamFormat? = when (answer) {
        ProviderAnswer.CD_16_44 -> StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100)
        ProviderAnswer.HIRES_24_96 -> StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96_000)
        ProviderAnswer.UNKNOWN_FLAC -> StreamFormat(codec = "flac")
        ProviderAnswer.MISSING, ProviderAnswer.ERROR -> null
    }

    private inner class TableSource(
        override val configId: String,
        override val kind: SourceKind,
        private val answer: ProviderAnswer,
        override val fixedLosslessCeiling: Boolean = kind == SourceKind.TIDAL,
        override val isKeyedAddon: Boolean = false,
        private val delayMs: Long = 0L,
        private val songOverride: Song? = null,
        private val advertisedUnknown: Boolean = false,
    ) : MusicSource {
        override val displayName = configId
        var searchCalls = 0
            private set
        var streamCalls = 0
            private set
        var startedAtMs: Long? = null
            private set
        var onStart: (() -> Unit)? = null

        override suspend fun health() = SourceHealth.Ok()

        override fun advertisedLosslessFormat(trackId: String): StreamFormat? {
            if (advertisedUnknown || fixedLosslessCeiling) return null
            return formatFor(answer)?.takeIf { it.bitDepth != null && it.sampleRateHz != null }
        }

        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> {
            searchCalls++
            onStart?.invoke()
            if (delayMs > 0L) delay(delayMs)
            return when (answer) {
                ProviderAnswer.MISSING -> emptyList()
                ProviderAnswer.ERROR -> throw IllegalStateException("$configId failed")
                else -> listOf(
                    songOverride ?: Song(
                        videoId = "$configId-1",
                        title = target?.title ?: "Midnight City",
                        artist = target?.artist ?: "M83",
                        albumName = target?.album,
                        thumbnailUrl = null,
                        durationText = "4:03",
                        sourceQuality = "LOSSLESS",
                        sourceHiRes = answer == ProviderAnswer.HIRES_24_96,
                    ),
                )
            }
        }

        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
            streamCalls++
            onStart?.invoke()
            if (delayMs > 0L) delay(delayMs)
            return when (answer) {
                ProviderAnswer.MISSING -> null
                ProviderAnswer.ERROR -> throw IllegalStateException("$configId stream failed")
                else -> SourceStream(
                    url = "https://$configId/$trackId.flac",
                    format = formatFor(answer)!!,
                    durationSec = 243,
                )
            }
        }
    }

    /**
     * Exact reference model of the pre-change `bestAcross` winner selection for the same table of
     * catalogue answers (when all catalogue rows have identical match confidence and Muzo produces
     * a keyedMatch that dominates catalogue matches).
     */
    private fun expectedLegacyWinner(
        muzo: ProviderAnswer?,
        firstBuiltInId: String,
        firstBuiltIn: ProviderAnswer,
        secondBuiltInId: String,
        secondBuiltIn: ProviderAnswer,
        waitForAll: Boolean,
    ): String? {
        val muzoFmt = muzo?.let(::formatFor)
        if (muzoFmt != null) return "muzo"
        val f1 = formatFor(firstBuiltIn)
        val f2 = formatFor(secondBuiltIn)
        if (!waitForAll) {
            return when {
                f1 != null -> firstBuiltInId
                f2 != null -> secondBuiltInId
                else -> null
            }
        }
        return when {
            f1 == null && f2 == null -> null
            f1 != null && f2 == null -> firstBuiltInId
            f1 == null && f2 != null -> secondBuiltInId
            else -> if (SourceResolver.isBetter(f2!!, f1!!)) secondBuiltInId else firstBuiltInId
        }
    }

    private val target = TrackMatcher.Target(
        title = "Midnight City",
        artist = "M83",
        durationSec = 243,
        album = "Hurry Up, We're Dreaming",
        videoId = "dX3k_QDnzHE",
    )

    @Test
    fun `same final choice across full Tidal Qobuz Muzo answer table for both waitForAll values`() = runBlocking {
        val tidalAnswers = listOf(
            ProviderAnswer.CD_16_44,
            ProviderAnswer.UNKNOWN_FLAC,
            ProviderAnswer.MISSING,
            ProviderAnswer.ERROR,
        )
        val qobuzAnswers = ProviderAnswer.entries
        val muzoAnswers = listOf(null) + ProviderAnswer.entries

        // 1. Tidal first, then Qobuz (with optional Muzo above both).
        for (waitForAll in listOf(false, true)) {
            for (muzoAns in muzoAnswers) {
                for (tidalAns in tidalAnswers) {
                    for (qobuzAns in qobuzAnswers) {
                        val sources = buildList {
                            if (muzoAns != null) {
                                add(TableSource("muzo", SourceKind.ADDON, muzoAns, fixedLosslessCeiling = false, isKeyedAddon = true))
                            }
                            add(TableSource("tidal", SourceKind.TIDAL, tidalAns))
                            add(TableSource("qobuz", SourceKind.QOBUZ, qobuzAns))
                        }
                        val actual = SourceResolver.bestAcross(sources, target, StreamRequest.Lossless, waitForAll = waitForAll)?.first?.configId
                        val expected = expectedLegacyWinner(muzoAns, "tidal", tidalAns, "qobuz", qobuzAns, waitForAll)
                        assertEquals(
                            "mismatch for waitForAll=$waitForAll muzo=$muzoAns tidal=$tidalAns qobuz=$qobuzAns",
                            expected,
                            actual,
                        )
                    }
                }
            }
        }

        // 2. Qobuz first, then Tidal (no Muzo) — verifies rank-order early stop + tie rule.
        for (waitForAll in listOf(false, true)) {
            for (qobuzAns in qobuzAnswers) {
                for (tidalAns in tidalAnswers) {
                    val qobuz = TableSource("qobuz", SourceKind.QOBUZ, qobuzAns)
                    val tidal = TableSource("tidal", SourceKind.TIDAL, tidalAns)
                    val actual = SourceResolver.bestAcross(listOf(qobuz, tidal), target, StreamRequest.Lossless, waitForAll = waitForAll)?.first?.configId
                    val expected = expectedLegacyWinner(null, "qobuz", qobuzAns, "tidal", tidalAns, waitForAll)
                    assertEquals(
                        "mismatch for Qobuz-first waitForAll=$waitForAll qobuz=$qobuzAns tidal=$tidalAns",
                        expected,
                        actual,
                    )
                    // When Qobuz succeeds with known 16/44.1 or 24/96 at maximum confidence, Tidal must be skipped completely.
                    if (qobuzAns == ProviderAnswer.CD_16_44 || qobuzAns == ProviderAnswer.HIRES_24_96) {
                        assertEquals("Tidal search should be skipped after confident Qobuz $qobuzAns", 0, tidal.searchCalls)
                        assertEquals("Tidal stream should be skipped after confident Qobuz $qobuzAns", 0, tidal.streamCalls)
                    }
                }
            }
        }
    }

    @Test
    fun `option A skips Qobuz stream on 16-44_1 peer but opens on 24-96 or unknown quality`() = runBlocking {
        // Tidal 16/44.1 + Qobuz 16/44.1 -> Qobuz searches once, 0 Qobuz stream calls, Tidal wins.
        run {
            val tidal = TableSource("tidal", SourceKind.TIDAL, ProviderAnswer.CD_16_44)
            val qobuz = TableSource("qobuz", SourceKind.QOBUZ, ProviderAnswer.CD_16_44)
            val winner = SourceResolver.bestAcross(listOf(tidal, qobuz), target, StreamRequest.Lossless, waitForAll = true)
            assertEquals("tidal", winner?.first?.configId)
            assertEquals(1, tidal.streamCalls)
            assertEquals(1, qobuz.searchCalls)
            assertEquals("Qobuz 16/44.1 cannot beat Tidal 16/44.1 -> 0 stream calls", 0, qobuz.streamCalls)
        }

        // Tidal 16/44.1 + Qobuz 24/96 -> Qobuz searches and opens 24/96, Qobuz wins.
        run {
            val tidal = TableSource("tidal", SourceKind.TIDAL, ProviderAnswer.CD_16_44)
            val qobuz = TableSource("qobuz", SourceKind.QOBUZ, ProviderAnswer.HIRES_24_96)
            val winner = SourceResolver.bestAcross(listOf(tidal, qobuz), target, StreamRequest.Lossless, waitForAll = true)
            assertEquals("qobuz", winner?.first?.configId)
            assertEquals(1, qobuz.streamCalls)
        }

        // Tidal 16/44.1 + Qobuz unknown advertised quality (returns 24/96) -> Qobuz opens and wins.
        run {
            val tidal = TableSource("tidal", SourceKind.TIDAL, ProviderAnswer.CD_16_44)
            val qobuz = TableSource("qobuz", SourceKind.QOBUZ, ProviderAnswer.HIRES_24_96, advertisedUnknown = true)
            val winner = SourceResolver.bestAcross(listOf(tidal, qobuz), target, StreamRequest.Lossless, waitForAll = true)
            assertEquals("qobuz", winner?.first?.configId)
            assertEquals(1, qobuz.streamCalls)
        }

        // Tidal unknown quality + Qobuz 16/44.1 -> Tidal quality unknown, so Qobuz MUST open and wins!
        run {
            val tidal = TableSource("tidal", SourceKind.TIDAL, ProviderAnswer.UNKNOWN_FLAC)
            val qobuz = TableSource("qobuz", SourceKind.QOBUZ, ProviderAnswer.CD_16_44)
            val winner = SourceResolver.bestAcross(listOf(tidal, qobuz), target, StreamRequest.Lossless, waitForAll = true)
            assertEquals("qobuz", winner?.first?.configId)
            assertEquals(1, qobuz.streamCalls)
        }
    }

    // ---- Decision 10: Match confidence check on early stop ------------------

    @Test
    fun `decision 10 - lower confidence Qobuz 24-96 does not skip higher confidence Tidal 16-44_1`() = runBlocking {
        // Target expects album "Hurry Up, We're Dreaming".
        // Qobuz (1st) only holds a compilation copy (different album -> albumEligible = false, 24/96).
        // Tidal (2nd) holds the exact album copy (albumEligible = true, 16/44.1).
        // Today Tidal wins on confidence! Early stop MUST NOT skip Tidal.
        val compilationRow = Song(
            videoId = "qobuz-comp",
            title = "Midnight City",
            artist = "M83",
            albumName = "Greatest Synth Hits",
            thumbnailUrl = null,
            durationText = "4:03",
            sourceQuality = "LOSSLESS",
            sourceHiRes = true,
        )
        val exactRow = Song(
            videoId = "tidal-exact",
            title = "Midnight City",
            artist = "M83",
            albumName = "Hurry Up, We're Dreaming",
            thumbnailUrl = null,
            durationText = "4:03",
            sourceQuality = "LOSSLESS",
        )
        val qobuz = TableSource("qobuz", SourceKind.QOBUZ, ProviderAnswer.HIRES_24_96, songOverride = compilationRow)
        val tidal = TableSource("tidal", SourceKind.TIDAL, ProviderAnswer.CD_16_44, songOverride = exactRow)

        val winner = SourceResolver.bestAcross(listOf(qobuz, tidal), target, StreamRequest.Lossless, waitForAll = true)
        assertEquals("higher-confidence Tidal must still win over lower-confidence Qobuz 24/96", "tidal", winner?.first?.configId)
        assertEquals(1, tidal.searchCalls)
        assertEquals(1, tidal.streamCalls)
    }

    @Test
    fun `decision 10 - lower confidence Qobuz 24-96 searches Tidal but skips Tidal stream when Tidal has no better match`() =
        runBlocking {
            val compilationRow = Song(
                videoId = "comp-1",
                title = "Midnight City",
                artist = "M83",
                albumName = "Greatest Synth Hits",
                thumbnailUrl = null,
                durationText = "4:03",
                sourceQuality = "LOSSLESS",
            )
            val qobuz = TableSource("qobuz", SourceKind.QOBUZ, ProviderAnswer.HIRES_24_96, songOverride = compilationRow)
            val tidal = TableSource("tidal", SourceKind.TIDAL, ProviderAnswer.CD_16_44, songOverride = compilationRow.copy(videoId = "tidal-comp"))

            val winner = SourceResolver.bestAcross(listOf(qobuz, tidal), target, StreamRequest.Lossless, waitForAll = true)
            assertEquals("qobuz", winner?.first?.configId)
            assertEquals("Tidal must be searched because Qobuz confidence was beatable", 1, tidal.searchCalls)
            assertEquals("Tidal stream must be skipped because its row cannot beat Qobuz on confidence or quality", 0, tidal.streamCalls)
        }

    // ---- Prefetch still picks Hi-Res Qobuz over Tidal 16/44.1 ---------------

    @Test
    fun `prefetchSubstitute keeps waitForAll and chooses Hi-Res Qobuz over Tidal 16-44_1`() = runBlocking {
        val future = Instant.now().plus(Duration.ofHours(12)).toString()
        store["zarz_session_tidal-web"] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"t1","session_secret":"tk1","expires_at":"$future"}"""
        store["zarz_session_qobuz-web"] =
            """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"q1","session_secret":"qk1","expires_at":"$future"}"""
        LosslessProvider.Tidal.session.reload()
        LosslessProvider.Qobuz.session.reload()

        val tidalCfg = SourceConfig(id = "tidal-pf", kind = SourceKind.TIDAL, enabled = true)
        val qobuzCfg = SourceConfig(id = "qobuz-pf", kind = SourceKind.QOBUZ, enabled = true)
        val ytCfg = SourceConfig(id = "yt-pf", kind = SourceKind.YOUTUBE, enabled = true)
        SourceRegistry.configs.value = listOf(tidalCfg, qobuzCfg, ytCfg)
        SourceRegistry.setEnabled(tidalCfg.id, true)
        SourceRegistry.setEnabled(qobuzCfg.id, true)

        val bts = java.util.Base64.getEncoder().encodeToString(
            """{"mimeType":"audio/flac","urls":["https://cdn.tidal/t1.flac"]}""".toByteArray(),
        )
        LosslessProvider.httpForTest = { url, _, _, _ ->
            if ("/oauth2/token" in url) {
                200 to """{"access_token":"tok","expires_in":3600}"""
            } else {
                200 to """{"items":[{"id":1,"title":"Midnight City","artist":{"name":"M83"},"duration":243,"streamReady":true}]}"""
            }
        }
        val tidalBrokerCalls = AtomicInteger()
        val qobuzSearchCalls = AtomicInteger()
        val qobuzStreamBrokerCalls = AtomicInteger()
        LosslessProvider.Tidal.session.transportReplyForTest = { _, url, _, _ ->
            tidalBrokerCalls.incrementAndGet()
            if ("/tickets" in url) {
                ZarzSession.TestReply(200, """{"ticket_id":"tt1"}""")
            } else {
                ZarzSession.TestReply(200, """{"data":{"sampleRate":44100,"bitDepth":16,"manifest":"$bts"}}""")
            }
        }
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, url, _, _ ->
            when {
                "/qbz/track/search" in url -> {
                    qobuzSearchCalls.incrementAndGet()
                    ZarzSession.TestReply(
                        200,
                        """{"tracks":{"items":[{"id":201,"title":"Midnight City","performer":{"name":"M83"},"duration":243,"streamable":true,"maximum_bit_depth":24,"maximum_sampling_rate":96}]}}""",
                    )
                }
                "/tickets" in url -> {
                    qobuzStreamBrokerCalls.incrementAndGet()
                    ZarzSession.TestReply(200, """{"ticket_id":"qt1"}""")
                }
                "/dl/qbz" in url -> {
                    qobuzStreamBrokerCalls.incrementAndGet()
                    ZarzSession.TestReply(200, """{"url":"https://cdn.qobuz/q201.flac","bit_depth":24,"sampling_rate":96}""")
                }
                else -> ZarzSession.TestReply(404, "{}")
            }
        }

        val warmed = SourceResolver.prefetchSubstitute(TrackMatcher.Target("Midnight City", "M83", durationSec = 243))
        assertNotNull(warmed)
        assertEquals("https://cdn.qobuz/q201.flac", warmed!!.url)
        assertEquals(24, warmed.format.bitDepth)
        assertEquals(96_000, warmed.format.sampleRateHz)
        assertEquals(2, tidalBrokerCalls.get())
        assertEquals(1, qobuzSearchCalls.get())
        assertEquals(2, qobuzStreamBrokerCalls.get())
    }

    // ---- Muzo fast, slow, and failing around 1500 ms hedge ------------------

    @Test
    fun `muzo fast win starts zero built-in calls for both waitForAll values`() = runTest {
        for (waitForAll in listOf(false, true)) {
            val startedAt = testScheduler.currentTime
            val muzo = TableSource("muzo", SourceKind.ADDON, ProviderAnswer.CD_16_44, fixedLosslessCeiling = false, isKeyedAddon = true, delayMs = 200L)
            val tidal = TableSource("tidal", SourceKind.TIDAL, ProviderAnswer.CD_16_44, delayMs = 100L)
            val qobuz = TableSource("qobuz", SourceKind.QOBUZ, ProviderAnswer.HIRES_24_96, delayMs = 100L)

            val winner = SourceResolver.bestAcross(listOf(muzo, tidal, qobuz), target, StreamRequest.Lossless, waitForAll = waitForAll)
            assertEquals("muzo", winner?.first?.configId)
            assertEquals(0, tidal.searchCalls)
            assertEquals(0, tidal.streamCalls)
            assertEquals(0, qobuz.searchCalls)
            assertEquals(0, qobuz.streamCalls)
            assertEquals(200L, testScheduler.currentTime - startedAt)
        }
    }

    @Test
    fun `muzo fast miss or error starts built-in immediately without waiting 1500ms`() = runTest {
        for (failureMode in listOf(ProviderAnswer.MISSING, ProviderAnswer.ERROR)) {
            val startTime = testScheduler.currentTime
            var tidalStartedAt = -1L
            val muzo = TableSource("muzo", SourceKind.ADDON, failureMode, fixedLosslessCeiling = false, isKeyedAddon = true, delayMs = 200L)
            val tidal = TableSource("tidal", SourceKind.TIDAL, ProviderAnswer.CD_16_44, delayMs = 100L).apply {
                onStart = { if (tidalStartedAt < 0) tidalStartedAt = testScheduler.currentTime - startTime }
            }

            val winner = SourceResolver.bestAcross(listOf(muzo, tidal), target, StreamRequest.Lossless, waitForAll = false)
            assertEquals("tidal", winner?.first?.configId)
            assertEquals("Tidal must start right when Muzo misses/errors at 200ms", 200L, tidalStartedAt)
        }
    }

    @Test
    fun `slow muzo releases built-in at 1500ms hedge and does not stall lossless`() = runTest {
        var tidalStartedAt = -1L
        val muzo = TableSource("muzo", SourceKind.ADDON, ProviderAnswer.CD_16_44, fixedLosslessCeiling = false, isKeyedAddon = true, delayMs = 5_000L)
        val tidal = TableSource("tidal", SourceKind.TIDAL, ProviderAnswer.CD_16_44, delayMs = 100L).apply {
            onStart = { if (tidalStartedAt < 0) tidalStartedAt = testScheduler.currentTime }
        }

        val winner = SourceResolver.bestAcross(listOf(muzo, tidal), target, StreamRequest.Lossless, waitForAll = false)
        assertEquals("tidal", winner?.first?.configId)
        assertEquals("built-in must start at MUZO_HEDGE_DELAY_MS", SourceResolver.MUZO_HEDGE_DELAY_MS, tidalStartedAt)
        assertTrue(
            "slow Muzo must not delay lossless beyond hedge + Tidal lookup (got ${testScheduler.currentTime}ms)",
            testScheduler.currentTime < 2_000L,
        )
    }

    @Test
    fun `slow muzo winning at 1700ms aborts remaining built-in work`() = runTest {
        val muzo = TableSource("muzo", SourceKind.ADDON, ProviderAnswer.CD_16_44, fixedLosslessCeiling = false, isKeyedAddon = true, delayMs = 1_700L)
        val tidal = TableSource("tidal", SourceKind.TIDAL, ProviderAnswer.CD_16_44, delayMs = 1_000L)
        val qobuz = TableSource("qobuz", SourceKind.QOBUZ, ProviderAnswer.HIRES_24_96, delayMs = 100L)

        val winner = SourceResolver.bestAcross(listOf(muzo, tidal, qobuz), target, StreamRequest.Lossless, waitForAll = true)
        assertEquals("muzo", winner?.first?.configId)
        assertEquals("Tidal started at 1500ms hedge", 1, tidal.searchCalls)
        assertEquals("Qobuz must never start once Muzo wins and aborts built-in job", 0, qobuz.searchCalls)
        assertEquals("completed promptly at 1700ms when Muzo won", 1_700L, testScheduler.currentTime)
    }
}
