package com.music.bitchord

import com.music.bitchord.ui.screens.SettingsWords
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** KO: what is typed into the Settings search finds its row by the new name and by the one it replaced. */
class SettingsSearchTest {

    private class SettingsRow(val title: String, val keywords: List<String>)

    private val source = File(Terminology.app, "src/main/java/com/music/bitchord/ui/screens/SettingsSheet.kt").readText()

    /** Every row of the Settings page with what it answers to, read from the calls that add them. */
    private val rows: List<SettingsRow> = run {
        val ko = ShownStrings.app("ko")
        val titles = Regex("""val (\w+) = stringResource\(R\.string\.(\w+)\)""").findAll(source)
            .associate { it.groupValues[1] to ko.getValue(it.groupValues[2]) }
        Regex("""(?<![\w.])row\(""").findAll(source).mapNotNull { call ->
            var depth = 1
            var end = call.range.last + 1
            while (depth > 0) {
                when (source[end++]) {
                    '(' -> depth++
                    ')' -> depth--
                }
            }
            val args = source.substring(call.range.last + 1, end - 1)
            val title = args.trim().takeWhile { it.isLetterOrDigit() }.let(titles::get) ?: return@mapNotNull null
            val named = Regex("""\w+""").findAll(args.replace(Regex(""""[^"]*""""), "")).mapNotNull { titles[it.value] }
            SettingsRow(title, (named + Regex(""""([^"]*)"""").findAll(args).map { it.groupValues[1] }).toList())
        }.toList()
    }

    private fun find(word: String): List<String> = rows.filter { SettingsWords.matches(word, it.keywords) }.map { it.title }

    @Test
    fun `the page is read whole`() {
        assertTrue("${rows.size}", rows.size > 120)
    }

    @Test
    fun `the new word and the one it replaced both find a setting`() {
        val words = (Terminology.terms.flatMap { it.settingsSearch } + Terminology.settingsSearchExtra)
            .distinct() - "단축키" // a PC has the keys for it
        val none = words.filter { find(it).isEmpty() }
        assertTrue("nothing found for: $none", none.isEmpty())
    }

    @Test
    fun `an old word leads to the row that has the new name`() {
        for ((word, title) in listOf(
            "파티" to "함께 듣기",
            "방 코드" to "함께 듣기",
            "애드온" to "음원 소스",
            "내장 무손실 음원" to "음원 소스",
            "대기열" to "다음 곡 목록에 재생한 곡 표시",
            "음절" to "가사 소스",
            "무료 티어" to "Gemini 무료 등급 사용 중",
            "외국어 곡 자동 번역" to "가사 자동 번역",
            "음량 평준화" to "음량 고르게",
            "스크로블" to "계정 및 연동",
            "앨범 아트" to "움직이는 커버",
            "새로워진 점" to "업데이트 후 새 기능 보기",
        )) assertTrue("$word → ${find(word)}", title in find(word))
    }

    @Test
    fun `a word nothing answers to finds nothing, and a blank one everything`() {
        assertEquals(emptyList<String>(), find("없는설정이름"))
        assertEquals(rows.size, find("  ").size)
        // One letter of an old word is not the old word.
        assertFalse(SettingsWords.matches("파", listOf("함께 듣기")))
    }
}
