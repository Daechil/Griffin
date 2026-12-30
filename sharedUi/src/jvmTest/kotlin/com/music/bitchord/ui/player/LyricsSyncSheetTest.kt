package com.music.bitchord.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.LocalSystemTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.SystemTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.sync.AppliedLyricsSync
import com.music.bitchord.data.lyrics.sync.LyricsFit
import com.music.bitchord.data.lyrics.sync.ManualSync
import com.music.bitchord.data.lyrics.sync.SongSyncRecord
import com.music.bitchord.data.lyrics.sync.SyncNow
import com.music.bitchord.data.lyrics.sync.SyncOffsets
import com.music.bitchord.playback.PlaybackPosition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The sheet's two layers, kept apart, and what a surface draws with around a track change. */
class LyricsSyncSheetTest {

    private val songA = "aaaaaaaaaaa"
    private val songB = "bbbbbbbbbbb"
    private val sync = MutableStateFlow(AppliedLyricsSync(trackKey = songA, now = SyncNow(lyricsId = "L1")))

    private val statsShown = MutableStateFlow(false)

    /** The app's side of the two saves, by the same rules, over [sync]. */
    private val settings = proxy<PlayerSettingsSource> { name, args ->
        when (name) {
            "getAppliedLyricsSync" -> sync
            "getReduceAnimation" -> MutableStateFlow(false)
            "getShowLyricsSyncStats" -> statsShown
            "setGlobalLyricsSync" -> sync.value = sync.value.copy(globalMs = args[0] as Int)
            "setSongLyricsSync" -> {
                val now = sync.value
                assertEquals(now.trackKey, args[0])
                val manual = (args[1] as Int?)?.let { SyncOffsets.editedManual(now.record?.manual, it, now.now, setAt = 1L) }
                sync.value = now.copy(record = SongSyncRecord(trackKey = songA, manual = manual))
            }
            else -> error("not expected here: $name")
        }
    }

    @BeforeTest
    fun install() = PlayerPlatform.install(
        proxy { name, _ -> if (name == "getSettings") settings else error("not expected here: $name") },
    )

    private fun song() = SyncLayer.Song(sync.value, songA)
    private fun global() = SyncLayer.Global(sync.value)

    @Test
    fun `plus on all songs moves the global value by a tenth, whatever the song has`() {
        song().set(1_300, settings)
        assertEquals(1_300, sync.value.appliedMs)
        global().step(1, settings)
        assertEquals(100, sync.value.globalMs)
        assertEquals(1_300, sync.value.song.songMs)
        assertEquals(1_400, sync.value.appliedMs)
    }

    @Test
    fun `plus on this song leaves the global value alone`() {
        global().set(500, settings)
        song().step(1, settings)
        assertEquals(500, sync.value.globalMs)
        assertEquals(100, song().valueMs)
        assertEquals(600, sync.value.appliedMs)
    }

    @Test
    fun `the slider at 0 is a value set by hand, and clearing takes it away`() {
        assertFalse(song().canReset)
        song().set(0, settings)
        assertTrue(song().canReset)
        assertNotNull(sync.value.record?.manual)
        song().reset(settings)
        assertFalse(song().canReset)
        assertEquals(0, sync.value.appliedMs)
    }

    @Test
    fun `the slider covers 10 s around the base for a song and 5 s for all`() {
        sync.value = sync.value.copy(record = SongSyncRecord(trackKey = songA, manual = ManualSync(300, baseMs = 23_000, lyricsId = "L1", setAt = 1L)))
        assertEquals(13_000..33_000, song().range)
        assertEquals(23_300, song().valueMs)
        song().setFraction(1f, settings)
        assertEquals(33_000, song().valueMs)
        song().step(1, settings)
        assertEquals(33_000, song().valueMs)
        assertEquals(-5_000..5_000, global().range)
        global().setFraction(0f, settings)
        assertEquals(-5_000, sync.value.globalMs)
        global().setFraction(0.5f, settings)
        assertEquals(0, sync.value.globalMs)
    }

