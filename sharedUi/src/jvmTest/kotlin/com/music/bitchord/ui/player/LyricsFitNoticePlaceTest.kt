package com.music.bitchord.ui.player

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.sync.AppliedLyricsSync
import com.music.bitchord.data.lyrics.sync.LyricsFit
import com.music.bitchord.playback.PlaybackPosition
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Bitmap
import java.lang.reflect.Proxy
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where the notice over doubtful lyrics is drawn: inside the space the caller gave the sheet, and clear of the words. */
class LyricsFitNoticePlaceTest {

    private val settings = proxy<PlayerSettingsSource> { name ->
        when (name) {
            "getAppliedLyricsSync" -> MutableStateFlow(AppliedLyricsSync(trackKey = "song"))
            "getLyricsSubLineSize" -> MutableStateFlow(100)
            "getReduceAnimation", "getReduceDynamicBlur" -> MutableStateFlow(true)
            "getLyricsBlur" -> MutableStateFlow(false)
            else -> error("not expected here: $name")
        }
    }

    @BeforeTest
    fun install() = PlayerPlatform.install(proxy { name -> if (name == "getSettings") settings else error("not expected here: $name") })

    private val owner = object : LifecycleOwner {
        override val lifecycle: Lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    private val words = listOf(LyricLine(0L, "one"), LyricLine(0L, "two"))

    /** The rows and columns something is drawn in, for [lines] on a sheet kept [TOP] clear of the top; null where the renderer's native library is missing. */
    private fun drawn(lines: List<LyricLine>): Pair<List<Int>, List<Int>>? {
        val scene = runCatching { ImageComposeScene(width = 420, height = 420) }.getOrNull() ?: return null
        return scene.use {
            it.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    StandaloneLyricsPanel(
                        lines = lines, subLines = null, trackKey = "song", position = PlaybackPosition(), isPlaying = false, onSeek = {},
                        modifier = Modifier.fillMaxSize().padding(top = TOP.dp),
                    )
                }
            }
            // The panel's first frames settle its scroll and its strings.
            for (frame in 0L..30L) { it.render(frame * 16_000_000L); Thread.sleep(2) }
            val pixels = Bitmap.makeFromImage(it.render(600_000_000L))
            val lit = (0 until 420).flatMap { y -> (0 until 420).filter { x -> (pixels.getColor(x, y) ushr 24) > 24 }.map { x -> x to y } }
            lit.map { (_, y) -> y }.distinct().sorted() to lit.map { (x, _) -> x }.distinct().sorted()
        }
    }

    @Test
    fun `the notice keeps to the caller's margins and stands above the first line`() {
        val (plainRows, _) = drawn(words) ?: return
        for (timed in listOf(false, true)) {
            val (rows, columns) = drawn(LyricsFit.DoubtedLines(words, timed))!!
            assertTrue(rows.first() >= TOP, "drawn at ${rows.first()}, over the status bar")
            assertTrue(columns.first() >= SIDE, "drawn at ${columns.first()}, outside the gutter")
            assertTrue(columns.last() < 420 - SIDE, "drawn at ${columns.last()}, outside the gutter")
            // The words move down to make room, by the same amount all through, instead of sharing it.
            assertTrue(rows.last() > plainRows.last() + 10, "the words did not make room: ${plainRows.last()} and ${rows.last()}")
        }
        assertEquals(plainRows, drawn(words)!!.first)
    }

    private inline fun <reified T> proxy(crossinline answer: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> answer(method.name) } as T

    private companion object {
        const val TOP = 60
        const val SIDE = 28
    }
}
