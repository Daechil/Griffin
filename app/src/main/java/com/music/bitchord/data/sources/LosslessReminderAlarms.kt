package com.music.bitchord.data.sources

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.music.bitchord.MainActivity
import com.music.bitchord.R
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.sources.lossless.LosslessProvider
import com.music.bitchord.data.sources.lossless.LosslessReminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

internal enum class VerifyNotificationKind {
    PROGRESS,
    SUCCEEDED,
    NEEDS_PERSON,
    FAILED,
}

internal enum class NotificationBlockReason {
    ALLOWED,
    NOTIFICATIONS_DISABLED,
    CHANNEL_DISABLED,
}

internal data class VerifyNotificationSpec(
    val shouldPost: Boolean,
    val channelId: String,
    val ongoing: Boolean,
    val silent: Boolean,
    val indeterminate: Boolean,
    val progressMax: Int,
    val progressCurrent: Int,
    val timeoutMs: Long?,
    val cancelProgressBeforePost: Boolean,
)

internal enum class NotificationIntentAction {
    NONE,
    OPEN_MANUAL_VERIFY,
    RETRY_VERIFY,
    RENEW_SESSION,
}

internal fun verifyNotificationSpec(
    kind: VerifyNotificationKind,
    foreground: Boolean,
    queueIndex: Int = 1,
    queueTotal: Int = 1,
    alreadyAlerted: Boolean = false,
): VerifyNotificationSpec {
    val shouldPost = !foreground
    return when (kind) {
        VerifyNotificationKind.PROGRESS -> {
            val multi = queueTotal > 1
            VerifyNotificationSpec(
                shouldPost = shouldPost,
                channelId = LosslessReminderAlarms.CHANNEL_PROGRESS_ID,
                ongoing = true,
                silent = true,
                indeterminate = !multi,
                progressMax = if (multi) queueTotal else 0,
                progressCurrent = if (multi) (queueIndex - 1).coerceIn(0, queueTotal) else 0,
                timeoutMs = LosslessReminderAlarms.PROGRESS_TIMEOUT_MS,
                cancelProgressBeforePost = false,
            )
        }
        VerifyNotificationKind.SUCCEEDED -> VerifyNotificationSpec(
            shouldPost = shouldPost,
            channelId = LosslessReminderAlarms.CHANNEL_ID,
            ongoing = false,
            silent = true,
            indeterminate = false,
            progressMax = 0,
            progressCurrent = 0,
            timeoutMs = LosslessReminderAlarms.SUCCESS_TIMEOUT_MS,
            cancelProgressBeforePost = true,
        )
        VerifyNotificationKind.NEEDS_PERSON -> VerifyNotificationSpec(
            shouldPost = shouldPost,
            channelId = LosslessReminderAlarms.CHANNEL_ID,
            ongoing = false,
            silent = alreadyAlerted,
            indeterminate = false,
            progressMax = 0,
            progressCurrent = 0,
            timeoutMs = null,
            cancelProgressBeforePost = true,
        )
        VerifyNotificationKind.FAILED -> VerifyNotificationSpec(
            shouldPost = shouldPost,
            channelId = LosslessReminderAlarms.CHANNEL_ID,
            ongoing = false,
            silent = alreadyAlerted,
            indeterminate = false,
            progressMax = 0,
            progressCurrent = 0,
            timeoutMs = null,
            cancelProgressBeforePost = true,
        )
    }
}

internal fun notificationBlockReason(
    notificationsEnabled: Boolean,
    channelImportance: Int?,
): NotificationBlockReason = when {
    !notificationsEnabled -> NotificationBlockReason.NOTIFICATIONS_DISABLED
    channelImportance == NotificationManager.IMPORTANCE_NONE -> NotificationBlockReason.CHANNEL_DISABLED
    else -> NotificationBlockReason.ALLOWED
}

internal fun classifyNotificationTap(
    verifyProviderId: String?,
    needsPerson: Boolean,
    renewProviderId: String?,
): Pair<NotificationIntentAction, String?> = when {
    !verifyProviderId.isNullOrBlank() -> (
        if (needsPerson) NotificationIntentAction.OPEN_MANUAL_VERIFY
        else NotificationIntentAction.RETRY_VERIFY
    ) to verifyProviderId
    !renewProviderId.isNullOrBlank() -> NotificationIntentAction.RENEW_SESSION to renewProviderId
    else -> NotificationIntentAction.NONE to null
}

