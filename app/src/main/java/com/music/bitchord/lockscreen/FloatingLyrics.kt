package com.music.bitchord.lockscreen

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.music.bitchord.R
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsTranslation
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.download.DownloadTranslations
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A small bar over other apps with the line being sung and, when the player
 * has already translated the song, its translation — the "floating lyrics" of
 * Korean music apps.
 *
 * Shown only while something plays, the setting is on, "Display over other
 * apps" is granted and the app itself is not in front (where the player
 * already shows the words). Driven by the playback service's lyric tick, so it
 * moves with the same line the notification shows.
 *
 * Drag it anywhere; tap it to open the app; hold it to put it away until the
 * app has been opened again (the setting stays on). Locked, it lets every touch
 * through to the app underneath and cannot be moved — and is drawn at the
 * opacity Android requires for a window touches pass through.
 *
 * The translation is only ever read from what is cached or kept: this bar
 * never asks for one, so it costs nothing.
 */
object FloatingLyrics {
    private const val TAG = "BitChord"
    private const val PREFS = "bitchord_settings"
    private const val KEY_X = "ko_floating_lyrics_x"
    private const val KEY_Y = "ko_floating_lyrics_y"
    /** Android lets touches through an overlay only at this opacity or below. */
    private const val PASS_THROUGH_ALPHA = 0.8f
    private const val TRANSLATION_RECHECK_MS = 15_000L
    /** Where the bar first appears, below the status bar. */
    private const val DEFAULT_Y_DP = 120

    private var scope: CoroutineScope? = null
    private var appContext: Context? = null
    private var appInFront = false

