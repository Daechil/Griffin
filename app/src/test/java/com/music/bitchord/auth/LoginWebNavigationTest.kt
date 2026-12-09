package com.music.bitchord.auth

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginWebNavigationTest {

    private fun intent(fallback: String?) = "intent://music.youtube.com/#Intent;scheme=https;" +
        (fallback?.let { "S.browser_fallback_url=$it;" } ?: "") + "end"

    @Test
    fun youtubeAllowsWebPages() {
        listOf(
            "https://accounts.google.com/ServiceLogin",
            "https://music.youtube.com/",
            "https://accounts.google.com/o?scope=a|b",
            "about:blank",
        ).forEach { assertEquals(it, YtLoginNavDecision.Allow, decideYtLoginNavigation(it)) }
    }

    @Test
    fun youtubeLoadsHttpsIntentFallback() {
        assertEquals(
            YtLoginNavDecision.LoadFallback("https://music.youtube.com/watch?v=1"),
            decideYtLoginNavigation(intent("https%3A%2F%2Fmusic.youtube.com%2Fwatch%3Fv%3D1")),
        )
    }

    @Test
    fun youtubeBlocksEverythingElse() {
        listOf(
            null,
            "",
            intent("http%3A%2F%2Fmusic.youtube.com%2F"),
            intent("javascript%3Aalert(1)"),
            intent(null),
            "intent://details?id=x#Intent;scheme=market;package=com.android.vending;end",
            "market://details?id=com.google.android.apps.youtube.music",
            "vnd.youtube://watch",
            "javascript:alert(1)",
        ).forEach { assertEquals("$it", YtLoginNavDecision.Block, decideYtLoginNavigation(it)) }
    }

    @Test
    fun youtubeBlocksSubframeIntentFallback() {
        assertEquals(
            YtLoginNavDecision.Block,
            decideYtLoginNavigation(intent("https%3A%2F%2Fmusic.youtube.com%2Fwatch%3Fv%3D1"), isForMainFrame = false),
        )
        assertEquals(
            YtLoginNavDecision.Allow,
            decideYtLoginNavigation("https://accounts.google.com/ServiceLogin", isForMainFrame = false),
        )
    }

    @Test
    fun spDcTokenIsExtracted() {
        assertEquals("abc123%3D", extractSpDcToken("foo=bar; sp_dc=abc123%3D; sp_t=xyz"))
        listOf(null, "", "   ", "sp_dc=", "sp_dc=  ; sp_t=xyz", "sp_t=xyz")
            .forEach { assertNull("$it", extractSpDcToken(it)) }
    }

    @Test
    fun spotifyLoginHostsAreFiltered() {
        assertTrue(isAllowedSpotifyLoginUrl("https://accounts.spotify.com/login"))
        assertTrue(isAllowedSpotifyLoginUrl("https://challenges.cloudflare.com/turnstile"))
        listOf(
            null,
            "http://accounts.spotify.com/login",
            "https://evil.example.com",
            "https://evilspotify.com",
            "https://accounts.spotify.com@evil.example.com/",
        ).forEach { assertFalse("$it", isAllowedSpotifyLoginUrl(it)) }
    }

    @Test
    fun spotifyIntentFallbackStaysOnLoginHosts() {
        assertEquals(
            "https://accounts.spotify.com/login",
            spotifyIntentFallbackUrl(intent("https%3A%2F%2Faccounts.spotify.com%2Flogin")),
        )
        assertNull(spotifyIntentFallbackUrl(intent("https%3A%2F%2Fevil.example.com%2F")))
        assertNull(spotifyIntentFallbackUrl(intent(null)))
    }

    @Test
    fun manifestKeepsPackageAndNotificationListenerQueries() {
        val manifest = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml")
            .map(::File)
            .first { it.isFile }
            .readText()
        val queries = manifest.substringAfter("<queries>").substringBefore("</queries>")
        assertTrue(queries.contains("com.music.bitchord.ko"))
        assertTrue(queries.contains("android.service.notification.NotificationListenerService"))
    }
}