/** How a notification-tap renewal is reported once it ends. */
internal enum class RenewTapFeedback {
    TOAST,
    /** The source was switched off by hand meanwhile. */
    NONE,
    NOTIFY_RENEWED,
    NOTIFY_RENEW_FAILED,
    NOTIFY_EXPIRED,
}

internal fun renewTapFeedback(
    outcome: LosslessReminders.Outcome,
    foreground: Boolean,
    verified: Boolean,
    expired: Boolean,
): RenewTapFeedback = when {
    foreground -> RenewTapFeedback.TOAST
    !verified -> if (expired) RenewTapFeedback.NOTIFY_EXPIRED else RenewTapFeedback.NONE
    // The central notice is skipped if the app was still open as the new end landed; the same ID absorbs a repeat.
    outcome is LosslessReminders.Outcome.Renewed -> RenewTapFeedback.NOTIFY_RENEWED
    else -> RenewTapFeedback.NOTIFY_RENEW_FAILED
}

/** Whole minutes until [endMs], at least 1, or null for a session held past its end, which has none to name. */
internal fun minutesLeft(endMs: Long?, nowMs: Long): Int? =
    endMs?.let { ((it - nowMs) / 60_000L).toInt().coerceAtLeast(1) }

/** Title and body of a completion notice. The end can carry a date, so it goes in the body, which can wrap. */
internal fun completionText(
    label: String,
    renewedUntil: String?,
    string: (Int, String) -> String,
): Pair<String, String?> =
    if (renewedUntil == null) {
        string(R.string.lossless_verify_succeeded_title, label) to null
    } else {
        string(R.string.lossless_renewed_title, label) to string(R.string.lossless_renewed_body, renewedUntil)
    }

/**
 * Which providers' result ID holds a completion notice. Opening the app clears those (a renewal can land during a
 * cold start, before the first onStart), but never an alert that has since taken the same ID.
 */
internal class ResultNotices {
    private val completions = mutableSetOf<LosslessProvider>()

    /** Runs [action], which posts or cancels [provider]'s result; [completion] when it posts a completion notice. */
    @Synchronized
    fun <T> replace(provider: LosslessProvider, completion: Boolean, action: () -> T): T {
        if (completion) completions += provider else completions -= provider
        return action()
    }

    @Synchronized
    fun clearCompletions(cancel: (LosslessProvider) -> Unit) {
        completions.forEach(cancel)
        completions.clear()
    }
}

/**
 * Only a session still held is "ending soon". One lost during the renewal has its own notice on the same
 * notification ID (auto verify's result, or [LosslessReminderAlarms.announceExpired]), and one dropped by hand has none.
 */
internal fun shouldNotifyRenewFailure(provider: LosslessProvider): Boolean = provider.session.verified.value

/** An earlier alert gives way to a new check, which ends in its own result; a renewal can fail silently, so it doesn't. */
internal fun progressReplacesResult(stage: LosslessVerifyStage): Boolean = stage != LosslessVerifyStage.RENEWING

/**
 * Android's half of [LosslessReminders]: an alarm at each lead renews the session in the background, which needs
 * no captcha. A quiet progress notification shows while it runs; a failure stays up only on the final leads. Tapping
 * it opens the app, which tries once more and says how it went ([LosslessRenewLink]).
 */
object LosslessReminderAlarms {
    private const val TAG = "BitChord"
    internal const val CHANNEL_ID = "lossless_sessions"
    internal const val CHANNEL_PROGRESS_ID = "lossless_verify_progress"
    private const val PROGRESS_NOTIFICATION_ID_BASE = 200_000
    internal const val EXTRA_PROVIDER = "lossless_provider"
    internal const val EXTRA_MINUTES = "lossless_minutes"
    internal const val EXTRA_VERIFY_PROVIDER = "lossless_verify_provider"
    internal const val EXTRA_VERIFY_NEEDS_PERSON = "lossless_verify_needs_person"
    internal const val PROGRESS_TIMEOUT_MS = 120_000L
    /** Long enough to be seen by someone listening with the screen off, short enough not to linger. */
    internal const val SUCCESS_TIMEOUT_MS = 10 * 60_000L
    private const val REQ_CODE_PROGRESS = 1
    private const val REQ_CODE_NEEDS_VERIFY = 2
    private const val REQ_CODE_VERIFY_FAILED = 3
    private const val REQ_CODE_SUCCEEDED = 4
    private const val REQ_CODE_RENEW_FAILED = 5
    private const val REQ_CODE_EXPIRED = 6

