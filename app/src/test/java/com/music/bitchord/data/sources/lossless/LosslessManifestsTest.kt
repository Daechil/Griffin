package com.music.bitchord.data.sources.lossless

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** KO: the only `file://` URL that may be read as a stream is a manifest saved in the one directory. */
class LosslessManifestsTest {

    private lateinit var cache: File
    private lateinit var saved: File
    private lateinit var secret: File

    @Before
    fun setUp() {
        cache = Files.createTempDirectory("lossless-manifests-test").toFile()
        LosslessManifests.install(cache)
        saved = File(cache, "lossless-manifests/tidal-1.mpd").apply { parentFile!!.mkdirs(); writeText("<MPD/>") }
        secret = File(cache, "secret.mpd").apply { writeText("secret") }
    }

    @After
    fun tearDown() {
        LosslessStore.manifestFile = { _, _ -> null }
        cache.deleteRecursively()
    }

    @Test
    fun `a saved manifest is read`() {
        val url = saved.toURI().toString()
        assertTrue(LosslessManifests.isOurs(url))
        assertEquals("<MPD/>", LosslessManifests.read(url))
    }

    @Test
    fun `any other file is refused however it is spelled`() {
        val dir = saved.parentFile!!.toURI().toString().trimEnd('/')
        for (url in listOf(
            secret.toURI().toString(),
            "$dir/../secret.mpd",
            "$dir/%2e%2e/secret.mpd",
            "$dir/nested/tidal-1.mpd",
            "$dir/tidal-1.mpd?x=1",
            "file://host/tidal-1.mpd",
            "file:",
            "https://example.invalid/tidal-1.mpd",
        )) {
            assertFalse(url, LosslessManifests.isOurs(url))
            assertThrows(url, IOException::class.java) { LosslessManifests.read(url) }
        }
    }
}
