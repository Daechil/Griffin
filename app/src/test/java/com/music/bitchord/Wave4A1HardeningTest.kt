package com.music.bitchord

import com.music.bitchord.data.Http
import com.music.bitchord.data.backup.DeviceManifest
import com.music.bitchord.data.backup.DriveApi
import com.music.bitchord.data.backup.ReplaySync
import com.music.bitchord.data.innertube.potoken.PoTokenWebView
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.scrobbling.PendingScrobble
import com.music.bitchord.data.scrobbling.ScrobbleDelivery
import com.music.bitchord.data.scrobbling.ScrobbleOutbox
import com.music.bitchord.data.scrobbling.ScrobbleProvider
import com.music.bitchord.data.scrobbling.ScrobbleStore
import com.music.bitchord.data.stats.Backup
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.data.stats.StoredBucket
import com.music.bitchord.data.stats.TrackEntry
import com.music.bitchord.data.webdav.WebDavClient
import com.music.bitchord.data.webdav.WebDavUploads
import com.music.bitchord.download.TranslateAhead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer
import okio.ForwardingSink
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.time.YearMonth
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext

class Wave4A1HardeningTest {

    // ── WebDavUploads & WebDavClient ─────────────────────────────────────────

    private class TrackingInputStream(data: ByteArray) : ByteArrayInputStream(data) {
        val closed = AtomicBoolean(false)
        override fun close() {
            closed.set(true)
            super.close()
        }
    }

    @Test
    fun `webDav directSendable discard always closes underlying stream`() {
        val stream = TrackingInputStream("audio-bytes".toByteArray())
        val sendable = WebDavUploads.directSendable(WebDavUploads.UploadSource(stream, 11L))

        assertFalse(stream.closed.get())
        sendable.discard()
        assertTrue(stream.closed.get())
    }

