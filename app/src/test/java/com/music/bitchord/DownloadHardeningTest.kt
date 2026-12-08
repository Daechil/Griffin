package com.music.bitchord

import com.music.bitchord.data.ProgressThrottle
import com.music.bitchord.data.webdav.WebDavAuth
import com.music.bitchord.download.DownloadStore
import com.music.bitchord.download.Downloader
import com.music.bitchord.download.MediaTagger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory

class DownloadHardeningTest {

    // ---- ProgressThrottle --------------------------------------------------

    @Test
    fun `progress throttle emits on 100ms elapsed, 1 percent delta, or completion`() {
        var now = 1_000L
        val throttle = ProgressThrottle(minIntervalMs = 100L, minDelta = 0.01f, nowMs = { now })

        // First call always emits.
        assertTrue(throttle.shouldEmit(0f))

        // Rapid sub-1% updates within 100ms are suppressed.
        now = 1_020L
        assertFalse(throttle.shouldEmit(0.004f))
        now = 1_050L
        assertFalse(throttle.shouldEmit(0.009f))

        // >= 1% delta emits even before 100ms.
        now = 1_060L
        assertTrue(throttle.shouldEmit(0.01f))

        // Tiny delta emits once 100ms have elapsed.
        now = 1_159L
        assertFalse(throttle.shouldEmit(0.012f))
        now = 1_160L
        assertTrue(throttle.shouldEmit(0.012f))

        // Completion (1.0f) emits immediately regardless of interval or delta.
        now = 1_161L
        assertTrue(throttle.shouldEmit(0.995f))
        now = 1_162L
        assertTrue(throttle.shouldEmit(1.0f))

        // Repeated 1.0f within 100ms does not spam unless forced.
        now = 1_163L
        assertFalse(throttle.shouldEmit(1.0f))
        assertTrue(throttle.shouldEmit(1.0f, force = true))
    }

    // ---- MediaTagger safe replacement & cover bounds -----------------------

    @Test
    fun `replaceFileAtomically swaps contents and removes source temp file`() {
        val dir = createTempDirectory("tagger-replace").toFile().also(File::deleteOnExit)
        val target = File(dir, "song.flac").apply { writeBytes("original-audio".toByteArray()) }
        val sourceDir = createTempDirectory("tagger-src").toFile().also(File::deleteOnExit)
        val source = File(sourceDir, "tagged.flac").apply { writeBytes("tagged-audio-v2".toByteArray()) }

        MediaTagger.replaceFileAtomically(target, source)

        assertArrayEquals("tagged-audio-v2".toByteArray(), target.readBytes())
        assertFalse("source temp file should be consumed", source.exists())
    }

    @Test
    fun `replaceFileAtomically preserves original target when source read fails`() {
        val dir = createTempDirectory("tagger-fail").toFile().also(File::deleteOnExit)
        val original = "intact-original-audio".toByteArray()
        val target = File(dir, "song.flac").apply { writeBytes(original) }
        val missingSource = File(dir, "does-not-exist.flac")

        val threw = runCatching { MediaTagger.replaceFileAtomically(target, missingSource) }.isFailure

        assertTrue("missing source should fail", threw)
        assertArrayEquals("original target must stay intact on failure", original, target.readBytes())
    }

    @Test
    fun `cover readBounded enforces byte ceiling and computeInSampleSize scales powers of two`() {
        val exact = ByteArray(1024) { 7 }
        assertArrayEquals(exact, MediaTagger.readBounded(ByteArrayInputStream(exact), 1024))
        assertNull(MediaTagger.readBounded(ByteArrayInputStream(ByteArray(1025)), 1024))
        assertNull(MediaTagger.readBounded(ByteArrayInputStream(ByteArray(0)), 1024))

        assertEquals(1, MediaTagger.computeInSampleSize(800, 800, 1000))
        assertEquals(1, MediaTagger.computeInSampleSize(1500, 1000, 1000))
        assertEquals(2, MediaTagger.computeInSampleSize(2000, 2000, 1000))
        assertEquals(4, MediaTagger.computeInSampleSize(4000, 3000, 1000))
    }

    // ---- DownloadStore lock-free I/O reservation ---------------------------

