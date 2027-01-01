package com.music.bitchord.data.lyrics

import com.music.bitchord.data.innertube.Innertube
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.mockwebserver.MockWebServer
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull

/** KO: the name an animated cover is looked up by again, out of what is already kept on disk. */
class ArtworkNameTest {

    private val video = "SX_ViT4Ra7k"
    private val lemon = OriginalNames.Name("Lemon", "Kenshi Yonezu")

    private val claude = MockWebServer()
    private val folder = Files.createTempDirectory("names").toFile()
    private val entries = OriginalNames::class.java.getDeclaredField("entries").apply { isAccessible = true }
    private val entriesBefore = entries.get(OriginalNames)
    private val languageBefore = Innertube.appLanguage
    private val keepBefore = LyricsTranslation.keepDir
    private val enabledBefore = LyricsTranslation.claudeEnabled
    private val keyBefore = LyricsTranslation.claudeApiKey
    private val queueBefore = OriginalNames.englishQueue

    @BeforeTest
    fun setUp() {
        claude.start()
        Innertube.appLanguage = { "ko" }
        LyricsTranslation.keepDir = folder
        // Claude could be asked, which is what makes its silence below mean something.
        LyricsTranslation.claudeEnabled = true
        LyricsTranslation.claudeApiKey = "test-key"
        LyricsTranslation.claudeApiBaseUrlOverride = claude.url("").toString().trimEnd('/')
    }

    @AfterTest
    fun tearDown() {
        OriginalNames.englishQueue = queueBefore
        LyricsTranslation.claudeApiBaseUrlOverride = null
        LyricsTranslation.claudeApiKey = keyBefore
        LyricsTranslation.claudeEnabled = enabledBefore
        LyricsTranslation.keepDir = keepBefore
        Innertube.appLanguage = languageBefore
        entries.set(OriginalNames, entriesBefore)
        folder.deleteRecursively()
        claude.shutdown()
    }

    /** What an earlier lookup of the video's English name kept, and what Claude and a search did for [title]. */
    private fun kept(english: OriginalNames.Name?, title: String = "레몬", artist: String = "요네즈 켄시") {
        fun quoted(text: String?) = text?.let { "\"$it\"" }
        fun key(raw: String) = raw.replace("\u0000", "\\u0000")
        File(folder, "original_names_v1.json").writeText(
            """{"entries":{""" +
                """"${key("v\u0000$video")}":{"youtubeChecked":true,"youtubeTitle":${quoted(english?.title)},"youtubeArtist":${quoted(english?.artist)}},""" +
                """"${key(OriginalNames.key(title, artist))}":{"youtubeChecked":true,"youtubeTitle":"Cover","youtubeArtist":"Somebody"}}}""",
        )
        entries.set(OriginalNames, null)
    }

    private fun name(title: String = "레몬", artist: String = "요네즈 켄시", videoId: String = video) =
        runBlocking { OriginalNames.forArtwork(videoId, title, artist) }

    @Test
    fun `a Hangul name is the video's own English one, and Claude is not asked`() {
        kept(lemon)
        assertEquals(lemon, name())
        assertEquals(lemon, name(title = "Lemon"))
        assertEquals(0, claude.requestCount)
    }

    @Test
    fun `any script but Latin is worth it, and Latin letters with accents are not`() {
        kept(lemon)
        assertEquals(lemon, name("檸檬", "米津玄師"))
        assertNull(name("Lemon", "Beyoncé"))
        assertNull(name("1004", "M83"))
    }

    @Test
    fun `no English name ends it there, with Claude and the search's find left alone`() {
        kept(null)
        assertNull(name())
        assertEquals(0, claude.requestCount)
    }

    @Test
    fun `a lookup that failed is told apart from no English name, and only the latter is kept`() {
        entries.set(OriginalNames, null)
        var asked = 0
        OriginalNames.englishQueue = { if (++asked <= 2) throw IOException("offline") else JsonObject(emptyMap()) }
        assertFails { name() }
        assertNull(runBlocking { OriginalNames.fromYouTubeMusicInEnglish(video, "레몬", "요네즈 켄시") })
        assertNull(name())
        assertNull(name())
        assertEquals(3, asked)
        assertEquals(0, claude.requestCount)
    }

    @Test
    fun `an English name of another take is not one`() {
        for (take in listOf("Lemon (Live)", "Lemon (Instrumental)", "Lemon (Remix)")) {
            kept(OriginalNames.Name(take, "Kenshi Yonezu"))
            assertNull(name(), take)
        }
        kept(OriginalNames.Name("Lemon (Live)", "Kenshi Yonezu"))
        assertEquals("Lemon (Live)", name("레몬 (라이브)")?.title)
    }

    @Test
    fun `a song with no video, and an app already in English, ask nobody`() {
        kept(lemon)
        assertNull(name(videoId = ""))
        assertNull(name(videoId = "webdav:레몬.flac"))
        Innertube.appLanguage = { "en" }
        assertNull(name())
    }
}
