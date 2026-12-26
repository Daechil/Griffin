package com.music.bitchord.auth

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.music.bitchord.R
import com.music.bitchord.data.sources.BootstrapResult
import com.music.bitchord.data.sources.InFlightKind
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.data.sources.LosslessVerifyStage
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.ZarzSession

/** The only host whose page may hand over a grant through the bridge. */
private const val BROKER_HOST = "api.zarz.moe"

/** The name the broker's page looks for its grant bridge under. */
private const val GRANT_BRIDGE = "MornyeGrant"

/** Toasts why [provider]'s check failed. */
internal fun toastVerifyFailed(context: Context, provider: LosslessProvider, message: String?) {
    Toast.makeText(context, "${provider.label}: ${message ?: context.getString(R.string.lossless_verify_failed)}", Toast.LENGTH_LONG).show()
}

/**
 * Sets [view] up for the broker's check at [url] (ported from GripS). The page ends
 * by redirecting to [ZarzSession.CALLBACK] with a grant, which is caught here before
 * Android tries to open it, and handed to [onGrant] once.
 */
@SuppressLint("SetJavaScriptEnabled")
internal fun <V : WebView> V.loadVerification(
    url: String,
    onMainFrameError: (String?) -> Unit = {},
    onGrant: (String) -> Unit,
): V = apply {
    val client = VerificationClient(
        pageHost = { this.url?.let { Uri.parse(it).host } },
        onMainFrameError = onMainFrameError,
        onGrant = onGrant,
    )
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.userAgentString = browserUserAgent(settings.userAgentString)
    // The page's first choice: WebView drops its script-started mornye:// redirect,
    // so it hands the grant to this bridge instead.
    addJavascriptInterface(
        object {
            @JavascriptInterface
            fun postMessage(message: String) = client.onBridgeMessage(message)
        },
        GRANT_BRIDGE,
    )
    webViewClient = client
    loadUrl(url)
}

/** Listens to the broker's page for [loadVerification]. */
internal class VerificationClient(
    private val pageHost: () -> String?,
    private val onMainFrameError: (String?) -> Unit,
    private val onGrant: (String) -> Unit,
    // Not View.post: in the background the page is in no window, and a view in none never runs what is posted to it.
    private val main: Handler = Handler(Looper.getMainLooper()),
    private val post: (Runnable) -> Unit = { main.post(it) },
) : WebViewClient() {
    private var granted = false
    @Volatile private var closed = false

    /** Nothing the page still says is passed on after this: it, and the page's owner, may be gone. */
    fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
    }

    /**
     * From the page's script, on WebView's own thread. Heard only while the broker's own
     * page is showing, so a page the captcha navigates on to can't post a grant.
     */
    fun onBridgeMessage(message: String) {
        if (closed) return
        post {
            // Before the address: a destroyed WebView must not be asked for it.
            if (!closed && pageHost().equals(BROKER_HOST, ignoreCase = true)) intercept(message, fromBridge = true)
        }
    }

    private fun fail(message: String?) {
        if (!granted && !closed) onMainFrameError(message)
    }

    /** True when [target] is not a web page this WebView should load. */
    private fun intercept(target: String, fromBridge: Boolean): Boolean {
        if (!fromBridge && (target.startsWith("http://") || target.startsWith("https://"))) return false
        val grant = ZarzSession.grantFrom(target) ?: target.takeIf { fromBridge && it.startsWith("gr_") }
        if (grant != null && !granted && !closed) {
            granted = true
            onGrant(grant)
        }
        // Any other non-web scheme (intent:, market:) is not this page's to open.
        return true
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
        intercept(request.url.toString(), fromBridge = false)

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        if (intercept(url, fromBridge = false)) view.stopLoading()
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) fail(error.description?.toString())
    }

    // An expired single-use challenge answers with an HTTP error page, not a load error.
    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
        val status = errorResponse?.statusCode ?: return
        if (request?.isForMainFrame == true && status >= 400 && !isChallengePage(status, errorResponse.responseHeaders)) {
            fail("HTTP $status")
        }
    }

    // Unhandled, a page renderer the system kills takes the app, and the music, down with it.
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        fail(null)
        return true
    }
}

/** Cloudflare sends its check as an error status, with a page that has to run for it to pass. */
private fun isChallengePage(status: Int, headers: Map<String, String>?): Boolean =
    status == 403 || status == 503 || headers.orEmpty().any { (name, value) ->
        name.equals("cf-mitigated", ignoreCase = true) && value.equals("challenge", ignoreCase = true)
    }

