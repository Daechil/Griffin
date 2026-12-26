package com.music.bitchord.lyricsync

import com.music.bitchord.data.BackupBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The sync records stay on this phone: every section of both rule files leaves them out. */
class LyricsSyncBackupTest {

    private fun section(file: String, name: String): String =
        File("src/main/res/xml/$file").readText().substringAfter("<$name>").substringBefore("</$name>")

    @Test
    fun `both the folder and the preferences are left out everywhere`() {
        val sections = listOf(
            section("backup_rules.xml", "full-backup-content"),
            section("data_extraction_rules.xml", "cloud-backup"),
            section("data_extraction_rules.xml", "device-transfer"),
        )
        for (rules in sections) {
            assertEquals(1, Regex("""<exclude domain="file" path="lyrics_sync" />""").findAll(rules).count())
            assertEquals(1, Regex("""<exclude domain="sharedpref" path="lyrics_sync.xml" />""").findAll(rules).count())
        }
        assertTrue(BackupBudget.excluded("file", "lyrics_sync/a.json"))
        assertTrue(BackupBudget.excluded("sharedpref", "lyrics_sync.xml"))
    }
}
