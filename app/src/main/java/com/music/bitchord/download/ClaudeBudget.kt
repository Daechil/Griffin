package com.music.bitchord.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.KoFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Says so, once each, when this month's Claude spending reaches the share of
 * the monthly limit Settings asks to be told about and when it reaches the
 * limit itself, and when today's limit is reached. Batches still out count
 * toward the month at what they are expected to cost, as the limit does.
 *
 * Paid Gemini spending is held to the same limits by itself, never added to
 * Claude's, as the limits themselves work. The free tier is never told of.
 */
object ClaudeBudget {
    private const val CHANNEL = "claude_budget"
    private const val PREFS = "bitchord_claude_budget"

    /** Whose spending is watched, and where what was said about it is kept. */
    internal enum class Payer(
        val monthId: Int,
        val dayId: Int,
        /** "2026-11|1.0": the month and the limit the level below was reached under. */
        val warnedForKey: String,
        val warnedLevelKey: String,
        val dayWarnedKey: String,
        val monthWarnTitle: Int,
        val monthWarnText: Int,
        val monthReachedTitle: Int,
        val monthReachedText: Int,
        val dayReachedTitle: Int,
        val dayReachedText: Int,
    ) {
        /** Its keys are what earlier versions saved: another name would send every alert again. */
        CLAUDE(
            0x7B0001, 0x7B0002, "warned_for", "warned_level", "day_warned",
            R.string.claude_budget_month_warn_title, R.string.claude_budget_month_warn_text,
            R.string.claude_budget_month_reached_title, R.string.claude_budget_month_reached_text,
            R.string.claude_budget_day_reached_title, R.string.claude_budget_day_reached_text,
        ),
        GEMINI(
            0x7B0003, 0x7B0004, "gemini_warned_for", "gemini_warned_level", "gemini_day_warned",
            R.string.gemini_budget_month_warn_title, R.string.gemini_budget_month_warn_text,
            R.string.gemini_budget_month_reached_title, R.string.gemini_budget_month_reached_text,
            R.string.gemini_budget_day_reached_title, R.string.gemini_budget_day_reached_text,
        ),
    }

    /** One thing to say: [level] percent of the month's [cap] is used, or, with [level] null, all of today's. */
    internal data class Alert(val payer: Payer, val level: Int?, val cap: Double, val spent: Double)

    private var context: Context? = null
    private val lock = Any()

    fun init(context: Context) {
        if (this.context != null) return
        val app = context.applicationContext
        this.context = app
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // A channel made by an earlier version takes its new name; one never made waits for its first alert.
        scope.launch {
            runCatching {
                if (app.getSystemService(NotificationManager::class.java)?.getNotificationChannel(CHANNEL) != null) channel(app)
            }
        }
        scope.launch {
            combine(
                AppSettings.claudeUsage,
                AppSettings.claudeToday,
                AppSettings.claudeMonthlyCap,
                AppSettings.claudeCapWarnPercent,
                AppSettings.claudeDailyCap,
            ) { _, _, _, _, _ -> Unit }.collect { runCatching { check(app) } }
        }
        scope.launch {
            combine(AppSettings.geminiPaidUsage, AppSettings.geminiTodayUsd, AppSettings.geminiFreeTier) { _, _, _ -> Unit }
                .collect { runCatching { check(app) } }
        }
        scope.launch { TranslateAhead.jobs.collect { runCatching { check(app) } } }
    }

    /** This month's share of the limit, batches still out included, 0..; null with no limit. */
    fun monthShare(): Double? {
        val cap = AppSettings.claudeMonthlyCap.value
        if (cap <= 0.0) return null
        val pending = runCatching { TranslateAhead.pendingUsd() }.getOrDefault(0.0)
        return (AppSettings.claudeSpentThisMonth() + pending) / cap
    }

    /** The same share for paid Gemini; nothing spent while the free tier is on. */
    private fun geminiMonthShare(): Double? {
        val cap = AppSettings.claudeMonthlyCap.value
        return if (cap <= 0.0) null else AppSettings.geminiEstimatedUsdThisMonth() / cap
    }

    private fun check(app: Context) =
        check(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)) { post(app, it) }

    internal fun check(prefs: SharedPreferences, tell: (Alert) -> Unit) = synchronized(lock) {
        check(Payer.CLAUDE, monthShare(), AppSettings.claudeSpentToday(), prefs, tell)
        check(Payer.GEMINI, geminiMonthShare(), AppSettings.geminiSpentTodayUsd(), prefs, tell)
    }

    private fun check(payer: Payer, share: Double?, spentToday: Double, prefs: SharedPreferences, tell: (Alert) -> Unit) {
        val cap = AppSettings.claudeMonthlyCap.value
        if (cap > 0.0 && share != null) {
            val month = java.time.YearMonth.now().toString()
            val warnedFor = "$month|$cap"
            // A new month or another limit: what was said under the old one no longer holds.
            val said = if (prefs.getString(payer.warnedForKey, null) == warnedFor) prefs.getInt(payer.warnedLevelKey, 0) else 0
            val warnAt = AppSettings.claudeCapWarnPercent.value
            val reached = when {
                share >= 1.0 -> 100
                warnAt in 1..99 && share * 100 >= warnAt -> warnAt
                else -> 0
            }
            if (reached > said) {
                tell(Alert(payer, reached, cap, cap * share))
            }
            if (reached != said || prefs.getString(payer.warnedForKey, null) != warnedFor) {
                prefs.edit().putString(payer.warnedForKey, warnedFor).putInt(payer.warnedLevelKey, maxOf(reached, said)).apply()
            }
        }
        val dayCap = AppSettings.claudeDailyCap.value
        val today = java.time.LocalDate.now().toString()
        if (dayCap > 0.0 && spentToday >= dayCap && prefs.getString(payer.dayWarnedKey, null) != today) {
            tell(Alert(payer, null, dayCap, spentToday))
            prefs.edit().putString(payer.dayWarnedKey, today).apply()
        }
    }

    private fun channel(app: Context): NotificationManager? {
        val manager = app.getSystemService(NotificationManager::class.java) ?: return null
        runCatching {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    app.getString(R.string.claude_budget_channel),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { setShowBadge(false) },
            )
        }
        return manager
    }

    private fun openApp(app: Context): PendingIntent? {
        val intent = app.packageManager.getLaunchIntentForPackage(app.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT) ?: return null
        return PendingIntent.getActivity(app, Payer.CLAUDE.monthId, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun post(app: Context, id: Int, title: String, text: String) {
        val manager = channel(app) ?: return
        if (!manager.areNotificationsEnabled()) return
        val notification = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(app))
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(id, notification) }
    }

    private fun post(app: Context, alert: Alert) {
        val format = KoFormat(app)
        val cap = format.limit(alert.cap)
        if (alert.level == null) {
            post(
                app,
                alert.payer.dayId,
                app.getString(alert.payer.dayReachedTitle),
                app.getString(alert.payer.dayReachedText, cap),
            )
            return
        }
        val reached = alert.level >= 100
        post(
            app,
            alert.payer.monthId,
            if (reached) {
                app.getString(alert.payer.monthReachedTitle)
            } else {
                app.getString(alert.payer.monthWarnTitle, alert.level)
            },
            app.getString(
                if (reached) alert.payer.monthReachedText else alert.payer.monthWarnText,
                format.money(alert.spent),
                cap,
            ),
        )
    }
}
