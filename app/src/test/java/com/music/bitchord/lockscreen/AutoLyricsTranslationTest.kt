package com.music.bitchord.lockscreen

import com.music.bitchord.data.settings.AppSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoLyricsTranslationTest {

    @Test
    fun eachModeAsksOnlyWhenItShould() {
        assertFalse(AutoLyricsTranslation.wanted(AppSettings.AUTO_TRANSLATE_OFF, claudeLive = true))
        assertTrue(AutoLyricsTranslation.wanted(AppSettings.AUTO_TRANSLATE_CLAUDE, claudeLive = true))
        assertFalse(AutoLyricsTranslation.wanted(AppSettings.AUTO_TRANSLATE_CLAUDE, claudeLive = false))
        assertTrue(AutoLyricsTranslation.wanted(AppSettings.AUTO_TRANSLATE_ANY, claudeLive = false))
        assertTrue(AutoLyricsTranslation.wanted(AppSettings.AUTO_TRANSLATE_ANY, claudeLive = true))
    }

    @Test
    fun aSongIsAskedForOncePerLanguage() {
        assertTrue(AutoLyricsTranslation.firstTime("auto-test-a|ko"))
        assertFalse(AutoLyricsTranslation.firstTime("auto-test-a|ko"))
        assertTrue(AutoLyricsTranslation.firstTime("auto-test-a|en"))
    }
}
