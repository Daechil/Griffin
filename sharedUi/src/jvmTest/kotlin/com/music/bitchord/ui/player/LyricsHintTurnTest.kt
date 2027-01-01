package com.music.bitchord.ui.player

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.music.bitchord.ui.tips.PlayerOverTips
import com.music.bitchord.ui.tips.ScreenTips
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** KO: the lyrics' buttons and their first-use hints together, left untouched, on a clock of the test's own. */
@OptIn(ExperimentalCoroutinesApi::class)
class LyricsHintTurnTest {
    private val seen = MutableStateFlow(emptySet<String>())

    private val settings = proxy<PlayerSettingsSource> { name, args ->
        when (name) {
            "getLyricsHintsSeen" -> seen
            "getKaraokeEnabled" -> MutableStateFlow(false)
            "markLyricsHintSeen" -> seen.value += args!![0] as String
            else -> error("not expected here: $name")
        }
    }

    @BeforeTest
    fun install() {
        PlayerPlatform.install(proxy<PlayerHost> { name, _ -> if (name == "getSettings") settings else error("not expected here: $name") })
        ScreenTips.startOver()
    }

    @AfterTest
    fun reset() = ScreenTips.startOver()

    // Over already, so a setting is read once, as each visit begins.
    private val owner = object : LifecycleOwner {
        override val lifecycle: Lifecycle = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.CREATED
            currentState = Lifecycle.State.DESTROYED
        }
    }

    private object NoDrawing : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    /** The lyrics opened for [ms] and left alone. Returns when each hint went up, and when the buttons went away. */
    private suspend fun TestScope.visit(ms: Long): Pair<Map<LyricsHint, Long>, Long?> {
        val clock = BroadcastFrameClock()
        val recomposer = Recomposer(coroutineContext + clock)
        launch(clock) { recomposer.runRecomposeAndApplyChanges() }
        val began = currentTime
        val shown = mutableMapOf<LyricsHint, Long>()
        var hidden: Long? = null
        var buttons by mutableStateOf(true)
        val composition = Composition(NoDrawing, recomposer)
        composition.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                PlayerOverTips()
                LyricsControlsIdle(idle = buttons, touches = 0) {
                    buttons = false
                    hidden = currentTime - began
                }
                if (buttons) {
                    for (hint in listOf(LyricsHint.TRANSLATE, LyricsHint.READING)) {
                        if (rememberLyricsHintTurn(hint, enabled = true)) shown.getOrPut(hint) { currentTime - began }
                    }
                }
            }
        }
        while (currentTime - began < ms) {
            delay(16)
            Snapshot.sendApplyNotifications()
            clock.sendFrame(currentTime * 1_000_000)
        }
        composition.dispose()
        recomposer.cancel()
        return shown to hidden
    }

    @Test
    fun `a hint left alone is read once and the next visit brings the next one`() = runTest {
        val (first, firstHidden) = visit(15_000)
        assertEquals(setOf(LyricsHint.TRANSLATE), first.keys)
        assertEquals(setOf("translate"), seen.value)
        // The hint first, for its six seconds, and only then the buttons, after their own five.
        assertTrue(firstHidden!! in 11_500..12_500, "buttons went after $firstHidden ms")

        val (second, _) = visit(15_000)
        assertEquals(setOf(LyricsHint.READING), second.keys)
        assertEquals(setOf("translate", "reading"), seen.value)

        // Nothing left to explain: the word about AI may come, and the buttons go as they always did.
        val (third, thirdHidden) = visit(8_000)
        assertEquals(emptySet(), third.keys)
        assertTrue(thirdHidden!! in 5_000..5_100, "buttons went after $thirdHidden ms")
    }

    @Test
    fun `lyrics closed under a hint leave nothing holding the buttons next time`() = runTest {
        val (first, _) = visit(3_000)
        assertEquals(setOf(LyricsHint.TRANSLATE), first.keys)
        assertEquals(emptySet(), seen.value, "it was not up long enough to count")
        assertEquals(null, LyricsHints.showing)
        seen.value = setOf("translate", "reading")
        val (_, hidden) = visit(8_000)
        assertFalse(hidden == null, "the buttons never went")
    }

    private inline fun <reified T> proxy(crossinline answer: (String, Array<Any?>?) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args -> answer(method.name, args) } as T
}
