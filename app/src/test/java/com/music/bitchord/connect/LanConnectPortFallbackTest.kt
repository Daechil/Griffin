package com.music.bitchord.connect

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies [startLanConnectServer] falls back cleanly to an ephemeral port when
 * the preferred TCP port (e.g. 47231) is already occupied, with zero uncaught
 * exceptions — both through the synchronous [isTcpPortAvailable] pre-check and
 * under a simulated TOCTOU race where Ktor CIO itself hits [java.net.BindException].
 */
class LanConnectPortFallbackTest {

    @Test
    fun fallsBackToEphemeralPortWhenPreferredPortIsOccupied() = runBlocking {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            ServerSocket().use { blocker ->
                blocker.bind(InetSocketAddress("0.0.0.0", 0))
                val occupiedPort = blocker.localPort
                assertFalse(isTcpPortAvailable("0.0.0.0", occupiedPort))

                val failures = CopyOnWriteArrayList<Int>()
                val started = startLanConnectServer(
                    candidates = listOf(occupiedPort, 0),
                    host = "0.0.0.0",
                    onPortFailure = { port, _ -> failures += port },
                ) {}

                try {
                    assertNotNull("Expected fallback to ephemeral port", started)
                    assertNotEquals(occupiedPort, started!!.port)
                    assertTrue("Expected valid ephemeral port, got ${started.port}", started.port > 0)
                    assertTrue("Expected failure callback for occupied port", occupiedPort in failures)
                } finally {
                    started?.server?.stopSuspend(0, 500)
                }
            }
            assertEquals("No uncaught exceptions should escape", emptyList<Throwable>(), uncaught.toList())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    @Test
    fun fallsBackCleanlyUnderToctouBindRaceInsideCio() = runBlocking {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            ServerSocket().use { blocker ->
                blocker.bind(InetSocketAddress("0.0.0.0", 0))
                val occupiedPort = blocker.localPort

                val failures = CopyOnWriteArrayList<Int>()
                // Skip pre-check to force Ktor CIO itself to attempt binding the occupied port.
                val started = startLanConnectServer(
                    candidates = listOf(occupiedPort, 0),
                    host = "0.0.0.0",
                    probePort = { _, _ -> true },
                    onPortFailure = { port, _ -> failures += port },
                ) {}

                try {
                    assertNotNull("Expected fallback to ephemeral port after CIO bind race", started)
                    assertNotEquals(occupiedPort, started!!.port)
                    assertTrue("Expected valid ephemeral port, got ${started.port}", started.port > 0)
                    assertTrue("Expected failure callback for occupied port", occupiedPort in failures)
                } finally {
                    started?.server?.stopSuspend(0, 500)
                }
            }
            assertEquals("No uncaught exceptions should escape CIO bind race", emptyList<Throwable>(), uncaught.toList())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }
}
