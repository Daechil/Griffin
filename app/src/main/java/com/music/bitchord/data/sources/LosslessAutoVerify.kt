package com.music.bitchord.data.sources

import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.music.bitchord.MainScreenLifecycle
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.runCatchingCancellable
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext

/** Stage of an in-flight lossless verification or session renewal. */
enum class LosslessVerifyStage {
    VERIFYING,
    EXCHANGING,
    RENEWING,
}

/** Position of a queued provider inside the current verification batch (1-based). */
data class LosslessQueuePosition(
    val index: Int,
    val total: Int,
)

/** Active verification/renewal progress shown in the in-app banner and ongoing notification. */
data class LosslessVerifyProgress(
    val provider: LosslessProvider,
    val stage: LosslessVerifyStage,
    val queueIndex: Int = 1,
    val queueTotal: Int = 1,
)

/** Which network stage is currently in flight for a provider across foreground and background. */
enum class InFlightKind {
    BOOTSTRAP,
    EXCHANGING,
}

/** Single-flight result of `/bootstrap` for a provider. */
sealed interface BootstrapResult {
    data object Granted : BootstrapResult
    data class Challenge(val url: String) : BootstrapResult
    data class Failed(val message: String?) : BootstrapResult
}

/** Result of a background verification or background grant exchange. */
sealed interface BackgroundVerifyOutcome {
    data object Granted : BackgroundVerifyOutcome
    data class NeedsPerson(val challengeUrl: String?) : BackgroundVerifyOutcome
    data class Failed(val message: String?) : BackgroundVerifyOutcome
}

/** How the broker's page ended with nobody there to answer it. */
sealed interface ChallengeResult {
    data class Passed(val grant: String) : ChallengeResult
    data object NeedsPerson : ChallengeResult
    data class Unreachable(val message: String?) : ChallengeResult
}

/** What [com.music.bitchord.auth.SilentLosslessVerify] should do when returning to foreground. */
enum class ForegroundReturnAction {
    ALREADY_VERIFIED_DONE,
    WAIT_IN_FLIGHT_EXCHANGE,
    AWAIT_IN_FLIGHT_BOOTSTRAP,
    OPEN_MANUAL_DIALOG,
    START_OR_RESUME_SILENT,
}

/**
 * Progress notification diff computed from the previously shown progress, the current progress of
 * every provider, and whether the app is in the foreground.
 */
data class ProgressNotificationOps(
    val show: List<LosslessVerifyProgress>,
    val cancel: Set<LosslessProvider>,
    val nextShown: Map<LosslessProvider, LosslessVerifyProgress>,
)

/**
 * Decides whether background auto-verification should run for a provider.
 * Covers both session expiry while in background and leaving the app mid-foreground auto-verify,
 * while never interfering when the manual captcha dialog is open for that provider.
 */
internal fun shouldRunBackgroundVerify(
    wanted: Boolean,
    foreground: Boolean,
    verified: Boolean,
    expired: Boolean,
    inPending: Boolean,
    manualDialogOpen: Boolean = false,
): Boolean = wanted && !foreground && !verified && !manualDialogOpen && (expired || inPending)

/**
 * Everything in progress right now, at most one entry per provider. [LosslessAutoVerify.activeProgress]
 * holds one provider only, so a second one still on the wire is filled in from [inFlight]; session
 * renewals ([renewing]) come last. A bootstrap for an open captcha dialog is the listener's own, not ours.
 */
internal fun resolveBackgroundProgress(
    auto: LosslessVerifyProgress?,
    inFlight: Map<LosslessProvider, InFlightKind>,
    manualDialogOpen: Set<LosslessProvider>,
    renewLink: LosslessVerifyProgress?,
    renewing: Set<LosslessProvider>,
): Map<LosslessProvider, LosslessVerifyProgress> = buildMap {
    renewing.forEach { put(it, LosslessVerifyProgress(it, LosslessVerifyStage.RENEWING)) }
    renewLink?.let { put(it.provider, it) }
    inFlight.forEach { (provider, kind) ->
        when (kind) {
            InFlightKind.EXCHANGING -> put(provider, LosslessVerifyProgress(provider, LosslessVerifyStage.EXCHANGING))
            InFlightKind.BOOTSTRAP -> if (provider !in manualDialogOpen) {
                put(provider, LosslessVerifyProgress(provider, LosslessVerifyStage.VERIFYING))
            }
        }
    }
    auto?.let { put(it.provider, it) }
}

/**
 * Computes progress notification operations so that:
 * - Foreground never shows a progress notification (banner only) and cancels any previously shown one.
 * - Only providers for which a progress notification was actually shown are cancelled (so the initial
 *   empty startup emission is a no-op and never wipes pre-existing notifications).
 * - A provider whose progress did not change is not posted again.
 */
internal fun resolveProgressNotificationOps(
    prevShown: Map<LosslessProvider, LosslessVerifyProgress>,
    active: Map<LosslessProvider, LosslessVerifyProgress>,
    foreground: Boolean,
): ProgressNotificationOps {
    val next = if (foreground) emptyMap() else active
    return ProgressNotificationOps(
        show = next.values.filter { prevShown[it.provider] != it },
        cancel = prevShown.keys - next.keys,
        nextShown = next,
    )
}

