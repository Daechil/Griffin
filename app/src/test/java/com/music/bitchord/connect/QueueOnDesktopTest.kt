package com.music.bitchord.connect

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Play next and Add to queue while a computer has the music. */
class QueueOnDesktopTest {

    private fun source(path: String) = File("src/main/java/com/music/bitchord/$path").readText().replace("\r\n", "\n")

    @Test
    fun `only what a computer can open is queued on it`() {
        val songs = listOf("dQw4w9WgXcQ", "content://media/1", "addon:x:1").map { Song(it, it, "Artist", null) }
        assertEquals(songs.take(1), LanConnect.sendable(songs, desktop = true))
        assertEquals(songs, LanConnect.sendable(songs, desktop = false))
    }

    @Test
    fun `play next and add to queue ask before they say it worked`() {
        val main = source("MainActivity.kt")
        for (name in listOf("addToQueue: (Song)", "playNext: (Song)", "queueSongs: (List<Song>, Boolean)")) {
            val code = main.substringAfter("val $name").substringBefore("\n    }\n")
            assertTrue("$name says yes unasked", "LanConnect.refuses(" in code)
        }
    }
}
