package com.music.bitchord.auth

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.music.bitchord.R
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.discord.DiscordRPC
import com.music.bitchord.data.web.QuietWebChromeClient
import com.my.kizzy.rpc.DiscordAuthenticationRefused
import com.my.kizzy.rpc.UserInfo
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Reads the token out of a completed login by dropping an iframe into the page
 * and alerting `localStorage.token` from it.
 *
 * The iframe is not decoration: Discord takes `localStorage` away from the
 * top-level window once the app boots, specifically so a snippet like this
 * can't read it. A fresh same-origin iframe gets an untouched handle on the
 * same store, where the key is still there. And `alert` is the channel because
 * it needs no `addJavascriptInterface` bridge — the string arrives in
 * [WebChromeClient.onJsAlert].
 *
 * Alerting `''` rather than throwing on a miss matters: the caller retries, and
 * a snippet that dies silently would leave the screen waiting forever.
 */
private const val TOKEN_SNIPPET = """
    (function () {
      try {
        var frame = document.createElement('iframe');
        document.body.appendChild(frame);
        var token = frame.contentWindow.localStorage.token;
        document.body.removeChild(frame);
        alert(token ? token.slice(1, -1) : '');
      } catch (e) {
        alert('');
      }
    })()
"""

/**
 * The token only lands in `localStorage` once the client has finished booting,
 * which is a moment or two after it starts navigating to `/app`, so the first
 * read usually comes back empty. Twelve tries at 500ms covers a slow boot
 * without spinning indefinitely on an account that never signed in.
 */
private const val MAX_TOKEN_ATTEMPTS = 12
private const val TOKEN_RETRY_MS = 500L
private const val REJECTED_TOKEN_RETRY_MS = 1_000L
private const val CLEAR_SESSION_TIMEOUT_MS = 2_000L

/** Discord login may only navigate on Discord's own hosts. */
internal fun isAllowedDiscordWebUrl(url: String?): Boolean {
    val host = runCatching { java.net.URI(url ?: return false).host?.lowercase() }.getOrNull() ?: return false
    return host == "discord.com" || host.endsWith(".discord.com") ||
        host == "discordapp.com" || host.endsWith(".discordapp.com")
}

internal fun buildExpiredDiscordCookieHeaders(cookieHeader: String?): List<String> {
    val names = cookieHeader?.split(";")
        ?.map { it.substringBefore("=").trim() }
        ?.filter { it.isNotEmpty() }
        ?.distinct()
        .orEmpty()
    return buildList {
        for (name in names) {
            val expired = "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
            if (name.startsWith("__Host-") || name.startsWith("__Secure-")) {
                add("$expired; Secure")
                if (!name.startsWith("__Host-")) {
                    add("$expired; Secure; Domain=.discord.com")
                    add("$expired; Secure; Domain=.discordapp.com")
                }
            } else {
                add(expired)
                add("$expired; Domain=.discord.com")
                add("$expired; Domain=.discordapp.com")
            }
        }
    }
}

internal suspend fun clearDiscordWebSessionWith(
    getCookieHeader: (origin: String) -> String?,
    setCookie: (origin: String, value: String, onDone: () -> Unit) -> Unit,
    flushCookies: suspend () -> Unit,
    deleteOrigin: (origin: String) -> Unit,
    awaitStorageBarrier: (onDone: () -> Unit) -> Unit,
    timeoutMs: Long = CLEAR_SESSION_TIMEOUT_MS,
) {
    val operations = DISCORD_SESSION_ORIGINS.flatMap { origin ->
        buildExpiredDiscordCookieHeaders(runCatching { getCookieHeader(origin) }.getOrNull())
            .map { header -> origin to header }
    }

    withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<Unit> { cont ->
            // Every setCookie call plus one WebStorage barrier must finish
            // before the login WebView loads discord.com/login.
            val remaining = AtomicInteger(operations.size + 1)
            val markStepDone = {
                if (remaining.decrementAndGet() == 0 && cont.isActive) {
                    cont.resume(Unit)
                }
            }

            for ((origin, header) in operations) {
                val doneOnce = AtomicBoolean(false)
                val stepDone = {
                    if (doneOnce.compareAndSet(false, true)) markStepDone()
                }
                val launched = runCatching {
                    setCookie(origin, header, stepDone)
                }.isSuccess
                if (!launched) stepDone()
            }

            DISCORD_SESSION_ORIGINS.forEach { origin ->
                runCatching { deleteOrigin(origin) }
            }
            val storageDoneOnce = AtomicBoolean(false)
            val storageDone = {
                if (storageDoneOnce.compareAndSet(false, true)) markStepDone()
            }
            val storageBarrierLaunched = runCatching {
                awaitStorageBarrier(storageDone)
            }.isSuccess
            if (!storageBarrierLaunched) storageDone()
        }
    }
    runCatching { flushCookies() }
}

