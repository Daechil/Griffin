package com.music.bitchord.auth

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import com.music.bitchord.data.web.QuietWebChromeClient

private const val LOGIN_URL =
    "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"

private val SPOTIFY_COOKIE_URLS = listOf(
    "https://open.spotify.com",
    "https://accounts.spotify.com",
    "https://www.spotify.com",
    "https://spotify.com",
)

private val LOGIN_HOST_SUFFIXES = listOf(
    "spotify.com", "scdn.co", "google.com", "gstatic.com", "googleusercontent.com",
    "facebook.com", "apple.com", "icloud.com", "recaptcha.net", "hcaptcha.com",
    "challenges.cloudflare.com",
)

internal fun isAllowedSpotifyLoginUrl(rawUrl: String?): Boolean {
    val (scheme, host) = schemeAndHost(rawUrl ?: return false)
    if (scheme != "https" || host == null) return false
    return LOGIN_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }
}

internal fun spotifyIntentFallbackUrl(rawUrl: String?): String? =
    intentHttpsFallback(rawUrl)?.takeIf(::isAllowedSpotifyLoginUrl)

internal fun extractSpDcToken(cookieHeader: String?): String? =
    cookieHeader?.split(";")
        ?.map { it.trim() }
        ?.firstOrNull { it.startsWith("sp_dc=") }
        ?.substringAfter("=")
        ?.takeIf { it.isNotBlank() }

/**
 * Signs the login WebView out of Spotify. Disconnecting only forgot the
 * stored cookie, and the WebView's own jar would have signed the next
 * "Sign in" straight back in. Only Spotify's cookies go — the same jar holds
 * the YouTube Music sign-in.
 */
fun clearSpotifyWebSession() {
    val cookies = CookieManager.getInstance()
    for (url in SPOTIFY_COOKIE_URLS) {
        val names = cookies.getCookie(url)?.split(";")
            ?.map { it.substringBefore("=").trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        for (name in names) {
            val expired = "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
            cookies.setCookie(url, expired)
            cookies.setCookie(url, "$expired; Domain=.spotify.com")
        }
    }
    cookies.flush()
    // Spotify's player also keeps session data in WebStorage. Expiring the
    // cookies alone leaves that behind for the next account on a shared device.
    runCatching {
        val storage = WebStorage.getInstance()
        SPOTIFY_COOKIE_URLS.forEach { storage.deleteOrigin(it) }
    }
}

/**
 * In-app Spotify sign-in. Lets the real accounts.spotify.com page handle the
 * login, then hands the `sp_dc` cookie to [onConnected] once the page lands on
 * open.spotify.com.
 *
 * Must be hosted as a root overlay, like [DiscordLoginScreen], never inside the
 * page content: that subtree is the `hazeSource` and the glass backdrop, both of
 * which record it into a layer and draw it a second time. A WebView drawn twice
 * flickers, drops parts of the page, and on some devices takes the app down in
 * Chromium's draw functor.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SpotifyLoginScreen(
    onConnected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                // MATCH_PARENT, not the WRAP_CONTENT Compose hands a bare view:
                // see DiscordLoginScreen — a zero layout viewport collapses
                // any page sized off `height: 100%`, and Spotify's is.
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // The device's own mobile Chrome, minus the WebView markers. A
                // desktop user agent served the desktop layout scaled into a
                // phone, where part of the page fell off screen.
                settings.userAgentString = browserUserAgent(settings.userAgentString)
                // The user agent alone no longer gets past the email step:
                // client hints and X-Requested-With have to agree with it.
                applySpotifySignInIdentity(this, settings)
                setBackgroundColor(0xFF121212.toInt())
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                webChromeClient = QuietWebChromeClient()
                var sent = false
                webViewClient = object : WebViewClient() {
                    // Spotify's own pages and the identity providers its sign-in
                    // hands off to; anything else is not part of logging in.
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest,
                    ): Boolean {
                        // Captcha and other auth iframes must load.
                        if (!request.isForMainFrame) return false
                        val url = request.url.toString()
                        if (url.startsWith("intent://", ignoreCase = true)) {
                            spotifyIntentFallbackUrl(url)?.let(view::loadUrl)
                            return true
                        }
                        return !isAllowedSpotifyLoginUrl(url)
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        canGoBack = view.canGoBack()
                        tryCaptureToken(view, url)
                    }

                    // The web player routes client-side, where onPageFinished never fires.
                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                        view?.let { tryCaptureToken(it, url) }
                    }

                    private fun tryCaptureToken(view: WebView, url: String?) {
                        if (sent || url?.startsWith("https://open.spotify.com") != true) return
                        val cookies = CookieManager.getInstance()
                        val token = extractSpDcToken(cookies.getCookie("https://open.spotify.com"))
                            ?: extractSpDcToken(cookies.getCookie("https://spotify.com"))
                            ?: return
                        sent = true
                        cookies.flush()
                        // Hide before handing over, so the web player this
                        // landed on doesn't flash up as the overlay tears down.
                        view.visibility = View.GONE
                        onConnected(token)
                    }
                }
                webView = this
                loadUrl(LOGIN_URL)
            }
        },
        onRelease = { it.destroy() },
    )

    BackHandler(enabled = canGoBack) {
        webView?.goBack()
    }
}
