package com.music.bitchord.playback

import android.net.TestUri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import com.music.bitchord.data.sources.SourceStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.NavigableSet
import java.util.TreeSet

/**
 * KO: one cache entry holds one YouTube file.
 *
 * YouTube serves a track in several (Premium's itag 774 is near twice 251's size), and which one answers can
 * change between two opens. The head of the one holds its seek table: with the rest from the other, a switch to
 * a video at 0:43 went on from 1:20, and one at 3:23 read past the end.
 */
class CachedRenditionTest {

    private val track = TestUri("bitchord://watch?v=$ID")
    private val cache = MemoryCache()
    private val field = AudioCache::class.java.getDeclaredField("cache").apply { isAccessible = true }

    @Before
    fun setUp() = field.set(AudioCache, cache)

    @After
    fun tearDown() {
        field.set(AudioCache, null)
        StreamChoice.forget(ID)
    }

    /** What the resolver's seam does with the link it is about to open. */
    private fun served(url: String, position: Long) {
        val spec = DataSpec(track, position, C.LENGTH_UNSET.toLong(), ID)
        AudioCache.requireSameFile(spec, url)
        AudioCache.recordServed(spec, url)
    }

    private fun youtube(itag: Int, bytes: Long, client: String = "WEB_REMIX") =
        "https://rr1.googlevideo.com/videoplayback?itag=$itag&clen=$bytes&c=$client"

    private fun held() = cache.getCachedSpans(ID).sumOf { it.length }

    @Test
    fun `a song begun in one file is not finished from another, but begun again`() {
        served(youtube(774, 9_600_000), 0)
        cache.add(ID, 0, MIB)

        assertThrows(RenditionChangedException::class.java) { served(youtube(251, 5_400_000), MIB) }
        // A player may be in the middle of it: what reads on drops it.
        assertEquals(MIB, held())
        AudioCache.discardRendition(track)
        assertEquals(0, held())

        served(youtube(251, 5_400_000), 0)
        cache.add(ID, 0, MIB)
        served(youtube(251, 5_400_000), MIB)
        assertEquals(MIB, held())
    }

    @Test
    fun `the same file from another client goes on`() {
        served(youtube(251, 5_400_000), 0)
        cache.add(ID, 0, MIB)
        served(youtube(251, 5_400_000, client = "VISIONOS"), MIB)
        assertEquals(MIB, held())
    }

    @Test
    fun `a song an earlier version left half cached is told by its length`() {
        cache.add(ID, 0, MIB)
        cache.applyContentMetadataMutations(ID, ContentMetadataMutations().also { ContentMetadataMutations.setContentLength(it, 9_600_000) })
        assertThrows(RenditionChangedException::class.java) { served(youtube(251, 5_400_000), MIB) }
    }

    @Test
    fun `a stream that isn't YouTube's own is not held to this`() {
        served(youtube(774, 9_600_000), 0)
        cache.add(ID, 0, MIB)
        served("https://addon.example/stream/1", MIB)
    }

    @Test
    fun `what is noted of a file with nothing of it cached holds nobody to it`() {
        served(youtube(774, 9_600_000), 0)
        served(youtube(251, 5_400_000), 0)
        cache.add(ID, 0, MIB)
        // The second is the one the entry was filled from.
        served(youtube(251, 5_400_000), MIB)
        assertThrows(RenditionChangedException::class.java) { served(youtube(774, 9_600_000), MIB) }
    }

    @Test
    fun `a link that gives no usable size is neither refused nor noted`() {
        cache.add(ID, 0, MIB)
        cache.applyContentMetadataMutations(ID, ContentMetadataMutations().also { ContentMetadataMutations.setContentLength(it, 9_600_000) })
        served(youtube(251, 0), MIB)
        served(youtube(251, -1), MIB)
        // What the entry was known by still stands.
        assertThrows(RenditionChangedException::class.java) { served(youtube(251, 5_400_000), MIB) }
    }

    @Test
    fun `only the app's own addresses are held to this`() {
        served(youtube(774, 9_600_000), 0)
        cache.add(ID, 0, MIB)
        val segment = TestUri("https://rr1.googlevideo.com/videoplayback?v=$ID")
        AudioCache.requireSameFile(DataSpec(segment, MIB, C.LENGTH_UNSET.toLong(), ID), youtube(251, 5_400_000))
    }

    /** Kept, it would be handed to everyone who asks for the song in the next 15 minutes. */
    @Test
    fun `a refused link is not remembered as the song's`() {
        served(youtube(774, 9_600_000), 0)
        cache.add(ID, 0, MIB)

        StreamChoice.remember(ID, SourceStream(youtube(251, 5_400_000)), substituted = false)
        assertThrows(RenditionChangedException::class.java) { served(youtube(251, 5_400_000), MIB) }
        assertNull(StreamChoice.of(ID))

        // Another link that is the song's is not what was refused.
        StreamChoice.remember(ID, SourceStream(youtube(774, 9_600_000)), substituted = false)
        assertThrows(RenditionChangedException::class.java) { served(youtube(251, 5_400_000), MIB) }
        assertEquals(youtube(774, 9_600_000), StreamChoice.of(ID)?.url)
    }

