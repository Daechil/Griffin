package com.music.bitchord.data.sources.lossless

import com.music.bitchord.data.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Reminders before a Tidal / Qobuz session ends, so it is renewed (no captcha) rather than lost to an app that
 * was closed or suspended through its last hour. Silent early-renewal slots (6h, 3h) attempt background renewal
 * without notifying on failure; final slots (60m, 30m) notify only when renewal fails (LosslessReminderAlarms).
 * Ported from GripS. Tapping a notification renews and says how it went ([renew]).
 */
object LosslessReminders {
    /** Silent early-renewal leads (minutes before expiry): never emit failure notifications. */
    val SILENT_LEADS_MINUTES = listOf(360, 180)

    /** Final notifying leads (minutes before expiry): notify only if renewal fails. */
    val NOTIFYING_LEADS_MINUTES = listOf(60, 30)

    /** All minutes before the end at which a renewal alarm is scheduled. */
    val LEADS_MINUTES = SILENT_LEADS_MINUTES + NOTIFYING_LEADS_MINUTES

    /** Sessions expiring within this window after reboot or APK upgrade are renewed immediately. */
    internal const val NEAR_EXPIRY_RENEW_MS = 6L * 60L * 60_000L

    sealed interface Outcome {
        data class Renewed(val untilMs: Long) : Outcome
        data object Failed : Outcome
    }

    fun provider(id: String): LosslessProvider? = LosslessProvider.all.firstOrNull { it.id == id }

    fun isSilentLead(leadMinutes: Int): Boolean = leadMinutes in SILENT_LEADS_MINUTES

    fun shouldNotifyOnFailure(leadMinutes: Int): Boolean = !isSilentLead(leadMinutes)

    suspend fun renew(provider: LosslessProvider): Outcome =
        provider.session.renewNow()?.let { Outcome.Renewed(it) } ?: Outcome.Failed

    /**
     * Handles one fired reminder alarm: attempts background renewal, invoking [onFailureNotify]
     * only when renewal fails on a notifying lead (never on [SILENT_LEADS_MINUTES]).
     */
    suspend fun handleAlarm(
        provider: LosslessProvider,
        leadMinutes: Int,
        onFailureNotify: () -> Unit,
    ): Outcome {
        val outcome = renew(provider)
        if (outcome is Outcome.Failed && shouldNotifyOnFailure(leadMinutes)) {
            onFailureNotify()
        }
        return outcome
    }

    /**
     * Restores alarms and renews near-expiry sessions (<= 6h remaining) after reboot or APK upgrade.
     * Rearms once upfront (in case the process ends early) and again if any session was extended.
     */
    internal suspend fun restoreAfterRestart(
        providers: List<LosslessProvider> = LosslessProvider.all,
        nowMs: () -> Long = System::currentTimeMillis,
        rearm: () -> Unit,
    ) {
        rearm()
        var renewedAny = false
        for (provider in providers) {
            val end = provider.session.expiresAtMs.value ?: continue
            if (end - nowMs() <= NEAR_EXPIRY_RENEW_MS) {
                if (runCatchingCancellable { provider.session.renewNow() }.getOrNull() != null) {
                    renewedAny = true
                }
            }
        }
        if (renewedAny) rearm()
    }

    /**
     * Keeps each session's reminders in step with its end: on every change [cancel] drops the old ones, then
     * [schedule] gets each lead still ahead (provider, minutes left, epoch ms). A session ended or dropped only cancels.
     */
    fun watch(
        scope: CoroutineScope,
        cancel: (LosslessProvider) -> Unit,
        schedule: (LosslessProvider, Int, Long) -> Unit,
    ) {
        LosslessProvider.all.forEach { provider ->
            scope.launch {
                provider.session.expiresAtMs.collect { end ->
                    cancel(provider)
                    if (end == null) return@collect
                    val now = System.currentTimeMillis()
                    LEADS_MINUTES.forEach { lead ->
                        val at = end - lead * 60_000L
                        if (at > now) schedule(provider, lead, at)
                    }
                }
            }
        }
    }
}
