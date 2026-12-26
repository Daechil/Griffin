package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.lyrics.sync.LyricsFit
import com.music.bitchord.lockscreen.NowPlayingLyrics
import com.music.bitchord.ui.MainViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Doubtful lyrics picked from the provider list, on their way from the player to the lock screen. */
class PickedLyricsShareTest {

    private val song = "picked-${System.nanoTime()}"

    @After
    fun clear() {
        NowPlayingLyrics.playingNow(null)
        NowPlayingLyrics.publish(null, null)
    }

    /** The view model without its constructor, which needs a running app: only what this one step touches. */
    private fun player(): MainViewModel {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val model = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, MainViewModel::class.java) as MainViewModel
        fun set(name: String, value: Any?) = MainViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.set(model, value)
        set("_lyrics", MutableStateFlow<List<LyricLine>?>(null))
        set("_lyricsSource", MutableStateFlow<LyricsSource?>(null))
        set("_lyricsChecked", MutableStateFlow(false))
        val request = Class.forName("com.music.bitchord.ui.MainViewModel\$LyricsRequest").declaredConstructors.first { it.parameterCount == 5 }
        set("currentLyricsRequest", request.apply { isAccessible = true }.newInstance(song, "Song", "Singer", 200_000L, null))
        return model
    }

    @Test
    fun `the lock screen is given the notice along with the lines the player shows`() {
        NowPlayingLyrics.playingNow(song)
        val doubted = LyricsRepository.Result(LyricsSource.KUGOU, listOf(LyricLine(1_000L, "a"), LyricLine(300_000L, "b")), timingSuspect = true)
        MainViewModel::class.java.getDeclaredMethod("showLyricsResult", LyricsRepository.Result::class.java)
            .apply { isAccessible = true }.invoke(player(), doubted)
        val shared = NowPlayingLyrics.current.value!!
        assertEquals(doubted.lines, shared.lines.toList())
        assertEquals(LyricsSource.KUGOU, shared.source)
        assertTrue((shared.lines as LyricsFit.DoubtedLines).timed)
    }
}
