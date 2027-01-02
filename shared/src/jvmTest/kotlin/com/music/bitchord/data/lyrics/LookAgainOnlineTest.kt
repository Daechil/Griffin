package com.music.bitchord.data.lyrics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** KO: a song started with no internet: "no lyrics" then is not the answer once there is some. */
class LookAgainOnlineTest {

    @Test
    fun `lyrics missed for want of internet are found once it is back, in the same song`() = runBlocking {
        val online = MutableStateFlow(false)
        FakeLyricsWeb { url ->
            if (!online.value) throw IOException("no internet")
            if (url.host == "unison.boidu.dev") """{"success":true,"data":{"lyrics":"[00:10.00] ten\n[01:00.00] sixty","format":"lrc","syncType":"linesync"}}""" else null
        }.use {
            val shown = mutableListOf<LyricsRepository.Result?>()
            val song = launch {
                lookAgainOnline(online) {
                    LyricsRepository.lyrics("offline-${System.nanoTime()}", "Song", "Singer", 200_000L, sources = setOf(LyricsSource.UNISON))
                        .also { shown += it } != null
                }
            }
            withTimeout(5_000) { while (shown.isEmpty()) yield() }
            assertNull(shown.single())
            assertTrue(song.isActive, "gave up on the song")

            online.value = true
            withTimeout(5_000) { song.join() }
            assertEquals(2, shown.size)
            assertEquals(LyricsSource.UNISON, shown.last()?.source)
        }
    }

    private fun looks(online: MutableStateFlow<Boolean>, vararg answers: () -> Boolean): Int = runBlocking {
        var asked = 0
        val job = launch { lookAgainOnline(online) { answers[asked++]() } }
        repeat(20) { yield() }
        job.cancel()
        asked
    }

    @Test
    fun `a miss with internet all along is the answer, and asks nobody twice`() {
        assertEquals(1, looks(MutableStateFlow(true), { false }))
    }

    @Test
    fun `what was found offline, in the file or kept, is not looked for again`() {
        assertEquals(1, looks(MutableStateFlow(false), { true }))
    }

    @Test
    fun `internet lost on the way, or back before the miss was told, counts as having had none`() {
        val lost = MutableStateFlow(true)
        assertEquals(1, looks(lost, { lost.value = false; false }))
        val back = MutableStateFlow(false)
        assertEquals(2, looks(back, { back.value = true; false }, { false }))
    }
}
