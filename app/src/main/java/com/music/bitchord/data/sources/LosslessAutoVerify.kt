package com.music.bitchord.data.sources

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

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

/**
 * KO: the listener's choice to keep Tidal and Qobuz verified without going to
 * Sources. With it on, an ended session leaves the source's switch on, and while
 * the app is open any source switched on but not verified gets its check opened
 * ([com.music.bitchord.auth.LosslessAutoVerifyHost]): first without a page, in
 * case the broker lets it through, then on screen when the captcha needs a person.
 * Nothing happens with the app in the background.
 */
object LosslessAutoVerify {
    private const val KEY = "ko_auto_verify"
    private const val TAG = "BitChord"

    private val queueLock = Any()
    private var batchCompleted = 0
    private var batchTotal = 0

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _pending = MutableStateFlow<List<LosslessProvider>>(emptyList())
    val pending: StateFlow<List<LosslessProvider>> = _pending.asStateFlow()

    private val _queuePositions = MutableStateFlow<Map<LosslessProvider, LosslessQueuePosition>>(emptyMap())
    val queuePositions: StateFlow<Map<LosslessProvider, LosslessQueuePosition>> = _queuePositions.asStateFlow()

    private val _activeProgress = MutableStateFlow<LosslessVerifyProgress?>(null)
    val activeProgress: StateFlow<LosslessVerifyProgress?> = _activeProgress.asStateFlow()

    private val foreground = MutableStateFlow(false)

    /** Follows whether the app is on screen. */
    private val foregroundObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) { foreground.value = true }
        override fun onStop(owner: LifecycleOwner) { foreground.value = false }
    }

    /** After [LosslessStore] is wired. */
    fun load() {
        _enabled.value = LosslessStore.read(KEY) == "1"
    }

    /**
     * After [SourceRegistry.init], with [scope] on the main thread. This is called
     * from the startup thread, so the observer is added from [scope]: the process
     * lifecycle throws for one added on any other thread, and auto verify would
     * then never see the app open.
     */
    fun install(
        scope: CoroutineScope,
        needsPerson: (LosslessProvider) -> Unit = {},
        onVerifyingChanged: (LosslessProvider, Boolean) -> Unit = { _, _ -> },
        observe: (DefaultLifecycleObserver) -> Unit = { ProcessLifecycleOwner.get().lifecycle.addObserver(it) },
    ) {
        scope.launch {
            runCatching { observe(foregroundObserver) }
                .onFailure { TrackLog.w(TAG, "Auto verify can't follow the app's foreground", it) }
        }
        LosslessProvider.all.forEach { provider ->
            val wanted = combine(_enabled, SourceRegistry.configs) { on, configs ->
                on && configs.any { it.kind == LosslessSource.kindOf(provider) && it.enabled }
            }.distinctUntilChanged()
            scope.launch {
                combine(wanted, foreground, provider.session.verified) { on, open, verified -> on && open && !verified }
                    .distinctUntilChanged().collect { due -> if (due) request(provider) }
            }
            // Its source switched off: a check under way (or about to start) is dropped.
            scope.launch { wanted.collect { if (!it) finished(provider) } }
            // KO: the session ran out with the app in the background (music playing on):
            // the broker may grant a new one outright, with no page; otherwise [needsPerson].
            scope.launch {
                combine(wanted, foreground, provider.session.verified, provider.session.expired) { on, open, verified, expired ->
                    on && !open && !verified && expired
                }.distinctUntilChanged().collect { due ->
                    if (due) tryInBackground(provider, needsPerson, onVerifyingChanged)
                }
            }
        }
    }

    internal suspend fun tryInBackground(
        provider: LosslessProvider,
        needsPerson: (LosslessProvider) -> Unit,
        onVerifyingChanged: (LosslessProvider, Boolean) -> Unit = { _, _ -> },
        verificationUrl: suspend (LosslessProvider) -> String = { it.session.verificationUrl() },
    ) {
        onVerifyingChanged(provider, true)
        val granted = try {
            runCatching { verificationUrl(provider).isEmpty() }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                .getOrDefault(false)
        } finally {
            onVerifyingChanged(provider, false)
        }
        TrackLog.d(TAG, "Auto verify ${provider.label} in the background: ${if (granted) "granted outright" else "needs a person"}")
        if (!granted) needsPerson(provider)
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        LosslessStore.write(KEY, if (on) "1" else null)
        if (!on) {
            synchronized(queueLock) {
                _activeProgress.value = null
                publishQueueLocked(emptyList())
            }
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