    /**
     * Put away by a long press: stays away until the app has been in front
     * again, so leaving the app after that brings it back. Turning it off for
     * good is the setting's job.
     */
    private var dismissed = false
    private val foreground = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            appInFront = true
            dismissed = false
            removeView()
        }

        override fun onStop(owner: LifecycleOwner) {
            appInFront = false
        }
    }

    private var root: LinearLayout? = null
    private var lineView: EdgedTextView? = null
    private var subView: EdgedTextView? = null
    private var nextView: EdgedTextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var appliedLock: Boolean? = null
    private var appliedLook: String? = null

    private var trackId: String? = null
    private var lines: List<LyricLine> = emptyList()
    /**
     * The lines carry times. Plain lyrics — every line at 0 — cannot follow
     * the song: the bar would sit on one line for the whole of it, so it is
     * not shown for them.
     */
    private var timed = false
    /** Each line's translation, by its place in [lines]; null where none was found. */
    private var translated: List<String?>? = null
    /** Every line with words had its translation found: no need to look again. */
    private var translationComplete = false
    private var lastTranslationCheck = 0L
    private var translationJob: Job? = null
    private var shownIndex = Int.MIN_VALUE

    /** Called by the playback service as it starts, on the main thread. */
    fun attach(context: Context) {
        if (scope != null) return
        val app = context.applicationContext
        appContext = app
        val owned = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = owned
        runCatching { ProcessLifecycleOwner.get().lifecycle.addObserver(foreground) }
        owned.launch {
            NowPlayingLyrics.current.collectLatest { entry ->
                trackId = entry?.videoId
                lines = entry?.lines.orEmpty()
                timed = lines.asSequence().map { it.timeMs }.distinct().take(2).count() > 1
                translated = null
                translationComplete = false
                lastTranslationCheck = 0L
                shownIndex = Int.MIN_VALUE
                translationJob?.cancel()
                lookUpTranslation(app)
            }
        }
        // A translation just made or shown by the player: looked for at once,
        // not on the next round.
        owned.launch {
            LyricsTranslation.translationsChanged.collect {
                if (!translationComplete) {
                    lastTranslationCheck = 0L
                    lookUpTranslation(app)
                }
            }
        }
    }

    fun detach(context: Context) {
        runCatching { ProcessLifecycleOwner.get().lifecycle.removeObserver(foreground) }
        scope?.cancel()
        scope = null
        translationJob = null
        removeView(context)
    }

    /**
     * The service's lyric tick: every half second while playing, and once as
     * playback stops. Shows, updates or removes the bar.
     */
    fun tick(context: Context, playing: Boolean, positionMs: Long) {
        val wanted = AppSettings.floatingLyrics.value && playing && !appInFront && !dismissed &&
            timed && lines.any { it.text.isNotBlank() } && Settings.canDrawOverlays(context)
        if (!wanted) {
            removeView(context)
            return
        }
        if (root == null && !addView(context)) return
        applyLock(context)
        applyLook(context)

        // The player's offset, then the bar's own on top: positive shows the words later, as in the player.
        val lyricsMs = positionMs - com.music.bitchord.lyricsync.LyricsSync.offsetMs(trackId, lines) - AppSettings.floatingLyricsOffsetMs.value
        val index = lines.indexOfLast { it.timeMs <= lyricsMs }
        if (!translationComplete && System.currentTimeMillis() - lastTranslationCheck > TRANSLATION_RECHECK_MS) {
            lookUpTranslation(context.applicationContext)
        }
        if (index == shownIndex) return
        shownIndex = index
        val line = lines.getOrNull(index)?.takeIf { !it.isGap && it.text.isNotBlank() }
        val translation = line?.let { translated?.getOrNull(index) }?.takeIf { it.isNotBlank() && it != line.text }
        val show = AppSettings.floatingLyricsShow.value
        // Translation only: a song with none yet still shows its own words rather than nothing.
        val main = if (show == AppSettings.FLOATING_TRANSLATION && translation != null) translation else line?.text
        val sub = translation.takeIf { show == AppSettings.FLOATING_BOTH }
        lineView?.text = main ?: "♪"
        subView?.text = sub.orEmpty()
        subView?.visibility = if (sub == null) View.GONE else View.VISIBLE
        // The next line with words, in what the bar shows: its translation where only that is shown.
        val next = if (AppSettings.floatingLyricsNextLine.value) {
            val at = (index + 1 until lines.size).firstOrNull { !lines[it].isGap && lines[it].text.isNotBlank() }
            at?.let { i ->
                val own = lines[i].text
                val its = translated?.getOrNull(i)?.takeIf { it.isNotBlank() && it != own }
                if (show == AppSettings.FLOATING_TRANSLATION && its != null) its else own
            }
        } else {
            null
        }
        nextView?.text = next.orEmpty()
        nextView?.visibility = if (next == null) View.GONE else View.VISIBLE
    }

    /** Back to where the bar first appears, top centre: for a bar dragged off the screen. */
    fun resetPosition(context: Context) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_X).remove(KEY_Y).apply()
        val view = root ?: return
        val layout = params ?: return
        val density = app.resources.displayMetrics.density
        layout.x = 0
        layout.y = (DEFAULT_Y_DP * density).toInt()
        runCatching { app.getSystemService(WindowManager::class.java)?.updateViewLayout(view, layout) }
    }

    /**
     * The player's translation of this song, never asked for here: the one
     * stored for exactly these lines where there is one, and otherwise line
     * by line from the song's translation as the player made it — this bar's
     * lyrics come from the service's own lookup, which can bring another
     * source or timing than the player's. Looked at again now and then, and
     * whenever a translation is written, until every line has one.
     */
    private fun lookUpTranslation(context: Context) {
        val id = trackId ?: return
        val source = lines
        if (source.isEmpty() || translationJob?.isActive == true) return
        lastTranslationCheck = System.currentTimeMillis()
        translationJob = scope?.launch {
            val found = try {
                withContext(Dispatchers.IO) { translationsFor(context, id, source) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (found != null && trackId == id && lines === source) {
                translated = found
                val wanted = source.indices.filter { source[it].text.isNotBlank() }
                translationComplete = wanted.all { found[it] != null }
                shownIndex = Int.MIN_VALUE
            }
        }
    }

    /** Each line's translation, by place; null when none of them has one. */
    internal suspend fun translationsFor(context: Context, id: String, source: List<LyricLine>): List<String?>? {
        val target = DownloadTranslations.targetLanguage(context)
        val exact = (LyricsTranslation.translate(id, source, target, cacheOnly = true) as? LyricsTranslation.Result.Translated)
            ?.lines?.takeIf { it.size == source.size }
        val byLine = LyricsTranslation.lineTranslations(id, target)
        if (exact == null && byLine == null) return null
        val result = source.mapIndexed { index, line ->
            exact?.getOrNull(index)?.text?.takeIf { it.isNotBlank() && it != line.text }
                ?: byLine?.get(LyricsTranslation.lineKey(line.text))
        }
        return result.takeIf { list -> list.any { it != null } }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addView(context: Context): Boolean {
        val window = context.getSystemService(WindowManager::class.java) ?: return false
        val density = context.resources.displayMetrics.density
        val maxWidth = context.resources.displayMetrics.widthPixels - (32 * density).toInt()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        val line = EdgedTextView(context).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            this.maxWidth = maxWidth
        }
        val sub = EdgedTextView(context).apply {
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            this.maxWidth = maxWidth
            visibility = View.GONE
        }
        val next = EdgedTextView(context).apply {
            setTextColor(0x8CFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            this.maxWidth = maxWidth
            visibility = View.GONE
        }
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val padH = (16 * density).toInt()
            val padV = (10 * density).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(0xD9121212.toInt())
            }
            addView(line)
            addView(sub)
            addView(next)
        }
        val layout = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = prefs.getInt(KEY_X, 0)
            y = prefs.getInt(KEY_Y, (DEFAULT_Y_DP * density).toInt())
        }

        val slop = ViewConfiguration.get(context).scaledTouchSlop
        val holdMs = ViewConfiguration.getLongPressTimeout().toLong()
        val handler = Handler(Looper.getMainLooper())
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var held = false
        // Held still for the long-press time: put the bar away. A drag or a
        // lift before then cancels it, so moving and tapping work as before.
        val putAway = Runnable {
            held = true
            bar.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            dismiss(context)
        }
        bar.setOnTouchListener { view, event ->
            val current = params ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = current.x
                    startY = current.y
                    dragging = false
                    held = false
                    handler.postDelayed(putAway, holdMs)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    // Pinned, a move is no drag: the bar stays put, and only a hold or a tap counts.
                    if (!dragging && !AppSettings.floatingLyricsPinned.value && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        handler.removeCallbacks(putAway)
                    }
                    if (AppSettings.floatingLyricsPinned.value && (abs(dx) > slop || abs(dy) > slop)) {
                        // A finger that wandered is not a tap or a hold either.
                        handler.removeCallbacks(putAway)
                        held = true
                    }
                    if (dragging && !held) {
                        current.x = startX + dx.toInt()
                        current.y = (startY + dy.toInt()).coerceAtLeast(0)
                        runCatching { window.updateViewLayout(view, current) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(putAway)
                    when {
                        held -> Unit
                        dragging -> prefs.edit().putInt(KEY_X, current.x).putInt(KEY_Y, current.y).apply()
                        else -> openApp(context)
                    }
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(putAway)
            }
            true
        }

        return runCatching {
            window.addView(bar, layout)
            root = bar
            lineView = line
            subView = sub
            nextView = next
            params = layout
            appliedLock = null
            appliedLook = null
            shownIndex = Int.MIN_VALUE
            true
        }.getOrElse {
            Log.w(TAG, "floating lyrics: could not add the window: ${it.message}")
            false
        }
    }

    /** Locked: touches pass through to the app underneath, at the opacity that requires. */
    private fun applyLock(context: Context) {
        val locked = AppSettings.floatingLyricsLocked.value
        if (locked == appliedLock) return
        val view = root ?: return
        val layout = params ?: return
        val window = context.getSystemService(WindowManager::class.java) ?: return
        layout.flags = if (locked) {
            layout.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            layout.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        layout.alpha = if (locked) PASS_THROUGH_ALPHA else 1f
        runCatching { window.updateViewLayout(view, layout) }
        appliedLock = locked
    }

    /** Text size, background and what is shown, as Settings has them now; applied when one changes. */
    private fun applyLook(context: Context) {
        val size = AppSettings.floatingLyricsSize.value
        val opacity = AppSettings.floatingLyricsOpacity.value.coerceIn(10, 100)
        val edge = AppSettings.floatingLyricsEdge.value
        val color = AppSettings.floatingLyricsTranslationColor.value
        val look = "$size/$opacity/${AppSettings.floatingLyricsShow.value}/$edge/$color/${AppSettings.floatingLyricsNextLine.value}"
        if (look == appliedLook) return
        val view = root ?: return
        val scale = when (size) {
            AppSettings.FLOATING_SMALL -> 0.82f
            AppSettings.FLOATING_LARGE -> 1.25f
            else -> 1f
        }
        lineView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * scale)
        subView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * scale)
        nextView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * scale)
        subView?.setTextColor(AppSettings.FLOATING_COLORS[color] ?: 0xCCFFFFFF.toInt())
        val density = context.resources.displayMetrics.density
        listOfNotNull(lineView, subView, nextView).forEach { text ->
            when (edge) {
                AppSettings.FLOATING_EDGE_SHADOW -> {
                    text.outlineWidth = 0f
                    text.setShadowLayer(3f * density, 0f, 1.2f * density, 0xD9000000.toInt())
                }
                AppSettings.FLOATING_EDGE_OUTLINE -> {
                    text.setShadowLayer(0f, 0f, 0f, 0)
                    text.outlineWidth = 2.2f * density
                }
                else -> {
                    text.setShadowLayer(0f, 0f, 0f, 0)
                    text.outlineWidth = 0f
                }
            }
        }
        view.background = GradientDrawable().apply {
            cornerRadius = 18 * context.resources.displayMetrics.density
            setColor(((opacity * 255 / 100) shl 24) or 0x121212)
        }
        appliedLook = look
        // The line on show is drawn again, in case what is shown changed.
        shownIndex = Int.MIN_VALUE
    }

    /** The long press: away until the app has been opened again, and say so. */
    private fun dismiss(context: Context) {
        dismissed = true
        removeView(context)
        runCatching {
            Toast.makeText(context, R.string.floating_lyrics_dismissed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openApp(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { context.startActivity(intent) }
    }

    private fun removeView(context: Context? = appContext) {
        val view = root ?: return
        val window = context?.getSystemService(WindowManager::class.java)
        runCatching { window?.removeViewImmediate(view) }
        root = null
        lineView = null
        subView = null
        nextView = null
        params = null
        appliedLock = null
        appliedLook = null
    }
}
