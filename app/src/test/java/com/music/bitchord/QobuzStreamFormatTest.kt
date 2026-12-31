package com.music.bitchord

import com.music.bitchord.data.sources.LosslessSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessStore
import com.music.bitchord.data.sources.lossless.ZarzSession
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.time.Duration
import java.time.Instant

/**
 * Qobuz's broker states a format id (`quality_label`) and no bit depth or sample rate. What that
 * id guarantees, narrowed by what the search said of the track, has to describe the stream.
 * The same table is held against the PC app in its `losslessProviders.test.ts`.
 */
class QobuzStreamFormatTest {

    private val store = mutableMapOf<String, String?>()

    /** Track ids in the order they were opened. */
    private val opened = mutableListOf<String>()

    @Before
    fun setUp() {
        LosslessStore.read = { store[it] }
        LosslessStore.write = { key, value -> store[key] = value }
        ZarzSession.sharedThrottle.reset()
        LosslessProvider.Qobuz.session.forget()
        store["zarz_session_qobuz-web"] = """{"install_id":"0123456789abcdef0123456789abcdef","session_id":"s1",""" +
            """"session_secret":"k1","expires_at":"${Instant.now().plus(Duration.ofHours(12))}"}"""
        LosslessProvider.Qobuz.session.reload()
    }

    @After
    fun tearDown() {
        LosslessProvider.Qobuz.session.transportReplyForTest = null
        LosslessProvider.Qobuz.session.forget()
        ZarzSession.sharedThrottle.reset()
        LosslessStore.read = { null }
        LosslessStore.write = { _, _ -> }
    }

    /** One catalogue row: what the search says of it, and what the broker answers for it beside the URL. */
    private data class Row(val id: String, val bits: Int?, val khz: Double?, val answer: String)

    private fun serve(vararg rows: Row) {
        LosslessProvider.Qobuz.clearSearchCache()
        LosslessProvider.Qobuz.session.transportReplyForTest = { _, url, body, _ ->
            when {
                "/track/search" in url -> ZarzSession.TestReply(
                    200,
                    rows.joinToString(",", """{"tracks":{"items":[""", "]}}") { row ->
                        """{"id":"${row.id}","title":"Midnight City","performer":{"name":"M83"},"duration":243,"streamable":true""" +
                            row.bits?.let { ""","maximum_bit_depth":$it""" }.orEmpty() +
                            row.khz?.let { ""","maximum_sampling_rate":$it""" }.orEmpty() + "}"
                    },
                )
                "/tickets" in url -> ZarzSession.TestReply(200, """{"ticket_id":"t"}""")
                else -> {
                    val row = rows.single { "\"id\":\"${it.id}\"" in body.orEmpty() }
                    opened += row.id
                    ZarzSession.TestReply(200, """{"success":true,"download_url":"https://cdn.example/${row.id}.flac"${row.answer}}""")
                }
            }
        }
    }

    private fun source() = LosslessSource(SourceConfig(id = "qobuz", kind = SourceKind.QOBUZ))

    private suspend fun formatOf(bits: Int?, khz: Double?, answer: String): StreamFormat? {
        serve(Row("1", bits, khz, answer))
        val source = source()
        source.search("Midnight City M83", 15)
        return source.stream("1", StreamRequest.Lossless)?.format
    }

    private fun label(id: Any) = ""","quality_label":"$id""""

    private fun flac(bits: Int?, hz: Int?) = StreamFormat(codec = "flac", bitDepth = bits, sampleRateHz = hz)

    @Test
    fun `the label and the search together describe the stream`() = runBlocking {
        // Each of these was seen from the broker, with a file header to match.
        assertEquals(flac(24, 192_000), formatOf(24, 192.0, label(27)))
        assertEquals(flac(24, 176_400), formatOf(24, 176.4, label(27)))
        assertEquals(flac(24, 96_000), formatOf(24, 96.0, label(7)))
        assertEquals(flac(24, 88_200), formatOf(24, 88.2, label(7)))
        assertEquals(flac(24, 48_000), formatOf(24, 48.0, label(7)))
        assertEquals(flac(24, 44_100), formatOf(24, 44.1, label(7)))
        assertEquals(flac(16, 44_100), formatOf(16, 44.1, label(6)))
        assertEquals("a number does as well as a string", flac(24, 96_000), formatOf(24, 96.0, ""","quality_label":7"""))
    }

