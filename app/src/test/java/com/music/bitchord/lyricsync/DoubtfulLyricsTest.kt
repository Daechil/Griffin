package com.music.bitchord.lyricsync

import android.content.Context
import com.music.bitchord.connect.ConnectMessage
import com.music.bitchord.connect.ConnectProtocol
import com.music.bitchord.connect.LyricsAnswer
import com.music.bitchord.connect.WireLyricLine
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.lyrics.sync.LyricsFit
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.download.LyricsTag
import com.music.bitchord.ui.replay.year.BestParts
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/** Lyrics timed to a longer cut, on the ways out of the lookup that are not the player's screen. */
class DoubtfulLyricsTest {

    /** Unison answers every search with a last line at this many minutes; its client is the one most sources share. */
    private var lastMinute = 3

    private val lazyClient = Class.forName("com.music.bitchord.data.lyrics.LyricsHttpKt")
        .getDeclaredField("client\$delegate").apply { isAccessible = true }.get(null) as Lazy<*>
    private val realClient = lazyClient.value
    private val sourcesBefore = AppSettings.lyricsSources.value

    private fun use(client: Any?) =
        lazyClient.javaClass.getDeclaredField("_value").apply { isAccessible = true }.set(lazyClient, client)

    @Before
    fun start() {
        AppSettings.lyricsSources.value = setOf(LyricsSource.UNISON)
        use(
            OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fake")
                    .body("""{"success":true,"data":{"lyrics":"[00:10.00] first\n[0$lastMinute:00.00] last","format":"lrc","syncType":"linesync"}}""".toResponseBody("text/plain".toMediaType()))
                    .build()
            }.build(),
        )
    }

    @After
    fun end() {
        use(realClient)
        AppSettings.lyricsSources.value = sourcesBefore
    }

    /** 3:20 long, and never an 11-character id, so nothing here asks YouTube. */
    private fun song() = Song("doubt-${System.nanoTime()}", "Song", "Singer", null, durationText = "3:20")

    // ---- The downloaded file ----------------------------------------------------

    @Test
    fun `a download is given lyrics that fit it`() = runBlocking {
        lastMinute = 3
        assertTrue(LyricsTag.forTrack(song())!!.plain.contains("last"))
    }

    @Test
    fun `a download is never given doubtful lyrics`() = runBlocking {
        lastMinute = 5
        assertNull(LyricsTag.forTrack(song()))
    }

    // ---- The Replay story's best parts --------------------------------------------

    /** The private lookup itself: the rest of [BestParts] asks YouTube for a curve first. */
    @Suppress("UNCHECKED_CAST")
    private suspend fun bestPartLines(song: Song): List<LyricLine>? {
        val lookup = BestParts::class.java.getDeclaredMethod(
            "syncedLines", Context::class.java, Song::class.java, Long::class.javaPrimitiveType, Continuation::class.java,
        ).apply { isAccessible = true }
        return suspendCoroutineUninterceptedOrReturn<Any?> { lookup.invoke(BestParts, null, song, 200_000L, it) } as List<LyricLine>?
    }

    @Test
    fun `a best part is not worked out from doubtful lyrics`() = runBlocking {
        lastMinute = 3
        assertNotNull(bestPartLines(song()))
        lastMinute = 5
        assertNull(bestPartLines(song()))
    }

    // ---- The notification and Bluetooth ---------------------------------------------

    @Test
    fun `the notification has no line to follow in doubtful lyrics`() {
        val lines = listOf(LyricLine(1_000L, "a"), LyricLine(300_000L, "b"))
        val found = LyricsRepository.Result(LyricsSource.LRCLIB, lines, timingSuspect = true)
        val (shown, source) = ServiceLyrics.pick(null, LyricsFit.forDisplay(found))
        assertEquals(listOf(0L, 0L), shown!!.map { it.timeMs })
        assertEquals(LyricsSource.LRCLIB, source)
        // Not the last line either, where a search by time would leave them all.
        for (position in listOf(0L, 5_000L, 400_000L)) assertEquals(-1, ServiceLyrics.lineIndexAt("song", shown, position))
        // Picked by hand, they are followed as they are timed.
        assertEquals(0, ServiceLyrics.lineIndexAt("song", LyricsFit.asPicked(found).lines, 5_000L))
        // The file's own words stay ahead of a sheet that has no times left.
        val inFile = listOf(LyricLine(0L, "a"))
        assertEquals(ServiceLyrics.Found(inFile, null), ServiceLyrics.pick(inFile, LyricsFit.forDisplay(found)))
    }

    // ---- The computer --------------------------------------------------------------------

    private val answer = LyricsAnswer("abcdefghijk", true, "lrclib", "LRCLIB", listOf(WireLyricLine(300_000L, "b")), timingSuspect = true)

    private fun json(message: ConnectMessage) = ConnectProtocol.json.encodeToString(ConnectMessage.serializer(), message)

    @Test
    fun `a computer is sent the times and the doubt`() {
        val sent = ConnectProtocol.json.parseToJsonElement(json(answer)).jsonObject
        assertEquals("lyrics", sent.getValue("t").jsonPrimitive.content)
        assertTrue(sent.getValue("timingSuspect").jsonPrimitive.boolean)
        assertEquals(answer, ConnectProtocol.json.decodeFromString(ConnectMessage.serializer(), json(answer)))
    }

    /** The answer as apps from before the doubt know it. */
    @Serializable
    private data class OldAnswer(val id: String, val found: Boolean, val source: String? = null, val label: String? = null, val lines: List<WireLyricLine> = emptyList())

    @Test
    fun `an app from before the doubt reads the rest as it always did, and its own answers are not doubted`() {
        val old = Json { ignoreUnknownKeys = true }.decodeFromString(OldAnswer.serializer(), json(answer))
        assertEquals(OldAnswer("abcdefghijk", true, "lrclib", "LRCLIB", answer.lines), old)
        val fromOld = ConnectProtocol.json.decodeFromString(ConnectMessage.serializer(), """{"t":"lyrics","id":"abcdefghijk","found":true}""")
        assertFalse((fromOld as LyricsAnswer).timingSuspect)
    }
}
