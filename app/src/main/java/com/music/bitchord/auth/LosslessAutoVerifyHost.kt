package com.music.bitchord.auth

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.runCatchingCancellable
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.data.sources.LosslessQueuePosition
import com.music.bitchord.data.sources.LosslessReminderAlarms
import com.music.bitchord.data.sources.LosslessRenewLink
import com.music.bitchord.data.sources.LosslessVerifyProgress
import com.music.bitchord.data.sources.LosslessVerifyStage
import com.music.bitchord.data.sources.lossless.LosslessProvider
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Ensures at most one terminal outcome wins for a silent verification attempt:
 * either an automatic grant callback or the timeout fallback to the manual dialog.
 */
internal class SilentVerifyGate {
    private val settled = AtomicBoolean(false)

    fun tryClaimGrant(): Boolean = settled.compareAndSet(false, true)

    fun tryClaimManualFallback(): Boolean = settled.compareAndSet(false, true)
}

/** Resolves the visible progress stage for [SilentLosslessVerify], or null when hidden. */
internal fun silentVerifyStage(
    exchanging: Boolean,
    stopped: Boolean,
    needsPerson: Boolean,
    settled: Boolean = false,
): LosslessVerifyStage? = when {
    settled || needsPerson -> null
    exchanging -> LosslessVerifyStage.EXCHANGING
    stopped -> null
    else -> LosslessVerifyStage.VERIFYING
}

/** Chooses which active progress pill should be shown over the app. */
internal fun resolveBannerProgress(
    autoProgress: LosslessVerifyProgress?,
    renewProgress: LosslessVerifyProgress?,
): LosslessVerifyProgress? = autoProgress ?: renewProgress

/** How long the check may try without a person before it is shown. */
private const val SILENT_MS = 12_000L
private const val TAG = "BitChord"

/**
 * KO: runs the check [LosslessAutoVerify] has queued, wherever the app is: first
 * without a page ([SilentLosslessVerify]), then [LosslessVerifyDialog] when the
 * captcha needs a person. Also renders a non-blocking top pill while silent
 * verification or notification-tap session renewal is in progress.
 */
@Composable
fun LosslessAutoVerifyHost() {
    val pending by LosslessAutoVerify.pending.collectAsStateWithLifecycle()
    val autoProgress by LosslessAutoVerify.activeProgress.collectAsStateWithLifecycle()
    val renewProgress by LosslessRenewLink.activeProgress.collectAsStateWithLifecycle()
    val provider = pending.firstOrNull()
    if (provider != null) {
        key(provider) {
            var needsPerson by remember { mutableStateOf(false) }
            var challengeUrl by remember { mutableStateOf<String?>(null) }
            val done = { LosslessAutoVerify.finished(provider) }
            if (needsPerson) {
                LosslessVerifyDialog(provider, initialUrl = challengeUrl, onDone = done)
            } else {
                SilentLosslessVerify(
                    provider,
                    onDone = done,
                    onNeedsPerson = { knownUrl ->
                        challengeUrl = knownUrl
                        needsPerson = true
                    },
                )
            }
        }
    }
    LosslessVerifyProgressOverlay(
        progress = resolveBannerProgress(autoProgress, renewProgress),
    )
}

@Composable
private fun LosslessVerifyProgressOverlay(progress: LosslessVerifyProgress?) {
    var displayed by remember { mutableStateOf<LosslessVerifyProgress?>(null) }
    if (progress != null) {
        displayed = progress
    }
    // No scrim or pointerInput: every touch outside the pill passes straight through to BitChordApp.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(top = 10.dp, start = 16.dp, end = 16.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = progress != null,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
        ) {
            displayed?.let { item ->
                LosslessVerifyProgressPill(item)
            }
        }
    }
}