/**
 * Forgets the Discord login held by the in-app WebView. Discord keeps cookies
 * and WebStorage separately from the app's encrypted token; disconnecting the
 * account must clear both without touching Google's or Spotify's sessions in
 * the same process-wide jar.
 */
fun clearDiscordWebSession() {
    val cookies = runCatching { CookieManager.getInstance() }.getOrNull()
    if (cookies != null) {
        DISCORD_SESSION_ORIGINS.forEach { origin ->
            buildExpiredDiscordCookieHeaders(cookies.getCookie(origin)).forEach { header ->
                cookies.setCookie(origin, header)
            }
        }
        runCatching { cookies.flush() }
    }
    runCatching {
        val storage = WebStorage.getInstance()
        DISCORD_SESSION_ORIGINS.forEach { storage.deleteOrigin(it) }
    }
}

/**
 * Clears Discord's WebView cookies and WebStorage and suspends until the
 * asynchronous WebView store operations finish, so a subsequent login page
 * load cannot race ahead of the clear and pick up a revoked token.
 */
suspend fun clearDiscordWebSessionAndAwait() {
    val cookies = runCatching { CookieManager.getInstance() }.getOrNull()
    val storage = runCatching { WebStorage.getInstance() }.getOrNull()
    clearDiscordWebSessionWith(
        getCookieHeader = { origin -> cookies?.getCookie(origin) },
        setCookie = { origin, value, onDone ->
            if (cookies == null) {
                onDone()
            } else {
                cookies.setCookie(origin, value) { onDone() }
            }
        },
        flushCookies = {
            if (cookies != null) {
                withContext(Dispatchers.IO) {
                    runCatching { cookies.flush() }
                }
            }
        },
        deleteOrigin = { origin -> storage?.deleteOrigin(origin) },
        awaitStorageBarrier = { onDone ->
            if (storage == null) {
                onDone()
            } else {
                storage.getOrigins { onDone() }
            }
        },
    )
}

private val DISCORD_SESSION_ORIGINS = listOf(
    "https://discord.com",
    "https://discordapp.com",
)

/**
 * Discord user tokens are three dot-separated segments. This is a shape check,
 * not authentication: it keeps arbitrary alert text out of the credential store.
 */
internal fun isDiscordTokenShape(token: String): Boolean =
    token.length >= 50 &&
        token.none { it.isWhitespace() } &&
        token.count { it == '.' } == 2

internal enum class CapturedTokenDecision {
    ACCEPT,
    IGNORE_INVALID,
    IGNORE_REJECTED,
}

/**
 * Decides whether a token harvested from the login WebView should be accepted.
 * When re-signing in after a gateway 4004 rejection, a token equal to
 * [rejectedToken] is ignored so the screen keeps waiting for a fresh login;
 * so is one in [refusedTokens], which Discord has answered 401 to on this screen.
 */