/** Decides what [com.music.bitchord.auth.SilentLosslessVerify] should do upon foreground return. */
internal fun resolveForegroundReturn(
    verified: Boolean,
    inFlight: InFlightKind?,
    directNeedsPerson: Boolean,
): ForegroundReturnAction = when {
    verified -> ForegroundReturnAction.ALREADY_VERIFIED_DONE
    inFlight == InFlightKind.EXCHANGING -> ForegroundReturnAction.WAIT_IN_FLIGHT_EXCHANGE
    inFlight == InFlightKind.BOOTSTRAP -> ForegroundReturnAction.AWAIT_IN_FLIGHT_BOOTSTRAP
    directNeedsPerson -> ForegroundReturnAction.OPEN_MANUAL_DIALOG
    else -> ForegroundReturnAction.START_OR_RESUME_SILENT
}

/**
 * Decides whether a verification or renewal transition should dismiss any stale result
 * notification (needs-person / failure) on the result ID:
 * - Returning to the app without verification (`!becameVerified && !renewed`) keeps still-valid alerts.
 * - Foreground verification (automatic, dialog) or renewal, or background external verification dismisses stale alerts.
 * - A background renewal posts its own completion notice, which replaces the result ID.
 * - Background auto-verify / grant exchange success (`!foreground && backgroundSuccessActive`) keeps
 *   the success notification that already replaces the result ID.
 */
internal fun shouldDismissResultNotificationOnVerified(
    becameVerified: Boolean,
    renewed: Boolean,
    foreground: Boolean,
    backgroundSuccessActive: Boolean,
): Boolean = when {
    renewed -> foreground
    !becameVerified -> false
    !foreground && backgroundSuccessActive -> false
    else -> true
}

/**
 * KO: the listener's choice to keep Tidal and Qobuz verified without going to
 * Sources. With it on, an ended session leaves the source's switch on: while
 * the app is open a theme-coloured top banner tracks silent checks (and hands
 * off to the manual captcha dialog when needed), and while in the background the
 * same check runs with no screen: a quiet progress notification follows it, and a
 * single result alert per source says how it ended.
 */
object LosslessAutoVerify {
    private const val KEY = "ko_auto_verify"
    private const val TAG = "BitChord"

    /** How long a broker challenge URL stays reusable before a fresh `/bootstrap` is required. */
    internal const val CHALLENGE_URL_TTL_MS = 3 * 60_000L
    private const val FOREGROUND_GRACE_MS = 1_500L

    /** Waits before a check that failed in the background (no network, a busy broker) is tried again. */
    internal val RETRY_DELAYS_MS = listOf(1L, 5L, 15L, 30L, 60L).map { it * 60_000L }

    /** [tried]: the page was already opened and did not pass by itself. */
    private data class CachedChallenge(
        val url: String,
        val recordedAtMs: Long,
        val tried: Boolean = false,
    )

    private class ActiveExchange(
        val job: Job,
        val listeners: MutableList<() -> Unit>,
        var settled: Boolean = false,
    )

    private val queueLock = Any()
    private val bgSequenceMutex = Mutex()
    private val fallbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var batchCompleted = 0
    private var batchTotal = 0

    private val lastChallengeUrl = mutableMapOf<LosslessProvider, CachedChallenge>()
    private val alertedProviders = mutableSetOf<LosslessProvider>()
    private val backgroundSuccessPosted = mutableSetOf<LosslessProvider>()
    private val activeBootstraps = mutableMapOf<LosslessProvider, Deferred<BootstrapResult>>()
    private val activeExchanges = mutableMapOf<LosslessProvider, ActiveExchange>()
    private val activeChallenges = mutableMapOf<LosslessProvider, Deferred<ChallengeResult>>()

    /** Monotonic deep-sleep-aware clock seam in milliseconds for deterministic JVM unit tests. */
    internal var clock: () -> Long = SystemClock::elapsedRealtime

    @Volatile private var appScope: CoroutineScope? = null
    @Volatile private var backgroundOutcomeCallback: (LosslessProvider, BackgroundVerifyOutcome, Boolean) -> Unit =
        { _, _, _ -> }
    @Volatile private var foregroundResultCallback: (LosslessProvider, Boolean, String?) -> Unit =
        { _, _, _ -> }

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _pending = MutableStateFlow<List<LosslessProvider>>(emptyList())
    val pending: StateFlow<List<LosslessProvider>> = _pending.asStateFlow()

    private val _queuePositions = MutableStateFlow<Map<LosslessProvider, LosslessQueuePosition>>(emptyMap())
    val queuePositions: StateFlow<Map<LosslessProvider, LosslessQueuePosition>> = _queuePositions.asStateFlow()

    private val _activeProgress = MutableStateFlow<LosslessVerifyProgress?>(null)
    val activeProgress: StateFlow<LosslessVerifyProgress?> = _activeProgress.asStateFlow()

    private val _foreground = MutableStateFlow(false)
    val foreground: StateFlow<Boolean> = _foreground.asStateFlow()

    /** The app's screen as [_foreground] has it, with how often it was opened: a short visit leaves only the count changed. */
    private data class AppScreen(val open: Boolean = false, val visits: Int = 0)

    private val _screen = MutableStateFlow(AppScreen())

    private fun setForeground(open: Boolean) {
        _foreground.value = open
        _screen.update { if (open && !it.open) AppScreen(open = true, visits = it.visits + 1) else it.copy(open = open) }
    }

    private val _inFlight = MutableStateFlow<Map<LosslessProvider, InFlightKind>>(emptyMap())
    val inFlight: StateFlow<Map<LosslessProvider, InFlightKind>> = _inFlight.asStateFlow()

    private val _manualDialogOpen = MutableStateFlow<Set<LosslessProvider>>(emptySet())
    internal val manualDialogOpen: StateFlow<Set<LosslessProvider>> = _manualDialogOpen.asStateFlow()

