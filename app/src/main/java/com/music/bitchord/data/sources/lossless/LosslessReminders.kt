package com.music.bitchord.data.sources.lossless

import com.music.bitchord.data.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Reminders before a Tidal / Qobuz session ends, so it is renewed (no captcha) rather than lost to an app that
 * was closed or suspended through its last hour. Silent early-renewal slot (3h) attempts background renewal
 * without notifying on failure; final slots (60m, 30m) notify only when renewal fails (LosslessReminderAlarms).
 * Ported from GripS. Tapping a notification renews and says how it went ([renew]).
 */
object LosslessReminders {
    /** Silent early-renewal leads (minutes before expiry): never emit failure notifications. */
    val SILENT_LEADS_MINUTES = listOf(180)

    /** Final notifying leads (minutes before expiry): notify only if renewal fails. */
    val NOTIFYING_LEADS_MINUTES = listOf(60, 30)

    /** All minutes before the end at which a renewal alarm is scheduled. */
    val LEADS_MINUTES = SILENT_LEADS_MINUTES + NOTIFYING_LEADS_MINUTES

    /** Retired leads kept only so an upgrade cancels leftover alarms and ignores any late firing. */
    internal val RETIRED_LEADS_MINUTES = listOf(360)

    /** Skip alarms less than 15 minutes ahead so clock skew or short sessions cannot cause a rapid renewal loop. */
    internal const val MIN_ALARM_DELAY_MS = 15L * 60_000L

    /** Sessions expiring within this window after reboot or APK upgrade are renewed immediately. */
    internal const val NEAR_EXPIRY_RENEW_MS = 6L * 60L * 60_000L

    sealed interface Outcome {
        data class Renewed(val untilMs: Long) : Outcome
        data object Failed : Outcome
    }

    fun provider(id: String): LosslessProvider? = LosslessProvider.all.firstOrNull { it.id == id }

    fun isSilentLead(leadMinutes: Int): Boolean =
        leadMinutes in SILENT_LEADS_MINUTES || leadMinutes in RETIRED_LEADS_MINUTES

    fun shouldNotifyOnFailure(leadMinutes: Int): Boolean = !isSilentLead(leadMinutes)

    /**
     * Returns `(leadMinutes, triggerAtMs)` pairs to schedule for a session ending at [endMs] as of [nowMs],
     * skipping any lead closer than [MIN_ALARM_DELAY_MS].
     */
    internal fun leadsToSchedule(endMs: Long, nowMs: Long): List<Pair<Int, Long>> =
        LEADS_MINUTES.mapNotNull { lead ->
            val at = endMs - lead * 60_000L
            if (at - nowMs >= MIN_ALARM_DELAY_MS) lead to at else null
        }

    suspend fun renew(provider: LosslessProvider): Outcome =
        provider.session.renewNow()?.let { Outcome.Renewed(it) } ?: Outcome.Failed

    /**
     * Handles one fired reminder alarm: attempts background renewal, invoking [onFailureNotify]
     * only when renewal fails on a notifying lead (never on [SILENT_LEADS_MINUTES]).
     * Ignores retired leads left over from an older app version.
     */
    suspend fun handleAlarm(
        provider: LosslessProvider,
        leadMinutes: Int,
        onFailureNotify: () -> Unit,
    ): Outcome {
        if (leadMinutes in RETIRED_LEADS_MINUTES) return Outcome.Failed
        if (provider.session.isRefused()) {
            provider.session.check()
            return Outcome.Failed
        }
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
                if (runCatchingCancellable { provider.session.renewEarly() }.getOrDefault(false)) {
                    renewedAny = true
                }
            }
        }
        if (renewedAny) rearm()
    }

    /**
     * Keeps each session's reminders in step with its end: on every change [cancel] drops the old ones, then
     * [schedule] gets each lead still at least [MIN_ALARM_DELAY_MS] ahead (provider, minutes left, epoch ms).
     * A session ended or dropped only cancels.
     */
    fun watch(
        scope: CoroutineScope,
        cancel: (LosslessProvider) -> Unit,
        schedule: (LosslessProvider, Int, Long) -> Unit,
        nowMs: () -> Long = System::currentTimeMillis,
    ) {
        LosslessProvider.all.forEach { provider ->
            scope.launch {
                provider.session.expiresAtMs.collect { end ->
                    cancel(provider)
                    if (end == null) return@collect
                    leadsToSchedule(end, nowMs()).forEach { (lead, at) ->
                        schedule(provider, lead, at)
                    }
                }
            }
        }
    }
}