@Composable
private fun LosslessVerifyProgressPill(progress: LosslessVerifyProgress) {
    val label = when (progress.stage) {
        LosslessVerifyStage.VERIFYING -> if (progress.queueTotal > 1) {
            stringResource(
                R.string.lossless_verifying_progress_multi,
                progress.provider.label,
                progress.queueIndex,
                progress.queueTotal,
            )
        } else {
            stringResource(R.string.lossless_verifying_progress, progress.provider.label)
        }
        LosslessVerifyStage.EXCHANGING -> stringResource(
            R.string.lossless_verifying_exchanging,
            progress.provider.label,
        )
        LosslessVerifyStage.RENEWING -> stringResource(
            R.string.lossless_verifying_renewing,
            progress.provider.label,
        )
    }
    Surface(
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.94f),
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 6.dp,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.14f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.inverseOnSurface,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A WebView that is there for the page to run in, never to be seen or touched. */
private class UnseenWebView(context: Context) : WebView(context) {
    init {
        alpha = 0f
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    // Touches go to the app underneath.
    override fun dispatchTouchEvent(event: MotionEvent) = false
}

/**
 * [provider]'s check without a page: the broker may grant a session outright, or its
 * challenge may pass by itself in an unseen, screen-sized WebView. [onNeedsPerson]
 * after [SILENT_MS]; [onDone] once it passed or failed. With the app in the background
 * it stops at once, and starts over when the app is back.
 */
@Composable
private fun SilentLosslessVerify(provider: LosslessProvider, onDone: () -> Unit, onNeedsPerson: (String?) -> Unit) {
    val context = LocalContext.current
    val root = LocalView.current.rootView as? ViewGroup
    val scope = rememberCoroutineScope()
    val queuePositions by LosslessAutoVerify.queuePositions.collectAsStateWithLifecycle()
    val position = queuePositions[provider] ?: LosslessQueuePosition(index = 1, total = 1)
    var url by remember { mutableStateOf<String?>(null) }
    var exchanging by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf(false) }
    var settled by remember { mutableStateOf(false) }
    var tries by remember { mutableIntStateOf(0) }
    val unseen = remember { AtomicReference<WebView?>(null) }
    fun clearIndicators() {
        LosslessAutoVerify.clearProgress(provider)
        LosslessReminderAlarms.cancelVerifying(context, provider)
    }
    fun drop() {
        unseen.getAndSet(null)?.let {
            root?.removeView(it)
            it.destroy()
        }
    }

    val stage = silentVerifyStage(
        exchanging = exchanging,
        stopped = stopped,
        needsPerson = false,
        settled = settled,
    )
    LaunchedEffect(provider, stage, position) {
        if (stage != null) {
            LosslessAutoVerify.reportStage(provider, stage)
            LosslessReminderAlarms.showVerifying(
                context = context,
                provider = provider,
                stage = stage,
                queueIndex = position.index,
                queueTotal = position.total,
            )
        } else {
            clearIndicators()
        }
    }
    DisposableEffect(provider) {
        onDispose { clearIndicators() }
    }

    // Done here, not by leaving the composition: nothing recomposes while the app is stopped.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (!exchanging) {
            TrackLog.d(TAG, "Auto verify ${provider.label}: stopped, app in the background")
            stopped = true
            clearIndicators()
            drop()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (stopped) {
            stopped = false
            url = null
            tries++
        }
    }

    LaunchedEffect(provider, tries) {
        runCatchingCancellable { provider.session.verificationUrl() }
            .onSuccess {
                if (it.isNotEmpty()) {
                    url = it
                } else {
                    TrackLog.d(TAG, "Auto verify ${provider.label}: granted outright")
                    settled = true
                    clearIndicators()
                    Toast.makeText(context, context.getString(R.string.lossless_verified_toast, provider.label), Toast.LENGTH_SHORT).show()
                    onDone()
                }
            }
            .onFailure {
                TrackLog.d(TAG, "Auto verify ${provider.label}: bootstrap failed")
                settled = true
                clearIndicators()
                toastVerifyFailed(context, provider, it.message)
                onDone()
            }
    }

    val current = url ?: return
    if (root == null) {
        LaunchedEffect(Unit) {
            settled = true
            clearIndicators()
            onNeedsPerson(current)
        }
        return
    }
    val gate = remember(current, tries) { SilentVerifyGate() }
    DisposableEffect(current, tries) {
        val view = UnseenWebView(context).loadVerification(current) { grant ->
            if (!gate.tryClaimGrant()) return@loadVerification
            TrackLog.d(TAG, "Auto verify ${provider.label}: passed without a person")
            exchanging = true
            scope.exchangeGrant(context, provider, grant) {
                settled = true
                onDone()
            }
        }
        root.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        unseen.set(view)
        onDispose { drop() }
    }
    LaunchedEffect(current, tries) {
        delay(SILENT_MS)
        if (!stopped && gate.tryClaimManualFallback()) {
            TrackLog.d(TAG, "Auto verify ${provider.label}: needs a person")
            settled = true
            clearIndicators()
            onNeedsPerson(current)
        }
    }
}
