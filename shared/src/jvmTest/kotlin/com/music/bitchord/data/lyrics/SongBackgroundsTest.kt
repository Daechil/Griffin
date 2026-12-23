package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SongBackgroundsTest {
    private val lyrics = listOf("完璧で究極のアイドル", "金輪際現れない一番星の生まれ変わり")

    private fun answer(background: String, vararg notes: Pair<String, String>, found: Boolean = true): String {
        val noteJson = notes.joinToString(",") { (p, m) -> "{\"phrase\":\"$p\",\"meaning\":\"$m\"}" }
        val text = kotlinx.serialization.json.JsonPrimitive(background).toString()
        return "{\"found\":$found,\"background\":$text,\"notes\":[$noteJson],\"confidence\":\"medium\",\"sources\":[\"namu.wiki\",\"namu.wiki\",\"Wikipedia\"]}"
    }

    @Test
    fun aGoodAnswerIsKept() {
        val value = assertNotNull(SongBackgrounds.parse(answer("「推しの子」 1기 오프닝이에요. 아이돌의 거짓과 사랑을 그려요.", "アイ" to "사랑(愛)과 이름(아이)"), "ko", lyrics, now = 5))
        assertTrue(value.found)
        assertEquals(listOf("namu.wiki", "Wikipedia"), value.sources)
        assertEquals(1, value.notes.size)
        assertEquals(5, value.at)
    }

    @Test
    fun aSentenceRepeatingTheLyricsIsDropped() {
        val value = assertNotNull(SongBackgrounds.parse(answer("오프닝이에요. 가사에 金輪際現れない一番星の生まれ変わり라고 나와요. 사랑을 그려요."), "ko", lyrics))
        assertFalse(value.background.contains("金輪際"))
        assertTrue(value.background.contains("오프닝"))
    }

    @Test
    fun aLongPhraseIsDropped() {
        val value = assertNotNull(SongBackgrounds.parse(answer("오프닝이에요.", "完璧で究極のアイドル、金輪際" to "긴 인용", "推し" to "최애"), "ko", lyrics))
        assertEquals(listOf("推し"), value.notes.map { it.phrase })
    }

    @Test
    fun notFoundKeepsNothingAndLastsAMonth() {
        val value = assertNotNull(SongBackgrounds.parse(answer("무언가", found = false), "ko", lyrics, now = 0))
        assertFalse(value.found)
        assertEquals("", value.background)
        assertTrue(SongBackgrounds.usable(value, now = 29L * 24 * 3600 * 1000))
        assertFalse(SongBackgrounds.usable(value, now = 31L * 24 * 3600 * 1000))
    }

    @Test
    fun anUnreadableAnswerIsNull() {
        assertEquals(null, SongBackgrounds.parse("not json", "ko", lyrics))
    }

    @Test
    fun oneSongOneKeyWhateverTheCredit() {
        assertEquals(
            SongBackgrounds.keyOf("テトリス - Tetoris", "Hiiragi Magnetite - Topic"),
            SongBackgrounds.keyOf("テトリス - Tetoris (feat. Kasane Teto)", "Hiiragi Magnetite"),
        )
        assertTrue(SongBackgrounds.keyOf("Lemon", "米津玄師") != SongBackgrounds.keyOf("Lemon", "Other"))
    }

    @Test
    fun theRequestNamesTheSong() {
        SongBackgrounds.noteSong("vid1", "アイドル", "YOASOBI", "アイドル")
        val context = assertNotNull(SongBackgrounds.context("vid1"))
        assertEquals("アイドル", (context["title"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(null, SongBackgrounds.context("unknown"))
    }

    @Test
    fun aBatchRequestLooksTheSongUpWhenAsked() = kotlinx.coroutines.runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("bgbatch").toFile()
        LyricsTranslation.cacheDir = dir
        LyricsTranslation.keepDir = dir
        SongBackgrounds.noteSong("vid2", "アイドル", "YOASOBI")
        val lines = listOf(LyricLine(0, "無敵の笑顔で荒らすメディア"), LyricLine(1000, "知りたいその秘密ミステリアス"))
        val plain = LyricsTranslation.aheadRequest("t0", "vid2", lines, "ko", LyricsTranslation.CLAUDE_HAIKU, reading = false)
        assertEquals(null, plain.params?.get("tools"))
        // The instruction is one cached block, and says nothing of this song's length.
        val system = plain.params?.get("system").toString()
        assertTrue(system.contains("cache_control"))
        assertFalse(system.contains("from 0 to 1"))
        val asked = LyricsTranslation.aheadRequest(
            "t0", "vid2", lines, "ko", LyricsTranslation.CLAUDE_HAIKU, reading = false,
            research = SongBackgrounds.SongName("アイドル", "YOASOBI"),
        )
        val params = assertNotNull(asked.params)
        assertNotNull(params["tools"])
        val schema = params.toString()
        assertTrue(schema.contains(SongBackgrounds.BATCH_FIELD))
        assertEquals("アイドル", asked.item?.researchTitle)
        // A pronunciation never looks anything up.
        val reading = LyricsTranslation.aheadRequest(
            "r0", "vid2", lines, "ko", LyricsTranslation.CLAUDE_HAIKU, reading = true,
            research = SongBackgrounds.SongName("アイドル", "YOASOBI"),
        )
        assertEquals(null, reading.params?.get("tools"))
    }

    @Test
    fun aBatchAnswerFilesTheBackground() {
        val dir = java.nio.file.Files.createTempDirectory("bgfile").toFile()
        LyricsTranslation.keepDir = dir
        val field = kotlinx.serialization.json.Json.parseToJsonElement(answer("오프닝이에요.", "推し" to "최애"))
        val song = SongBackgrounds.SongName("アイドル (Official)", "YOASOBI")
        assertNotNull(SongBackgrounds.fileBatchAnswer(song, "ko", field, lyrics, searches = 2))
        val kept = assertNotNull(SongBackgrounds.stored("アイドル", "YOASOBI"))
        assertEquals(2, kept.searches)
        assertEquals(null, SongBackgrounds.fileBatchAnswer(song, "ko", null, lyrics, searches = 0))
    }

    @Test
    fun aCoverIsLookedUpAsTheOriginal() {
        val cover = SongBackgrounds.nameFor("抜錨 / ナナホシ管弦楽団", "월피스 카터")
        assertEquals("抜錨", cover.title)
        assertEquals("ナナホシ管弦楽団", cover.artist)
        assertEquals("월피스 카터", cover.sungBy)
        // The slash naming the upload's own artist is only dropped.
        val own = SongBackgrounds.nameFor("Lemon / 米津玄師", "米津玄師")
        assertEquals("Lemon", own.title)
        assertEquals(null, own.sungBy)
        // No slash, nothing changes.
        assertEquals(SongBackgrounds.SongName("アイドル", "YOASOBI"), SongBackgrounds.nameFor("アイドル", "YOASOBI"))
        // The cover and the original share what is kept.
        assertEquals(SongBackgrounds.keyOf("抜錨", "ナナホシ管弦楽団"), SongBackgrounds.keyOf(cover.title, cover.artist))
    }

    @Test
    fun theTitleInTheReadersLanguageIsKeptAndSent() {
        val text = "{\"found\":true,\"background\":\"오리지널 곡이에요.\",\"notes\":[],\"title\":\"발묘\",\"confidence\":\"medium\",\"sources\":[\"나무위키\"]}"
        val value = assertNotNull(SongBackgrounds.parse(text, "ko", lyrics))
        assertEquals("발묘", value.title)
        val missing = assertNotNull(SongBackgrounds.parse(text.replace("true", "false"), "ko", lyrics))
        assertEquals("", missing.title)
    }

    @Test
    fun cacheTalliesKeepTheirModelAndBatch() {
        assertEquals("claude-sonnet-5-6:cache_read:batch", LyricsTranslation.cacheModel("claude-sonnet-5-6:batch", LyricsTranslation.CACHE_READ_SUFFIX))
        assertEquals("claude-sonnet-5-5:cache_read:batch", LyricsTranslation.cacheModel("claude-sonnet-5-5:batch", LyricsTranslation.CACHE_READ_SUFFIX))
        assertEquals("claude-haiku-5-5:cache_write", LyricsTranslation.cacheModel("claude-haiku-5-5", LyricsTranslation.CACHE_WRITE_SUFFIX))
        assertEquals("claude-sonnet-5-6", LyricsTranslation.baseModel("claude-sonnet-5-6:cache_read:batch"))
        assertEquals("claude-sonnet-5-5", LyricsTranslation.baseModel("claude-sonnet-5-5:cache_read:batch"))
    }
}
