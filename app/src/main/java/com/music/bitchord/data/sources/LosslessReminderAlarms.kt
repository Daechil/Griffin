package com.music.bitchord.data.sources

import android.app.AlarmManager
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

/**
 * Android's half of [LosslessReminders]: an alarm at each lead renews the session in the background, which needs
 * no captcha, and a notification goes up only when that fails. Tapping it opens the app, which tries once more and
 * says how it went ([LosslessRenewLink]).
 */
object LosslessReminderAlarms {
    private const val CHANNEL_ID = "lossless_sessions"
    internal const val CHANNEL_PROGRESS_ID = "lossless_verify_progress"
    private const val PROGRESS_NOTIFICATION_ID_BASE = 200_000
    internal const val EXTRA_PROVIDER = "lossless_provider"
    internal const val EXTRA_MINUTES = "lossless_minutes"

    /** Call once at startup, after the sources are loaded. */
    fun install(context: Context, scope: CoroutineScope) {
        val app = context.applicationContext
        LosslessReminders.watch(
            scope,
            cancel = { provider -> LosslessReminders.LEADS_MINUTES.forEach { alarms(app).cancel(alarm(app, provider, it)) } },
            schedule = { provider, minutes, at -> schedule(app, provider, minutes, at) },
        )
    }

    /** A reboot drops every alarm: set again each lead still ahead of the sessions held now. */
    fun rearm(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        LosslessProvider.all.forEach { provider ->
            val end = provider.session.expiresAtMs.value ?: return@forEach
            LosslessReminders.LEADS_MINUTES.forEach { lead ->
                val at = end - lead * 60_000L
                if (at > now) schedule(app, provider, lead, at)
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

    private fun requestCode(provider: LosslessProvider, minutes: Int) = provider.id.hashCode() * 1000 + minutes

    internal fun notifyFailed(context: Context, provider: LosslessProvider, minutes: Int) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.lossless_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            context,
            requestCode(provider, minutes),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_PROVIDER, provider.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(context.getString(R.string.lossless_expiring_title, provider.label))
            .setContentText(context.getString(R.string.lossless_renew_failed_body, minutes))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Without the notification permission nothing shows; the in-app notice still covers the session's end.
        runCatching { NotificationManagerCompat.from(context).notify(provider.id.hashCode(), notification) }
    }

    /** KO: auto verify couldn't renew [provider] in the background; tapping opens the app, which opens the check. */
    internal fun notifyNeedsVerify(context: Context, provider: LosslessProvider) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.lossless_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            context,
            requestCode(provider, 0),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_PROVIDER, provider.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(context.getString(R.string.lossless_needs_verify_title, provider.label))
            .setContentText(context.getString(R.string.lossless_needs_verify_body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(provider.id.hashCode(), notification) }
    }

    internal fun verifyProgressNotificationId(providerId: String): Int {
        val candidate = PROGRESS_NOTIFICATION_ID_BASE + (providerId.hashCode() and 0x0FFF)
        return if (candidate == providerId.hashCode()) candidate + 1 else candidate
    }

    /** Quiet ongoing progress notification while [provider] is verifying or renewing. */
    internal fun showVerifying(
        context: Context,
        provider: LosslessProvider,
        stage: LosslessVerifyStage = LosslessVerifyStage.VERIFYING,
        queueIndex: Int = 1,
        queueTotal: Int = 1,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_PROGRESS_ID,
            context.getString(R.string.lossless_verify_progress_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
        // Deliberately omit EXTRA_PROVIDER so tapping the progress notification only brings the app to front
        // without re-triggering LosslessRenewLink.consume.
        val open = PendingIntent.getActivity(
            context,
            verifyProgressNotificationId(provider.id),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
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
        val notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(0, 0, true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(verifyProgressNotificationId(provider.id), notification) }
    }

    internal fun cancelVerifying(context: Context, provider: LosslessProvider) {
        runCatching { NotificationManagerCompat.from(context).cancel(verifyProgressNotificationId(provider.id)) }
    }

    internal fun dismiss(context: Context, provider: LosslessProvider) {
        NotificationManagerCompat.from(context).cancel(provider.id.hashCode())
    }
}

/** A reminder's alarm: renew quietly; only a failure reaches the shade. */
class LosslessReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val provider = intent.getStringExtra(LosslessReminderAlarms.EXTRA_PROVIDER)?.let(LosslessReminders::provider) ?: return
        val minutes = intent.getIntExtra(LosslessReminderAlarms.EXTRA_MINUTES, 0)
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // GRIFFIN: silent early-renewal slots (360m, 180m) must never show failure notifications.
                LosslessReminders.handleAlarm(provider, minutes) {
                    LosslessReminderAlarms.notifyFailed(app, provider, minutes)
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

/** The failure notification, tapped: renew once more and say how it went. */
object LosslessRenewLink {
    private val lock = Any()
    private val tokenCounter = AtomicLong(0L)
    private val activeEntries = mutableListOf<Pair<Long, LosslessProvider>>()

    private val _activeProgress = MutableStateFlow<LosslessVerifyProgress?>(null)
    val activeProgress: StateFlow<LosslessVerifyProgress?> = _activeProgress.asStateFlow()

    fun consume(activity: MainActivity, intent: Intent?) {
        val provider = intent?.getStringExtra(LosslessReminderAlarms.EXTRA_PROVIDER)?.let(LosslessReminders::provider) ?: return
        intent.removeExtra(LosslessReminderAlarms.EXTRA_PROVIDER)
        val app = activity.applicationContext
        LosslessReminderAlarms.dismiss(app, provider)
        MainScope().launch {
            val outcome = runRenewing(
                provider = provider,
                onStart = { LosslessReminderAlarms.showVerifying(app, provider, LosslessVerifyStage.RENEWING) },
                onEnd = { LosslessReminderAlarms.cancelVerifying(app, provider) },
            ) {
                LosslessReminders.renew(provider)
            }
            val message = when (outcome) {
                is LosslessReminders.Outcome.Renewed -> app.getString(
                    R.string.lossless_renewed_until, provider.label, formatEnd(app, outcome.untilMs),
                )
                LosslessReminders.Outcome.Failed -> {
                    // KO: a transient renew failure leaves a valid session intact; only re-verify once it is no longer verified.
                    if (requestVerifyOnRenewFailure(provider)) return@launch
                    app.getString(R.string.lossless_renew_failed, provider.label)
                }
            }
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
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

    internal fun requestVerifyOnRenewFailure(provider: LosslessProvider): Boolean {
        if (!LosslessAutoVerify.enabled.value || provider.session.verified.value) return false
        LosslessAutoVerify.request(provider)
        return true
    }

    /** "18:42", with the date when it isn't today (a session runs hours, so it can end tomorrow). */
    private fun formatEnd(context: Context, ms: Long): String {
        val flags = DateUtils.FORMAT_SHOW_TIME or if (DateUtils.isToday(ms)) 0 else DateUtils.FORMAT_SHOW_DATE
        return DateUtils.formatDateTime(context, ms, flags)
    }
}
