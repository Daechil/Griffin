package com.music.bitchord

import com.music.bitchord.ui.player.adjustedLyricsPosition
import com.music.bitchord.ui.player.adjustedLyricsSeekTarget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Which way a sync value moves the words, against the file shared with the PC app; the rest of it is SyncOffsetsTest's. */
class LyricsSyncSignsTest {

    @Test
    fun `both apps move the words the same way`() {
        val fixture = File("../shared/src/jvmTest/resources/syncOffsets12Cells.fixture.json").readText()
        val signs = Json.parseToJsonElement(fixture).jsonObject.getValue("signs").jsonArray.map { it.jsonObject }
        assertEquals(6, signs.size)
        for (sign in signs) {
            fun ms(name: String) = sign[name]?.jsonPrimitive?.long
            val applied = ms("appliedMs")!!.toInt()
            ms("positionMs")?.let { assertEquals("$sign", ms("expectLyricMs"), adjustedLyricsPosition(it, applied)) }
                ?: assertEquals("$sign", ms("expectSeekMs"), adjustedLyricsSeekTarget(ms("lineMs")!!, applied))
        }
    }
}