    @Test
    fun `reserveNameAndRun releases reservation on failure and allows concurrent reservations during IO`() {
        val base = "ConcurrentTest-${System.nanoTime()}.flac"

        // Failure inside allocation releases the reservation so the next caller gets the base name.
        val failed = runCatching {
            DownloadStore.reserveNameAndRun<Unit>(
                baseName = base,
                exists = { false },
                onReserved = { _, _ -> error("simulated MediaStore failure") },
            )
        }.isFailure
        assertTrue(failed)

        val enteredIo = CountDownLatch(1)
        val finishIo = CountDownLatch(1)
        val secondName = AtomicReference<String?>(null)
        val firstRelease = AtomicReference<(() -> Unit)?>(null)
        val secondRelease = AtomicReference<(() -> Unit)?>(null)

        val worker1 = Thread {
            DownloadStore.reserveNameAndRun(
                baseName = base,
                exists = { false },
                onReserved = { candidate, release ->
                    firstRelease.set(release)
                    enteredIo.countDown()
                    assertTrue(finishIo.await(5, TimeUnit.SECONDS))
                    candidate
                },
            )
        }
        worker1.start()
        assertTrue("worker1 should enter IO outside nameLock", enteredIo.await(5, TimeUnit.SECONDS))

        // While worker1 is blocked in IO, another thread must be able to reserve a distinct name without blocking.
        val gotSecond = DownloadStore.reserveNameAndRun(
            baseName = base,
            exists = { false },
            onReserved = { candidate, release ->
                secondRelease.set(release)
                secondName.set(candidate)
                candidate
            },
        )
        assertTrue("second caller should receive a distinct suffixed name", gotSecond != base)
        assertEquals(gotSecond, secondName.get())

        finishIo.countDown()
        worker1.join(5_000)
        firstRelease.get()?.invoke()
        secondRelease.get()?.invoke()

        // After both release, the base name is available again.
        val reused = DownloadStore.reserveNameAndRun(
            baseName = base,
            exists = { false },
            onReserved = { candidate, release ->
                release()
                candidate
            },
        )
        assertEquals(base, reused)
    }

    // ---- Downloader transportClient & cancellability -----------------------

    @Test
    fun `downloader fetchDirect and probe use transportClient without WebDAV credentials`() = runBlocking {
        val server = MockWebServer().apply { start() }
        val prevHost = WebDavAuth.host
        val prevHeader = WebDavAuth.authHeader
        WebDavAuth.update(server.url("/").host, "Basic c2VjcmV0OnBhc3M=")
        try {
            val flacBytes = "fLaC".toByteArray() + ByteArray(64) { 1 }
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .addHeader("Content-Range", "bytes 0-${flacBytes.size - 1}/${flacBytes.size}")
                    .setBody(okio.Buffer().write(flacBytes)),
            )
            val probed = Downloader.probe(server.url("/track.flac").toString(), emptyMap())
            assertNotNull(probed)
            assertNull(
                "probe must not send WebDAV Authorization header",
                server.takeRequest(2, TimeUnit.SECONDS)?.getHeader("Authorization"),
            )

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Length", flacBytes.size.toString())
                    .setBody(okio.Buffer().write(flacBytes)),
            )
            val sink = ByteArrayOutputStream()
            val written = Downloader.fetchDirect(
                url = server.url("/track.flac").toString(),
                headers = emptyMap(),
                sink = sink,
                onProgress = { _, _ -> },
            )
            assertEquals(flacBytes.size.toLong(), written)
            assertNull(
                "fetchDirect must not send WebDAV Authorization header",
                server.takeRequest(2, TimeUnit.SECONDS)?.getHeader("Authorization"),
            )
        } finally {
            WebDavAuth.update(prevHost, prevHeader)
            server.shutdown()
        }
    }

    @Test
    fun `downloader fetchDirect cancels promptly when coroutine is cancelled`() = runBlocking {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeadersDelay(10, TimeUnit.SECONDS)
                    .setBody("delayed"),
            )
            var caughtCancellation = false
            val job = launch(Dispatchers.IO) {
                try {
                    Downloader.fetchDirect(
                        url = server.url("/slow").toString(),
                        headers = emptyMap(),
                        sink = ByteArrayOutputStream(),
                        onProgress = { _, _ -> },
                    )
                } catch (e: CancellationException) {
                    caughtCancellation = true
                    throw e
                }
            }
            delay(150)
            val cancelStart = System.nanoTime()
            job.cancel()
            job.join()
            val elapsedMs = (System.nanoTime() - cancelStart) / 1_000_000L
            assertTrue("fetchDirect should rethrow CancellationException", caughtCancellation)
            assertTrue("cancel should complete promptly instead of waiting 10s (took ${elapsedMs}ms)", elapsedMs < 2_000L)
        } finally {
            server.shutdown()
        }
    }
}
