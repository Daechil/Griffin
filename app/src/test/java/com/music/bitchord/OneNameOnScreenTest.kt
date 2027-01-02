package com.music.bitchord

import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.hi_res_lossless
import com.music.bitchord.sharedui.resources.lossless
import com.music.bitchord.ui.components.WelcomeGuide
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** KO: what two screens show, or read out, for the same thing. */
class OneNameOnScreenTest {

    /** The notification's, which Media3 names itself: its own Korean is "일시중지". */
    private val notificationPause = "media3_controls_pause_description"

    @Test
    fun `every pause button is read out by one name`() {
        for ((locale, name) in listOf("ko" to "일시정지", "en" to "Pause")) {
            val app = ShownStrings.app(locale)
            val read = listOf("pause", "widget_pause", "lock_screen_lyrics_pause", notificationPause).associateWith { app[it] } + ("player" to ShownStrings.shared(locale)["pause"])
            assertEquals(read.mapValues { name }, read)
        }
    }

    @Test
    fun `a room is named with the word every other screen has for one`() {
        val room = Terminology.terms.single { it.id == "1" }
        assertEquals("%1\$s의 ${room.ko.first()}", ShownStrings.shared("ko")["listen_together_jam"])
        assertEquals("%1\$s’s ${room.en.first()}", ShownStrings.shared("en")["listen_together_jam"])
    }

    @Test
    fun `the guide calls the two qualities what the player's badge does`() {
        assertEquals(
            listOf(Res.string.lossless to R.string.guide_sound_lossless, Res.string.hi_res_lossless to R.string.guide_sound_hi_res),
            WelcomeGuide.qualities,
        )
    }

    /** Touches stop at the name and sign-in pages; a screen reader would go through to the home page under them. */
    @Test
    fun `the page under the name and sign-in pages is not read out`() {
        val main = File(Terminology.app, "src/main/java/com/music/bitchord/MainActivity.kt").readText().replace("\r\n", "\n")
        val page = main.substringAfter("        Isolated {\n            Row(\n").substringBefore(") {\n")
        assertTrue(page, ".snapshotBackdropSource(pageBackdrop" in page)
        assertTrue(page, ".then(if (onboardingComplete) Modifier else Modifier.clearAndSetSemantics {})" in page)
        // Drawn outside that row, so still read.
        assertTrue(main.indexOf("            OnboardingScreen(\n") > main.indexOf(page))
    }
}