    @Test
    fun `a label is a ceiling the search cannot raise`() = runBlocking {
        assertEquals("a cd copy of a hi-res track", flac(16, 44_100), formatOf(24, 96.0, label(6)))
        assertEquals("a cd copy, depth unsaid", flac(16, 44_100), formatOf(null, 96.0, label(6)))
        assertEquals("7 stops at 96 kHz", flac(24, 96_000), formatOf(24, 192.0, label(7)))
        assertEquals("in the same rate family", flac(24, 88_200), formatOf(24, 176.4, label(7)))
    }

    @Test
    fun `a label never makes a 16-bit track 24-bit`() = runBlocking {
        assertEquals(flac(16, 44_100), formatOf(16, 44.1, label(27)))
        assertEquals(flac(16, 44_100), formatOf(16, 44.1, label(7)))
        assertEquals("rate unsaid", flac(16, 44_100), formatOf(16, null, label(27)))
    }

    @Test
    fun `without the search's word only what the label guarantees is claimed`() = runBlocking {
        assertEquals(flac(16, 44_100), formatOf(null, null, label(6)))
        assertEquals(flac(24, 44_100), formatOf(null, null, label(7)))
        assertEquals(flac(24, 96_000), formatOf(null, null, label(27)))
        assertEquals("depth alone", flac(24, 44_100), formatOf(24, null, label(7)))
    }

    @Test
    fun `an mp3 is not called lossless`() = runBlocking {
        assertEquals(StreamFormat(codec = "mp3", kbps = 320), formatOf(24, 96.0, label(5)))
    }

    @Test
    fun `a label that says nothing known leaves the resolution unstated`() = runBlocking {
        for (answer in listOf("", label("hi-res-max"), label(99), ""","quality_label":null""")) {
            assertEquals(answer, flac(null, null), formatOf(24, 96.0, answer))
        }
    }

    @Test
    fun `a stated depth and rate outrank the label`() = runBlocking {
        val stated = ""","bit_depth":24,"sampling_rate":44.1"""
        assertEquals(flac(24, 44_100), formatOf(24, 192.0, stated + label(27)))
        assertEquals(flac(24, 44_100), formatOf(16, 44.1, stated + label(6)))
        assertEquals("depth alone keeps no rate it does not fit", flac(16, null), formatOf(24, 192.0, ""","bit_depth":16""" + label(27)))
        assertEquals("empty fields are no statement", flac(24, 96_000), formatOf(24, 96.0, ""","bit_depth":0,"sampling_rate":null""" + label(7)))
    }

    private val target = TrackMatcher.Target("Midnight City", "M83", durationSec = 243)

    private suspend fun download() = SourceResolver.resolveBitExactForDownload(
        listOf(source()), target, StreamRequest.Lossless, strictLength = true,
    ).premium?.second

    @Test
    fun `one candidate is opened when no other can be better`() = runBlocking {
        serve(Row("1", 24, 88.2, label(7)), Row("2", 24, 88.2, label(7)), Row("3", 24, 88.2, label(7)))
        val picked = download()
        assertEquals("https://cdn.example/1.flac", picked?.url)
        assertEquals(flac(24, 88_200), picked?.format)
        assertEquals(listOf("1"), opened)
    }

    @Test
    fun `a 24-bit candidate behind a 16-bit one is found when the search left one unlabelled`() = runBlocking {
        serve(Row("1", 16, 44.1, label(6)), Row("2", null, null, label(27)))
        assertEquals("https://cdn.example/2.flac", download()?.url)
        assertEquals(listOf("1", "2"), opened)
    }
}
