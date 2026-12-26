package com.music.bitchord.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.sources.BootstrapResult
import com.music.bitchord.data.sources.ForegroundReturnAction
import com.music.bitchord.data.sources.InFlightKind
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.data.sources.LosslessRenewLink
import com.music.bitchord.data.sources.LosslessVerifyProgress
import com.music.bitchord.data.sources.LosslessVerifyStage
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.resolveForegroundReturn
import com.music.bitchord.ui.icons.SfIcons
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

/** Chooses which active progress card should be shown over the app. */
internal fun resolveBannerProgress(
    autoProgress: LosslessVerifyProgress?,
    renewProgress: LosslessVerifyProgress?,
): LosslessVerifyProgress? = autoProgress ?: renewProgress

/** Computed display state for the top lossless verification banner card. */
internal data class VerifyBannerUiState(
    val visible: Boolean,
    val progress: LosslessVerifyProgress?,
    val showQueueChip: Boolean,
    val determinateFraction: Float?,
)

/**
 * Resolves banner visibility, queue chip (`1/2`), and determinate progress fraction.
 * Uses `(index - 0.5f) / total` for multi-provider batches so `1/2` renders as 25% rather than 0%.
 * Suppresses the banner whenever [LosslessVerifyDialog] is visible (including `finishing` and its
 * closing transition).
 */
internal fun resolveVerifyBannerUiState(
    progress: LosslessVerifyProgress?,
    dismissed: Boolean,
    dialogVisible: Boolean = false,
): VerifyBannerUiState {
    if (progress == null || dismissed || dialogVisible) {
        return VerifyBannerUiState(
            visible = false,
            progress = null,
            showQueueChip = false,
            determinateFraction = null,
        )
    }
    val showChip = progress.stage == LosslessVerifyStage.VERIFYING && progress.queueTotal > 1
    val fraction = if (showChip) {
        ((progress.queueIndex - 0.5f) / progress.queueTotal.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }
    return VerifyBannerUiState(
        visible = true,
        progress = progress,
        showQueueChip = showChip,
        determinateFraction = fraction,
    )
}

/** Whether `ON_STOP` means the app actually moved to the background rather than recreating for a config change. */
internal fun shouldStopSilentVerifyOnStop(
    isChangingConfigurations: Boolean,
    exchanging: Boolean,
    settled: Boolean,
): Boolean = !isChangingConfigurations && !exchanging && !settled

internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

/** How long the check may try without a person before it is shown. */
private const val SILENT_MS = 12_000L
/** Grace window matching Android Dialog's window fade-out so the banner never flashes under a closing dialog. */
private const val DIALOG_CLOSE_SETTLE_MS = 250L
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
    val manualRequested by LosslessAutoVerify.manualVerifyRequested.collectAsStateWithLifecycle()
    val dialogVisibleProviders by LosslessAutoVerify.dialogVisible.collectAsStateWithLifecycle()
    val provider = pending.firstOrNull()
    if (provider != null) {
        key(provider) {
            val initialManual = remember(provider) { LosslessAutoVerify.consumeManualVerify(provider) }
            var needsPerson by remember { mutableStateOf(initialManual.first) }
            var challengeUrl by remember { mutableStateOf(initialManual.second) }
            LaunchedEffect(provider, manualRequested) {
                if (provider in manualRequested) {
                    val (direct, cachedUrl) = LosslessAutoVerify.consumeManualVerify(provider)
                    if (direct) {
                        if (!cachedUrl.isNullOrBlank()) challengeUrl = cachedUrl
                        needsPerson = true
                    }
                }
            }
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
        dialogVisible = dialogVisibleProviders.isNotEmpty(),
    )
}

@Composable
private fun LosslessVerifyProgressOverlay(
    progress: LosslessVerifyProgress?,
    dialogVisible: Boolean,
) {
    var dismissed by remember { mutableStateOf(false) }
    if (progress == null && dismissed) {
        dismissed = false
    }
    var dialogSettling by remember { mutableStateOf(dialogVisible) }
    if (dialogVisible && !dialogSettling) {
        dialogSettling = true
    }
    LaunchedEffect(dialogVisible) {
        if (dialogVisible) {
            dialogSettling = true
        } else if (dialogSettling) {
            delay(DIALOG_CLOSE_SETTLE_MS)
            dialogSettling = false
        }
    }
    val uiState = resolveVerifyBannerUiState(
        progress = progress,
        dismissed = dismissed,
        dialogVisible = dialogVisible || dialogSettling,
    )
    var displayed by remember { mutableStateOf<VerifyBannerUiState?>(null) }
    if (uiState.visible) {
        displayed = uiState
    }
    // No scrim or pointerInput: every touch outside the card passes straight through to BitChordApp.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(top = 10.dp, start = 16.dp, end = 16.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = uiState.visible,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
        ) {
            displayed?.let { item ->
                LosslessVerifyProgressCard(
                    uiState = item,
                    onDismiss = { dismissed = true },
                )
            }
        }
    }
}

