package com.music.bitchord.lyricsync

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.lockscreen.NowPlayingLyrics
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

/** Whose lyrics the notification and Bluetooth follow, and the source that travels with them. */
class ServiceLyricsSourceTest {

    private val screen = listOf(LyricLine(1_000L, "a"), LyricLine(2_000L, "b"))
    private val service = listOf(LyricLine(1_500L, "a"), LyricLine(2_500L, "b"))
    private val plain = listOf(LyricLine(0L, "a"), LyricLine(0L, "b"))

    /** A new id each time: the shared object remembers the last track the player showed. */
    private val song = "service-lyrics-${System.nanoTime()}"

    @Before
    fun start() = NowPlayingLyrics.playingNow(song)

    @After
    fun clear() = NowPlayingLyrics.publish(null, null)

    private fun screenShows(lines: List<LyricLine>, source: LyricsSource? = LyricsSource.LRCLIB) =
        NowPlayingLyrics.publishFromPlayer(NowPlayingLyrics.Entry(song, lines, source))

    @Test
    fun `the player's lyrics come first`() {
        screenShows(screen)
        assertSame(screen, ServiceLyrics.linesFor(song, service))
    }

    @Test
    fun `without the player's, the service's own are used`() {
        assertSame(service, ServiceLyrics.linesFor(song, service))
        assertNull(ServiceLyrics.linesFor(song, null))
    }

    @Test
    fun `another song's lyrics on the player are not used`() {
        screenShows(screen)
        assertSame(service, ServiceLyrics.linesFor("another-song", service))
    }

    @Test
    fun `plain lyrics on the player give way to the service's`() {
        screenShows(plain)
        assertSame(service, ServiceLyrics.linesFor(song, service))
    }

    @Test
    fun `plain lyrics on the player are used when the service has none`() {
        screenShows(plain)
        assertSame(plain, ServiceLyrics.linesFor(song, null))
    }

    @Test
    fun `the tick follows the same lines as the notification`() {
        screenShows(screen)
        assertEquals(100L, LyricTicker.serviceWaitMs(song, 1_900L, 1f, service))
    }

    @Test
    fun `the player's source travels with its lines`() {
        screenShows(screen, LyricsSource.BINI_LYRICS)
        assertEquals(NowPlayingLyrics.Entry(song, screen, LyricsSource.BINI_LYRICS), NowPlayingLyrics.current.value)
    }

    @Test
    fun `the service's source travels with its lines`() {
        val (lines, source) = ServiceLyrics.pick(null, LyricsRepository.Result(LyricsSource.KUGOU, service))
        NowPlayingLyrics.publish(song, lines, source)
        assertEquals(NowPlayingLyrics.Entry(song, service, LyricsSource.KUGOU), NowPlayingLyrics.current.value)
    }

    @Test
    fun `the service does not replace the player's lyrics or their source`() {
        screenShows(screen, LyricsSource.LRCLIB)
        NowPlayingLyrics.publish(song, service, LyricsSource.KUGOU)
        assertEquals(LyricsSource.LRCLIB, NowPlayingLyrics.current.value?.source)
    }

    @Test
    fun `words from inside the file name no source`() {
        val timed = LyricsRepository.Result(LyricsSource.KUGOU, service)
        val untimed = LyricsRepository.Result(LyricsSource.GENIUS, plain)
        assertEquals(ServiceLyrics.Found(screen, null), ServiceLyrics.pick(screen, timed))
        assertEquals(ServiceLyrics.Found(plain, null), ServiceLyrics.pick(plain, untimed))
        assertEquals(ServiceLyrics.Found(plain, null), ServiceLyrics.pick(plain, null))
        // Plain in the file, synced at a source: the source's, and its name.
        assertEquals(ServiceLyrics.Found(service, LyricsSource.KUGOU), ServiceLyrics.pick(plain, timed))
        assertEquals(ServiceLyrics.Found(null, null), ServiceLyrics.pick(null, null))
    }
}