    /**
     * Tracks whether [com.music.bitchord.auth.LosslessVerifyDialog] is currently mounted on screen
     * (including `finishing == true`). Kept separate from [manualDialogOpen] so background handoff
     * rules during token exchange remain unaffected while the top banner stays hidden behind the dialog.
     */
    private val _dialogVisible = MutableStateFlow<Set<LosslessProvider>>(emptySet())
    internal val dialogVisible: StateFlow<Set<LosslessProvider>> = _dialogVisible.asStateFlow()

    private val _manualVerifyRequested = MutableStateFlow<Set<LosslessProvider>>(emptySet())
    internal val manualVerifyRequested: StateFlow<Set<LosslessProvider>> = _manualVerifyRequested.asStateFlow()

    /** Follows whether the app's own screen is up: the lock screen player is not, see [MainScreenLifecycle]. */
    private val foregroundObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = setForeground(true)
        override fun onStop(owner: LifecycleOwner) = setForeground(false)
    }

    /** After [LosslessStore] is wired. */
    fun load() {
        _enabled.value = LosslessStore.read(KEY) == "1"
    }

    /**
     * After [SourceRegistry.init], with [scope] on the main thread. This is called
     * from the startup thread, so the observer is added from [scope]: a
     * lifecycle throws for one added on any other thread, and auto verify would
     * then never see the app open.
     *
     * [runChallenge] opens the broker's page in the background; without it, a challenge goes straight to a person.
     */
    fun install(
        scope: CoroutineScope,
        onBackgroundOutcome: (LosslessProvider, BackgroundVerifyOutcome, Boolean) -> Unit = { _, _, _ -> },
        onForegroundResult: (LosslessProvider, Boolean, String?) -> Unit = { _, _, _ -> },
        onProgressNotificationOps: (ProgressNotificationOps) -> Unit = {},
        onSourceCancelled: (LosslessProvider) -> Unit = {},
        onVerifiedDismissResult: (LosslessProvider) -> Unit = {},
        onBackgroundRenewed: (LosslessProvider, Long) -> Unit = { _, _ -> },
        onForegroundEntered: () -> Unit = {},
        verificationUrl: suspend (LosslessProvider) -> String = { it.session.verificationUrl() },
        runChallenge: suspend (LosslessProvider, String) -> ChallengeResult = { _, _ -> ChallengeResult.NeedsPerson },
        observe: (DefaultLifecycleObserver) -> Unit = { MainScreenLifecycle.lifecycle.addObserver(it) },
    ) {
        appScope = scope
        backgroundOutcomeCallback = onBackgroundOutcome
        foregroundResultCallback = onForegroundResult

        scope.launch {
            runCatching { observe(foregroundObserver) }
                .onFailure { TrackLog.w(TAG, "Auto verify can't follow the app's foreground", it) }
        }

        // A renewal can land during a cold start, before the first onStart; its notice must not outlive the opening.
        scope.launch { _foreground.collect { open -> if (open) onForegroundEntered() } }

        // Central progress notification sync: notifications only in background, and only cancel
        // providers that actually had a progress notification posted.
        scope.launch {
            var prevShown = emptyMap<LosslessProvider, LosslessVerifyProgress>()
            // `verified` drops at once when the source is switched off, before the abandoned request returns.
            val renewing = combine(
                LosslessProvider.all.map { provider ->
                    combine(provider.session.renewing, provider.session.verified) { active, held ->
                        provider.takeIf { active && held }
                    }
                },
            ) { it.filterNotNull().toSet() }
            val active = combine(
                _activeProgress, _inFlight, _manualDialogOpen, LosslessRenewLink.activeProgress, renewing,
                ::resolveBackgroundProgress,
            )
            combine(_foreground, active, ::Pair).distinctUntilChanged().collect { (fg, progress) ->
                val ops = resolveProgressNotificationOps(prevShown, progress, fg)
                prevShown = ops.nextShown
                if (ops.show.isNotEmpty() || ops.cancel.isNotEmpty()) {
                    onProgressNotificationOps(ops)
                }
            }
        }

        LosslessProvider.all.forEach { provider ->
            val wanted = combine(_enabled, SourceRegistry.configs) { on, configs ->
                on && configs.any { it.kind == LosslessSource.kindOf(provider) && it.enabled }
            }.distinctUntilChanged()

            scope.launch {
                combine(wanted, _foreground, provider.session.verified) { on, open, verified ->
                    on && open && !verified
                }.distinctUntilChanged().collect { due -> if (due) request(provider) }
            }

            // Verified or renewed -> reset alert sound suppression and dismiss stale
            // needs-person/failure result notifications (while preserving a background success alert).
            // A renewal that lands in the background says so, whichever path ran it.
            scope.launch {
                var wasVerified = provider.session.verified.value
                var lastKnownExpiry = provider.session.expiresAtMs.value
                var sawNullExpiryWhileVerified = wasVerified && lastKnownExpiry == null
                combine(provider.session.verified, provider.session.expiresAtMs) { verified, expiry ->
                    verified to expiry
                }.distinctUntilChanged().collect { (verified, expiry) ->
                    val prevExpiry = lastKnownExpiry
                    val becameVerified = verified && !wasVerified
                    val renewed = verified && wasVerified && expiry != null &&
                        ((prevExpiry != null && expiry > prevExpiry) || sawNullExpiryWhileVerified)
                    wasVerified = verified
                    if (!verified) {
                        lastKnownExpiry = null
                        sawNullExpiryWhileVerified = false
                        synchronized(queueLock) {
                            backgroundSuccessPosted.remove(provider)
                        }
                    } else {
                        if (expiry != null) {
                            lastKnownExpiry = expiry
                            sawNullExpiryWhileVerified = false
                        } else {
                            sawNullExpiryWhileVerified = true
                        }
                        if (becameVerified || renewed) {
                            val bgSuccessActive = synchronized(queueLock) {
                                alertedProviders.remove(provider)
                                lastChallengeUrl.remove(provider)
                                _manualVerifyRequested.value = _manualVerifyRequested.value - provider
                                _inFlight.value[provider] != null || provider in backgroundSuccessPosted
                            }
                            if (
                                shouldDismissResultNotificationOnVerified(
                                    becameVerified = becameVerified,
                                    renewed = renewed,
                                    foreground = _foreground.value,
                                    backgroundSuccessActive = bgSuccessActive,
                                )
                            ) {
                                onVerifiedDismissResult(provider)
                            }
                            if (renewed && !_foreground.value) onBackgroundRenewed(provider, expiry)
                        }
                    }
                }
            }

            // Source switched off (or auto verify off): drop any pending or in-flight check
            // and reset alert sound suppression so the next unverified window alerts normally.
            // Only act on a true -> false transition so an initial startup `false` never wipes
            // pre-existing session-expiry reminder notifications sharing the same notification ID.
            scope.launch {
                var wasWanted = false
                wanted.collect { isWanted ->
                    if (wasWanted && !isWanted) {
                        cancelProviderState(provider)
                        onSourceCancelled(provider)
                    }
                    wasWanted = isWanted
                }
            }

            // Unified background auto-verify trigger: handles both background expiry and leaving
            // mid-foreground check, while skipping providers whose manual captcha dialog is open.
            val inPending = _pending.map { provider in it }.distinctUntilChanged()
            val manualOpen = _manualDialogOpen.map { provider in it }.distinctUntilChanged()
            scope.launch {
                combine(
                    wanted,
                    _screen,
                    provider.session.verified,
                    provider.session.expired,
                    inPending,
                ) { isWanted, screen, verified, expired, pendingNow ->
                    BackgroundTriggerSnapshot(isWanted, screen, verified, expired, pendingNow)
                }.combine(manualOpen) { snap, dialogOpen ->
                    val due = shouldRunBackgroundVerify(
                        wanted = snap.wanted,
                        foreground = snap.screen.open,
                        verified = snap.verified,
                        expired = snap.expired,
                        inPending = snap.inPending,
                        manualDialogOpen = dialogOpen,
                    )
                    // Nothing is collected while a check runs, so an app opened and left meanwhile shows only in the visits.
                    due to snap.screen.visits
                }.distinctUntilChanged().collect { (due, _) ->
                    if (due) {
                        verifyInBackground(provider) {
                            tryInBackground(
                                provider = provider,
                                verificationUrl = verificationUrl,
                                runChallenge = runChallenge,
                                onOutcome = onBackgroundOutcome,
                                stillWanted = { switchedOn(provider) },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun switchedOn(provider: LosslessProvider): Boolean = _enabled.value && SourceRegistry.configs.value.any {
        it.kind == LosslessSource.kindOf(provider) && it.enabled
    }

    /**
     * Runs [attempt] while [provider]'s check is due, and again after each of [RETRY_DELAYS_MS] while it fails:
     * nothing else would, since a source that stays due is never reported due twice. One that needs a person
     * has said so, and waits for them.
     */
    private suspend fun verifyInBackground(provider: LosslessProvider, attempt: suspend () -> BackgroundVerifyOutcome?) {
        fun due(retry: Boolean) = shouldRunBackgroundVerify(
            wanted = switchedOn(provider),
            foreground = _foreground.value,
            verified = provider.session.verified.value,
            // The failed attempt left the queue, but is still owed its retry.
            expired = provider.session.expired.value || retry,
            inPending = provider in _pending.value,
            manualDialogOpen = provider in _manualDialogOpen.value,
        )
        val visits = _screen.value.visits
        for (wait in listOf(0L) + RETRY_DELAYS_MS) {
            val retry = wait > 0L
            if (retry) {
                val called = withTimeoutOrNull(wait) {
                    // After a visit to the app the check starts over, with its waits.
                    combine(
                        _screen, _enabled, SourceRegistry.configs, provider.session.verified, _manualDialogOpen,
                    ) { screen, _, _, _, _ -> screen.visits == visits && due(retry = true) }.first { !it }
                }
                if (called != null) return
            }
            val outcome = bgSequenceMutex.withLock {
                if (!due(retry)) return
                try {
                    attempt()
                } catch (e: CancellationException) {
                    // Cancelling the shared bootstrap Deferred when a source or
                    // auto-verify is toggled off must not kill this collector;
                    // rethrow only if the collector's own scope was cancelled.
                    coroutineContext.ensureActive()
                    null
                }
            }
            if (outcome !is BackgroundVerifyOutcome.Failed) return
        }
    }

    private data class BackgroundTriggerSnapshot(
        val wanted: Boolean,
        val screen: AppScreen,
        val verified: Boolean,
        val expired: Boolean,
        val inPending: Boolean,
    )

    private fun cancelProviderState(provider: LosslessProvider) {
        val bootstrapToCancel: Deferred<BootstrapResult>?
        val challengeToCancel: Deferred<ChallengeResult>?
        synchronized(queueLock) {
            bootstrapToCancel = activeBootstraps.remove(provider)
            challengeToCancel = activeChallenges.remove(provider)
            if (_inFlight.value[provider] == InFlightKind.BOOTSTRAP) {
                _inFlight.value = _inFlight.value - provider
            }
            lastChallengeUrl.remove(provider)
            alertedProviders.remove(provider)
            _manualDialogOpen.value = _manualDialogOpen.value - provider
            _manualVerifyRequested.value = _manualVerifyRequested.value - provider
        }
        bootstrapToCancel?.cancel()
        challengeToCancel?.cancel()
        finished(provider)
    }

    /**
     * Single-flight `/bootstrap` per [provider]: concurrent foreground and background callers
     * share one in-flight broker call instead of sending duplicate requests.
     */
    internal suspend fun awaitBootstrap(
        provider: LosslessProvider,
        verificationUrl: suspend (LosslessProvider) -> String = { it.session.verificationUrl() },
    ): BootstrapResult {
        val hostScope = appScope ?: CoroutineScope(
            SupervisorJob() + (coroutineContext[ContinuationInterceptor] ?: Dispatchers.Default),
        )
        var startedHere = false
        val deferred: Deferred<BootstrapResult> = synchronized(queueLock) {
            activeBootstraps[provider]?.takeIf { it.isActive }?.let { return@synchronized it }
            val created = hostScope.async(start = CoroutineStart.LAZY) {
                runCatchingCancellable { verificationUrl(provider) }.fold(
                    onSuccess = { url ->
                        if (url.isEmpty()) {
                            synchronized(queueLock) {
                                if (!_foreground.value) backgroundSuccessPosted.add(provider)
                                lastChallengeUrl.remove(provider)
                                alertedProviders.remove(provider)
                            }
                            BootstrapResult.Granted
                        } else {
                            recordChallengeUrl(provider, url)
                            BootstrapResult.Challenge(url)
                        }
                    },
                    onFailure = { error -> BootstrapResult.Failed(error.message) },
                )
            }
            activeBootstraps[provider] = created
            _inFlight.value = _inFlight.value + (provider to InFlightKind.BOOTSTRAP)
            created.invokeOnCompletion {
                synchronized(queueLock) {
                    if (activeBootstraps[provider] === created) {
                        activeBootstraps.remove(provider)
                        if (_inFlight.value[provider] == InFlightKind.BOOTSTRAP) {
                            _inFlight.value = _inFlight.value - provider
                        }
                    }
                }
            }
            startedHere = true
            created
        }
        if (startedHere) deferred.start()
        return deferred.await()
    }

    /**
     * Runs `/session/exchange` inside the application-lifetime scope so leaving the app,
     * configuration changes, or closing the captcha dialog never cancels a one-use grant.
     * Routes the final feedback to foreground Toast or background result notification.
     */
    internal fun exchangeGrant(
        provider: LosslessProvider,
        grant: String,
        complete: suspend (LosslessProvider, String) -> Unit = { p, g -> p.session.completeGrant(g) },
        startImmediately: Boolean = true,
        onComplete: () -> Unit = {},
    ): Job {
        val scope = appScope ?: fallbackScope
        var createdEntry: ActiveExchange? = null
        val entry = synchronized(queueLock) {
            // Check !isCompleted rather than isActive so a LAZY job registered before start()
            // still coalesces a second call instead of launching a duplicate one-use grant exchange.
            activeExchanges[provider]?.takeIf { !it.job.isCompleted }?.let { active ->
                active.listeners.add(onComplete)
                return@synchronized active
            }
            _manualDialogOpen.value = _manualDialogOpen.value - provider
            // Drop the one-use challenge URL as soon as exchange starts so a failed exchange
            // never re-uses a spent URL on subsequent background checks or dialog opens.
            lastChallengeUrl.remove(provider)
            _inFlight.value = _inFlight.value + (provider to InFlightKind.EXCHANGING)

            lateinit var holder: ActiveExchange
            val created = scope.launch(start = CoroutineStart.LAZY) {
                var succeeded = false
                var discarded = false
                var cancelled = false
                var errorMessage: String? = null
                var completionCallbacks: List<() -> Unit>? = null
                try {
                    complete(provider, grant)
                    if (provider.session.verified.value) {
                        succeeded = true
                    } else {
                        // Source was turned off (session.forget()) mid-exchange: completeGrant
                        // discarded the session silently, so do not announce success or failure.
                        discarded = true
                    }
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                } catch (e: Exception) {
                    errorMessage = e.message
                } finally {
                    completionCallbacks = settleExchange(
                        provider = provider,
                        entry = holder,
                        succeeded = succeeded,
                    )
                    clearProgress(provider)
                    if (cancelled && completionCallbacks != null) {
                        finished(provider)
                        completionCallbacks.forEach { it() }
                    }
                }

                if (!discarded) {
                    if (_foreground.value) {
                        foregroundResultCallback(provider, succeeded, errorMessage)
                    } else if (succeeded) {
                        backgroundOutcomeCallback(provider, BackgroundVerifyOutcome.Granted, false)
                    } else {
                        val alreadyAlerted = markAndCheckAlreadyAlerted(provider)
                        backgroundOutcomeCallback(provider, BackgroundVerifyOutcome.Failed(errorMessage), alreadyAlerted)
                    }
                }
                finished(provider)
                completionCallbacks?.forEach { it() }
            }
            holder = ActiveExchange(created, mutableListOf(onComplete))
            activeExchanges[provider] = holder
            createdEntry = holder
            holder
        }
        createdEntry?.let { created ->
            // Handles cancellation before start() (when the coroutine body never enters) as well
            // as any already-cancelled scope, outside queueLock so callbacks never run under lock.
            created.job.invokeOnCompletion {
                val callbacks = settleExchange(
                    provider = provider,
                    entry = created,
                    succeeded = false,
                )
                if (callbacks != null) {
                    clearProgress(provider)
                    finished(provider)
                    callbacks.forEach { it() }
                }
            }
            if (startImmediately && !created.job.isCompleted) {
                reportStage(provider, LosslessVerifyStage.EXCHANGING)
                created.job.start()
            }
        }
        return entry.job
    }

    /**
     * Atomically settles [entry] at most once, clearing active tracking and `_inFlight` and
     * returning the drained completion listeners — or `null` if [entry] was already settled.
     */
    private fun settleExchange(
        provider: LosslessProvider,
        entry: ActiveExchange,
        succeeded: Boolean,
    ): List<() -> Unit>? = synchronized(queueLock) {
        if (entry.settled) return null
        entry.settled = true
        if (succeeded && !_foreground.value) {
            backgroundSuccessPosted.add(provider)
        }
        if (activeExchanges[provider] === entry) {
            activeExchanges.remove(provider)
            if (_inFlight.value[provider] == InFlightKind.EXCHANGING) {
                _inFlight.value = _inFlight.value - provider
            }
        }
        if (succeeded) {
            lastChallengeUrl.remove(provider)
            alertedProviders.remove(provider)
            _manualVerifyRequested.value = _manualVerifyRequested.value - provider
        }
        entry.listeners.toList().also { entry.listeners.clear() }
    }

    /**
     * Runs [action] once any currently active grant exchange for [provider] settles,
     * or immediately if no exchange is running. Lets the Sources screen defer turning
     * off a switch when the user closes the captcha dialog while the exchange is in flight.
     */
    internal fun afterActiveExchange(provider: LosslessProvider, action: () -> Unit) {
        val deferred = synchronized(queueLock) {
            val active = activeExchanges[provider]
            if (active != null && !active.settled && !active.job.isCompleted) {
                active.listeners.add(action)
                true
            } else {
                false
            }
        }
        if (!deferred) action()
    }

    internal suspend fun tryInBackground(
        provider: LosslessProvider,
        verificationUrl: suspend (LosslessProvider) -> String = { it.session.verificationUrl() },
        runChallenge: suspend (LosslessProvider, String) -> ChallengeResult = { _, _ -> ChallengeResult.NeedsPerson },
        onOutcome: (LosslessProvider, BackgroundVerifyOutcome, Boolean) -> Unit = { p, outcome, alreadyAlerted ->
            backgroundOutcomeCallback(p, outcome, alreadyAlerted)
        },
        stillWanted: () -> Boolean = { true },
    ): BackgroundVerifyOutcome? {
        val blocked = synchronized(queueLock) {
            provider in _manualDialogOpen.value || _inFlight.value[provider] == InFlightKind.EXCHANGING
        }
        if (blocked) return null

        val cached = synchronized(queueLock) { freshChallengeLocked(provider) }
        if (cached != null) TrackLog.d(TAG, "Auto verify ${provider.label} in the background: reusing cached challenge")
        if (cached?.tried != true) reportStage(provider, LosslessVerifyStage.VERIFYING)
        val outcome = try {
            when (val result = cached?.let { BootstrapResult.Challenge(it.url) } ?: awaitBootstrap(provider, verificationUrl)) {
                BootstrapResult.Granted -> BackgroundVerifyOutcome.Granted
                is BootstrapResult.Failed -> BackgroundVerifyOutcome.Failed(result.message)
                is BootstrapResult.Challenge -> when (
                    val page = if (cached?.tried == true) {
                        ChallengeResult.NeedsPerson
                    } else {
                        openChallenge(provider, result.url, stillWanted, runChallenge)
                    }
                ) {
                    // Back in the app, which runs the check itself, or no longer wanted.
                    null -> return null
                    // The exchange reports its own result, wherever the app is by then.
                    is ChallengeResult.Passed -> {
                        if (!stillWanted()) return null
                        TrackLog.d(TAG, "Auto verify ${provider.label} in the background: passed without a person")
                        exchangeGrant(provider, page.grant).join()
                        return if (provider.session.verified.value) {
                            BackgroundVerifyOutcome.Granted
                        } else {
                            BackgroundVerifyOutcome.Failed(null)
                        }
                    }
                    is ChallengeResult.Unreachable -> {
                        clearChallengeUrl(provider, result.url)
                        // The app's own page may have spent the kept address before it was left; ask for a new one.
                        if (cached != null) return tryInBackground(provider, verificationUrl, runChallenge, onOutcome, stillWanted)
                        BackgroundVerifyOutcome.Failed(page.message)
                    }
                    ChallengeResult.NeedsPerson -> {
                        markChallengeTried(provider, result.url)
                        BackgroundVerifyOutcome.NeedsPerson(result.url)
                    }
                }
            }
        } finally {
            // Back in the foreground the queued host owns the progress; with nothing queued, nobody would clear it.
            if (!_foreground.value || provider !in _pending.value) clearProgress(provider)
        }

        // Returned to foreground while /bootstrap was in flight: the foreground host shares
        // the same single-flight Deferred and owns Toast/dialog handling from here.
        if (_foreground.value) return outcome
        // Switched off meanwhile, which has cleared the check and its alerts already.
        if (!stillWanted()) return null

        val summary = when (outcome) {
            BackgroundVerifyOutcome.Granted -> "granted outright"
            is BackgroundVerifyOutcome.NeedsPerson -> "needs a person"
            is BackgroundVerifyOutcome.Failed -> "failed"
        }
        TrackLog.d(TAG, "Auto verify ${provider.label} in the background: $summary")

        when (outcome) {
            BackgroundVerifyOutcome.Granted -> {
                clearAlerted(provider)
                synchronized(queueLock) {
                    backgroundSuccessPosted.add(provider)
                    lastChallengeUrl.remove(provider)
                    _manualVerifyRequested.value = _manualVerifyRequested.value - provider
                }
                finished(provider)
                onOutcome(provider, outcome, false)
            }
            is BackgroundVerifyOutcome.NeedsPerson, is BackgroundVerifyOutcome.Failed -> {
                val alreadyAlerted = markAndCheckAlreadyAlerted(provider)
                if (provider !in _manualDialogOpen.value) finished(provider)
                onOutcome(provider, outcome, alreadyAlerted)
            }
        }
        return outcome
    }

    /**
     * [runChallenge] on [url], dropped (null) as soon as the app is open again, and not opened (null) once the source
     * is no longer [stillWanted]. Switching the source or auto verify off cancels it, so a grant that comes too late
     * is never exchanged for a source no longer wanted.
     */
    private suspend fun openChallenge(
        provider: LosslessProvider,
        url: String,
        stillWanted: () -> Boolean,
        runChallenge: suspend (LosslessProvider, String) -> ChallengeResult,
    ): ChallengeResult? = coroutineScope {
        val page = async(start = CoroutineStart.LAZY) { runChallenge(provider, url) }
        // Under the lock switching off clears [activeChallenges] with: it is seen here, or it cancels this page.
        val wanted = synchronized(queueLock) { stillWanted().also { if (it) activeChallenges[provider] = page } }
        if (!wanted) {
            page.cancel()
            return@coroutineScope null
        }
        var appOpened = false
        val opened = launch {
            _foreground.first { it }
            appOpened = true
            page.cancel()
        }
        try {
            val result = page.await()
            if (synchronized(queueLock) { activeChallenges[provider] !== page }) throw CancellationException("Switched off")
            result
        } catch (e: CancellationException) {
            ensureActive()
            if (!appOpened) throw e
            null
        } finally {
            opened.cancel()
            synchronized(queueLock) { if (activeChallenges[provider] === page) activeChallenges.remove(provider) }
        }
    }

    /**
     * A track is being looked up and [provider], switched on, has no session to answer with. One lost in an earlier
     * run of the app is not [com.music.bitchord.data.sources.lossless.ZarzSession.expired] in this one, so with the
     * app never opened (playback resumed from a headset or the notification) nothing else asks for its check. Once
     * per loss: a check that ended without a session has alerted, and is not run again for every track.
     */
    internal fun onTrackWithoutSession(provider: LosslessProvider) {
        if (_foreground.value || provider.session.verified.value || !switchedOn(provider)) return
        val asked = synchronized(queueLock) {
            provider in alertedProviders || provider in _inFlight.value || provider in activeChallenges
        }
        if (!asked) request(provider)
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        LosslessStore.write(KEY, if (on) "1" else null)
        if (!on) {
            val toCancel: List<Deferred<*>>
            synchronized(queueLock) {
                toCancel = activeBootstraps.values + activeChallenges.values
                activeBootstraps.clear()
                activeChallenges.clear()
                _inFlight.value = _inFlight.value.filterValues { it == InFlightKind.EXCHANGING }
                lastChallengeUrl.clear()
                alertedProviders.clear()
                _manualDialogOpen.value = emptySet()
                _manualVerifyRequested.value = emptySet()
                _activeProgress.value = null
                publishQueueLocked(emptyList())
            }
            toCancel.forEach { it.cancel() }
            // Back to the usual rule: a source without a session is switched off.
            LosslessProvider.all.filterNot { it.session.verified.value }.forEach(LosslessSource::switchOffInRegistry)
        }
    }

    /** Queues [provider]'s check, once. */
    fun request(provider: LosslessProvider) {
        synchronized(queueLock) {
            val current = _pending.value
            if (provider in current) return
            val updated = current + provider
            batchTotal = maxOf(batchTotal, batchCompleted + updated.size)
            publishQueueLocked(updated)
        }
    }

    /** Tapping a "needs person" notification opens the manual captcha dialog directly. */
    fun requestManualVerify(provider: LosslessProvider) {
        synchronized(queueLock) {
            _manualVerifyRequested.value = _manualVerifyRequested.value + provider
            val current = _pending.value
            val updated = listOf(provider) + (current - provider)
            if (updated != current) {
                batchTotal = maxOf(batchTotal, batchCompleted + updated.size)
                publishQueueLocked(updated)
            }
        }
    }

    internal fun setManualDialogOpen(provider: LosslessProvider, open: Boolean) {
        synchronized(queueLock) {
            _manualDialogOpen.value = if (open) {
                _manualDialogOpen.value + provider
            } else {
                _manualDialogOpen.value - provider
            }
        }
    }

    internal fun setDialogVisible(provider: LosslessProvider, visible: Boolean) {
        synchronized(queueLock) {
            _dialogVisible.value = if (visible) {
                _dialogVisible.value + provider
            } else {
                _dialogVisible.value - provider
            }
        }
    }

    internal fun recordChallengeUrl(provider: LosslessProvider, url: String) {
        if (url.isBlank()) return
        synchronized(queueLock) {
            lastChallengeUrl[provider] = CachedChallenge(url = url, recordedAtMs = clock())
        }
    }

    internal fun clearChallengeUrl(provider: LosslessProvider, expectedUrl: String? = null) {
        synchronized(queueLock) {
            if (expectedUrl == null || lastChallengeUrl[provider]?.url == expectedUrl) {
                lastChallengeUrl.remove(provider)
            }
        }
    }

    /** [url]'s page was opened and did not pass by itself: only a person can, so it is not opened unseen again. */
    internal fun markChallengeTried(provider: LosslessProvider, url: String) {
        synchronized(queueLock) {
            lastChallengeUrl[provider]?.takeIf { it.url == url }?.let { lastChallengeUrl[provider] = it.copy(tried = true) }
        }
    }

    private fun freshChallengeLocked(provider: LosslessProvider): CachedChallenge? {
        val entry = lastChallengeUrl[provider] ?: return null
        val ageMs = clock() - entry.recordedAtMs
        if (ageMs in 0 until CHALLENGE_URL_TTL_MS) return entry
        lastChallengeUrl.remove(provider)
        return null
    }

    /**
     * Whether [provider]'s alert was tapped, and the kept address for the dialog to open. One already tried unseen is
     * left out: it is single-use, and would greet the person with an error page. The dialog then asks for its own.
     */
    internal fun consumeManualVerify(provider: LosslessProvider): Pair<Boolean, String?> =
        synchronized(queueLock) {
            val direct = provider in _manualVerifyRequested.value
            if (direct) {
                _manualVerifyRequested.value = _manualVerifyRequested.value - provider
            }
            direct to freshChallengeLocked(provider)?.takeUnless { it.tried }?.url
        }

    /**
     * Returns whether an alert sound was already played for [provider] during the current
     * unverified window, and records that it has now been alerted.
     */
    internal fun markAndCheckAlreadyAlerted(provider: LosslessProvider): Boolean =
        synchronized(queueLock) {
            !alertedProviders.add(provider)
        }

    internal fun clearAlerted(provider: LosslessProvider) {
        synchronized(queueLock) {
            alertedProviders.remove(provider)
        }
    }

    /** The check closed, passed or not; a source still unverified is asked again next time the app opens. */
    fun finished(provider: LosslessProvider) {
        synchronized(queueLock) {
            val current = _pending.value
            if (provider !in current) {
                if (_activeProgress.value?.provider == provider) _activeProgress.value = null
                return
            }
            val wasHead = current.firstOrNull() == provider
            val updated = current - provider
            if (_activeProgress.value?.provider == provider) {
                _activeProgress.value = null
            }
            if (updated.isEmpty()) {
                publishQueueLocked(emptyList())
            } else {
                if (wasHead) {
                    batchCompleted += 1
                    batchTotal = maxOf(batchTotal, batchCompleted + updated.size)
                } else {
                    batchTotal = batchCompleted + updated.size
                }
                publishQueueLocked(updated)
            }
        }
    }

    /** Returns the 1-based position of [provider] in the current batch, or `1/1` if not queued. */
    fun queuePosition(provider: LosslessProvider): LosslessQueuePosition =
        _queuePositions.value[provider] ?: LosslessQueuePosition(index = 1, total = 1)

    internal fun reportStage(provider: LosslessProvider, stage: LosslessVerifyStage) {
        synchronized(queueLock) {
            val pos = _queuePositions.value[provider] ?: LosslessQueuePosition(index = 1, total = 1)
            _activeProgress.value = LosslessVerifyProgress(
                provider = provider,
                stage = stage,
                queueIndex = pos.index,
                queueTotal = pos.total,
            )
        }
    }

    internal fun clearProgress(provider: LosslessProvider? = null) {
        synchronized(queueLock) {
            if (provider == null || _activeProgress.value?.provider == provider) {
                _activeProgress.value = null
            }
        }
    }

    /**
     * Whether the app is on screen, allowing for a cold start: a session found lost while the process comes up
     * is reported before the activity's first onStart.
     */
    internal suspend fun settledForeground(graceMs: Long = FOREGROUND_GRACE_MS): Boolean =
        withTimeoutOrNull(graceMs) { _foreground.first { it } } ?: false

    internal fun setForegroundForTest(inForeground: Boolean) = setForeground(inForeground)

    internal fun resetForTest() {
        val bootstraps: List<Deferred<*>>
        val exchanges: List<Job>
        synchronized(queueLock) {
            bootstraps = activeBootstraps.values + activeChallenges.values
            activeBootstraps.clear()
            activeChallenges.clear()
            exchanges = activeExchanges.values.map { entry ->
                entry.settled = true
                entry.listeners.clear()
                entry.job
            }
            activeExchanges.clear()
            _inFlight.value = emptyMap()
            _manualDialogOpen.value = emptySet()
            _dialogVisible.value = emptySet()
            _manualVerifyRequested.value = emptySet()
            lastChallengeUrl.clear()
            alertedProviders.clear()
            backgroundSuccessPosted.clear()
            _activeProgress.value = null
            publishQueueLocked(emptyList())
        }
        bootstraps.forEach { it.cancel() }
        exchanges.forEach { it.cancel() }
        clock = SystemClock::elapsedRealtime
        setForeground(false)
        _enabled.value = false
        appScope = null
        backgroundOutcomeCallback = { _, _, _ -> }
        foregroundResultCallback = { _, _, _ -> }
    }

    private fun publishQueueLocked(list: List<LosslessProvider>) {
        _pending.value = list
        if (list.isEmpty()) {
            batchCompleted = 0
            batchTotal = 0
            _queuePositions.value = emptyMap()
            return
        }
        val total = batchTotal.coerceAtLeast(batchCompleted + list.size)
        batchTotal = total
        val positions = buildMap(list.size) {
            list.forEachIndexed { offset, provider ->
                put(provider, LosslessQueuePosition(index = batchCompleted + offset + 1, total = total))
            }
        }
        _queuePositions.value = positions
        _activeProgress.value?.let { active ->
            positions[active.provider]?.let { pos ->
                if (active.queueIndex != pos.index || active.queueTotal != pos.total) {
                    _activeProgress.value = active.copy(queueIndex = pos.index, queueTotal = pos.total)
                }
            }
        }
    }
}