internal fun decideCapturedDiscordToken(
    url: String?,
    rawMessage: String,
    rejectedToken: String?,
    refusedTokens: Set<String> = emptySet(),
): CapturedTokenDecision {
    if (!isAllowedDiscordWebUrl(url)) return CapturedTokenDecision.IGNORE_INVALID
    if (rawMessage.isBlank() || rawMessage == "null" || rawMessage == "undefined") {
        return CapturedTokenDecision.IGNORE_INVALID
    }
    if (!isDiscordTokenShape(rawMessage)) return CapturedTokenDecision.IGNORE_INVALID
    if ((!rejectedToken.isNullOrEmpty() && rawMessage == rejectedToken) || rawMessage in refusedTokens) {
        return CapturedTokenDecision.IGNORE_REJECTED
    }
    return CapturedTokenDecision.ACCEPT
}

/**
 * Returns the token that must not be re-accepted by [DiscordLoginScreen] when
 * re-authenticating after close 4004, or `null` for a normal sign-in.
 */
internal fun rejectedTokenForLogin(authRejected: Boolean, currentToken: String): String? =
    if (authRejected && currentToken.isNotEmpty()) currentToken else null

/** What Discord said about a captured token, before it is saved. */
internal enum class DiscordTokenCheck {
    VERIFIED,

    /** HTTP 401: this token is no good, and asking again won't change that. */
    REFUSED,

    /** Nobody answered, or not Discord: says nothing about the token, so worth a retry. */
    CHECK_FAILED,
}

internal fun discordTokenCheckOf(info: Result<UserInfo>): DiscordTokenCheck = when {
    info.isSuccess -> DiscordTokenCheck.VERIFIED
    info.exceptionOrNull() is DiscordAuthenticationRefused -> DiscordTokenCheck.REFUSED
    else -> DiscordTokenCheck.CHECK_FAILED
}

private val WEBVIEW_VERSION_TOKEN = Regex("""Version/\d+(\.\d+)*\s*""")

/**
 * Used only if the platform hands us a user agent we don't recognise, so that a
 * blank login page can never be the outcome of the string being unparseable.
 */
private const val FALLBACK_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; SM-S921U; Build/UP1A.231005.007) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36"

/**
 * Strips the two tokens that mark a user agent as coming from a WebView.
 *
 * Discord's parser reads the `; wv` and `Version/4.0` pair as "Android Browser
 * 4.0" — something it dropped support for years ago — and serves a shell that
 * never renders the login form, leaving the screen blank. Confirmed on a Galaxy
 * S22, where the page logs `WebRTC is not supported on Android Browser 4.0` and
 * then paints nothing. Kizzy hit the same wall and read it as a Motorola quirk
 * (dead8309/Kizzy#345), but the offending tokens are in every Android WebView's
 * user agent; only Discord's tolerance for them has changed.
 *
 * Editing the platform string rather than substituting a constant keeps the
 * real device and the real Chrome version in there, so this doesn't rot into
 * claiming to be a two-year-old browser the next time Discord raises the floor.
 */
internal fun browserUserAgent(platformUserAgent: String?): String {
    val stripped = platformUserAgent
        ?.replace("; wv", "")
        ?.replace(WEBVIEW_VERSION_TOKEN, "")
        ?.replace("  ", " ")
        ?.trim()
    return stripped?.takeIf { it.contains("Chrome/") } ?: FALLBACK_USER_AGENT
}

/**
 * True once the page has left the sign-in flow, which is the point the token is
 * in `localStorage` and worth reading. Deliberately not a match on one path:
 * a completed login lands on `/app` or `/channels/@me` depending on how the
 * session was established, and matching the wrong one means a sign-in that
 * appears to succeed and then does nothing.
 */
private fun isSignedIn(url: String?): Boolean =
    url != null &&
        url.startsWith("https://discord.com/") &&
        !url.contains("/login") &&
        !url.contains("/register")

