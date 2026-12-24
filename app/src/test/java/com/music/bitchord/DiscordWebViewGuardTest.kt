package com.music.bitchord

import com.music.bitchord.auth.CapturedTokenDecision
import com.music.bitchord.auth.buildExpiredDiscordCookieHeaders
import com.music.bitchord.auth.clearDiscordWebSessionWith
import com.music.bitchord.auth.decideCapturedDiscordToken
import com.music.bitchord.auth.isAllowedDiscordWebUrl
import com.music.bitchord.auth.isDiscordTokenShape
import com.music.bitchord.auth.rejectedTokenForLogin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordWebViewGuardTest {

    private val oldToken = "MTA" + "a".repeat(40) + ".Gaaa." + "b".repeat(40)
    private val newToken = "MTA" + "c".repeat(40) + ".Gbbb." + "d".repeat(40)

    @Test
    fun `only Discord hosts may navigate`() {
        assertTrue(isAllowedDiscordWebUrl("https://discord.com/login"))
        assertTrue(isAllowedDiscordWebUrl("https://canary.discord.com/channels/@me"))
        assertFalse(isAllowedDiscordWebUrl("https://discord.com.evil.example/"))
        assertFalse(isAllowedDiscordWebUrl("javascript:alert(1)"))
        assertFalse(isAllowedDiscordWebUrl(null))
    }

    @Test
    fun `arbitrary alert text is not a Discord token`() {
        assertFalse(isDiscordTokenShape("hello"))
        assertFalse(isDiscordTokenShape("<html>"))
        assertTrue(isDiscordTokenShape("MTA" + "x".repeat(40) + ".Gaaa." + "y".repeat(40)))
    }

    @Test
    fun `normal first sign-in accepts any valid Discord token`() {
        assertEquals(
            CapturedTokenDecision.ACCEPT,
            decideCapturedDiscordToken("https://discord.com/app", oldToken, rejectedToken = null),
        )
        assertEquals(
            CapturedTokenDecision.ACCEPT,
            decideCapturedDiscordToken("https://discord.com/channels/@me", newToken, rejectedToken = ""),
        )
    }

    @Test
    fun `re-sign-in ignores rejected token and accepts a fresh one`() {
        assertEquals(
            CapturedTokenDecision.IGNORE_REJECTED,
            decideCapturedDiscordToken("https://discord.com/app", oldToken, rejectedToken = oldToken),
        )
        assertEquals(
            CapturedTokenDecision.ACCEPT,
            decideCapturedDiscordToken("https://discord.com/app", newToken, rejectedToken = oldToken),
        )
        assertEquals(
            CapturedTokenDecision.IGNORE_INVALID,
            decideCapturedDiscordToken("https://discord.com/app", "", rejectedToken = oldToken),
        )
        assertEquals(
            CapturedTokenDecision.IGNORE_INVALID,
            decideCapturedDiscordToken("https://discord.com/app", "null", rejectedToken = oldToken),
        )
        assertEquals(
            CapturedTokenDecision.IGNORE_INVALID,
            decideCapturedDiscordToken("https://evil.example/app", newToken, rejectedToken = oldToken),
        )
    }

    @Test
    fun `rejectedTokenForLogin only returns current token when auth was rejected`() {
        assertEquals(oldToken, rejectedTokenForLogin(authRejected = true, currentToken = oldToken))
        assertNull(rejectedTokenForLogin(authRejected = true, currentToken = ""))
        assertNull(rejectedTokenForLogin(authRejected = false, currentToken = oldToken))
        assertNull(rejectedTokenForLogin(authRejected = false, currentToken = ""))
    }

    @Test
    fun `clearDiscordWebSessionWith clears only Discord origins and waits for async callbacks before returning`() =
        runBlocking {
            val queriedOrigins = mutableListOf<String>()
            val deletedOrigins = mutableListOf<String>()
            val pendingCookieCallbacks = mutableListOf<() -> Unit>()
            var pendingStorageBarrier: (() -> Unit)? = null
            var flushed = false
            val loginStarted = CompletableDeferred<Unit>()

            val job = async {
                clearDiscordWebSessionWith(
                    getCookieHeader = { origin ->
                        queriedOrigins += origin
                        if (origin == "https://discord.com") "__dcfduid=1; __Host-token=2" else null
                    },
                    setCookie = { _, _, onDone ->
                        pendingCookieCallbacks += onDone
                    },
                    flushCookies = { flushed = true },
                    deleteOrigin = { origin -> deletedOrigins += origin },
                    awaitStorageBarrier = { onDone -> pendingStorageBarrier = onDone },
                    timeoutMs = 5_000L,
                )
                loginStarted.complete(Unit)
            }

            // Let coroutine start and register callbacks.
            repeat(5) { yield() }
            assertEquals(listOf("https://discord.com", "https://discordapp.com"), queriedOrigins)
            assertEquals(listOf("https://discord.com", "https://discordapp.com"), deletedOrigins)
            assertTrue(pendingCookieCallbacks.isNotEmpty())
            assertFalse("login must not start before cookies and storage finish", loginStarted.isCompleted)
            assertFalse(flushed)

            // Finish all cookie callbacks, but leave storage barrier pending.
            pendingCookieCallbacks.forEach { it() }
            repeat(5) { yield() }
            assertFalse("login must still wait for WebStorage barrier", loginStarted.isCompleted)

            // Now complete the WebStorage barrier -> flush runs and login may open.
            pendingStorageBarrier?.invoke()
            job.await()
            assertTrue(flushed)
            assertTrue(loginStarted.isCompleted)
        }

    @Test
    fun `clearDiscordWebSessionWith unblocks on timeout if a WebView callback stalls`() = runBlocking {
        var flushed = false
        clearDiscordWebSessionWith(
            getCookieHeader = { null },
            setCookie = { _, _, _ -> },
            flushCookies = { flushed = true },
            deleteOrigin = {},
            awaitStorageBarrier = { /* intentionally never invokes callback */ },
            timeoutMs = 50L,
        )
        assertTrue(flushed)
    }

    @Test
    fun `buildExpiredDiscordCookieHeaders preserves Secure rules for Host and Secure prefixes`() {
        val headers = buildExpiredDiscordCookieHeaders("__Host-a=1; __Secure-b=2; locale=ko")
        assertTrue(headers.any { it.startsWith("__Host-a=") && it.contains("; Secure") && !it.contains("Domain=") })
        assertFalse(headers.any { it.startsWith("__Host-a=") && it.contains("Domain=") })
        assertTrue(headers.any { it.startsWith("__Secure-b=") && it.contains("; Secure; Domain=.discord.com") })
        assertTrue(headers.any { it.startsWith("locale=") && it.contains("Domain=.discord.com") })
    }
}

