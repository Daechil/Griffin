package com.my.kizzy.gateway

import com.my.kizzy.gateway.entities.presence.Activity
import com.my.kizzy.gateway.entities.presence.Presence
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiscordGatewayAuthAndReplayTest {

    private lateinit var server: MockWebServer

    @BeforeTest
    fun start() {
        server = MockWebServer()
        server.start()
    }

    @AfterTest
    fun stop() = server.shutdown()

    private fun wsUrl() = server.url("/?v=9&encoding=json").toString().replace("http", "ws")

    @Test
    fun close4004StopsReconnectingFiresAuthFailedAndNewSocketConnectsNormally(): Unit = runBlocking {
        val connections = AtomicInteger(0)
        val authFailedCount = AtomicInteger(0)
        val authFailedSignal = CompletableDeferred<Unit>()

        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    connections.incrementAndGet()
                    webSocket.send("""{"op":10,"d":{"heartbeat_interval":41250}}""")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.contains("\"op\":2,")) {
                        webSocket.close(4004, "Authentication failed.")
                    }
                }
            }),
        )

        val rejected = DiscordWebSocket(
            token = "revoked-token",
            gatewayUrl = wsUrl(),
            onAuthFailed = {
                authFailedCount.incrementAndGet()
                authFailedSignal.complete(Unit)
            },
        )
        try {
            rejected.connect()
            withTimeout(10_000) { authFailedSignal.await() }
            // Give the reconnect loop plenty of room (> 1s initial backoff) to prove it stopped.
            Thread.sleep(1_600)
            assertEquals(1, connections.get())
            assertEquals(1, authFailedCount.get())
            assertFalse(rejected.isWebSocketConnected())
        } finally {
            rejected.close()
        }

        // A fresh sign-in creates a new socket that connects and publishes normally.
        val published = CompletableDeferred<String>()
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"op":10,"d":{"heartbeat_interval":41250}}""")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    when {
                        text.contains("\"op\":1,") -> webSocket.send("""{"op":11}""")
                        text.contains("\"op\":2,") -> webSocket.send(
                            """{"op":0,"t":"READY","s":1,"d":{"session_id":"s2","resume_gateway_url":"ws://${server.hostName}:${server.port}"}}""",
                        )
                        text.contains("\"op\":3,") -> published.complete(text)
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null)
                }
            }),
        )
        val fresh = DiscordWebSocket(
            token = "fresh-token",
            gatewayUrl = wsUrl(),
            onAuthFailed = { authFailedCount.incrementAndGet() },
        )
        try {
            val presence = Presence(activities = listOf(Activity(name = "Griffin", details = "Fresh Song")))
            withTimeout(10_000) { fresh.sendActivity(presence) }
            val frame = withTimeout(5_000) { published.await() }
            assertTrue(frame.contains("Fresh Song"))
            assertEquals(1, authFailedCount.get())
        } finally {
            fresh.close()
        }
    }

    @Test
    fun non4004CloseReconnectsWithoutTriggeringAuthFailed(): Unit = runBlocking {
        val connections = AtomicInteger(0)
        val authFailedCount = AtomicInteger(0)
        val secondConnected = CompletableDeferred<Unit>()

        // 1st connection closes with 4000 (transient unknown error)
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    connections.incrementAndGet()
                    webSocket.send("""{"op":10,"d":{"heartbeat_interval":41250}}""")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.contains("\"op\":2,")) {
                        webSocket.close(4000, "Unknown error")
                    }
                }
            }),
        )
        // 2nd connection succeeds
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    connections.incrementAndGet()
                    secondConnected.complete(Unit)
                    webSocket.send("""{"op":10,"d":{"heartbeat_interval":41250}}""")
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null)
                }
            }),
        )

        val socket = DiscordWebSocket(
            token = "valid-token",
            gatewayUrl = wsUrl(),
            onAuthFailed = { authFailedCount.incrementAndGet() },
        )
        try {
            socket.connect()
            withTimeout(10_000) { secondConnected.await() }
            assertEquals(2, connections.get())
            assertEquals(0, authFailedCount.get())
        } finally {
            socket.close()
        }
    }

    @Test
    fun replayAfterReadyNeverOverwritesNewerPresenceWithOlderSong(): Unit = runBlocking {
        val sentPayloads = Collections.synchronizedList(mutableListOf<String>())
        val firstReady = CompletableDeferred<Unit>()
        val secondReady = CompletableDeferred<Unit>()
        var connIndex = 0

        fun listener() = object : WebSocketListener() {
            val idx = ++connIndex
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""{"op":10,"d":{"heartbeat_interval":41250}}""")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                when {
                    text.contains("\"op\":1,") -> webSocket.send("""{"op":11}""")
                    text.contains("\"op\":2,") -> {
                        webSocket.send(
                            """{"op":0,"t":"READY","s":1,"d":{"session_id":"s$idx","resume_gateway_url":"ws://${server.hostName}:${server.port}"}}""",
                        )
                        if (idx == 1) firstReady.complete(Unit) else secondReady.complete(Unit)
                    }
                    text.contains("\"op\":6,") -> {
                        webSocket.send("""{"op":0,"t":"RESUMED","s":2,"d":{}}""")
                        secondReady.complete(Unit)
                    }
                    text.contains("\"op\":3,") -> {
                        sentPayloads.add(text)
                        if (idx == 1 && text.contains("Old Song")) {
                            // Force a gateway reconnect (op 7) after the first song is sent.
                            webSocket.send("""{"op":7}""")
                        }
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }
        }

        server.enqueue(MockResponse().withWebSocketUpgrade(listener()))
        server.enqueue(MockResponse().withWebSocketUpgrade(listener()))

        val socket = DiscordWebSocket(token = "token", gatewayUrl = wsUrl())
        try {
            val oldSong = Presence(activities = listOf(Activity(name = "Griffin", details = "Old Song")))
            val newSong = Presence(activities = listOf(Activity(name = "Griffin", details = "New Song")))

            withTimeout(10_000) { socket.sendActivity(oldSong) }
            withTimeout(10_000) { firstReady.await() }
            // Wait for reconnect READY, then immediately push New Song so it races with READY replay.
            withTimeout(10_000) { secondReady.await() }
            withTimeout(10_000) { socket.sendActivity(newSong) }
            Thread.sleep(600)

            assertTrue(sentPayloads.isNotEmpty())
            assertTrue(
                sentPayloads.last().contains("New Song"),
                "Final presence must be New Song, never overwritten by Old Song: $sentPayloads",
            )
        } finally {
            socket.close()
        }
    }
}