    /** It asks by the song's address alone, where the player's open names the entry. */
    @Test
    fun `the song's address alone is told from another file too`() {
        served(youtube(774, 9_600_000), 0)
        cache.add(ID, 0, MIB)
        AudioCache.requireSameFile(DataSpec(track), youtube(774, 9_600_000))
        assertThrows(RenditionChangedException::class.java) { AudioCache.requireSameFile(DataSpec(track), youtube(251, 5_400_000)) }
    }

    /** Its copy reaches the player past the resolver, so whichever way a stream was found, it is checked. */
    @Test
    fun `Smart Track Buffering copies nothing that wasn't checked against the cached file`() {
        val service = File("src/main/java/com/music/bitchord/playback/PlaybackService.kt").readText()
        val choice = service.substringAfter("private suspend fun smartBufferStream(").substringBefore("private suspend fun ")
        assertTrue(
            choice.contains(
                "streamToBuffer(mediaId, uri)?.takeIf { runCatching { AudioCache.requireSameFile(DataSpec(uri), it.url) }.isSuccess }",
            ),
        )
        // Nothing else asks for one unchecked.
        assertEquals(2, Regex("""\bstreamToBuffer\(""").findAll(service).count())
    }

    /** The watch may hang up before it is told; why the read was refused still decides whether the entry goes. */
    @Test
    fun `the watch's read is known by its first failure`() {
        val bridge = File("src/main/java/com/music/bitchord/wear/WearBridge.kt").readText()
        val ended = bridge.substringAfter("internal fun serveStream(").substringAfter("} catch (e: Exception) {").substringBefore("} finally {")
        assertTrue(ended.contains("if (refused == null) refused = e"))
    }

    /** The song can change while the entry is dropped, which is off the main thread. */
    @Test
    fun `a version swap asks again whether it is still wanted after dropping the entry`() {
        val service = File("src/main/java/com/music/bitchord/playback/PlaybackService.kt").readText()
        val again = service.substringAfter("AudioCache.discardRendition(cut) }").substringBefore("standbyPlayer.prepare()")
        assertTrue(again.contains("if (leftBehind()) return@launch"))
    }

    /** Smart Track Buffering copies the stream it is told of, and hands it to the player past the resolver. */
    @Test
    fun `a stream is refused before anything is told of it`() {
        val service = File("src/main/java/com/music/bitchord/playback/PlaybackService.kt").readText()
        val seam = service.substringAfter("streamResolver.resolveDataSpec(dataSpec).also {")
        val check = seam.indexOf("AudioCache.requireSameFile(dataSpec, resolvedUrl)")
        assertTrue(check in 0 until seam.indexOf("SmartTrackBuffer.noteResolvedStream("))
    }

    private companion object {
        const val ID = "video000001"
        const val MIB = 1024L * 1024
    }

    /** What the checks above ask of a cache, without its files. */
    private class MemoryCache : Cache {
        private val spans = HashMap<String, TreeSet<CacheSpan>>()
        private val metadata = HashMap<String, DefaultContentMetadata>()

        fun add(key: String, position: Long, length: Long) {
            spans.getOrPut(key) { TreeSet() } += CacheSpan(key, position, length, 0, File("span"))
        }

        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet(spans[key].orEmpty())
        override fun getContentMetadata(key: String): ContentMetadata = metadata[key] ?: DefaultContentMetadata.EMPTY
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {
            metadata[key] = (metadata[key] ?: DefaultContentMetadata.EMPTY).copyWithMutationsApplied(mutations)
        }
        override fun removeResource(key: String) {
            spans.remove(key)
            metadata.remove(key)
        }
        override fun getKeys(): Set<String> = spans.keys.toSet()
        override fun getUid(): Long = 0
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener) = getCachedSpans(key)
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCacheSpace(): Long = 0
        override fun startReadWrite(key: String, position: Long, length: Long) = error("not used")
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long) = error("not used")
        override fun startFile(key: String, position: Long, length: Long) = error("not used")
        override fun commitFile(file: File, length: Long) = error("not used")
        override fun releaseHoleSpan(holeSpan: CacheSpan) = error("not used")
        override fun removeSpan(span: CacheSpan) = error("not used")
        override fun isCached(key: String, position: Long, length: Long) = error("not used")
        override fun getCachedLength(key: String, position: Long, length: Long) = error("not used")
        override fun getCachedBytes(key: String, position: Long, length: Long) = error("not used")
    }
}