    private val resultNotices = ResultNotices()

    /** Call once at startup, after the sources are loaded. */
    fun install(context: Context, scope: CoroutineScope) {
        val app = context.applicationContext
        LosslessReminders.watch(
            scope,
            cancel = { provider -> cancelAll(app, provider) },
            schedule = { provider, minutes, at -> schedule(app, provider, minutes, at) },
        )
    }

    /** A reboot or upgrade drops or changes alarms: clear old slots (including retired 360m) and re-arm active leads. */
    fun rearm(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        LosslessProvider.all.forEach { provider ->
            cancelAll(app, provider)
            val end = provider.session.expiresAtMs.value ?: return@forEach
            LosslessReminders.leadsToSchedule(end, now).forEach { (lead, at) ->
                schedule(app, provider, lead, at)
            }
        }
    }

    private fun cancelAll(context: Context, provider: LosslessProvider) {
        val manager = alarms(context)
        (LosslessReminders.LEADS_MINUTES + LosslessReminders.RETIRED_LEADS_MINUTES).forEach { minutes ->
            PendingIntent.getBroadcast(
                context,
                requestCode(provider, minutes),
                Intent(context, LosslessReminderReceiver::class.java)
                    .putExtra(EXTRA_PROVIDER, provider.id)
                    .putExtra(EXTRA_MINUTES, minutes),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )?.let { existing ->
                manager.cancel(existing)
                existing.cancel()
            }
        }
    }

