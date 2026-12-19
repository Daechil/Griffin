package com.music.bitchord.auth

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.JavascriptInterface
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
import androidx.compose.runtime.rememberCoroutineScope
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
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.data.sources.LosslessReminderAlarms
import com.music.bitchord.data.sources.LosslessVerifyStage
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.ZarzSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The only host whose page may hand over a grant through the bridge. */
private const val BROKER_HOST = "api.zarz.moe"

/** Toasts why [provider]'s check failed. */
internal fun toastVerifyFailed(context: Context, provider: LosslessProvider, message: String?) {
    Toast.makeText(context, "${provider.label}: ${message ?: context.getString(R.string.lossless_verify_failed)}", Toast.LENGTH_LONG).show()
}

/** Trades [grant] for [provider]'s session, says how it went, then [onDone] either way. */
internal fun CoroutineScope.exchangeGrant(context: Context, provider: LosslessProvider, grant: String, onDone: () -> Unit) {
    launch {
        runCatching { provider.session.completeGrant(grant) }
            .onSuccess {
                LosslessAutoVerify.clearProgress(provider)
                LosslessReminderAlarms.cancelVerifying(context, provider)
                Toast.makeText(context, context.getString(R.string.lossless_verified_toast, provider.label), Toast.LENGTH_SHORT).show()
                onDone()
            }
            .onFailure {
                LosslessAutoVerify.clearProgress(provider)
                LosslessReminderAlarms.cancelVerifying(context, provider)
                if (it is CancellationException) throw it // closed meanwhile: nothing to say
                toastVerifyFailed(context, provider, it.message)
                onDone()
            }
    }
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
    var granted = false

    /** True when [target] is not a web page this WebView should load. */
    fun intercept(target: String, fromBridge: Boolean): Boolean {
        if (!fromBridge && (target.startsWith("http://") || target.startsWith("https://"))) return false
        val grant = ZarzSession.grantFrom(target) ?: target.takeIf { fromBridge && it.startsWith("gr_") }
        if (grant != null && !granted) {
            granted = true
            onGrant(grant)
        }
        // Any other non-web scheme (intent:, market:) is not this page's to open.
        return true
    }

    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.userAgentString = browserUserAgent(settings.userAgentString)
    // The page's first choice: WebView drops its script-started mornye:// redirect,
    // so it hands the grant to this bridge instead. Heard only while the broker's own
    // page is showing, so a page the captcha navigates on to can't post one.
    addJavascriptInterface(
        object {
            @JavascriptInterface
            fun postMessage(message: String) {
                post {
                    val host = this@apply.url?.let { Uri.parse(it).host }
                    if (host.equals(BROKER_HOST, ignoreCase = true)) intercept(message, fromBridge = true)
                }
            }
        },
        "MornyeGrant",
    )
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
            intercept(request.url.toString(), fromBridge = false)

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (intercept(url, fromBridge = false)) view.stopLoading()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame && !granted) {
                onMainFrameError(error.description?.toString())
            }
        }

        // An expired single-use challenge answers with an HTTP error page, not a load error.
        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
            if (request?.isForMainFrame == true && !granted && (errorResponse?.statusCode ?: 0) >= 400) {
                onMainFrameError("HTTP ${errorResponse?.statusCode}")
            }
        }
    }
    loadUrl(url)
}

/** The broker's one-time check for [provider], on screen for the captcha. */
@Composable
fun LosslessVerifyDialog(
    provider: LosslessProvider,
    initialUrl: String? = null,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var url by remember { mutableStateOf<String?>(null) }
    var finishing by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val finishDialog = {
        LosslessReminderAlarms.cancelVerifying(context, provider)
        onDone()
    }

    LaunchedEffect(provider, finishing) {
        if (finishing) {
            LosslessReminderAlarms.showVerifying(
                context = context,
                provider = provider,
                stage = LosslessVerifyStage.EXCHANGING,
            )
        } else {
            LosslessReminderAlarms.cancelVerifying(context, provider)
        }
    }
    DisposableEffect(provider) {
        onDispose { LosslessReminderAlarms.cancelVerifying(context, provider) }
    }

    LaunchedEffect(provider, attempt) {
        if (attempt == 0 && !initialUrl.isNullOrBlank()) {
            url = initialUrl
            return@LaunchedEffect
        }
        runCatching { provider.session.verificationUrl() }
            .onSuccess { if (it.isEmpty()) finishDialog() else url = it }
            .onFailure {
                if (it is CancellationException) throw it
                LosslessReminderAlarms.cancelVerifying(context, provider)
                toastVerifyFailed(context, provider, it.message)
                finishDialog()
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
                                            loadError = message ?: context.getString(R.string.lossless_verify_unreachable)
                                        },
                                    ) { grant ->
                                        finishing = true
                                        scope.exchangeGrant(context, provider, grant, finishDialog)
                                    }
                                },
                                onRelease = { it.destroy() },
                            )
                        }
                    }
                }
            }
        }
    }
}