    @Test
    fun `a value saved anew under other lyrics starts from a base of 0`() {
        sync.value = sync.value.copy(
            record = SongSyncRecord(trackKey = songA, manual = ManualSync(300, baseMs = 23_000, lyricsId = "L1", setAt = 1L)),
            now = SyncNow(lyricsId = "L2"),
        )
        assertEquals(300, song().valueMs)
        song().step(1, settings)
        assertEquals(400, song().valueMs)
        assertEquals(0, sync.value.record?.manual?.baseMs)
        assertEquals("L2", sync.value.record?.manual?.lyricsId)
    }

    @Test
    fun `seconds read to a tenth, with no sign on nothing`() {
        assertEquals(listOf("0.0", "0.0", "+0.1", "-1.3", "+23.3"), listOf(0, -40, 100, -1_300, 23_300).map(::syncSeconds).map { it.replace(',', '.') })
    }

    @Test
    fun `the old single value is gone from what the player can read or write`() {
        val names = PlayerSettingsSource::class.java.methods.map { it.name }
        assertTrue("getAppliedLyricsSync" in names)
        assertEquals(emptyList(), names.filter { it.contains("LyricsOffsetMs") })
    }

    @Test
    fun `the first frame of the next song has the global value alone`() {
        sync.value = sync.value.copy(globalMs = 200, record = SongSyncRecord(trackKey = songA, manual = ManualSync(1_300, setAt = 1L)))
        var showing by mutableStateOf(songA)
        val drawn = mutableListOf<Pair<String, Long>>()
        val position = PlaybackPosition().apply { report(10_000L) }
        compose({ drawn += showing to 10_000L - rememberLyricPlayhead(position, showing).positionMs }) { frame ->
            assertEquals(listOf(songA to 1_500L), drawn)
            // The screen moves on before the service has said so.
            drawn.clear()
            showing = songB
            frame.until { drawn.isNotEmpty() }
            assertEquals(listOf(songB to 200L), drawn)
            drawn.clear()
            showing = songA
            frame.until { drawn.isNotEmpty() }
            assertEquals(listOf(songA to 1_500L), drawn)
        }
    }

