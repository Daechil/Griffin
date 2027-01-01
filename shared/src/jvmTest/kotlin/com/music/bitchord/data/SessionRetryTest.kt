package com.music.bitchord.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals

/** KO: which refusals [YtMusicRepository.callWithSessionRetry] asks again after, against real HTTP answers. */
class SessionRetryTest {

    /** Requests made, and session refreshes, for a signed-in call answered with [code] and [body] throughout. */
    private fun attempts(code: Int, body: String): Pair<Int, Int> = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(4) { server.enqueue(MockResponse.Builder().code(code).body(body).build()) }
            val url = server.url("/youtubei/v1/search").toString()
            var refreshes = 0
            HttpClient(OkHttp) { expectSuccess = true }.use { client ->
                YtMusicRepository.callWithSessionRetry(
                    label = "search:test",
                    block = { client.get(url) },
                    hasCookie = { true },
                    refreshSession = { refreshes++ },
                )
            }
            server.requestCount to refreshes
        }
    }

    private val sorry = "<html><head><title>Sorry...</title></head><body>Our systems have detected unusual traffic " +
        "from your computer network. Error 403</body></html>"

    @Test
    fun `Google's block page is not asked again`() = assertEquals(1 to 0, attempts(403, sorry))

    @Test
    fun `too many requests is not asked again`() {
        assertEquals(1 to 0, attempts(429, sorry))
        assertEquals(1 to 0, attempts(429, """{"error":{"code":429,"message":"Request rejected"}}"""))
    }

    @Test
    fun `an expired sign-in is asked again once`() {
        assertEquals(2 to 1, attempts(401, """{"error":{"code":401,"status":"UNAUTHENTICATED"}}"""))
        assertEquals(2 to 1, attempts(403, """{"error":{"code":403,"status":"PERMISSION_DENIED"}}"""))
    }
}
