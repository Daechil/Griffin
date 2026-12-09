package com.music.bitchord.ui.components

import com.music.bitchord.R
import com.music.bitchord.data.settings.encodeGuideTips
import com.music.bitchord.data.settings.parseGuideTips
import com.music.bitchord.ui.navigation.AppRoute
import com.music.bitchord.ui.navigation.RouteEntry
import com.music.bitchord.ui.screens.SettingsCategory
import com.music.bitchord.ui.screens.SettingsFocus
import com.music.bitchord.ui.screens.SettingsSpotlight
import com.music.bitchord.ui.screens.SpotlightRequest
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun `every spotlight target sits on the settings page its shortcut opens`() {
        fun check(label: String, shortcut: GuideShortcut?, focus: SettingsFocus?) {
            if (focus == null) return
            val category = (shortcut?.let { targetRouteFor(it) } as? AppRoute.SettingsSection)?.category
            assertEquals(label, focus.category, category)
        }
        WelcomeGuide.pages.forEachIndexed { i, page ->
            check("page ${i + 1}", page.shortcut, page.focus)
            page.rows.forEachIndexed { j, row -> check("page ${i + 1} row ${j + 1}", row.shortcut, row.focus) }
        }
        val snapshot = ChecklistSnapshot(false, false, false, false, false)
        checklistItems(snapshot).forEach { check("checklist ${it.name}", it.shortcut, it.focus) }
        // Page 4: every row's "take me there" lands on its own setting.
        assertTrue(WelcomeGuide.pages[3].rows.all { it.focus != null })
        assertEquals(SettingsFocus.QUEUE_GROUP, fallbackFor(SettingsFocus.QUEUE_TIDY_AUTO))
        assertEquals(SettingsFocus.LYRICS_DISPLAY_GROUP, fallbackFor(SettingsFocus.LYRICS_SOURCES))
        for (focus in SettingsFocus.entries) fallbackFor(focus)?.let { assertEquals(focus.category, it.category) }
    }

    @Test
    fun `a lyrics sources fallback says how to bring the row back, in the screens' words`() {
        assertEquals(R.string.guide_lyrics_sources_needs_synced, missingNoticeFor(SettingsFocus.LYRICS_SOURCES))
        val banned = Regex("lossless|tidal|qobuz|flac|hi-res|무손실|하이레스|AppRoute\\.Sources", RegexOption.IGNORE_CASE)
        val formal = Regex("합니다|습니다|습니까|하십시오")
        val res = File(".").canonicalFile.let { if (File(it, "app/src/main/res").exists()) File(it, "app/src/main/res") else File(it, "src/main/res") }
        for (locale in listOf("values", "values-ko")) {
            val strings = strings(locale)
            val text = strings.getValue("guide_lyrics_sources_needs_synced")
            for (label in listOf("hide_lyrics_preview", "lyrics_sources")) {
                assertTrue("$locale \"$text\" should name ${strings.getValue(label)}", text.contains(strings.getValue(label)))
            }
            assertFalse("$locale: $text", banned.containsMatchIn(text) || formal.containsMatchIn(text))
            val raw = File(res, "$locale/strings_ko.xml").readText()
            assertTrue("$locale/strings_ko.xml keeps CRLF", raw.contains("\r\n") && !raw.replace("\r\n", "").contains("\n"))
            val line = raw.lines().single { "\"guide_lyrics_sources_needs_synced\"" in it }
            // A bare apostrophe breaks aapt; each one is escaped.
            assertFalse(line, Regex("(?<!\\\\)'").containsMatchIn(line))
        }
    }

    @Test
    fun `a spotlight falls back only when its row is not on the page`() {
        val request = SpotlightRequest(1, SettingsFocus.QUEUE_TIDY_AUTO, SettingsFocus.QUEUE_GROUP)
        assertEquals(
            SettingsFocus.QUEUE_TIDY_AUTO to false,
            SettingsSpotlight.resolveTarget(request, setOf(SettingsFocus.QUEUE_TIDY_AUTO, SettingsFocus.QUEUE_GROUP)),
        )
        assertEquals(SettingsFocus.QUEUE_GROUP to true, SettingsSpotlight.resolveTarget(request, setOf(SettingsFocus.QUEUE_GROUP)))
        assertNull(SettingsSpotlight.resolveTarget(request, setOf(SettingsFocus.RADIO_FRESH)))
        assertNull(SettingsSpotlight.resolveTarget(request.copy(fallback = null), emptySet()))
    }

    @Test
    fun `a spotlight request is taken once`() {
        SettingsSpotlight.request(SettingsFocus.RADIO_FRESH)
        val id = SettingsSpotlight.pending.value!!.id
        assertFalse(SettingsSpotlight.consume(id + 1))
        assertTrue(SettingsSpotlight.consume(id))
        assertFalse(SettingsSpotlight.consume(id))
        assertNull(SettingsSpotlight.pending.value)
        SettingsSpotlight.request(SettingsFocus.RADIO_FRESH)
        assertTrue(SettingsSpotlight.pending.value!!.id != id)
        SettingsSpotlight.clear()
        assertNull(SettingsSpotlight.pending.value)
    }

    @Test
    fun `the spotlight scrolls the row to the upper part of the visible page`() {
        // Visible part: 100..900 (viewport 0..1000, 100 under the bar, 100 over the bottom bar).
        fun delta(top: Float, height: Float) = SettingsSpotlight.computeScrollDelta(top, height, 0f, 1000f, 100f, 100f)
        // Below: scrolled down until its top is at 100 + (800 - 100) * 0.35 = 345.
        assertEquals(1655f, delta(2000f, 100f), 0.01f)
        // Above: scrolled back up.
        assertTrue(delta(-500f, 100f) < 0f)
        // Taller than what is visible: its top goes to the top of the visible part.
        assertEquals(1900f, delta(2000f, 1200f), 0.01f)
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