    // Inexact: a reminder minutes late still lands inside the session's last hour, and needs no exact-alarm permission.
    private fun schedule(context: Context, provider: LosslessProvider, minutes: Int, at: Long) =
        alarms(context).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm(context, provider, minutes))

    private fun alarms(context: Context) = context.getSystemService(AlarmManager::class.java)

    private fun alarm(context: Context, provider: LosslessProvider, minutes: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode(provider, minutes),
        Intent(context, LosslessReminderReceiver::class.java)
            .putExtra(EXTRA_PROVIDER, provider.id)
            .putExtra(EXTRA_MINUTES, minutes),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun requestCode(provider: LosslessProvider, code: Int) = provider.id.hashCode() * 1000 + code

    private fun ensureSessionsChannel(context: Context, manager: NotificationManager) {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.lossless_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    private fun ensureProgressChannel(context: Context, manager: NotificationManager) {
        val channel = NotificationChannel(
            CHANNEL_PROGRESS_ID,
            context.getString(R.string.lossless_verify_progress_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    internal fun blockReason(
        context: Context,
        channelId: String = CHANNEL_PROGRESS_ID,
    ): NotificationBlockReason {
        val manager = context.applicationContext.getSystemService(NotificationManager::class.java)
            ?: return NotificationBlockReason.NOTIFICATIONS_DISABLED
        val enabled = manager.areNotificationsEnabled()
        val channelImportance = manager.getNotificationChannel(channelId)?.importance
        return notificationBlockReason(enabled, channelImportance)
    }

    fun canShowVerifyNotification(
        context: Context,
        channelId: String = CHANNEL_PROGRESS_ID,
    ): Boolean = blockReason(context, channelId) == NotificationBlockReason.ALLOWED

    private fun openAppOnlyIntent(context: Context, provider: LosslessProvider, reqCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode(provider, reqCode),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** [minutes] left, or null for a session held past its end: it can still be renewed, but isn't "ending soon". */
    internal fun notifyFailed(context: Context, provider: LosslessProvider, minutes: Int?) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureSessionsChannel(context, manager)
        val open = PendingIntent.getActivity(
            context,
            requestCode(provider, REQ_CODE_RENEW_FAILED),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_PROVIDER, provider.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(
                context.getString(
                    if (minutes != null) R.string.lossless_expiring_title else R.string.lossless_renew_failed_title,
                    provider.label,
                ),
            )
            .setContentText(
                if (minutes != null) {
                    context.getString(R.string.lossless_renew_failed_body, minutes)
                } else {
                    context.getString(R.string.lossless_verify_failed_body)
                },
            )
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Without the notification permission nothing shows; the in-app notice still covers the session's end.
        postResult(context, provider, notification)
    }

    /** A session ended with auto verify off: a toast in the app, a notification behind it, where a toast is missed. */
    internal suspend fun announceExpired(context: Context, provider: LosslessProvider) = announceExpired(
        provider = provider,
        notify = { notifyExpired(context, provider) },
        toast = {
            Toast.makeText(
                context,
                context.getString(R.string.lossless_verify_expired_notice, provider.label),
                Toast.LENGTH_LONG,
            ).show()
        },
    )

    /** [notify] returns false when notifications are blocked, which leaves the [toast]. */
    internal suspend fun announceExpired(provider: LosslessProvider, notify: () -> Boolean, toast: () -> Unit) {
        val foreground = LosslessAutoVerify.settledForeground()
        if (!provider.session.expired.value) return
        if (!foreground && notify()) return
        toast()
    }

    /** False when notifications are blocked. The source is already off, so tapping only opens the app. */
    internal fun notifyExpired(context: Context, provider: LosslessProvider): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        ensureSessionsChannel(context, manager)
        if (!canShowVerifyNotification(context, CHANNEL_ID)) return false
        val body = context.getString(R.string.lossless_verify_expired_body)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(context.getString(R.string.lossless_verify_expired_title, provider.label))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openAppOnlyIntent(context, provider, REQ_CODE_EXPIRED))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        return postResult(context, provider, notification)
    }

    /**
     * Background verification, or a renewal when [renewedUntilMs] is given, succeeded: cancel the progress ID
     * and post a silent completion notice that clears itself after [SUCCESS_TIMEOUT_MS].
     */
    internal fun notifySucceeded(context: Context, provider: LosslessProvider, renewedUntilMs: Long? = null) {
        val spec = verifyNotificationSpec(
            kind = VerifyNotificationKind.SUCCEEDED,
            foreground = LosslessAutoVerify.foreground.value,
        )
        if (spec.cancelProgressBeforePost) cancelVerifying(context, provider)
        if (!spec.shouldPost) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureSessionsChannel(context, manager)
        val reason = blockReason(context, spec.channelId)
        if (reason != NotificationBlockReason.ALLOWED) {
            TrackLog.d(TAG, "Skip verify succeeded notification for ${provider.label}: $reason")
            return
        }
        val (title, body) = completionText(
            label = provider.label,
            renewedUntil = renewedUntilMs?.let { formatEnd(context, it) },
            string = { id, arg -> context.getString(id, arg) },
        )
        val builder = NotificationCompat.Builder(context, spec.channelId)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(title)
            .setSilent(spec.silent)
            .setAutoCancel(true)
            .setContentIntent(openAppOnlyIntent(context, provider, REQ_CODE_SUCCEEDED))
        body?.let { builder.setContentText(it).setStyle(NotificationCompat.BigTextStyle().bigText(it)) }
        spec.timeoutMs?.let { builder.setTimeoutAfter(it) }
        postResult(context, provider, builder.build(), completion = true)
    }

    /** KO: auto verify couldn't finish [provider] without a captcha; tapping opens the captcha dialog directly. */
    internal fun notifyNeedsVerify(
        context: Context,
        provider: LosslessProvider,
        alreadyAlerted: Boolean = false,
    ) {
        val spec = verifyNotificationSpec(
            kind = VerifyNotificationKind.NEEDS_PERSON,
            foreground = LosslessAutoVerify.foreground.value,
            alreadyAlerted = alreadyAlerted,
        )
        if (spec.cancelProgressBeforePost) cancelVerifying(context, provider)
        if (!spec.shouldPost) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureSessionsChannel(context, manager)
        val reason = blockReason(context, spec.channelId)
        if (reason != NotificationBlockReason.ALLOWED) {
            TrackLog.d(TAG, "Skip needs-verify notification for ${provider.label}: $reason")
            return
        }
        val open = PendingIntent.getActivity(
            context,
            requestCode(provider, REQ_CODE_NEEDS_VERIFY),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_VERIFY_PROVIDER, provider.id)
                .putExtra(EXTRA_VERIFY_NEEDS_PERSON, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, spec.channelId)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(context.getString(R.string.lossless_needs_verify_title, provider.label))
            .setContentText(context.getString(R.string.lossless_needs_verify_body))
            .setSilent(spec.silent)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        postResult(context, provider, notification)
    }

    /** Background verification or grant exchange failed; tapping opens the app and retries verification. */
    internal fun notifyVerifyFailed(
        context: Context,
        provider: LosslessProvider,
        alreadyAlerted: Boolean = false,
    ) {
        val spec = verifyNotificationSpec(
            kind = VerifyNotificationKind.FAILED,
            foreground = LosslessAutoVerify.foreground.value,
            alreadyAlerted = alreadyAlerted,
        )
        if (spec.cancelProgressBeforePost) cancelVerifying(context, provider)
        if (!spec.shouldPost) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureSessionsChannel(context, manager)
        val reason = blockReason(context, spec.channelId)
        if (reason != NotificationBlockReason.ALLOWED) {
            TrackLog.d(TAG, "Skip verify-failed notification for ${provider.label}: $reason")
            return
        }
        val open = PendingIntent.getActivity(
            context,
            requestCode(provider, REQ_CODE_VERIFY_FAILED),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_VERIFY_PROVIDER, provider.id)
                .putExtra(EXTRA_VERIFY_NEEDS_PERSON, false),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, spec.channelId)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(context.getString(R.string.lossless_verify_failed_title, provider.label))
            .setContentText(context.getString(R.string.lossless_verify_failed_body))
            .setSilent(spec.silent)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        postResult(context, provider, notification)
    }

    internal fun verifyProgressNotificationId(providerId: String): Int {
        val candidate = PROGRESS_NOTIFICATION_ID_BASE + (providerId.hashCode() and 0x0FFF)
        return if (candidate == providerId.hashCode()) candidate + 1 else candidate
    }

    /** Quiet ongoing progress notification while [provider] is verifying or renewing in the background. */
    internal fun showVerifying(
        context: Context,
        provider: LosslessProvider,
        stage: LosslessVerifyStage = LosslessVerifyStage.VERIFYING,
        queueIndex: Int = 1,
        queueTotal: Int = 1,
    ) {
        val spec = verifyNotificationSpec(
            kind = VerifyNotificationKind.PROGRESS,
            foreground = LosslessAutoVerify.foreground.value,
            queueIndex = queueIndex,
            queueTotal = queueTotal,
        )
        if (!spec.shouldPost) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureProgressChannel(context, manager)
        val reason = blockReason(context, spec.channelId)
        if (reason != NotificationBlockReason.ALLOWED) {
            TrackLog.d(TAG, "Skip verify progress notification for ${provider.label}: $reason")
            return
        }
        if (progressReplacesResult(stage)) dismiss(context, provider)
        // Deliberately omit EXTRA_PROVIDER / EXTRA_VERIFY_PROVIDER so tapping the progress notification
        // only brings the app to front without triggering a renew loop.
        val open = openAppOnlyIntent(context, provider, REQ_CODE_PROGRESS)
        val title = when (stage) {
            LosslessVerifyStage.VERIFYING -> if (queueTotal > 1) {
                context.getString(R.string.lossless_verifying_progress_multi, provider.label, queueIndex, queueTotal)
            } else {
                context.getString(R.string.lossless_verifying_progress, provider.label)
            }
            LosslessVerifyStage.EXCHANGING -> context.getString(R.string.lossless_verifying_exchanging, provider.label)
            LosslessVerifyStage.RENEWING -> context.getString(R.string.lossless_verifying_renewing, provider.label)
        }
        val body = when (stage) {
            LosslessVerifyStage.VERIFYING -> context.getString(R.string.lossless_verifying_notification_body)
            LosslessVerifyStage.EXCHANGING -> context.getString(R.string.lossless_verifying_exchanging_body)
            LosslessVerifyStage.RENEWING -> context.getString(R.string.lossless_verifying_renewing_body)
        }
        val builder = NotificationCompat.Builder(context, spec.channelId)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(spec.ongoing)
            .setOnlyAlertOnce(true)
            .setSilent(spec.silent)
            .setProgress(spec.progressMax, spec.progressCurrent, spec.indeterminate)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open)
        spec.timeoutMs?.let { builder.setTimeoutAfter(it) }
        runCatching { NotificationManagerCompat.from(context).notify(verifyProgressNotificationId(provider.id), builder.build()) }
    }

    internal fun cancelVerifying(context: Context, provider: LosslessProvider) {
        runCatching { NotificationManagerCompat.from(context).cancel(verifyProgressNotificationId(provider.id)) }
    }

    internal fun dismiss(context: Context, provider: LosslessProvider) {
        resultNotices.replace(provider, completion = false) { cancelResult(context, provider) }
    }

    /** The app came on screen: a completion notice has nothing left to say, an alert still does. */
    internal fun dismissCompletions(context: Context) = resultNotices.clearCompletions { cancelResult(context, it) }

    private fun cancelResult(context: Context, provider: LosslessProvider) {
        runCatching { NotificationManagerCompat.from(context).cancel(provider.id.hashCode()) }
    }

    private fun postResult(
        context: Context,
        provider: LosslessProvider,
        notification: Notification,
        completion: Boolean = false,
    ): Boolean = resultNotices.replace(provider, completion) {
        runCatching { NotificationManagerCompat.from(context).notify(provider.id.hashCode(), notification) }.isSuccess
    }

    /** "18:42", with the date when it isn't today (a session runs hours, so it can end tomorrow). */
    internal fun formatEnd(context: Context, ms: Long): String {
        val flags = DateUtils.FORMAT_SHOW_TIME or if (DateUtils.isToday(ms)) 0 else DateUtils.FORMAT_SHOW_DATE
        return DateUtils.formatDateTime(context, ms, flags)
    }
}

/** A reminder's alarm: renew quietly. Progress and success are posted by [LosslessAutoVerify.install]'s observers. */
class LosslessReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val provider = intent.getStringExtra(LosslessReminderAlarms.EXTRA_PROVIDER)?.let(LosslessReminders::provider) ?: return
        val minutes = intent.getIntExtra(LosslessReminderAlarms.EXTRA_MINUTES, 0)
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // GRIFFIN: silent early-renewal slot (180m) and retired slots (360m) must never show failure notifications.
                LosslessReminders.handleAlarm(provider, minutes) {
                    if (shouldNotifyRenewFailure(provider)) LosslessReminderAlarms.notifyFailed(app, provider, minutes)
                }
            } finally {
                pending.finish()
            }
        }
    }
}

