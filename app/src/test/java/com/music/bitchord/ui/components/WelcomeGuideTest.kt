package com.music.bitchord.ui.components

import com.music.bitchord.data.settings.encodeGuideTips
import com.music.bitchord.data.settings.parseGuideTips
import com.music.bitchord.ui.navigation.AppRoute
import com.music.bitchord.ui.navigation.RouteEntry
import com.music.bitchord.ui.screens.SettingsCategory
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class WelcomeGuideTest {
    @Test
    fun `a new install gets the guide, someone updating does not`() {
        // Not through onboarding yet: new, whatever the install time says.
        assertEquals(WelcomeGuide.PENDING, WelcomeGuide.firstState(onboarded = false, freshInstall = false))
        assertEquals(WelcomeGuide.PENDING, WelcomeGuide.firstState(onboarded = false, freshInstall = true))
        assertEquals(WelcomeGuide.PENDING, WelcomeGuide.firstState(onboarded = true, freshInstall = true))
        // Onboarded and updated: has been using the app.
        assertEquals(WelcomeGuide.DONE, WelcomeGuide.firstState(onboarded = true, freshInstall = false))
    }

    @Test
    fun `it waits for onboarding and is shown once`() {
        assertFalse(WelcomeGuide.shouldShow(WelcomeGuide.PENDING, onboarded = false))
        assertTrue(WelcomeGuide.shouldShow(WelcomeGuide.PENDING, onboarded = true))
        assertFalse(WelcomeGuide.shouldShow(WelcomeGuide.DONE, onboarded = true))
        assertFalse(WelcomeGuide.shouldShow(WelcomeGuide.UNDECIDED, onboarded = true))
    }

    /**
     * Every place the guide sends someone is written with the labels the screens show, in
     * both languages: a renamed row fails here instead of leaving the guide pointing nowhere.
     */
    @Test
    fun `the guide's paths name the labels the screens show`() {
        val paths = mapOf(
            "guide_where_lyrics_sources" to listOf("settings", "ko_cat_lyrics", "lyrics_sources"),
            "guide_where_ko_claude" to listOf("settings", "ko_cat_claude", "ko_features_claude"),
            "guide_where_ahead_menu" to listOf("translate_ahead"),
            "guide_where_ko_cost" to listOf("settings", "ko_cat_claude", "ko_group_cost"),
            "guide_where_ko_playback" to listOf("settings", "ko_cat_lyrics", "ko_group_lyrics_anywhere"),
            "guide_where_ko_queue" to listOf("settings", "playback", "ko_group_queue"),
            "guide_where_spotify" to listOf("settings", "account_integrations", "spotify"),
            "guide_where_party" to listOf("settings", "listen_together"),
            "guide_where_ko" to listOf("settings"),
            "guide_where_whats_new" to listOf("settings", "ko_cat_about", "whats_new_row"),
            "guide_where_replay" to listOf("settings", "ko_cat_about", "guide_replay_row"),
            "guide_skipped_notice" to listOf("settings", "ko_cat_about", "guide_replay_row"),
            "claude_key_rejected_notice" to listOf("settings", "ko_cat_claude", "ko_features_claude"),
            "whats_new_never_detail" to listOf("settings", "ko_cat_about"),
        )
        for (locale in listOf("values", "values-ko")) {
            val strings = strings(locale)
            for ((path, labels) in paths) {
                val text = strings.getValue(path)
                for (label in labels) {
                    val shown = strings.getValue(label)
                    assertTrue("$locale/$path \"$text\" should name \"$shown\" ($label)", text.contains(shown))
                }
            }
        }
    }

    @Test
    fun `every page and row has its words in both languages`() {
        for (locale in listOf("values", "values-ko")) {
            val strings = strings(locale)
            assertTrue(locale, strings.keys.count { it.startsWith("guide_") } >= 50)
        }
        assertEquals(7, WelcomeGuide.pages.size)
        assertTrue(WelcomeGuide.pages.drop(1).all { it.rows.isNotEmpty() })
    }

    @Test
    fun `every shortcut opens its own page, one step from the guide`() {
        val targets = GuideShortcut.entries.map(::targetRouteFor)
        assertEquals(
            listOf(
                AppRoute.SettingsSection(SettingsCategory.LYRICS),
                AppRoute.SettingsSection(SettingsCategory.KO_FEATURES),
                AppRoute.SettingsSection(SettingsCategory.PLAYBACK),
                AppRoute.Spotify,
                AppRoute.ListenTogether,
                AppRoute.AccountScrobbling,
            ),
            targets,
        )
        assertFalse(AppRoute.Sources in targets)
        assertFalse(AppRoute.Settings in targets)
    }

    @Test
    fun `the guide comes back once the page it opened is closed`() {
        val anchor = WelcomeGuide.ReturnAnchor(entryId = 1, page = 4)
        val opened = RouteEntry(1, AppRoute.AccountScrobbling, 0)
        val deeper = RouteEntry(2, AppRoute.Spotify, 0)
        assertTrue(shouldResumeGuide(anchor, emptyList(), open = false, suspendReturn = false))
        assertTrue(shouldResumeGuide(anchor, listOf(deeper), open = false, suspendReturn = false))
        assertFalse(shouldResumeGuide(anchor, listOf(opened), open = false, suspendReturn = false))
        assertFalse(shouldResumeGuide(anchor, listOf(opened, deeper), open = false, suspendReturn = false))
        assertFalse(shouldResumeGuide(anchor, emptyList(), open = false, suspendReturn = true))
        assertFalse(shouldResumeGuide(anchor, emptyList(), open = true, suspendReturn = false))
        assertFalse(shouldResumeGuide(null, emptyList(), open = false, suspendReturn = false))
    }

    @Test
    fun `leaving the Claude page without a key asks once`() {
        val page = WelcomeGuide.CLAUDE_PAGE_INDEX
        assertEquals(WelcomeGuide.Extra.CLAUDE_SETUP, WelcomeGuide.pages[page].extra)
        assertTrue(shouldWarnNoClaudeKey(page, hasClaudeKey = false, alreadyWarned = false))
        assertFalse(shouldWarnNoClaudeKey(page, hasClaudeKey = true, alreadyWarned = false))
        assertFalse(shouldWarnNoClaudeKey(page + 1, hasClaudeKey = false, alreadyWarned = false))
        assertFalse(shouldWarnNoClaudeKey(page, hasClaudeKey = false, alreadyWarned = true))
    }

    @Test
    fun `the checklist reflects what is set up`() {
        val none = checklistItems(ChecklistSnapshot(false, false, false, false, false))
        assertEquals(5, none.size)
        assertEquals(0, none.count { it.done })
        val some = checklistItems(ChecklistSnapshot(true, false, true, false, true))
        assertEquals(listOf(true, false, true, false, true), some.map { it.done })
        assertEquals(
            listOf(
                GuideShortcut.ACCOUNT_INTEGRATIONS,
                GuideShortcut.LYRICS_SETTINGS,
                GuideShortcut.CLAUDE_SETTINGS,
                GuideShortcut.LYRICS_SETTINGS,
                GuideShortcut.SPOTIFY,
            ),
            some.map { it.shortcut },
        )
    }

    @Test
    fun `a tip shows once, after onboarding and outside the guide`() {
        val id = GuideTips.CHART
        assertTrue(shouldShowGuideTip(id, onboarded = true, guideOpen = false, dismissed = emptySet()))
        assertFalse(shouldShowGuideTip(id, onboarded = false, guideOpen = false, dismissed = emptySet()))
        assertFalse(shouldShowGuideTip(id, onboarded = true, guideOpen = true, dismissed = emptySet()))
        assertFalse(shouldShowGuideTip(id, onboarded = true, guideOpen = false, dismissed = setOf(id)))
        val all = setOf(GuideTips.CHART, GuideTips.SPOTIFY, GuideTips.PARTY)
        assertEquals(all, parseGuideTips(encodeGuideTips(all)))
        assertEquals(emptySet<String>(), parseGuideTips(null))
        assertEquals(emptySet<String>(), parseGuideTips(""))
    }

    @Test
    fun `furigana sits over its own kanji`() {
        assertEquals(
            listOf("星" to "ほし", "空" to "ぞら", "の" to null, "下" to "した", "で" to null),
            rubySegments("星(ほし)空(ぞら)の下(した)で"),
        )
    }

    @Test
    fun `the guide leaves audio quality sources out`() {
        val banned = listOf("무손실", "lossless", "tidal", "qobuz", "flac", "hi-res", "하이레스")
        for (locale in listOf("values", "values-ko")) {
            val offenders = strings(locale).filter { (name, text) ->
                name.startsWith("guide_") && banned.any { text.contains(it, ignoreCase = true) }
            }
            assertTrue("$locale: ${offenders.keys}", offenders.isEmpty())
        }
    }

    @Test
    fun `the Claude key guide has five steps and opens only https links`() {
        val steps = ClaudeKeyGuide.steps
        assertEquals((1..5).toList(), steps.map { it.stepNumber })
        val urls = steps.mapNotNull { it.actionUrl }
        assertEquals(listOf(ClaudeKeyGuide.BILLING_URL, ClaudeKeyGuide.KEYS_URL), urls)
        assertTrue(urls.all { it.startsWith("https://") })
        assertTrue(steps.all { (it.actionUrl == null) == (it.actionLabelRes == null) })
    }

    @Test
    fun `the Claude key guide's answers name the menus the screens show`() {
        val paths = mapOf(
            "claude_key_guide_faq_google_a" to listOf("settings", "ko_cat_claude", "claude_key_recheck"),
            "claude_key_guide_faq_cost_a" to listOf("settings", "ko_cat_claude", "ko_group_cost"),
        )
        val expected = mapOf(
            "values" to listOf("Settings", "Claude translation", "Check the key again", "Cost and log"),
            "values-ko" to listOf("설정", "Claude 번역", "키 다시 확인", "비용과 기록"),
        )
        for ((locale, labels) in expected) {
            val strings = strings(locale)
            for ((path, keys) in paths) {
                val text = strings.getValue(path)
                val shownPath = keys.joinToString(" › ") { strings.getValue(it) }
                assertTrue("$locale/$path \"$text\" should name \"$shownPath\"", text.contains(shownPath))
            }
            val answers = paths.keys.joinToString(" ") { strings.getValue(it) }
            for (label in labels) assertTrue("$locale should say \"$label\"", answers.contains(label))
        }
    }

    @Test
    fun `the Claude key guide has the same strings in both languages`() {
        val en = strings("values").keys.filter { it.startsWith("claude_key_guide_") }.toSet()
        val ko = strings("values-ko").keys.filter { it.startsWith("claude_key_guide_") }.toSet()
        assertTrue(en.isNotEmpty())
        assertEquals(en, ko)
    }

    private fun strings(locale: String): Map<String, String> {
        val root = File(".").canonicalFile
        val res = if (File(root, "app/src/main/res").exists()) File(root, "app/src/main/res") else File(root, "src/main/res")
        val out = HashMap<String, String>()
        File(res, locale).listFiles { f -> f.name.startsWith("strings") && f.extension == "xml" }.orEmpty().forEach { file ->
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as Element
                out[e.getAttribute("name")] = e.textContent
            }
        }
        return out
    }
}