    @Test
    fun `a tap on a line lands where the line is drawn`() {
        sync.value = sync.value.copy(globalMs = 200, record = SongSyncRecord(trackKey = songA, manual = ManualSync(1_300, setAt = 1L)))
        var playhead: LyricPlayhead? = null
        compose({ playhead = rememberLyricPlayhead(PlaybackPosition(), songA) }) {
            assertEquals(11_500L, playhead?.seekTarget(10_000L))
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun `the stats line has the song's value for its own song only, all in one unit`() {
        sync.value = sync.value.copy(globalMs = 200, record = SongSyncRecord(trackKey = songA, manual = ManualSync(1_300, setAt = 1L)))
        val lines = listOf(LyricLine(10_000L, "zxqv one"), LyricLine(187_700L, "zxqv two"))
        var showing by mutableStateOf(songA)
        var text = ""
        // What finding the right strings asks for; the real theme would come from Skia's native half.
        val around = arrayOf(LocalDensity provides Density(1f), LocalSystemTheme provides SystemTheme.Dark)
        compose({ CompositionLocalProvider(*around) { text = lyricsStatsText(showing, null, lines, 200_000L) } }) { frame ->
            frame.until { "1" in text }
            val own = text.replace(',', '.')
            assertTrue("+12.3" in own && "+1.5" in own && "+1.3" in own, own)
            // "+1.5초" or "+1.5 s", whichever language runs this: every number the same.
            assertEquals(1, Regex("""[+-]\d+\.\d(초| s|s)""").findAll(own).map { it.groupValues[1] }.also { assertEquals(3, it.count(), own) }.toSet().size, own)
            // The player moves on before the service has said so.
            showing = songB
            frame.until { "1.5" !in text.replace(',', '.') }
            val next = text.replace(',', '.')
            assertTrue("+0.2" in next && "+1.3" !in next && "(" !in next, next)
        }
    }

    @Test
    fun `the stats line is there only while its own setting is on, whatever Stats for nerds says`() {
        for (on in listOf(false, true, false)) {
            statsShown.value = on
            var drawn = false
            // Anything else it read, Stats for nerds above all, would fail as not expected.
            compose({ LyricsStatsSlot { drawn = true } }) { assertEquals(on, drawn) }
        }
        val sleeve = File("src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerControls.kt").readText()
            .substringAfter("internal fun SleeveNerdStats(").substringBefore("private fun NerdStatsLines(")
        assertTrue("\n        LyricsStatsSlot(lyricsStats)" in sleeve.replace("\r", ""))
        assertEquals(1, Regex("lyricsStats\\b(?!:)").findAll(sleeve).count(), "nowhere else")
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun `the stats line says how long a cut the source timed its lyrics to, where it said`() {
        val lines = listOf(LyricLine(10_000L, "zxqv one"), LyricLine(187_700L, "zxqv two"))
        var shown by mutableStateOf(LyricsFit.stated(lines, 201.4))
        var text = ""
        val around = arrayOf(LocalDensity provides Density(1f), LocalSystemTheme provides SystemTheme.Dark)
        compose({ CompositionLocalProvider(*around) { text = lyricsStatsText(songA, null, shown, 200_000L) } }) { frame ->
            frame.until { "201.4" in text.replace(',', '.') }
            shown = lines.toMutableList().apply { removeAt(0) }
            frame.until { "201" !in text }
            assertTrue("zxqv" !in text, text)
        }
    }

    /** Written to build/ for a look: a song with a value, one set for other lyrics, and none. */
    @Test
    fun render() {
        val record = SongSyncRecord(trackKey = songA, manual = ManualSync(1_300, lyricsId = "L1", setAt = 1L))
        val states = mapOf(
            "song" to sync.value.copy(globalMs = 100, record = record),
            "other-lyrics" to sync.value.copy(record = record, now = SyncNow(lyricsId = "L2")),
            "none" to AppliedLyricsSync(globalMs = -300),
        )
        for ((name, state) in states) {
            sync.value = state
            draw({ Box(Modifier.background(Color(0xFF3A2E4A)).padding(20.dp)) { LyricsSyncControls() } }) { scene ->
                // The strings load on their own time.
                repeat(20) { scene.render(it * 16_000_000L); Thread.sleep(10) }
                val png = scene.render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes
                File("build/lyrics-sync-sheet-$name.png").also { it.parentFile.mkdirs() }.writeBytes(png)
                assertTrue(png.isNotEmpty())
            }
        }
    }

    /** Past its end, so flows are read as they stand and not followed: that would take a main thread, which tests here lack. */
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.CREATED
            currentState = Lifecycle.State.DESTROYED
        }
    }

    /** Composes [content] with nothing to draw on, so it runs where Skia's native half is missing too. */
    private fun compose(content: @Composable () -> Unit, check: (frame: () -> Unit) -> Unit) {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(NoNodes(), recomposer)
        try {
            composition.setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) { content() } }
            check {
                Snapshot.sendApplyNotifications()
                clock.sendFrame(System.nanoTime())
            }
        } finally {
            composition.dispose()
            recomposer.cancel()
            scope.cancel()
        }
    }

    /** Frames until [done], for at most 5 s: a change reaches the composition in its own time. */
    private fun (() -> Unit).until(done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!done() && System.nanoTime() < end) {
            this()
            Thread.sleep(2)
        }
    }

    private class NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    /** Skipped where the renderer's native library is missing, as the other picture tests are. */
    private fun draw(content: @Composable () -> Unit, check: (ImageComposeScene) -> Unit) {
        val scene = runCatching { ImageComposeScene(width = 420, height = 420) }.getOrNull() ?: return
        scene.use {
            it.setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) { content() } }
            check(it)
        }
    }

    private inline fun <reified T> proxy(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            answer(method.name, args ?: emptyArray()).takeIf { it !== Unit }
        } as T
}
