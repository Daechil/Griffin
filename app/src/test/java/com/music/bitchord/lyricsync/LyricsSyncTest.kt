package com.music.bitchord.lyricsync

import android.content.SharedPreferences
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.sync.SongOffset
import com.music.bitchord.data.lyrics.sync.lyricsIdOf
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.lockscreen.NowPlayingLyrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class LyricsSyncTest {

    private val songA = "aaaaaaaaaaa"
    private val songB = "bbbbbbbbbbb"
    private val lines = listOf(LyricLine(1_000L, "a"), LyricLine(5_000L, "b"), LyricLine(9_000L, "c"))

    @Before
    fun open() = LyricsSync.open(prefs, folder, CoroutineScope(Dispatchers.Unconfined))

    @After
    fun reset() {
        listOf(songA, songB).forEach { LyricsSync.setSongMs(it, null) }
        AppSettings.lyricsOffsetMs.value = 0
        LyricsSync.trackChanged(null)
        LyricsSync.lyricsShown(null, null)
        LyricsSync.setAutoEnabled(false)
        NowPlayingLyrics.playingNow(null)
        NowPlayingLyrics.publish(null, null)
    }

    @Test
    fun `one song's value leaves the next song alone and is there on the way back`() {
        LyricsSync.trackChanged(songA)
        LyricsSync.setSongMs(songA, 1_000)
        assertEquals(1_000, LyricsSync.current().appliedMs)
        LyricsSync.trackChanged(songB)
        assertEquals(0, LyricsSync.current().appliedMs)
        assertEquals(SongOffset.None, LyricsSync.current().song)
        LyricsSync.trackChanged(songA)
        assertEquals(1_000, LyricsSync.current().appliedMs)
    }

    @Test
    fun `a song's value never reaches the global one, nor the other way round`() {
        AppSettings.lyricsOffsetMs.value = 100
        LyricsSync.trackChanged(songA)
        LyricsSync.setSongMs(songA, 1_300)
        assertEquals(100, AppSettings.lyricsOffsetMs.value)
        val now = LyricsSync.current()
        assertEquals(Triple(100, 1_300, 1_400), Triple(now.globalMs, now.song.songMs, now.appliedMs))
        AppSettings.lyricsOffsetMs.value = 200
        assertEquals(1_300, LyricsSync.current().song.songMs)
    }

    @Test
    fun `0 by hand is a value, and taking it away is not the same`() {
        LyricsSync.trackChanged(songA)
        LyricsSync.setSongMs(songA, 0)
        assertEquals(SongOffset.Source.MANUAL, LyricsSync.current().song.source)
        LyricsSync.setSongMs(songA, null)
        assertEquals(SongOffset.None, LyricsSync.current().song)
    }

    @Test
    fun `the screens' value follows, tied to its song`() = runBlocking {
        LyricsSync.trackChanged(songA)
        LyricsSync.setSongMs(songA, 700)
        val applied = withTimeout(5_000) { LyricsSync.applied.first { it.trackKey == songA && it.appliedMs == 700 } }
        assertEquals(0, applied.offsetMsFor(songB))
    }

    @Test
    fun `lyrics count for their own song only, on whichever side of it they come`() {
        LyricsSync.trackChanged(songA)
        LyricsSync.lyricsShown(songA, "1111111111111111")
        assertEquals("1111111111111111", LyricsSync.current().lyricsId)
        LyricsSync.trackChanged(songB)
        assertNull(LyricsSync.current().lyricsId)
        LyricsSync.trackChanged(songA)
        LyricsSync.lyricsShown(songB, "2222222222222222")
        assertNull(LyricsSync.current().lyricsId)
        LyricsSync.trackChanged(songB)
        assertEquals("2222222222222222", LyricsSync.current().lyricsId)
    }

    @Test
    fun `the player's lyrics carry their id, and a value is kept with it`() = runBlocking {
        LyricsSync.trackChanged(songA)
        NowPlayingLyrics.playingNow(songA)
        NowPlayingLyrics.publish(songA, lines)
        assertEquals(lyricsIdOf(lines), NowPlayingLyrics.current.value?.lyricsId)
        withTimeout(5_000) { LyricsSync.applied.first { it.trackKey == songA && it.lyricsId == lyricsIdOf(lines) } }
        LyricsSync.setSongMs(songA, 400)
        assertEquals(lyricsIdOf(lines), LyricsSync.current().record?.manual?.lyricsId)
    }

    @Test
    fun `the notification and Bluetooth line turns by the global and the song's value`() {
        AppSettings.lyricsOffsetMs.value = 500
        LyricsSync.setSongMs(songA, 1_000)
        assertEquals(1_500, LyricsSync.offsetMs(songA, lines))
        assertEquals(0, ServiceLyrics.lineIndexAt(songA, lines, 6_499L))
        assertEquals(1, ServiceLyrics.lineIndexAt(songA, lines, 6_500L))
        assertEquals("another song", 1, ServiceLyrics.lineIndexAt(songB, lines, 5_500L))
        assertEquals(500, LyricsSync.offsetMs(null, null))
    }

    @Test
    fun `without song values every surface has the global value alone, as before`() {
        for (global in listOf(-5_000, 0, 700)) {
            AppSettings.lyricsOffsetMs.value = global
            LyricsSync.trackChanged(songA)
            assertEquals(global, LyricsSync.current().offsetMsFor(songA))
            assertEquals(global, LyricsSync.offsetMs(songA, lines))
            assertEquals(global, LyricsSync.offsetMs(songB, lines))
        }
    }

    @Test
    fun `the sleep until the next line counts the song's value, and setting one ends it`() = runTest {
        LyricsSync.trackChanged(songA)
        NowPlayingLyrics.playingNow(songA)
        NowPlayingLyrics.publish(songA, lines)
        val before = LyricTicker.serviceWaitMs(songA, 4_800L, 1f, lines)
        LyricsSync.setSongMs(songA, 100)
        assertEquals(before + 100, LyricTicker.serviceWaitMs(songA, 4_800L, 1f, lines))
        runUntil { LyricsSync.applied.value == LyricsSync.current() }
        var ticks = 0
        backgroundScope.launch { LyricTicker().run({ 60_000L }) { ticks++ } }
        runCurrent()
        assertEquals(1, ticks)
        LyricsSync.setSongMs(songA, 200)
        runUntil { ticks == 2 }
        assertEquals(2, ticks)
    }

    @Test
    fun `the sleep after a track change is the new song's, before any lyrics are up for it`() {
        NowPlayingLyrics.playingNow(songA)
        NowPlayingLyrics.publish(songA, lines)
        LyricsSync.setSongMs(songB, 100)
        LyricsSync.trackChanged(songB)
        NowPlayingLyrics.playingNow(songB)
        assertNull(NowPlayingLyrics.current.value)
        // The service's own lookup came first: the song's value counts without the player.
        assertEquals(300L, LyricTicker.serviceWaitMs(songB, 4_800L, 1f, lines))
        // Nothing found yet: no line of the last song's to wake for.
        assertEquals(LyricTicker.serviceWaitMs(songB, 4_800L, 1f, null), LyricTicker.serviceWaitMs(songB, 4_990L, 1f, null))
    }

    @Test
    fun `the service hands on its lyrics only with the song they are for`() {
        val service = File("src/main/java/com/music/bitchord/playback/PlaybackService.kt").readLines()
        val handedOn = service.filter { "ServiceLyrics.linesFor(" in it || "LyricTicker.serviceWaitMs(" in it }
        assertEquals(2, handedOn.size)
        handedOn.forEach { assertTrue(it, "serviceLyrics?.takeIf { serviceLyricsFor == " in it) }
    }

    @Test
    fun `with the service gone nothing is playing, and only the global value is in force`() {
        AppSettings.lyricsOffsetMs.value = 500
        LyricsSync.setSongMs(songA, 1_000)
        LyricsSync.trackChanged(songA)
        NowPlayingLyrics.playingNow(songA)
        NowPlayingLyrics.publish(songA, lines)
        // What the service's onDestroy does.
        NowPlayingLyrics.publish(null, null)
        NowPlayingLyrics.playingNow(null)
        LyricsSync.trackChanged(null)
        assertNull(NowPlayingLyrics.current.value)
        assertEquals(500, LyricsSync.current().appliedMs)
        val source = File("src/main/java/com/music/bitchord/playback/PlaybackService.kt").readText().substringAfter("override fun onDestroy()").substringBefore("super.onDestroy()")
        assertTrue("LyricsSync.trackChanged(null)" in source && "NowPlayingLyrics.playingNow(null)" in source)
    }

    @Test
    fun `opening again changes nothing`() {
        val untouched: SharedPreferences = proxy { name, _ -> error("read again: $name") }
        LyricsSync.open(untouched, File(folder, "elsewhere"), CoroutineScope(Dispatchers.Unconfined))
        LyricsSync.setAutoEnabled(true)
        assertEquals("still the first ones", true, kept["auto_enabled"])
        assertFalse(File(folder, "elsewhere").exists())
    }

    @Test
    fun `whether songs may be moved automatically is off until chosen, and remembered`() {
        assertFalse(LyricsSync.autoEnabled.value)
        LyricsSync.setAutoEnabled(true)
        assertTrue(LyricsSync.autoEnabled.value)
        assertEquals("what the next start reads", true, kept["auto_enabled"])
        assertTrue(LyricsSync.current().now.autoEnabled)
    }

    /** One for the class: the object under test is opened once, as in the app. */
    companion object {
        private val folder: File = File.createTempFile("lyrics", "sync").let { it.delete(); it.also { dir -> dir.mkdirs(); dir.deleteOnExit() } }
        private val kept = mutableMapOf<String, Any?>()

        private val prefs: SharedPreferences = proxy { name, args ->
            when (name) {
                "edit" -> editor
                "contains" -> args[0] in kept
                "getAll" -> kept
                else -> kept[args[0]] ?: args[1]
            }
        }
        private val editor: SharedPreferences.Editor = proxy { name, args ->
            when (name) {
                "apply" -> Unit
                "commit" -> true
                else -> itself().also { kept[args[0] as String] = args[1] }
            }
        }

        private fun itself(): SharedPreferences.Editor = editor

        private inline fun <reified T> proxy(crossinline answer: (String, Array<Any?>) -> Any?): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
                answer(method.name, args ?: emptyArray()).takeIf { it !== Unit }
            } as T
    }
}
