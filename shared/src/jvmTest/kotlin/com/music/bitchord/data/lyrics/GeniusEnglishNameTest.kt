package com.music.bitchord.data.lyrics

import com.music.bitchord.data.innertube.Innertube
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** KO: a whole lookup hands [Genius] the playing video's English artist, out of what is already kept on disk. */
class GeniusEnglishNameTest {

    private val video = "SX_ViT4Ra7k"
    private val asked = CopyOnWriteArrayList<HttpUrl>()
    private val folder = Files.createTempDirectory("names").toFile()
    private val entries = OriginalNames::class.java.getDeclaredField("entries").apply { isAccessible = true }
    private val entriesBefore = entries.get(OriginalNames)
    private val languageBefore = Innertube.appLanguage
    private val keepBefore = LyricsTranslation.keepDir
    private val lazyClient = Genius::class.java.getDeclaredField("httpClient\$delegate").apply { isAccessible = true }.get(Genius) as Lazy<*>
    private val real = lazyClient.value

    private fun put(client: Any?) = lazyClient.javaClass.getDeclaredField("_value").apply { isAccessible = true }.set(lazyClient, client)

    @BeforeTest
    fun setUp() {
        Innertube.appLanguage = { "ko" }
        LyricsTranslation.keepDir = folder
        fun hit(title: String, artist: String, page: String) = """{"result":{"title":"$title","artist_names":"$artist","url":"https://genius.com/$page"}}"""
        val found = """{"response":{"sections":[{"type":"song","hits":[${hit("Lemon", "N.E.R.D & Rihanna", "nerd")},${hit("Lemon", "Kenshi Yonezu", "kenshi")}]}]}}"""
        put(
            OkHttpClient.Builder().addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url
                    asked += url
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fake")
                        .body((if (url.encodedPath.startsWith("/api/")) found else "<html></html>").toResponseBody("text/plain".toMediaType())).build()
                },
            ).build(),
        )
    }

    @AfterTest
    fun tearDown() {
        put(real)
        LyricsTranslation.keepDir = keepBefore
        Innertube.appLanguage = languageBefore
        entries.set(OriginalNames, entriesBefore)
        folder.deleteRecursively()
    }

    private fun pagesFor(englishArtist: String?): List<String> {
        fun quoted(text: String?) = text?.let { "\"$it\"" }
        File(folder, "original_names_v1.json").writeText(
            """{"entries":{"v\u0000$video":{"youtubeChecked":true,"youtubeTitle":${quoted(englishArtist?.let { "Lemon" })},"youtubeArtist":${quoted(englishArtist)}}}}""",
        )
        entries.set(OriginalNames, null)
        runBlocking { LyricsRepository.lyrics(video, "Lemon", "米津玄師", 255_000L, sources = setOf(LyricsSource.GENIUS)) }
        return asked.map { it.encodedPath }.filterNot { it.startsWith("/api/") }.distinct()
    }

    @Test
    fun `the page opened is the one by the artist's English name`() {
        assertEquals(listOf("/kenshi"), pagesFor("Kenshi Yonezu"))
    }

    @Test
    fun `a name with only a note beside it in Latin letters is asked about in English`() {
        runBlocking { Genius.lyrics("Lemon", "米津玄師 (Official Audio)") { "Kenshi Yonezu" } }
        assertEquals(listOf("/kenshi"), asked.map { it.encodedPath }.filterNot { it.startsWith("/api/") }.distinct())
    }

    @Test
    fun `in English too, a name in another script is asked about`() {
        Innertube.appLanguage = { "en" }
        assertEquals(listOf("/kenshi"), pagesFor("Kenshi Yonezu"))
    }

    @Test
    fun `in English, only Korean, Japanese and Chinese names are worth it`() {
        Innertube.appLanguage = { "en" }
        for ((title, artist) in listOf("밤편지" to "IU", "Lemon" to "米津玄師", "ハルカ" to "YOASOBI", "Song" to "さユり")) {
            assertEquals(true, OriginalNames.englishWorthTrying(video, title, artist), "$title $artist")
        }
        assertEquals(false, OriginalNames.englishWorthTrying(video, "Déjà Vu", "Beyoncé"))
        assertEquals(false, OriginalNames.englishWorthTrying("disk:밤편지", "밤편지", "아이유"))
    }

    @Test
    fun `no page is opened when nobody can say whose Lemon it is`() {
        assertEquals(emptyList(), pagesFor(null))
    }
}
