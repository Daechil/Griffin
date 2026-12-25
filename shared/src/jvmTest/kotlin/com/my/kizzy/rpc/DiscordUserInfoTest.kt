package com.my.kizzy.rpc

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** KO: only a 401 says the token is bad; anything else says nothing about it. */
class DiscordUserInfoTest {

    private val token = "fixture-token"

    private suspend fun ask(client: HttpClient, url: String) =
        KizzyRPC.getUserInfo(client, url, token, "Test", null)

    @Test
    fun `an answered check names the account and carries the token`(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"id":"1","username":"fixture","global_name":null,"avatar":"h"}"""))
            HttpClient(OkHttp).use { client ->
                val info = ask(client, server.url("/users/@me").toString()).getOrThrow()
                assertEquals("fixture", info.name)
                assertEquals("https://cdn.discordapp.com/avatars/1/h.png", info.avatar)
                assertEquals(token, server.takeRequest().getHeader("Authorization"))
            }
        }
    }

    @Test
    fun `only 401 is a refusal`(): Unit = runBlocking {
        MockWebServer().use { server ->
            HttpClient(OkHttp).use { client ->
                val url = server.url("/users/@me").toString()
                server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"401: Unauthorized"}"""))
                assertIs<DiscordAuthenticationRefused>(ask(client, url).exceptionOrNull())
                for (code in listOf(403, 429, 500)) {
                    server.enqueue(MockResponse().setResponseCode(code).setBody("{}"))
                    val answer = ask(client, url)
                    assertTrue(answer.isFailure, "HTTP $code")
                    assertFalse(answer.exceptionOrNull() is DiscordAuthenticationRefused, "HTTP $code")
                }
            }
        }
    }

    @Test
    fun `being offline is not a refusal and the failure does not name the token`(): Unit = runBlocking {
        HttpClient(OkHttp) { engine { config { dns { throw UnknownHostException("offline fixture") } } } }.use { client ->
            val failure = ask(client, "https://offline.invalid/").exceptionOrNull()
            assertIs<UnknownHostException>(failure)
            assertFalse(failure.toString().contains(token))
        }
    }
}