/**
 * In-app Discord sign-in for Rich Presence.
 *
 * Loads discord.com/login and lets the real page handle authentication — 2FA,
 * passkeys, the lot. Once the page leaves the sign-in flow this starts lifting
 * the session token out of it, asks Discord whose it is, and hands both to
 * [onTokenVerified] once. A token Discord refuses, or one it couldn't be asked
 * about, is never handed over: a dead one saved here fails silently later.
 *
 * There is no OAuth scope that lets a third party set a user's presence, so the
 * account's own token is the only credential that can do this. It goes straight
 * into the encrypted [AuthStore] and is never sent anywhere but Discord.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DiscordLoginScreen(
    onTokenVerified: (token: String, account: UserInfo) -> Unit,
    modifier: Modifier = Modifier,
    rejectedToken: String? = null,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var released by remember { mutableStateOf(false) }
    var pendingRetry by remember { mutableStateOf<Runnable?>(null) }
    var failure by remember { mutableStateOf<DiscordTokenCheck?>(null) }
    var retryCheck by remember { mutableStateOf<(() -> Unit)?>(null) }
    val verified by rememberUpdatedState(onTokenVerified)
    val scope = rememberCoroutineScope()

    Column(modifier.fillMaxSize()) {
    AndroidView(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        factory = { context ->
            WebView(context).apply {
                // Not cosmetic, and not redundant with the modifier above.
                // A WebView whose LayoutParams height is WRAP_CONTENT — which is
                // what Compose hands a bare view — makes Chromium set
                // force_zero_layout_height, so the *layout* viewport becomes 0
                // while the visual one stays correct. Discord sizes its entire
                // client off a `height: 100%` chain, so every box in it collapses
                // and the login form lays out to nothing: a fully populated DOM
                // that paints an empty screen, with no CSS able to fix it. The
                // YouTube login next door survives the same quirk only because
                // that page is ordinary document flow.
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )

                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = browserUserAgent(settings.userAgentString)

                var captured = false
                var checking = false
                val refusedTokens = mutableSetOf<String>()
                var attempts = 0
                var loggedRejected = false

                fun cancelPendingHarvest(view: WebView) {
                    pendingRetry?.let { view.removeCallbacks(it) }
                    pendingRetry = null
                }

                fun harvestToken() {
                    if (captured || checking || released) return
                    if (attempts >= MAX_TOKEN_ATTEMPTS) {
                        TrackLog.w(
                            "Discord",
                            "no token in localStorage after $attempts tries",
                            about = null,
                        )
                        return
                    }
                    attempts++
                    evaluateJavascript(TOKEN_SNIPPET, null)
                }

                fun scheduleHarvest(view: WebView, delayMs: Long) {
                    if (captured || released) return
                    cancelPendingHarvest(view)
                    val runnable = Runnable {
                        pendingRetry = null
                        harvestToken()
                    }
                    pendingRetry = runnable
                    view.postDelayed(runnable, delayMs)
                }

                fun finish(view: WebView, token: String, account: UserInfo) {
                    cancelPendingHarvest(view)
                    captured = true
                    TrackLog.d("Discord", "sign-in verified after $attempts read(s)", about = null)
                    // Hide before handing the token over, so the Discord
                    // client we're sitting on doesn't flash up as the
                    // overlay tears down.
                    view.visibility = View.GONE
                    // The web client stops here. Left running it opens a
                    // gateway session of its own on the same token, beside
                    // the one PlaybackService opens with it.
                    view.stopLoading()
                    view.loadUrl("about:blank")
                    verified(token, account)
                }

                fun verify(view: WebView, token: String) {
                    cancelPendingHarvest(view)
                    checking = true
                    failure = null
                    scope.launch {
                        val info = withContext(Dispatchers.IO) { DiscordRPC.getUserInfo(token) }
                        checking = false
                        if (released) return@launch
                        val check = discordTokenCheckOf(info)
                        info.getOrNull()?.let { return@launch finish(view, token, it) }
                        TrackLog.w("Discord", "sign-in not saved: $check", about = null)
                        failure = check
                        if (check == DiscordTokenCheck.REFUSED) {
                            // The page may be signed in again by now with another one.
                            refusedTokens += token
                            attempts = 0
                            scheduleHarvest(view, REJECTED_TOKEN_RETRY_MS)
                        }
                    }
                }
                retryCheck = {
                    failure = null
                    attempts = 0
                    harvestToken()
                }

                fun onDiscordUrlObserved(view: WebView?, url: String?) {
                    if (!isAllowedDiscordWebUrl(url)) return
                    if (isSignedIn(url)) {
                        harvestToken()
                    } else {
                        view?.let { cancelPendingHarvest(it) }
                        attempts = 0
                    }
                }

                webViewClient = object : WebViewClient() {
                    @Deprecated("Deprecated in Java")
                    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                        if (!isAllowedDiscordWebUrl(url)) return true
                        onDiscordUrlObserved(view, url)
                        return false
                    }

                    /**
                     * The one hook that also fires for `pushState`. Discord's
                     * client routes itself from the login form to the app without
                     * a real navigation, so [shouldOverrideUrlLoading] alone can
                     * miss the moment the token appears — and which URL it lands
                     * on differs between `/app` and `/channels/@me` depending on
                     * how the session was established.
                     */
                    override fun doUpdateVisitedHistory(
                        view: WebView?,
                        url: String?,
                        isReload: Boolean,
                    ) {
                        onDiscordUrlObserved(view, url)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        canGoBack = view?.canGoBack() == true
                        onDiscordUrlObserved(view, url)
                    }
                }

                webChromeClient = object : QuietWebChromeClient() {
                    override fun onJsAlert(
                        view: WebView,
                        url: String,
                        message: String,
                        result: JsResult,
                    ): Boolean {
                        result.confirm()
                        if (captured || checking || released) return true
                        // Any page can call alert(). Only a Discord page, a
                        // token-shaped payload, and a token different from the
                        // one just rejected on close 4004 may be captured.
                        when (decideCapturedDiscordToken(view.url, message, rejectedToken, refusedTokens)) {
                            CapturedTokenDecision.IGNORE_INVALID -> {
                                scheduleHarvest(view, TOKEN_RETRY_MS)
                                return true
                            }
                            CapturedTokenDecision.IGNORE_REJECTED -> {
                                if (attempts > 0) attempts--
                                if (!loggedRejected) {
                                    loggedRejected = true
                                    TrackLog.d(
                                        "Discord",
                                        "ignoring rejected token; waiting for new sign-in",
                                        about = null,
                                    )
                                }
                                if (isSignedIn(view.url)) {
                                    scheduleHarvest(view, REJECTED_TOKEN_RETRY_MS)
                                }
                                return true
                            }
                            CapturedTokenDecision.ACCEPT -> {
                                verify(view, message)
                                return true
                            }
                        }
                    }
                }

                webView = this
                loadUrl("https://discord.com/login")
            }
        },
        // Removed from the screen is not stopped: a detached WebView keeps
        // Discord's client running in the background for as long as it lives.
        onRelease = {
            released = true
            pendingRetry?.let { runnable -> it.removeCallbacks(runnable) }
            pendingRetry = null
            it.destroy()
        },
    )
        failure?.let { check ->
            Surface(Modifier.fillMaxWidth(), tonalElevation = 6.dp) {
                // KO: edge to edge, so the message and its button have to clear the
                // navigation bar themselves; the surface still runs behind it.
                Column(Modifier.navigationBarsPadding().padding(16.dp)) {
                    Text(
                        stringResource(
                            if (check == DiscordTokenCheck.REFUSED) {
                                R.string.discord_sign_in_refused
                            } else {
                                R.string.discord_sign_in_check_failed
                            },
                        ),
                    )
                    if (check == DiscordTokenCheck.CHECK_FAILED) {
                        Button(onClick = { retryCheck?.invoke() }) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
        }
    }

    BackHandler(enabled = canGoBack) {
        webView?.goBack()
    }
}
