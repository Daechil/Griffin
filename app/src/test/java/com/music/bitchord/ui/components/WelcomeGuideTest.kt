package com.music.bitchord.ui.components

import com.music.bitchord.R
import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.data.settings.GuideState
import com.music.bitchord.data.settings.encodeGuideTips
import com.music.bitchord.data.settings.parseGuideTips
import com.music.bitchord.ui.navigation.AppRoute
import com.music.bitchord.ui.navigation.RouteEntry
import com.music.bitchord.ui.screens.SettingsCategory
import com.music.bitchord.ui.screens.SettingsFocus
import com.music.bitchord.ui.screens.HELP_SEARCH_WORDS
import com.music.bitchord.ui.screens.SettingsWords
import com.music.bitchord.ui.screens.SettingsSpotlight
import com.music.bitchord.ui.screens.SpotlightRequest
import com.music.bitchord.ui.tips.ScreenTip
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
            "guide_skipped_notice" to listOf("settings", "help_title"),
            "guide_ready_body_2" to listOf("settings", "help_title"),
            "guide_ready_body_3" to listOf("whats_new_title"),
            "guide_ai_ask_body_2" to listOf("settings", "ko_cat_claude"),
            "guide_outside_body_1" to listOf("floating_lyrics"),
            "ai_choice_ahead" to listOf("translate_ahead"),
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
    fun `eight pages in their order, each short and with one way out at most`() {
        assertEquals(
            listOf("WELCOME", "LYRICS", "AI", "SOUND", "MUSIC", "TOGETHER", "OUTSIDE", "READY"),
            WelcomeGuide.pages.map { it.id.name },
        )
        val lines = mapOf(
            "WELCOME" to 2, "LYRICS" to 3, "AI" to 2, "SOUND" to 3, "MUSIC" to 3, "TOGETHER" to 3, "OUTSIDE" to 3, "READY" to 3,
        )
        for (page in WelcomeGuide.pages) assertEquals(page.id.name, lines[page.id.name], page.lines.size)
        for (locale in listOf("values", "values-ko")) {
            val strings = strings(locale)
            for (id in lines.keys.map { it.lowercase() }) {
                assertTrue("$locale $id", strings.getValue("guide_${id}_title").isNotBlank())
                for (n in 1..lines.getValue(id.uppercase())) {
                    val line = strings.getValue("guide_${id}_body_$n")
                    assertTrue("$locale guide_${id}_body_$n is ${line.length} long", line.length <= if (locale == "values") 60 else 40)
                }
            }
        }
        assertEquals("the key is asked for on page three", 2, WelcomeGuide.AI_PAGE_INDEX)
        assertEquals(WelcomeGuide.PageId.AI, WelcomeGuide.pages[WelcomeGuide.AI_PAGE_INDEX].id)
    }

    @Test
    fun `each page's shortcut is the page it talks about`() {
        assertEquals(
            listOf(null, null, null, AppRoute.Sources, AppRoute.Spotify, AppRoute.ListenTogether, AppRoute.SettingsSection(SettingsCategory.LYRICS), null),
            WelcomeGuide.pages.map { page -> page.shortcut?.let(::targetRouteFor) },
        )
        assertEquals(SettingsFocus.FLOATING_LYRICS, WelcomeGuide.pages.single { it.id == WelcomeGuide.PageId.OUTSIDE }.focus)
    }

    @Test
    fun `every shortcut opens its own page, one step from the guide`() {
        assertEquals(
            listOf(
                AppRoute.SettingsSection(SettingsCategory.LYRICS),
                AppRoute.SettingsSection(SettingsCategory.KO_FEATURES),
                AppRoute.Sources,
                AppRoute.Spotify,
                AppRoute.ListenTogether,
                AppRoute.AccountScrobbling,
            ),
            GuideShortcut.entries.map(::targetRouteFor),
        )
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
    fun `going on from the AI page with no key asks once, ever`() {
        val page = WelcomeGuide.AI_PAGE_INDEX
        assertTrue(shouldAskAboutAi(page, hasKey = false, asked = false))
        assertFalse("any AI's key will do", shouldAskAboutAi(page, hasKey = true, asked = false))
        assertFalse(shouldAskAboutAi(page + 1, hasKey = false, asked = false))
        assertFalse(shouldAskAboutAi(page, hasKey = false, asked = true))
    }

    @Test
    fun `the checklist reflects what is set up`() {
        val none = checklistItems(ChecklistSnapshot(false, false, false, false, false, false))
        assertEquals(6, none.size)
        assertEquals(0, none.count { it.done })
        val some = checklistItems(
            ChecklistSnapshot(signedIn = true, wordByWord = false, aiOn = true, betterQuality = false, spotify = true, outsideLyrics = false),
        )
        assertEquals(listOf(true, false, true, false, true, false), some.map { it.done })
        assertEquals(
            listOf(
                GuideShortcut.ACCOUNT_INTEGRATIONS,
                GuideShortcut.LYRICS_SETTINGS,
                GuideShortcut.CLAUDE_SETTINGS,
                GuideShortcut.SOURCES,
                GuideShortcut.SPOTIFY,
                GuideShortcut.LYRICS_SETTINGS,
            ),
            some.map { it.shortcut },
        )
    }

    @Test
    fun `AI counts as set up only with the key of the one in use`() {
        assertTrue(aiReady(AiProviderId.GEMINI, on = true, claudeKey = "", geminiKey = "key"))
        assertTrue(aiReady(AiProviderId.CLAUDE, on = true, claudeKey = "key", geminiKey = ""))
        assertFalse(aiReady(AiProviderId.CLAUDE, on = true, claudeKey = "", geminiKey = "key"))
        assertFalse(aiReady(AiProviderId.CLAUDE, on = false, claudeKey = "key", geminiKey = "key"))
    }

    @Test
    fun `the newer tips are the ones kept from who already used the app`() {
        val before = setOf(ScreenTip.LYRICS_TRANSLATE, ScreenTip.LYRICS_READING, ScreenTip.LYRICS_FURIGANA, ScreenTip.PARTY, ScreenTip.SPOTIFY, ScreenTip.CHART)
        assertEquals((ScreenTip.entries - before).map { it.key }.toSet(), GuideState.NEW_TIPS)
        // Stored since the first version of them: renaming one would bring it back.
        assertEquals(listOf("listen_together", "spotify_library", "ko_charts"), listOf(ScreenTip.PARTY, ScreenTip.SPOTIFY, ScreenTip.CHART).map { it.key })
        val all = ScreenTip.entries.map { it.key }.toSet()
        assertEquals(all, parseGuideTips(encodeGuideTips(all)))
        assertEquals(emptySet<String>(), parseGuideTips(null))
        assertEquals(emptySet<String>(), parseGuideTips(""))
    }

    @Test
    fun `the help page's topics each open the place they are about`() {
        assertEquals(
            listOf(
                AppRoute.SettingsSection(SettingsCategory.LYRICS),
                AppRoute.SettingsSection(SettingsCategory.KO_FEATURES),
                AppRoute.Sources,
                AppRoute.Spotify,
                AppRoute.ListenTogether,
                AppRoute.SettingsSection(SettingsCategory.LYRICS),
            ),
            helpTopics.map { targetRouteFor(it.shortcut) },
        )
        assertEquals(SettingsFocus.FLOATING_LYRICS, helpTopics.last().focus)
        assertEquals("only AI has keys to make", listOf(AiProviderId.GEMINI, AiProviderId.CLAUDE), helpTopics[1].keyGuides)
        assertTrue(helpTopics.filterIndexed { i, _ -> i != 1 }.all { it.keyGuides.isEmpty() })
        assertEquals(listOf(4, 4, 4, 3, 3, 4), helpTopics.map { it.lines.size })
    }

    @Test
    fun `the help page quotes the screens' own labels`() {
        val quoted = mapOf(
            "help_lyrics_3" to "lyrics_offset", "help_lyrics_4" to "translation_kind_meaning", "help_sound_3" to "direct_source_stream",
            "help_ai_3" to "claude_monthly_cap",
        )
        val strings = strings("values-ko")
        for ((text, label) in quoted) {
            assertTrue("$text should name ${strings[label]}", strings.getValue(text).contains(strings.getValue(label)))
        }
    }

    @Test
    fun `looking for help in Settings finds its page`() {
        for (query in listOf("도움말", "안내", "가이드", "튜토리얼", "처음", "help", "guide", "tips", "tutorial")) {
            assertTrue(query, SettingsWords.matches(query, HELP_SEARCH_WORDS.asList()))
        }
    }

    @Test
    fun `furigana sits over its own kanji`() {
        assertEquals(
            listOf("星" to "ほし", "空" to "ぞら", "の" to null, "下" to "した", "で" to null),
            rubySegments("星(ほし)空(ぞら)の下(した)で"),
        )
    }

    /**
     * Until this guide had a page on sound it kept Tidal, Qobuz and lossless out altogether. They
     * have that page now; the word for it stays an aside after what it means, and FLAC stays out.
     */
    @Test
    fun `better sound is told in plain words`() {
        val guide = Regex("^(guide|help|tip|ai_choice|key_guide)_")
        for (locale in listOf("values", "values-ko")) {
            val strings = strings(locale).filterKeys { guide.containsMatchIn(it) && it != "guide_lyrics_sources_needs_synced" }
            assertTrue(locale, strings.size > 100)
            val jargon = strings.filterValues { Regex("flac|하이레스|비트레이트|샘플레이트|bitrate", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            assertTrue("$locale: ${jargon.keys}", jargon.isEmpty())
            val bare = strings.filterValues { Regex("무손실|lossless", RegexOption.IGNORE_CASE).containsMatchIn(it.replace(Regex("\\((무손실|lossless)\\)"), "")) }
            assertTrue("$locale: ${bare.keys}", bare.isEmpty())
        }
    }

    @Test
    fun `each AI has a key guide of its own, opening only its maker's https pages`() {
        fun urls(guide: KeyGuide) = guide.steps.map { it.url }
        assertEquals(3, GeminiKeyGuide.guide.steps.size)
        assertEquals(listOf("https://aistudio.google.com/apikey", null, null), urls(GeminiKeyGuide.guide))
        assertEquals(5, ClaudeKeyGuide.guide.steps.size)
        assertEquals(
            listOf(null, "https://platform.claude.com/settings/billing", "https://platform.claude.com/settings/keys", null, null),
            urls(ClaudeKeyGuide.guide),
        )
        for (guide in listOf(GeminiKeyGuide.guide, ClaudeKeyGuide.guide)) {
            assertTrue(guide.steps.all { (it.url == null) == (it.action == null) })
            assertEquals(3, guide.notes.size)
            assertEquals(2, guide.questions.size)
        }
        assertEquals(GeminiKeyGuide.guide, keyGuideFor(AiProviderId.GEMINI))
        assertEquals(ClaudeKeyGuide.guide, keyGuideFor(AiProviderId.CLAUDE))
    }

    @Test
    fun `the key guides say how many steps, how a key begins, and no prices`() {
        for (locale in listOf("values", "values-ko")) {
            val strings = strings(locale)
            assertTrue(strings.getValue("key_guide_gemini_title").contains("3"))
            assertTrue(strings.getValue("key_guide_claude_title").contains("5"))
            for (key in listOf("AIza", "AQ.")) assertTrue(strings.getValue("key_guide_gemini_3_detail").contains(key))
            assertTrue(strings.getValue("key_guide_claude_5_detail").contains("sk-ant-"))
            // Free use has a daily limit, and what is sent may be used: both said before the key is made.
            assertTrue(strings.getValue("key_guide_gemini_note_1").contains(if (locale == "values") "daily limit" else "하루"))
            assertTrue(strings.getValue("key_guide_gemini_note_3").contains(if (locale == "values") "improve its services" else "서비스 개선"))
            val priced = strings.filterKeys { it.startsWith("key_guide_") || it.startsWith("ai_choice_") || it.startsWith("guide_") }
                .filterValues { Regex("[$₩][0-9]|[0-9]\\s*(센트|달러|cent|dollar|won)|몇 원").containsMatchIn(it) }
            assertTrue("$locale prices change: ${priced.keys}", priced.isEmpty())
        }
    }

    @Test
    fun `the guide has the same strings in both languages`() {
        val ours = Regex("^(guide|help|tip|ai_choice|key_guide)_")
        assertEquals(strings("values").keys.filter { ours.containsMatchIn(it) }.toSet(), strings("values-ko").keys.filter { ours.containsMatchIn(it) }.toSet())
    }

    @Test
    fun `every spotlight target sits on the settings page its shortcut opens`() {
        fun check(label: String, shortcut: GuideShortcut?, focus: SettingsFocus?) {
            if (focus == null) return
            val category = (shortcut?.let { targetRouteFor(it) } as? AppRoute.SettingsSection)?.category
            assertEquals(label, focus.category, category)
        }
        WelcomeGuide.pages.forEach { check(it.id.name, it.shortcut, it.focus) }
        checklistItems(ChecklistSnapshot(false, false, false, false, false, false)).forEach { check("checklist ${it.name}", it.shortcut, it.focus) }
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