/** On a page being taken down: like [VerificationClient], it must outlive a renderer the system kills. */
private object ClosedPageClient : WebViewClient() {
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail) = true
}

/**
 * Takes down a page [loadVerification] opened. Each step stands alone: a WebView whose renderer is gone, or
 * whose package is mid-update, may throw at any of them and still has to be destroyed.
 */
internal fun WebView.closeVerification() {
    runCatching { (webViewClient as? VerificationClient)?.close() }
    runCatching { removeJavascriptInterface(GRANT_BRIDGE) }
    runCatching { stopLoading() }
    runCatching { onPause() }
    runCatching { webViewClient = ClosedPageClient }
    runCatching { webChromeClient = null }
    runCatching { loadUrl("about:blank") }
    runCatching { destroy() }
}

/** The broker's one-time check for [provider], on screen for the captcha. */
@Composable
fun LosslessVerifyDialog(
    provider: LosslessProvider,
    initialUrl: String? = null,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    var url by remember { mutableStateOf<String?>(null) }
    var finishing by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val finishDialog = {
        onDone()
    }

    // Track dialog visibility continuously across both captcha solving and finishing so the
    // top progress banner never renders underneath the dialog or its closing transition.
    DisposableEffect(provider) {
        LosslessAutoVerify.setDialogVisible(provider, true)
        onDispose {
            LosslessAutoVerify.setDialogVisible(provider, false)
        }
    }

    // While the user is actively solving the captcha (!finishing), keep this provider out of
    // background auto-verify so leaving briefly never drops the dialog or posts a duplicate alert.
    // Once finishing == true, release manual protection and expose EXCHANGING stage so leaving
    // mid-exchange seamlessly shows the background progress and result notification.
    DisposableEffect(provider, finishing) {
        if (!finishing) {
            LosslessAutoVerify.setManualDialogOpen(provider, true)
        } else {
            LosslessAutoVerify.setManualDialogOpen(provider, false)
            LosslessAutoVerify.reportStage(provider, LosslessVerifyStage.EXCHANGING)
        }
        onDispose {
            LosslessAutoVerify.setManualDialogOpen(provider, false)
            if (LosslessAutoVerify.inFlight.value[provider] != InFlightKind.EXCHANGING) {
                LosslessAutoVerify.clearProgress(provider)
            }
        }
    }

    LaunchedEffect(provider, attempt) {
        if (attempt == 0 && !initialUrl.isNullOrBlank()) {
            url = initialUrl
            return@LaunchedEffect
        }
        when (val result = LosslessAutoVerify.awaitBootstrap(provider)) {
            BootstrapResult.Granted -> finishDialog()
            is BootstrapResult.Challenge -> url = result.url
            is BootstrapResult.Failed -> {
                toastVerifyFailed(context, provider, result.message)
                finishDialog()
            }
        }
    }

    Dialog(onDismissRequest = finishDialog, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    Text(
                        stringResource(R.string.lossless_verify_title, provider.label),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
                    )
                    TextButton(onClick = finishDialog, modifier = Modifier.align(Alignment.CenterEnd)) { Text(stringResource(R.string.cancel)) }
                }
                val current = url
                when {
                    loadError != null -> {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = stringResource(R.string.lossless_verify_unreachable),
                                style = MaterialTheme.typography.titleSmall,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(
                                onClick = {
                                    loadError = null
                                    url = null
                                    attempt++
                                },
                            ) {
                                Text(stringResource(R.string.try_again))
                            }
                        }
                    }
                    current == null || finishing -> {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = stringResource(
                                    if (finishing) R.string.lossless_verifying_exchanging else R.string.lossless_verify_preparing,
                                    provider.label,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    else -> {
                        key(attempt, current) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                        )
                                    }.loadVerification(
                                        url = current,
                                        onMainFrameError = { message ->
                                            LosslessAutoVerify.clearChallengeUrl(provider, current)
                                            loadError = message ?: context.getString(R.string.lossless_verify_unreachable)
                                        },
                                    ) { grant ->
                                        finishing = true
                                        LosslessAutoVerify.exchangeGrant(provider, grant, onComplete = finishDialog)
                                    }
                                },
                                onRelease = { it.closeVerification() },
                            )
                        }
                    }
                }
            }
        }
    }
}
