package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.download.MediaTagger
import com.music.bitchord.download.MediaTagger.Artwork
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

/** KO: a song saved again takes its cover from the one already on the device, and opens no other file. */
class SavedCoverTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var folder: File
    private val fetched = mutableListOf<String>()
    private val fromYouTube = Artwork(byteArrayOf(9, 9), "image/jpeg")
    private val maxres = "https://i.ytimg.com/vi/abcdefghijk/maxresdefault.jpg"
    private val hq = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg"

    @Before
    fun setUp() {
        folder = temp.newFolder("files", "download-artwork")
    }

    private fun jpeg(size: Int = 64) = ByteArray(size).also {
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()).copyInto(it)
        byteArrayOf(0xFF.toByte(), 0xD9.toByte()).copyInto(it, size - 2)
    }

    private fun url(file: File) = "file://" + file.toURI().rawPath

    private fun cover(
        thumbnailUrl: String,
        videoId: String = "abcdefghijk",
        decodes: (ByteArray) -> Boolean = { true },
        fetch: (String) -> Artwork? = { fromYouTube },
    ) = MediaTagger.artworkFrom(
        folder, Song(videoId = videoId, title = "T", artist = "A", thumbnailUrl = thumbnailUrl), decodes,
    ) { fetched += it; fetch(it) }

    private fun assertFromYouTube(thumbnailUrl: String, decodes: (ByteArray) -> Boolean = { true }) {
        fetched.clear()
        assertEquals(thumbnailUrl, fromYouTube, cover(thumbnailUrl, decodes = decodes))
        assertEquals(listOf(maxres), fetched)
    }

    @Test
    fun `the saved cover is used without asking the network`() {
        val saved = File(folder, "a.jpg").apply { writeBytes(jpeg()) }
        assertArrayEquals(jpeg(), cover(url(saved))?.bytes)
        assertEquals(emptyList<String>(), fetched)
    }

    @Test
    fun `a saved cover that is gone is fetched from YouTube`() = assertFromYouTube(url(File(folder, "gone.jpg")))

    @Test
    fun `a video without the large thumbnail gets the one every video has`() {
        val art = cover(url(File(folder, "gone.jpg"))) { url -> fromYouTube.takeIf { url == hq } }
        assertEquals(fromYouTube, art)
        assertEquals(listOf(maxres, hq), fetched)
    }

    @Test
    fun `a broken saved cover is replaced by YouTube's`() {
        val saved = File(folder, "a.jpg")
        for (broken in listOf(ByteArray(0), jpeg().copyOf(40), ByteArray(64), "<html></html>".toByteArray())) {
            saved.writeBytes(broken)
            assertFromYouTube(url(saved))
        }
        // Whole by its markers, but no picture.
        saved.writeBytes(jpeg())
        assertFromYouTube(url(saved), decodes = { false })
    }

    @Test
    fun `a broken copy of a web cover is fetched again`() {
        val web = "https://lh3.googleusercontent.com/x=w120-h120"
        val sidecar = File(folder, MediaTagger.artworkName(web)).apply { writeBytes(jpeg()) }
        assertArrayEquals(jpeg(), cover(web)?.bytes)
        assertEquals(emptyList<String>(), fetched)
        sidecar.writeBytes(jpeg().copyOf(40))
        assertEquals(fromYouTube, cover(web))
        assertEquals(listOf("https://lh3.googleusercontent.com/x=w1200-h1200"), fetched)
    }

    @Test
    fun `a file outside the cover folder is never opened`() {
        val outside = File(folder.parentFile, "secret.jpg").apply { writeBytes(jpeg()) }
        val sibling = temp.newFolder("files", "download-artwork-other").resolve("a.jpg").apply { writeBytes(jpeg()) }
        val nested = File(folder, "sub").apply { mkdir() }.resolve("a.jpg").apply { writeBytes(jpeg()) }
        val root = url(folder).trimEnd('/')
        listOf(
            url(outside), url(sibling), url(nested), root,
            "$root/../secret.jpg", "$root/%2e%2e/secret.jpg", "$root/..%2Fsecret.jpg",
            "file:///etc/passwd", "file:///etc/hosts",
        ).forEach { assertFromYouTube(it) }
    }

    @Test
    fun `a file address naming a host or that cannot be read is refused`() {
        val saved = File(folder, "a.jpg").apply { writeBytes(jpeg()) }
        val path = saved.toURI().rawPath
        listOf("file://host$path", "file://localhost$path", "file:a.jpg", "file:///bad path%", "file://").forEach { assertFromYouTube(it) }
    }

    @Test
    fun `a saved cover over the size limit is refused`() {
        val saved = File(folder, "a.jpg").apply { writeBytes(jpeg(MediaTagger.MAX_COVER_BYTES)) }
        assertEquals(MediaTagger.MAX_COVER_BYTES, cover(url(saved))?.bytes?.size)
        RandomAccessFile(saved, "rw").use { it.setLength(0) }
        saved.writeBytes(jpeg(MediaTagger.MAX_COVER_BYTES + 1))
        assertFromYouTube(url(saved))
    }

    @Test
    fun `a song that is not YouTube's gets no stranger's cover`() {
        assertNull(cover(url(File(folder, "gone.jpg")), videoId = "local:42"))
        assertEquals(emptyList<String>(), fetched)
    }
}