    @Test
    fun `webDav stageToTempFile deletes temp file and closes stream when embed throws`() {
        val cacheDir = Files.createTempDirectory("webdav-stage-err").toFile()
        try {
            val stream = TrackingInputStream("sample-audio-payload".toByteArray())
            val source = WebDavUploads.UploadSource(stream, 20L)
            var createdTmp: File? = null

            val staged = WebDavUploads.stageToTempFile(cacheDir, source) { tmp ->
                createdTmp = tmp
                assertTrue(tmp.exists())
                throw IOException("tag embed failed")
            }

            assertNull(staged)
            assertTrue(stream.closed.get())
            assertTrue("temp file should have been created before embed threw", createdTmp != null)
            assertFalse("temp file must be deleted on embed failure", createdTmp!!.exists())
            assertEquals(0, cacheDir.listFiles()?.size ?: 0)
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `webDav stageToTempFile propagates cancellation and cleans up temp file`() {
        val cacheDir = Files.createTempDirectory("webdav-stage-cancel").toFile()
        try {
            val stream = TrackingInputStream("sample-audio-payload".toByteArray())
            val source = WebDavUploads.UploadSource(stream, 20L)
            var createdTmp: File? = null

            try {
                WebDavUploads.stageToTempFile(cacheDir, source) { tmp ->
                    createdTmp = tmp
                    throw CancellationException("cancelled during embed")
                }
                fail("Expected CancellationException to propagate")
            } catch (_: CancellationException) {
                // expected
            }

            assertTrue(stream.closed.get())
            assertFalse(createdTmp!!.exists())
            assertEquals(0, cacheDir.listFiles()?.size ?: 0)
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `webDav progressThrottle throttles by 100ms or 1 percent and emits completion immediately`() {
        val throttle = WebDavUploads.ProgressThrottle(minIntervalMs = 100L, minDelta = 0.01f)

        // First progress always emits.
        assertTrue(throttle.shouldEmit(0.001f, nowMs = 1_000L))
        // Tiny delta within 100ms is suppressed.
        assertFalse(throttle.shouldEmit(0.005f, nowMs = 1_050L))
        // >= 1% delta emits even within 100ms.
        assertTrue(throttle.shouldEmit(0.012f, nowMs = 1_060L))
        // < 1% delta after >= 100ms emits.
        assertTrue(throttle.shouldEmit(0.015f, nowMs = 1_160L))
        // Near completion suppressed if within 100ms and < 1% delta.
        assertTrue(throttle.shouldEmit(0.995f, nowMs = 1_170L))
        assertFalse(throttle.shouldEmit(0.999f, nowMs = 1_180L))
        // Exact completion (1.0f) always emits immediately.
        assertTrue(throttle.shouldEmit(1.0f, nowMs = 1_185L))
    }

    @Test
    fun `webDav StreamBody writes 64KB chunks and flushes only once at end`() {
        val payload = ByteArray(200 * 1024) { (it % 251).toByte() }
        val sinkBuffer = Buffer()
        var flushCalls = 0
        val countingSink = object : ForwardingSink(sinkBuffer) {
            override fun flush() {
                flushCalls++
                super.flush()
            }
        }
        val buffered = countingSink.buffer()
        val progressUpdates = mutableListOf<Long>()

        val body = WebDavClient.StreamBody(
            stream = ByteArrayInputStream(payload),
            length = payload.size.toLong(),
            mime = "audio/mpeg".toMediaType(),
            onProgress = { progressUpdates += it },
        )
        body.writeTo(buffered)

        assertEquals(payload.size.toLong(), sinkBuffer.size)
        assertTrue(payload.contentEquals(sinkBuffer.readByteArray()))
        assertEquals("StreamBody should flush once at completion, not per 8KB chunk", 1, flushCalls)
        // 200KB / 64KB = 4 reads (64K, 64K, 64K, 8K)
        assertTrue("Expected <= 4 chunk progress callbacks, got ${progressUpdates.size}", progressUpdates.size <= 4)
        assertEquals(payload.size.toLong(), progressUpdates.last())
    }

    @Test
    fun `webDav parseMultistatus reuses hardened xml factory across calls and rejects doctype`() {
        val validXml = """<?xml version="1.0" encoding="utf-8"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>/music/track.mp3</d:href>
    <d:propstat><d:prop><d:displayname>track.mp3</d:displayname></d:prop></d:propstat>
  </d:response>
</d:multistatus>"""
        val xxeXml = """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
<d:multistatus xmlns:d="DAV:">
  <d:response><d:href>/music/&xxe;.mp3</d:href></d:response>
</d:multistatus>"""

        repeat(3) {
            val entries = WebDavClient.parseMultistatus(validXml, "https://dav.example.com/music")
            assertEquals(1, entries.size)
            assertEquals("track.mp3", entries.single().displayName)
        }
        assertTrue(WebDavClient.parseMultistatus(xxeXml, "https://dav.example.com/music").isEmpty())
    }

    // ── ListeningStats ───────────────────────────────────────────────────────

    @Test
    fun `listeningStats flushAndAwait joins an already-started flush`() = runBlocking {
        val dir = Files.createTempDirectory("listening-stats-flush").toFile()
        try {
            ListeningStats.initDirectoryForTest(dir)
            val song = Song(videoId = "vid-1", title = "Song One", artist = "Artist One", thumbnailUrl = null)
            ListeningStats.record(song, playedMs = 15_000L, countsAsPlay = true)

            // Trigger fire-and-forget flush, then immediately await completion.
            ListeningStats.flush()
            ListeningStats.flushAndAwait()

            val exported = ListeningStats.exportAll()
            assertEquals(1, exported.size)
            val track = exported.single().tracks.single { it.id == "vid-1" }
            assertEquals(15_000L, track.ms)
            assertEquals(1, track.plays)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `listeningStats record before hydration preserves existing on-disk month`() = runBlocking {
        val dir = Files.createTempDirectory("listening-stats-hydrate").toFile()
        try {
            val currentMonth = YearMonth.now().toString()
            val existing = StoredBucket(
                month = currentMonth,
                tracks = listOf(
                    TrackEntry(id = "vid-1", title = "Song One", artist = "Artist One", ms = 20_000L, plays = 2),
                ),
            )
            File(dir, "$currentMonth.json").writeText(
                Json { encodeDefaults = true }.encodeToString(StoredBucket.serializer(), existing),
            )

            ListeningStats.initDirectoryForTest(dir)
            val song = Song(videoId = "vid-1", title = "Song One", artist = "Artist One", thumbnailUrl = null)
            ListeningStats.record(song, playedMs = 5_000L, countsAsPlay = true)
            ListeningStats.flush()
            ListeningStats.flushAndAwait()

            val exported = ListeningStats.exportAll()
            val track = exported.single { it.month == currentMonth }.tracks.single { it.id == "vid-1" }
            assertEquals(25_000L, track.ms)
            assertEquals(3, track.plays)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ── ScrobbleOutbox ───────────────────────────────────────────────────────

    private class MemoryScrobbleStore(var payload: String? = null) : ScrobbleStore {
        var writes = 0
        override fun read(): String? = payload
        override fun write(text: String) {
            payload = text
            writes++
        }
    }

    private fun pendingScrobble(track: String, ts: Long) = PendingScrobble(
        provider = ScrobbleProvider.LASTFM,
        account = "lastfm:tester",
        artist = "Artist",
        track = track,
        timestampSeconds = ts,
        listenedAtSeconds = ts,
    )

    @Test
    fun `scrobbleOutbox drain persists already-sent items even when cancelled midway`() = runTest {
        val store = MemoryScrobbleStore()
        val outbox = ScrobbleOutbox(store = store, clock = { 1_000L }, jitter = { 0L })
        outbox.enqueue(pendingScrobble("First", 100L))
        outbox.enqueue(pendingScrobble("Second", 200L))
        outbox.enqueue(pendingScrobble("Third", 300L))

        try {
            outbox.drain(setOf("lastfm:tester")) { item ->
                if (item.track == "Third") {
                    throw CancellationException("drain cancelled on 3rd item")
                }
                ScrobbleDelivery.Sent
            }
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }

        // Reopen from persisted store: First & Second must already be gone, Third must stay.
        val reopened = ScrobbleOutbox(store = store, clock = { 1_000L }, jitter = { 0L })
        assertEquals(listOf("Third"), reopened.snapshot().map { it.track })
    }

    @Test
    fun `scrobbleOutbox drain cancelled before any state change skips redundant write`() = runTest {
        val store = MemoryScrobbleStore()
        val outbox = ScrobbleOutbox(store = store, clock = { 1_000L }, jitter = { 0L })
        outbox.enqueue(pendingScrobble("Only", 100L))
        val writesBeforeDrain = store.writes

        try {
            outbox.drain(setOf("lastfm:tester")) {
                throw CancellationException("cancelled immediately")
            }
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }

        assertEquals(writesBeforeDrain, store.writes)
        assertEquals(1, ScrobbleOutbox(store = store).pendingCount())
    }

    // ── ReplaySync & Backup ──────────────────────────────────────────────────

    private fun driveFile(
        id: String,
        name: String,
        kind: String,
        deviceId: String,
        month: String? = null,
        sizeBytes: Long = 100L,
    ) = DriveApi.DriveFile(
        id = id,
        name = name,
        md5 = "md5-$id",
        modifiedAt = "2026-12-08T00:00:00Z",
        sizeBytes = sizeBytes,
        properties = buildMap {
            put("kind", kind)
            put("deviceId", deviceId)
            if (month != null) put("month", month)
        },
    )

    @Test
    fun `replaySync resolveOwnManifest separates missing and 404 from network or parse errors`() = runTest {
        val manifestFile = driveFile("m1", "device-d1.json.gz", "device", "d1")
        val manifest = DeviceManifest(deviceId = "d1", name = "Phone", ownerInstall = "i1", updatedAt = 42L)

        assertEquals(
            ReplaySync.ManifestLookup.Missing,
            ReplaySync.resolveOwnManifest(null) { manifest },
        )
        assertEquals(
            ReplaySync.ManifestLookup.Missing,
            ReplaySync.resolveOwnManifest(manifestFile) { throw DriveApi.DriveError(404, "Not found") },
        )
        assertEquals(
            ReplaySync.ManifestLookup.Found(manifest),
            ReplaySync.resolveOwnManifest(manifestFile) { manifest },
        )

        val transient = ReplaySync.resolveOwnManifest(manifestFile) { throw IOException("timeout") }
        assertTrue(transient is ReplaySync.ManifestLookup.Failed)
        assertTrue((transient as ReplaySync.ManifestLookup.Failed).cause is IOException)

        val unauth = ReplaySync.resolveOwnManifest(manifestFile) { throw DriveApi.Unauthorized() }
        assertTrue(unauth is ReplaySync.ManifestLookup.Failed)
        assertTrue((unauth as ReplaySync.ManifestLookup.Failed).cause is DriveApi.Unauthorized)

        val http500 = ReplaySync.resolveOwnManifest(manifestFile) { throw DriveApi.DriveError(500, "Server error") }
        assertTrue(http500 is ReplaySync.ManifestLookup.Failed)

        try {
            ReplaySync.resolveOwnManifest(manifestFile) { throw CancellationException("cancelled") }
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun `replaySync Listing withDeviceUpdate updates own device without re-listing Drive`() {
        val peerManifest = driveFile("pm", "device-peer.json.gz", "device", "peer")
        val peerMonth = driveFile("pm1", "replay-peer-2026-11.json.gz", "replay", "peer", "2026-11")
        val oldOwnMonth = driveFile("om0", "replay-me-2026-10.json.gz", "replay", "me", "2026-10")
        val initial = ReplaySync.Listing(listOf(peerManifest, peerMonth, oldOwnMonth))

        val newOwnManifest = driveFile("om", "device-me.json.gz", "device", "me")
        val newOwnMonth = driveFile("om1", "replay-me-2026-12.json.gz", "replay", "me", "2026-12")
        val updated = initial.withDeviceUpdate(
            deviceId = "me",
            manifestFile = newOwnManifest,
            uploadedMonths = mapOf("2026-12" to newOwnMonth),
            deletedMonths = listOf("2026-10"),
        )

        assertEquals(newOwnManifest, updated.manifests["me"])
        assertEquals(peerManifest, updated.manifests["peer"])
        assertEquals(setOf("2026-12"), updated.months["me"]?.keys)
        assertEquals(setOf("2026-11"), updated.months["peer"]?.keys)
    }

    @Test
    fun `replaySync mapBoundedParallel limits concurrent downloads to 4`() = runBlocking {
        val inFlight = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val items = (1..16).toList()

        val results = ReplaySync.mapBoundedParallel(items) { value ->
            withContext(Dispatchers.IO) {
                val now = inFlight.incrementAndGet()
                peak.accumulateAndGet(now, ::maxOf)
                try {
                    delay(20L)
                    value * 10
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }

        assertEquals(items.map { it * 10 }, results)
        assertTrue("Peak concurrency must be <= 4, was ${peak.get()}", peak.get() <= 4)
        assertTrue("Expected parallel execution (> 1), was ${peak.get()}", peak.get() > 1)
    }

    @Test
    fun `backup readFrom propagates CancellationException instead of misreporting corrupt file`() = runBlocking {
        val cancellingStream = object : InputStream() {
            override fun read(): Int {
                throw CancellationException("backup import cancelled")
            }
        }

        try {
            Backup.readFrom(cancellingStream)
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
    }

    // ── TranslateAhead CoalescingDiskWriter ──────────────────────────────────

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `translateAhead CoalescingDiskWriter debounces and coalesces rapid updates`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val writerScope = CoroutineScope(dispatcher + SupervisorJob())
        val written = Collections.synchronizedList(mutableListOf<Int>())
        val writer = TranslateAhead.CoalescingDiskWriter<Int>(
            scope = writerScope,
            debounceMs = 150L,
            ioDispatcher = dispatcher,
            write = { value -> written += value },
        )
        try {
            for (i in 1..20) {
                writer.schedule(i)
            }
            // Before debounce window elapses, nothing has been written synchronously.
            advanceTimeBy(100L)
            assertTrue(written.isEmpty())

            // After debounce window, all 20 rapid updates coalesce into one write of the latest state.
            advanceUntilIdle()
            assertEquals(listOf(20), written)
        } finally {
            writerScope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `translateAhead CoalescingDiskWriter flush writes pending snapshot immediately`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val writerScope = CoroutineScope(dispatcher + SupervisorJob())
        val written = Collections.synchronizedList(mutableListOf<String>())
        val writer = TranslateAhead.CoalescingDiskWriter<String>(
            scope = writerScope,
            debounceMs = 5_000L,
            ioDispatcher = dispatcher,
            write = { value -> written += value },
        )
        try {
            writer.schedule("v1")
            writer.schedule("v2")
            writer.flush()

            assertEquals(listOf("v2"), written)
            advanceUntilIdle()
            assertEquals(listOf("v2"), written)
        } finally {
            writerScope.cancel()
        }
    }

    // ── PoTokenWebView ───────────────────────────────────────────────────────

    @Test
    fun `poTokenWebView uses Http transportClient without ambient WebDAV auth`() {
        assertSame(Http.transportClient, PoTokenWebView.httpClient)
        assertNotSame(Http.client, PoTokenWebView.httpClient)
    }

    @Test
    fun `poTokenWebView ContinuationRegistry removes entry immediately when coroutine cancels`() = runTest {
        val registry = PoTokenWebView.ContinuationRegistry<String>()
        val registered = CompletableDeferred<Unit>()

        val job = launch {
            suspendCancellableCoroutine<String> { cont ->
                registry.registerCancellable("video#1", cont)
                registered.complete(Unit)
            }
        }

        registered.await()
        assertEquals(1, registry.size())

        job.cancel()
        job.join()

        assertEquals(0, registry.size())
        assertNull(registry.pop("video#1"))
    }

    @Test
    fun `poTokenWebView ContinuationRegistry popAll is atomic under concurrent adds`() = runBlocking {
        val registry = PoTokenWebView.ContinuationRegistry<String>()
        val poppedKeys = Collections.synchronizedSet(HashSet<String>())
        val total = 500
        val dummy = object : Continuation<String> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<String>) = Unit
        }

        val jobs = (0 until 4).map { worker ->
            async(Dispatchers.Default) {
                for (i in 0 until total) {
                    val key = "w$worker#$i"
                    registry.put(key, dummy)
                    if (i % 10 == 0) {
                        poppedKeys.addAll(registry.popAll().keys)
                    }
                }
            }
        }
        jobs.awaitAll()
        poppedKeys.addAll(registry.popAll().keys)

        assertEquals(0, registry.size())
        assertEquals(4 * total, poppedKeys.size)
    }
}
