package com.music.bitchord.playback

import android.net.TestUri
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/** What earlier sessions kept is gone over behind the launch, and a song started meanwhile is fetched once. */
class SongCacheSweepTest {

    private val track = TestUri("bitchord://source?s=addon&t=42")

    @After
    fun tearDown() = AudioCache.sweep.load("done") {}.also { AudioCache.sweep.await() }

    @Test
    fun `a song played during the sweep waits for it, and isn't fetched a second time`() {
        val held = ConcurrentHashMap.newKeySet<String>().apply { add("left half done") }
        val from = System.nanoTime()
        AudioCache.sweep.load("sweep") {
            Thread.sleep(SWEEP_MS)
            held.clear() // as dropForeign does to every unfinished addon file
        }
        assertTrue((System.nanoTime() - from) / 1_000_000 < SWEEP_MS / 2)

        var fetched = 0
        fun play() {
            if (held.add(AudioCache.cacheKeyOf(track))) fetched++
        }
        play()
        Thread.sleep(SWEEP_MS * 2)
        play()
        assertEquals(1, fetched)
    }

    private companion object {
        const val SWEEP_MS = 300L
    }
}
