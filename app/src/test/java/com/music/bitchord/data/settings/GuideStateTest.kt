package com.music.bitchord.data.settings

import com.music.bitchord.data.settings.GuideState.DONE
import com.music.bitchord.data.settings.GuideState.PENDING
import com.music.bitchord.data.settings.GuideState.UNDECIDED
import com.music.bitchord.testing.MapPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** KO: who gets the first-use guide and the new screen tips by themselves: new listeners, and no one else. */
class GuideStateTest {
    @After
    fun tidy() = AppSettings.attachPrefsForTest(MapPreferences(), MapPreferences())

    private fun start(
        state: Int,
        onboarded: Boolean,
        freshInstall: Boolean,
        tips: String? = null,
        decidedFor: Int? = null,
    ): MapPreferences {
        val prefs = MapPreferences(
            linkedMapOf<String, Any?>("ko_welcome_guide_state" to state, "onboarding_complete" to onboarded).apply {
                tips?.let { put("ko_dismissed_guide_tips", it) }
                decidedFor?.let { put("ko_guide_tips_version", it) }
            },
        )
        AppSettings.attachPrefsForTest(prefs, MapPreferences())
        AppSettings.decideGuide(freshInstall = freshInstall, version = 500)
        return prefs
    }

    private fun result() = AppSettings.welcomeGuideState.value to (GuideState.NEW_TIPS.all { it in AppSettings.dismissedGuideTips.value })

    @Test
    fun `a new install gets the guide and the tips`() {
        start(UNDECIDED, onboarded = false, freshInstall = true)
        assertEquals(PENDING to false, result())
    }

    @Test
    fun `someone who finished the guide gets neither`() {
        start(DONE, onboarded = true, freshInstall = false, tips = "ko_charts")
        assertEquals(DONE to true, result())
        assertTrue("what was closed stays closed", "ko_charts" in AppSettings.dismissedGuideTips.value)
    }

    @Test
    fun `an update ends a guide that was never finished`() {
        start(PENDING, onboarded = true, freshInstall = false)
        assertEquals(DONE to true, result())
    }

    @Test
    fun `installed, stopped at the name page and updated is still new`() {
        start(PENDING, onboarded = false, freshInstall = false)
        assertEquals(PENDING to false, result())
        start(UNDECIDED, onboarded = false, freshInstall = false)
        assertEquals(PENDING to false, result())
    }

    @Test
    fun `a new install closed in the middle of the guide sees it again`() {
        start(PENDING, onboarded = true, freshInstall = true)
        assertEquals(PENDING to false, result())
    }

    @Test
    fun `an old version with no guide, updated straight to this one, gets neither`() {
        start(UNDECIDED, onboarded = true, freshInstall = false)
        assertEquals(DONE to true, result())
    }

    @Test
    fun `it is decided once a version, by how things stood as the app started`() {
        // Past the name page since the version was decided on: still in the middle of the guide.
        start(PENDING, onboarded = true, freshInstall = false, decidedFor = 500)
        assertEquals(PENDING to false, result())
        // The next version is an update like any other, and closes no tips someone asked to see again.
        start(PENDING, onboarded = true, freshInstall = false, decidedFor = 499)
        assertEquals(DONE to false, result())
        val prefs = start(DONE, onboarded = true, freshInstall = false)
        assertEquals(500, prefs.map["ko_guide_tips_version"])
    }

    @Test
    fun `settings Android brought back to a new phone are no new listener's`() {
        val prefs = MapPreferences(
            linkedMapOf("ko_welcome_guide_state" to PENDING, "onboarding_complete" to true, "ko_guide_tips_version" to 500),
        )
        AppSettings.attachPrefsForTest(prefs, MapPreferences())
        AppSettings.decideGuide(freshInstall = true, version = 500, restored = true)
        assertEquals(DONE to true, result())
    }

    @Test
    fun `a restored backup never brings the guide or a closed tip back`() {
        for (backup in listOf(
            mapOf("theme" to "dark"),
            mapOf("theme" to "dark", "ko_welcome_guide_state" to PENDING, "ko_dismissed_guide_tips" to "spotify_library"),
        )) {
            start(PENDING, onboarded = false, freshInstall = true, tips = "ko_charts")
            AppSettings.importPrefs(backup)
            assertEquals(DONE to true, result())
            assertTrue("ko_charts" in AppSettings.dismissedGuideTips.value)
            assertEquals("ko_dismissed_guide_tips" in backup, "spotify_library" in AppSettings.dismissedGuideTips.value)
        }
    }

    @Test
    fun `the guide's records stay out of a backup`() {
        val mine = listOf(
            "ko_welcome_guide_state", "ko_dismissed_guide_tips", "ko_guide_ai_skip_asked", "ko_guide_ai_unset", "ko_guide_tips_version",
        )
        assertEquals(setOf("theme"), AppSettings.filterExportablePrefs(mine.associateWith { 1 } + ("theme" to "dark")).keys)
    }

    @Test
    fun `leaving without an AI is remembered, and no AI setting moves`() {
        val prefs = start(PENDING, onboarded = true, freshInstall = true)
        AppSettings.setGuideAiSkipAsked(true)
        AppSettings.finishGuide(hasAiKey = false)
        assertEquals(DONE, AppSettings.welcomeGuideState.value)
        assertTrue(AppSettings.guideAiUnset.value && AppSettings.guideAiSkipAsked.value)
        assertTrue(prefs.map.keys.none { it in setOf("ko_ai_provider", "ko_gemini_free_tier", "claude_translation") })
        AppSettings.finishGuide(hasAiKey = true)
        assertFalse(AppSettings.guideAiUnset.value)
    }

    @Test
    fun `asking for the tips again brings back every one of them and no dialog's answer`() {
        val prefs = start(DONE, onboarded = true, freshInstall = false, tips = "ko_charts")
        AppSettings.markLyricsHintSeen("translate")
        AppSettings.setLosslessCutWarning(false)
        AppSettings.showTipsAgain(hasAiKey = false)
        assertEquals(emptySet<String>(), AppSettings.dismissedGuideTips.value)
        assertEquals(emptySet<String>(), AppSettings.lyricsHintsSeen.value)
        assertTrue(AppSettings.guideAiUnset.value)
        assertFalse(AppSettings.losslessCutWarning.value)
        assertEquals(DONE, AppSettings.welcomeGuideState.value)
        // And they stay back on the next start.
        AppSettings.attachPrefsForTest(prefs, MapPreferences())
        AppSettings.decideGuide(freshInstall = false, version = 500)
        assertEquals(DONE to false, result())
    }
}
