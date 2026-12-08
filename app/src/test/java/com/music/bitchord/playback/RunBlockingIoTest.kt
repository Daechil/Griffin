package com.music.bitchord.playback

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class RunBlockingIoTest {

    @Test
    fun `returns value when suspending block succeeds`() {
        val result = runBlockingIo {
            delay(1)
            "ok"
        }
        assertEquals("ok", result)
    }

    @Test
    fun `converts TimeoutCancellationException to IOException preserving cause`() {
        try {
            runBlockingIo(timeoutMessage = "resolve timed out") {
                withTimeout(10L) {
                    delay(5_000L)
                }
            }
            fail("Expected IOException on timeout")
        } catch (e: IOException) {
            assertFalse(e is InterruptedIOException)
            assertEquals("resolve timed out", e.message)
            assertTrue(e.cause is TimeoutCancellationException)
        }
    }

    @Test
    fun `converts InterruptedException to InterruptedIOException and restores interrupt flag`() {
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val caught = AtomicReference<Throwable?>()
        val interruptedAfterCatch = AtomicBoolean(false)

        val worker = Thread {
            try {
                runBlockingIo(interruptedMessage = "loader interrupted") {
                    started.countDown()
                    delay(10_000L)
                }
            } catch (t: Throwable) {
                interruptedAfterCatch.set(Thread.currentThread().isInterrupted)
                Thread.interrupted() // clear before thread exit
                caught.set(t)
            } finally {
                finished.countDown()
            }
        }

        worker.start()
        assertTrue(started.await(5, TimeUnit.SECONDS))
        worker.interrupt()
        assertTrue(finished.await(5, TimeUnit.SECONDS))

        val error = caught.get()
        assertTrue("Expected InterruptedIOException but got $error", error is InterruptedIOException)
        assertEquals("loader interrupted", error?.message)
        assertTrue(error?.cause is InterruptedException)
        assertTrue("Interrupt flag must be restored", interruptedAfterCatch.get())
    }

    @Test
    fun `passes direct IOException through without wrapping`() {
        val original = IOException("upstream failure")
        try {
            runBlockingIo { throw original }
            fail("Expected original IOException")
        } catch (e: IOException) {
            assertSame(original, e)
        }
    }
}