@Composable
private fun LosslessVerifyProgressCard(
    uiState: VerifyBannerUiState,
    onDismiss: () -> Unit,
) {
    val progress = uiState.progress ?: return
    val title = when (progress.stage) {
        LosslessVerifyStage.VERIFYING -> if (uiState.showQueueChip) {
            stringResource(R.string.lossless_verifying_banner_multi_title)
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
    val subtitle = when (progress.stage) {
        LosslessVerifyStage.VERIFYING -> if (uiState.showQueueChip) {
            stringResource(R.string.lossless_verifying_banner_multi_subtitle, progress.provider.label)
        } else {
            stringResource(R.string.lossless_verifying_banner_subtitle)
        }
        LosslessVerifyStage.EXCHANGING -> stringResource(R.string.lossless_verifying_banner_exchanging_subtitle)
        LosslessVerifyStage.RENEWING -> stringResource(R.string.lossless_verifying_banner_renewing_subtitle)
    }
    val hideLabel = stringResource(R.string.lossless_verify_banner_hide)
    val queueLabel = if (uiState.showQueueChip) "${progress.queueIndex}/${progress.queueTotal}" else null
    val announcement = listOfNotNull(title, subtitle, queueLabel).joinToString(", ")

    Surface(
        onClick = onDismiss,
        modifier = Modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
                contentDescription = announcement
                onClick(label = hideLabel) {
                    onDismiss()
                    true
                }
            },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = SfIcons.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (queueLabel != null) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Text(
                            text = queueLabel,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
                Icon(
                    imageVector = SfIcons.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
            val fraction = uiState.determinateFraction
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.outline,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.outline,
                )
            }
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
    val queuePositions by LosslessAutoVerify.queuePositions.collectAsStateWithLifecycle()
    val position = queuePositions[provider]
    var url by remember { mutableStateOf<String?>(null) }
    var exchanging by remember {
        mutableStateOf(LosslessAutoVerify.inFlight.value[provider] == InFlightKind.EXCHANGING)
    }
    var stopped by remember { mutableStateOf(false) }
    var settled by remember { mutableStateOf(false) }
    var tries by remember { mutableIntStateOf(0) }
    val unseen = remember { AtomicReference<WebView?>(null) }
    fun clearIndicators() {
        LosslessAutoVerify.clearProgress(provider)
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
        } else if (LosslessAutoVerify.inFlight.value[provider] != InFlightKind.EXCHANGING) {
            clearIndicators()
        }
    }
    DisposableEffect(provider) {
        onDispose {
            if (LosslessAutoVerify.inFlight.value[provider] != InFlightKind.EXCHANGING) {
                clearIndicators()
            }
        }
    }

    // Done here, not by leaving the composition: nothing recomposes while the app is stopped.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        val changingConfig = context.findActivity()?.isChangingConfigurations == true
        if (changingConfig) {
            drop()
        } else if (shouldStopSilentVerifyOnStop(isChangingConfigurations = false, exchanging = exchanging, settled = settled)) {
            TrackLog.d(TAG, "Auto verify ${provider.label}: stopped, app in the background")
            stopped = true
            clearIndicators()
            drop()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (stopped) {
            val (directNeeds, cachedUrl) = LosslessAutoVerify.consumeManualVerify(provider)
            when (
                resolveForegroundReturn(
                    verified = provider.session.verified.value,
                    inFlight = LosslessAutoVerify.inFlight.value[provider],
                    directNeedsPerson = directNeeds,
                )
            ) {
                ForegroundReturnAction.ALREADY_VERIFIED_DONE -> {
                    settled = true
                    clearIndicators()
                    onDone()
                }
                ForegroundReturnAction.WAIT_IN_FLIGHT_EXCHANGE -> {
                    exchanging = true
                    stopped = false
                }
                ForegroundReturnAction.AWAIT_IN_FLIGHT_BOOTSTRAP -> {
                    stopped = false
                    tries++
                }
                ForegroundReturnAction.OPEN_MANUAL_DIALOG -> {
                    settled = true
                    clearIndicators()
                    onNeedsPerson(cachedUrl)
                }
                ForegroundReturnAction.START_OR_RESUME_SILENT -> {
                    stopped = false
                    url = null
                    tries++
                }
            }
        }
    }

    LaunchedEffect(provider, tries) {
        if (settled || exchanging) return@LaunchedEffect
        if (provider.session.verified.value) {
            settled = true
            clearIndicators()
            onDone()
            return@LaunchedEffect
        }
        when (val result = LosslessAutoVerify.awaitBootstrap(provider)) {
            is BootstrapResult.Challenge -> {
                if (stopped || !LosslessAutoVerify.foreground.value) return@LaunchedEffect
                LosslessAutoVerify.recordChallengeUrl(provider, result.url)
                url = result.url
            }
            BootstrapResult.Granted -> {
                if (stopped || !LosslessAutoVerify.foreground.value) return@LaunchedEffect
                TrackLog.d(TAG, "Auto verify ${provider.label}: granted outright")
                settled = true
                clearIndicators()
                Toast.makeText(context, context.getString(R.string.lossless_verified_toast, provider.label), Toast.LENGTH_SHORT).show()
                onDone()
            }
            is BootstrapResult.Failed -> {
                if (stopped || !LosslessAutoVerify.foreground.value) return@LaunchedEffect
                TrackLog.d(TAG, "Auto verify ${provider.label}: bootstrap failed")
                settled = true
                clearIndicators()
                toastVerifyFailed(context, provider, result.message)
                onDone()
            }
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
        val view = UnseenWebView(context).loadVerification(
            url = current,
            onMainFrameError = { LosslessAutoVerify.clearChallengeUrl(provider, current) },
        ) { grant ->
            if (!gate.tryClaimGrant()) return@loadVerification
            TrackLog.d(TAG, "Auto verify ${provider.label}: passed without a person")
            exchanging = true
            LosslessAutoVerify.exchangeGrant(provider, grant) {
                settled = true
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
            LosslessAutoVerify.markChallengeTried(provider, current)
            settled = true
            clearIndicators()
            onNeedsPerson(current)
        }
    }
}