/** After a reboot or APK upgrade: renew near-expiry sessions within the broadcast budget and re-arm alarms. */
class LosslessBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!shouldHandleAction(intent.action)) return
        val app = context.applicationContext
        val pending = goAsync()
        if (pending == null) {
            LosslessReminderAlarms.rearm(app)
            return
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(RESTORE_BUDGET_MS) {
                    LosslessReminders.restoreAfterRestart(
                        rearm = { LosslessReminderAlarms.rearm(app) },
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val RESTORE_BUDGET_MS = 8_000L

        internal fun shouldHandleAction(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED
    }
}

/** Handles notification taps for verification alerts and session-renewal failures. */
object LosslessRenewLink {
    private val lock = Any()
    private val tokenCounter = AtomicLong(0L)
    private val activeEntries = mutableListOf<Pair<Long, LosslessProvider>>()

    private val _activeProgress = MutableStateFlow<LosslessVerifyProgress?>(null)
    val activeProgress: StateFlow<LosslessVerifyProgress?> = _activeProgress.asStateFlow()

    fun consume(activity: MainActivity, intent: Intent?) {
        if (intent == null) return
        val verifyProviderId = intent.getStringExtra(LosslessReminderAlarms.EXTRA_VERIFY_PROVIDER)
        val needsPerson = intent.getBooleanExtra(LosslessReminderAlarms.EXTRA_VERIFY_NEEDS_PERSON, false)
        val renewProviderId = intent.getStringExtra(LosslessReminderAlarms.EXTRA_PROVIDER)
        val (action, providerId) = classifyNotificationTap(verifyProviderId, needsPerson, renewProviderId)
        if (action == NotificationIntentAction.NONE || providerId == null) return

        val app = activity.applicationContext
        when (action) {
            NotificationIntentAction.OPEN_MANUAL_VERIFY, NotificationIntentAction.RETRY_VERIFY -> {
                intent.removeExtra(LosslessReminderAlarms.EXTRA_VERIFY_PROVIDER)
                intent.removeExtra(LosslessReminderAlarms.EXTRA_VERIFY_NEEDS_PERSON)
                val provider = LosslessReminders.provider(providerId) ?: return
                LosslessReminderAlarms.dismiss(app, provider)
                if (action == NotificationIntentAction.OPEN_MANUAL_VERIFY) {
                    LosslessAutoVerify.requestManualVerify(provider)
                } else {
                    LosslessAutoVerify.request(provider)
                }
            }
            NotificationIntentAction.RENEW_SESSION -> {
                intent.removeExtra(LosslessReminderAlarms.EXTRA_PROVIDER)
                val provider = LosslessReminders.provider(providerId) ?: return
                LosslessReminderAlarms.dismiss(app, provider)
                MainScope().launch {
                    val outcome = runRenewing(provider = provider) {
                        LosslessReminders.renew(provider)
                    }
                    val message = when (outcome) {
                        is LosslessReminders.Outcome.Renewed -> app.getString(
                            R.string.lossless_renewed_until, provider.label, LosslessReminderAlarms.formatEnd(app, outcome.untilMs),
                        )
                        LosslessReminders.Outcome.Failed -> {
                            // KO: a transient renew failure leaves a valid session intact; only re-verify once it is no longer verified.
                            if (requestVerifyOnRenewFailure(provider)) return@launch
                            app.getString(R.string.lossless_renew_failed, provider.label)
                        }
                    }
                    val feedback = renewTapFeedback(
                        outcome = outcome,
                        foreground = LosslessAutoVerify.foreground.value,
                        verified = provider.session.verified.value,
                        expired = provider.session.expired.value,
                    )
                    when (feedback) {
                        RenewTapFeedback.TOAST -> Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                        RenewTapFeedback.NONE -> Unit
                        RenewTapFeedback.NOTIFY_RENEWED -> LosslessReminderAlarms.notifySucceeded(
                            app, provider, (outcome as? LosslessReminders.Outcome.Renewed)?.untilMs,
                        )
                        RenewTapFeedback.NOTIFY_RENEW_FAILED -> LosslessReminderAlarms.notifyFailed(
                            app, provider, minutesLeft(provider.session.expiresAtMs.value, System.currentTimeMillis()),
                        )
                        RenewTapFeedback.NOTIFY_EXPIRED -> LosslessReminderAlarms.announceExpired(app, provider)
                    }
                }
            }
            NotificationIntentAction.NONE -> Unit
        }
    }

    internal suspend fun <T> runRenewing(
        provider: LosslessProvider,
        onStart: () -> Unit = {},
        onEnd: () -> Unit = {},
        block: suspend () -> T,
    ): T {
        val token = tokenCounter.incrementAndGet()
        synchronized(lock) {
            activeEntries.add(token to provider)
            publishLocked()
        }
        onStart()
        return try {
            block()
        } finally {
            synchronized(lock) {
                activeEntries.removeAll { it.first == token }
                publishLocked()
            }
            onEnd()
        }
    }

    private fun publishLocked() {
        _activeProgress.value = activeEntries.lastOrNull()?.let { (_, provider) ->
            LosslessVerifyProgress(provider = provider, stage = LosslessVerifyStage.RENEWING)
        }
    }

    /**
     * True when auto verify leaves nothing more to say about the failure: a lost session's check is queued, or the
     * source was switched off by hand during the renewal, which must not queue one.
     */
    internal fun requestVerifyOnRenewFailure(provider: LosslessProvider): Boolean {
        if (!LosslessAutoVerify.enabled.value || provider.session.verified.value) return false
        val switchedOn = SourceRegistry.configs.value.any { it.kind == LosslessSource.kindOf(provider) && it.enabled }
        if (switchedOn) LosslessAutoVerify.request(provider)
        return true
    }
}
