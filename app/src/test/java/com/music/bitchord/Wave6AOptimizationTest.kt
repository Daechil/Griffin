package com.music.bitchord

import android.content.SharedPreferences
import android.net.TestUri
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.LocalPlaylistStore
import com.music.bitchord.playback.ChunkedDataSource
import com.music.bitchord.playback.DynamicLruCacheEvictor
import com.music.bitchord.playback.RangeEndedEarlyException
import com.music.bitchord.playback.TransitionFilterProcessor
import com.music.bitchord.playback.audio.AudioBlock
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class Wave6AOptimizationTest {

    @After
    fun tearDown() {
        runBlocking { LocalPlaylistStore.flushForTest() }
        LocalPlaylistStore.initForTest(null)
    }

    @Test
    fun `localPlaylistStore safely parses missing, null, literal null, and blank optional fields`() {
        val raw = """
            [
              {
                "id": "sp_local_1",
                "title": "Mixed Fields",
                "songs": [
                  {
                    "videoId": "v1",
                    "title": "Missing Optionals",
                    "artist": "Artist 1"
                  },
                  {
                    "videoId": "v2",
                    "title": "Null And Blank Optionals",
                    "artist": "Artist 2",
                    "thumbnailUrl": "null",
                    "durationText": null,
                    "artistId": "   ",
                    "albumId": "",
                    "albumName": "null",
                    "isVideo": false
                  },
                  {
                    "videoId": "v3",
                    "title": "Populated Song",
                    "artist": "Artist 3",
                    "thumbnailUrl": "https://example.com/art.jpg",
                    "durationText": "3:45",
                    "artistId": "UC123",
                    "albumId": "MPREb_123",
                    "albumName": "Album 3",
                    "isVideo": true
                  }
                ]
              }
            ]
        """.trimIndent()

        val parsed = LocalPlaylistStore.parsePlaylists(raw)
        assertEquals(1, parsed.size)
        val playlist = parsed.single()
        assertEquals("sp_local_1", playlist.id)
        assertEquals("Mixed Fields", playlist.title)
        assertEquals(3, playlist.songs.size)

        val s1 = playlist.songs[0]
        assertEquals("v1", s1.videoId)
        assertNull(s1.thumbnailUrl)
        assertNull(s1.durationText)
        assertNull(s1.artistId)
        assertNull(s1.albumId)
        assertNull(s1.albumName)
        assertEquals(false, s1.isVideo)

        val s2 = playlist.songs[1]
        assertEquals("v2", s2.videoId)
        assertNull(s2.thumbnailUrl)
        assertNull(s2.durationText)
        assertNull(s2.artistId)
        assertNull(s2.albumId)
        assertNull(s2.albumName)
        assertEquals(false, s2.isVideo)

        val s3 = playlist.songs[2]
        assertEquals("v3", s3.videoId)
        assertEquals("https://example.com/art.jpg", s3.thumbnailUrl)
        assertEquals("3:45", s3.durationText)
        assertEquals("UC123", s3.artistId)
        assertEquals("MPREb_123", s3.albumId)
        assertEquals("Album 3", s3.albumName)
        assertEquals(true, s3.isVideo)

        val roundTripped = LocalPlaylistStore.parsePlaylists(LocalPlaylistStore.serializePlaylists(parsed))
        assertEquals(parsed, roundTripped)
    }

    @Test
    fun `localPlaylistStore concurrent updates preserve all entries and flush via IO writer`() {
        val prefs = FakeSharedPreferences()
        LocalPlaylistStore.initForTest(prefs)

        val threadCount = 8
        val perThread = 10
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threadCount)

        val workers = (0 until threadCount).map { workerIdx ->
            Thread {
                startGate.await()
                try {
                    repeat(perThread) { itemIdx ->
                        val label = "P-$workerIdx-$itemIdx"
                        LocalPlaylistStore.savePlaylist(
                            title = label,
                            songs = listOf(Song(videoId = "vid-$label", title = label, artist = "A", thumbnailUrl = null)),
                        )
                    }
                } finally {
                    doneGate.countDown()
                }
            }.also { it.start() }
        }
        startGate.countDown()
        assertTrue(doneGate.await(10, TimeUnit.SECONDS))
        workers.forEach { it.join(5_000) }

        runBlocking { LocalPlaylistStore.flushForTest() }

        val expectedCount = threadCount * perThread
        val inMemory = LocalPlaylistStore.playlists.value
        assertEquals(expectedCount, inMemory.size)
        assertEquals(expectedCount, inMemory.map { it.id }.toSet().size)

        val persistedJson = prefs.getString("playlists_json", null)
        assertNotNull(persistedJson)
        val persisted = LocalPlaylistStore.parsePlaylists(persistedJson!!)
        assertEquals(expectedCount, persisted.size)
        assertEquals(inMemory.map { it.title }.toSet(), persisted.map { it.title }.toSet())
    }

    @Test
    @OptIn(UnstableApi::class)
    fun `transitionFilterProcessor AtomicReference echo ring handoff never loses updates`() {
        val processor = TransitionFilterProcessor()
        processor.configure(sampleRate = 48_000, channelCount = 2)

        // Two controller updates before audio thread runs: larger pending ring must win.
        processor.setEcho(delaySeconds = 0.25f, send = 0.6f, dry = 0.8f)
        assertEquals(24_000, processor.pendingEchoRingCapacityForTest)
        processor.setEcho(delaySeconds = 0.50f, send = 0.6f, dry = 0.8f)
        assertEquals(48_000, processor.pendingEchoRingCapacityForTest)

        val block = AudioBlock(channelCount = 2, capacityFrames = 128)
        block.setFrameCount(128)
        processor.process(block)
        assertNull(processor.pendingEchoRingCapacityForTest)
        assertEquals(48_000, processor.echoRingCapacityForTest)

        // Concurrent handoff stress: controller grows echo delay up to 1.0s while audio thread processes.
        val done = AtomicBoolean(false)
        val audioThread = Thread {
            val audioBlock = AudioBlock(channelCount = 2, capacityFrames = 64)
            while (!done.get()) {
                audioBlock.clear()
                audioBlock.setFrameCount(64)
                processor.process(audioBlock)
            }
        }
        audioThread.start()
        try {
            for (step in 51..100) {
                processor.setEcho(delaySeconds = step / 100f, send = 0.5f, dry = 0.7f)
            }
        } finally {
            done.set(true)
            audioThread.join(5_000)
        }

        // One final audio pass must adopt the final 1.0s ring (96,000 samples) without loss.
        block.clear()
        block.setFrameCount(128)
        processor.process(block)
        assertNull(processor.pendingEchoRingCapacityForTest)
        assertEquals(96_000, processor.echoRingCapacityForTest)
    }

    @Test
    @OptIn(UnstableApi::class)
    fun `chunkedDataSource read with zero length returns early without opening upstream`() {
        val openCalls = AtomicInteger(0)
        val readCalls = AtomicInteger(0)
        val upstream = object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long {
                openCalls.incrementAndGet()
                return 1024L
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                readCalls.incrementAndGet()
                return length
            }

            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val source = ChunkedDataSource(upstream, chunkBytes = 1024L)
        assertEquals(0, source.read(ByteArray(16), 0, 0))
        assertEquals(0, openCalls.get())
        assertEquals(0, readCalls.get())

        // Even with remaining bytes and chunkRemaining == 0 (which would otherwise trigger openChunk),
        // read(length = 0) must return 0 immediately without touching upstream.open.
        val bytesRemainingField = ChunkedDataSource::class.java.getDeclaredField("bytesRemaining")
        bytesRemainingField.isAccessible = true
        bytesRemainingField.setLong(source, 4096L)

        assertEquals(0, source.read(ByteArray(16), 0, 0))
        assertEquals(0, openCalls.get())
        assertEquals(0, readCalls.get())
    }

    /** Serves [total] bytes by range, except that the ranges [empty] names (by opening order) end at once. */
    @OptIn(UnstableApi::class)
    private class RangedUpstream(private val total: Int, private val empty: (Int) -> Boolean) : DataSource {
        val opened = mutableListOf<Long>()
        private var left = 0L
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun open(dataSpec: DataSpec): Long {
            left = if (empty(opened.size)) 0L else minOf(dataSpec.length, total - dataSpec.position)
            opened += dataSpec.position
            return dataSpec.length
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (left == 0L) return C.RESULT_END_OF_INPUT
            return minOf(length.toLong(), left).toInt().also { left -= it }
        }

        override fun getUri(): Uri? = null
        override fun close() = Unit
    }

    @OptIn(UnstableApi::class)
    private fun readAll(source: ChunkedDataSource, total: Int): Int {
        val uri = TestUri("https://audio.test/song?clen=$total")
        source.open(DataSpec.Builder().setUri(uri).build())
        val buffer = ByteArray(64)
        var read = 0
        while (true) {
            val count = source.read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) return read
            read += count
        }
    }

    /** Laya #135: reported as the end, a cut stream played on in silence to the track's stated length. */
    @Test
    @OptIn(UnstableApi::class)
    fun `ranges that keep ending early are an error, not the end of the track`() {
        val upstream = RangedUpstream(total = 300) { it >= 1 }
        val cut = assertThrows(RangeEndedEarlyException::class.java) {
            readAll(ChunkedDataSource(upstream, chunkBytes = 100L), total = 300)
        }
        assertEquals(100L, cut.position)
        assertEquals(200L, cut.missing)
        assertEquals("the first range and three tries at the next", listOf(0L, 100L, 100L, 100L), upstream.opened)
    }

    @Test
    @OptIn(UnstableApi::class)
    fun `a track read to its last byte ends normally`() {
        val upstream = RangedUpstream(total = 250) { false }
        assertEquals(250, readAll(ChunkedDataSource(upstream, chunkBytes = 100L), total = 250))
    }

    @Test
    @OptIn(UnstableApi::class)
    fun `one empty range is asked for again and read on from`() {
        val upstream = RangedUpstream(total = 300) { it == 1 }
        assertEquals(300, readAll(ChunkedDataSource(upstream, chunkBytes = 100L), total = 300))
        assertEquals(listOf(0L, 100L, 100L, 200L), upstream.opened)
    }

    @Test
    @OptIn(UnstableApi::class)
    fun `dynamicLruCacheEvictor breaks eviction loop when removeSpan makes no progress`() {
        val evictor = DynamicLruCacheEvictor(
            maxBytes = 100L,
            headBytes = 0L,
            headBudgetBytes = 0L,
        )
        val removeAttempts = AtomicInteger(0)
        val stuckCache = Proxy.newProxyInstance(
            Cache::class.java.classLoader,
            arrayOf(Cache::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "removeSpan" -> {
                    // Deliberately do not call evictor.onSpanRemoved to simulate a stuck/locked span.
                    removeAttempts.incrementAndGet()
                    null
                }
                "getCacheSpace" -> 160L
                "toString" -> "StuckCache"
                "hashCode" -> 1
                "equals" -> false
                else -> defaultPrimitive(method.returnType)
            }
        } as Cache

        val span1 = CacheSpan("track-1", 0L, 80L, 1L, null)
        val span2 = CacheSpan("track-2", 0L, 80L, 2L, null)

        evictor.onSpanAdded(stuckCache, span1)
        assertEquals(0, removeAttempts.get())

        evictor.onSpanAdded(stuckCache, span2)
        assertEquals(1, removeAttempts.get())

        evictor.applyNow(stuckCache)
        assertEquals(2, removeAttempts.get())
    }

    @Test
    fun `localMediaRepository sha256 cache key is deterministic and unique across hashCode collisions`() {
        // "Aa" and "BB" have the exact same 32-bit Java String.hashCode().
        val uriA = "content://media/external/audio/media/Aa"
        val uriB = "content://media/external/audio/media/BB"
        assertEquals(uriA.hashCode(), uriB.hashCode())

        val keyA1 = LocalMediaRepository.embeddedArtCacheKey(uriA)
        val keyA2 = LocalMediaRepository.embeddedArtCacheKey(uriA)
        val keyB = LocalMediaRepository.embeddedArtCacheKey(uriB)

        assertEquals(keyA1, keyA2)
        assertEquals(32, keyA1.length)
        assertTrue(keyA1.matches(Regex("^[0-9a-f]{32}$")))
        assertNotEquals(keyA1, keyB)

        val tempDir = Files.createTempDirectory("wave6a-art-test").toFile()
        try {
            val artA = byteArrayOf(1, 2, 3, 4)
            val artB = byteArrayOf(5, 6, 7, 8)
            val fileUrlA = LocalMediaRepository.cachedEmbeddedArt(tempDir, uriA, artA)
            val fileUrlB = LocalMediaRepository.cachedEmbeddedArt(tempDir, uriB, artB)
            assertNotNull(fileUrlA)
            assertNotNull(fileUrlB)
            assertNotEquals(fileUrlA, fileUrlB)

            val fileA = File(fileUrlA!!.removePrefix("file://"))
            val fileB = File(fileUrlB!!.removePrefix("file://"))
            assertArrayEquals(artA, fileA.readBytes())
            assertArrayEquals(artB, fileB.readBytes())
            assertTrue(
                "No temporary files should remain after atomic publish",
                tempDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") },
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun defaultPrimitive(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Short.TYPE -> 0.toShort()
        Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        Character.TYPE -> '\u0000'
        else -> null
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val lock = Any()
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = synchronized(lock) { HashMap(data) }
        override fun getString(key: String?, defValue: String?): String? =
            synchronized(lock) { data[key] as? String ?: defValue }
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? =
            synchronized(lock) { data[key] as? Set<String> ?: defValues }
        override fun getInt(key: String?, defValue: Int): Int =
            synchronized(lock) { (data[key] as? Number)?.toInt() ?: defValue }
        override fun getLong(key: String?, defValue: Long): Long =
            synchronized(lock) { (data[key] as? Number)?.toLong() ?: defValue }
        override fun getFloat(key: String?, defValue: Float): Float =
            synchronized(lock) { (data[key] as? Number)?.toFloat() ?: defValue }
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            synchronized(lock) { data[key] as? Boolean ?: defValue }
        override fun contains(key: String?): Boolean = synchronized(lock) { data.containsKey(key) }
        override fun edit(): SharedPreferences.Editor = Editor(this)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private class Editor(private val prefs: FakeSharedPreferences) : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putStringSet(key: String?, values: Set<String>?): SharedPreferences.Editor {
                if (key != null) pending[key] = values
                return this
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) removed += key
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                return this
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                synchronized(prefs.lock) {
                    if (clearAll) prefs.data.clear()
                    removed.forEach(prefs.data::remove)
                    pending.forEach { (key, value) ->
                        if (value == null) prefs.data.remove(key) else prefs.data[key] = value
                    }
                }
            }
        }
    }
}
