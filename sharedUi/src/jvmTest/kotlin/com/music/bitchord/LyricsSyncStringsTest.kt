package com.music.bitchord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The sync strings exist in both languages, with the same places to fill in, and in nobody else's file. */
class LyricsSyncStringsTest {

    private fun strings(path: String): Map<String, String> =
        Regex("""<string name="([^"]+)">(.*?)</string>""")
            .findAll(File("src/commonMain/composeResources/$path").readText()).associate { it.groupValues[1] to it.groupValues[2] }

    @Test
    fun `English and Korean match one to one`() {
        val english = strings("values/strings_lyrics_sync.xml")
        val korean = strings("values-ko/strings_lyrics_sync.xml")
        assertTrue(english.size >= 12)
        assertEquals(english.keys, korean.keys)
        fun places(text: String) = Regex("""%\d\\?\${'$'}s""").findAll(text).map { it.value }.sorted().toList()
        for ((name, text) in english) assertEquals(name, places(text), places(korean.getValue(name)))
        assertEquals(emptySet<String>(), english.keys intersect strings("values/strings.xml").keys)
    }
}
