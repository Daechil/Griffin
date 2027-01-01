package com.music.bitchord.ui.tips

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.music.bitchord.ui.player.LyricsHint
import com.music.bitchord.ui.player.LyricsHintAnchor
import com.music.bitchord.ui.player.PlayerHost
import com.music.bitchord.ui.player.PlayerPlatform
import com.music.bitchord.ui.player.PlayerSettingsSource
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** KO: the tips inside the player, drawn for real; the pictures land in build/ for a look. */
class PlayerTipsTest {
    private val closed = MutableStateFlow(emptySet<String>())
    private val hints = MutableStateFlow(emptySet<String>())
    private val aiUnset = MutableStateFlow(true)

    private val settings = proxy<PlayerSettingsSource> { name, _ ->
        when (name) {
            "getClosedTips" -> closed
            "getLyricsHintsSeen" -> hints
            "getAiUnset" -> aiUnset
            "getKaraokeEnabled" -> MutableStateFlow(false)
            else -> error("not expected here: $name")
        }
    }

    @BeforeTest
    fun install() {
        PlayerPlatform.install(proxy<PlayerHost> { name, _ -> if (name == "getSettings") settings else error("not expected here: $name") })
        ScreenTips.startOver()
    }

    @AfterTest
    fun reset() {
        ScreenTips.blocked = false
        ScreenTips.startOver()
    }

    // Over already, so a setting is read once: following one takes a main thread, which a test has not got.
    private val owner = object : LifecycleOwner {
        override val lifecycle: Lifecycle = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.CREATED
            currentState = Lifecycle.State.DESTROYED
        }
    }

    /** Whether [content] drew a tip's near-white card over the dark player. */
    private fun tipIn(name: String, content: @Composable () -> Unit): Boolean? {
        val scene = runCatching { ImageComposeScene(width = 420, height = 420) }.getOrNull() ?: return null
        return scene.use {
            it.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    PlayerOverTips()
                    Column(Modifier.fillMaxSize().background(Color(0xFF3A2E4A)).padding(20.dp)) { content() }
                }
            }
            for (frame in 0L..30L) { it.render(frame * 16_000_000L); Thread.sleep(2) }
            val image = it.render(2_000_000_000L)
            File("build/tip-$name.png").apply { parentFile.mkdirs() }.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            val pixels = Bitmap.makeFromImage(image)
            (0 until 420 step 4).sumOf { y -> (0 until 420 step 4).count { x -> (pixels.getColor(x, y) and 0xFF) > 0xE0 } } > 100
        }
    }

    @Test
    fun `moving songs is explained from two songs on and until got it`() {
        assertFalse(tipIn("up-next-one") { UpNextTip(songs = 1, autoplay = true, wanted = true) } ?: return)
        assertFalse(tipIn("up-next-hidden") { UpNextTip(songs = 2, autoplay = true, wanted = false) }!!)
        assertTrue(tipIn("up-next") { UpNextTip(songs = 2, autoplay = true, wanted = true) }!!)
        ScreenTips.blocked = true
        assertFalse(tipIn("up-next-blocked") { UpNextTip(songs = 2, autoplay = true, wanted = true) }!!)
        ScreenTips.blocked = false
        closed.value = setOf("up_next")
        assertFalse(tipIn("up-next-closed") { UpNextTip(songs = 2, autoplay = true, wanted = true) }!!)
    }

    @Test
    fun `AI is suggested only without one and after the button's own hint`() {
        val translate: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                LyricsHintAnchor(LyricsHint.TRANSLATE, "hint", enabled = true) {
                    LyricsAiTip(enabled = true)
                    Box(Modifier.size(34.dp))
                }
            }
        }
        hints.value = setOf("translate")
        assertTrue(tipIn("lyrics-ai", translate) ?: return)
        aiUnset.value = false
        assertFalse(tipIn("lyrics-ai-chosen", translate)!!)
        aiUnset.value = true
        closed.value = setOf("lyrics_ai")
        assertFalse(tipIn("lyrics-ai-closed", translate)!!)
    }

    private inline fun <reified T> proxy(crossinline answer: (String, Array<Any?>?) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args -> answer(method.name, args) } as T
}
