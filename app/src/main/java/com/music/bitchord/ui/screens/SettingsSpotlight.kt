package com.music.bitchord.ui.screens

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.music.bitchord.ui.components.KoNotice
import com.music.bitchord.ui.theme.AccentRed
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull

/**
 * KO: a setting the guide's "take me there" points at. The settings page it opens
 * scrolls the row into view and makes it shimmer twice, so nobody has to hunt for it.
 * Kept out of [SettingsScreen], whose method is near the JVM size limit.
 */
internal enum class SettingsFocus(val category: SettingsCategory) {
    LYRICS_SOURCES(SettingsCategory.LYRICS),
    LYRICS_DISPLAY_GROUP(SettingsCategory.LYRICS),
    FLOATING_LYRICS(SettingsCategory.LYRICS),
    BLUETOOTH_LYRICS(SettingsCategory.LYRICS),
    RADIO_FRESH(SettingsCategory.PLAYBACK),
    QUEUE_TIDY_AUTO(SettingsCategory.PLAYBACK),
    QUEUE_GROUP(SettingsCategory.PLAYBACK),
    CLAUDE_TRANSLATION(SettingsCategory.KO_FEATURES),
}

internal data class SpotlightRequest(
    val id: Long,
    val target: SettingsFocus,
    val fallback: SettingsFocus? = null,
    @param:StringRes val missingNoticeRes: Int? = null,
)

internal object SettingsSpotlight {
    val pending = MutableStateFlow<SpotlightRequest?>(null)
    private val nextId = AtomicLong(1L)

    fun request(target: SettingsFocus, fallback: SettingsFocus? = null, @StringRes missingNoticeRes: Int? = null) {
        pending.value = SpotlightRequest(nextId.getAndIncrement(), target, fallback, missingNoticeRes)
    }

    /** Takes the request once: a second page, or the same one recomposed after rotation, finds nothing. */
    fun consume(id: Long): Boolean {
        if (pending.value?.id != id) return false
        pending.value = null
        return true
    }

    fun clear() {
        pending.value = null
    }

    /** The row to show, and whether it is the fallback because the row itself is not on the page. */
    fun resolveTarget(request: SpotlightRequest, available: Set<SettingsFocus>): Pair<SettingsFocus, Boolean>? = when {
        request.target in available -> request.target to false
        request.fallback != null && request.fallback in available -> request.fallback to true
        else -> null
    }

    /** How far to scroll (down positive) so the item sits about a third of the way down the visible part. */
    fun computeScrollDelta(
        itemTopY: Float,
        itemHeight: Float,
        viewportTopY: Float,
        viewportHeight: Float,
        topInsetPx: Float,
        bottomInsetPx: Float,
    ): Float {
        val visibleTop = viewportTopY + topInsetPx
        val visibleBottom = viewportTopY + viewportHeight - bottomInsetPx
        val visibleHeight = (visibleBottom - visibleTop).coerceAtLeast(1f)
        val desiredTop = if (itemHeight >= visibleHeight) visibleTop else visibleTop + (visibleHeight - itemHeight) * 0.35f
        return itemTopY - desiredTop
    }
}

/** One settings page's spotlight targets, and the one shimmering now. */
internal class SettingsSpotlightHost(val category: SettingsCategory) {
    private val anchors = HashMap<SettingsFocus, LayoutCoordinates>()
    var viewport: LayoutCoordinates? = null
    var activeTarget by mutableStateOf<SettingsFocus?>(null)
    var shimmerProgress by mutableFloatStateOf(0f)

    fun anchor(target: SettingsFocus, coordinates: LayoutCoordinates) {
        anchors[target] = coordinates
    }

    fun forget(target: SettingsFocus) {
        anchors.remove(target)
    }

    fun availableKeys(): Set<SettingsFocus> = anchors.filterValues { it.isAttached }.keys

    fun bounds(target: SettingsFocus): Pair<Float, Float>? =
        anchors[target]?.takeIf { it.isAttached }?.let { it.positionInRoot().y to it.size.height.toFloat() }
}

internal val LocalSettingsSpotlight = staticCompositionLocalOf<SettingsSpotlightHost?> { null }

/** Marks a row (or card) as [target]; drawn over with a soft shimmer while it is the one being shown. */
@Composable
internal fun Modifier.settingsSpotlight(target: SettingsFocus?): Modifier {
    val host = LocalSettingsSpotlight.current ?: return this
    if (target == null) return this
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val tintColor = if (isLight) AccentRed else Color.White
    val tintMaxAlpha = if (isLight) 0.10f else 0.13f
    val sheenTint = if (isLight) lerp(AccentRed, Color.White, 0.72f) else Color.White
    val sheenMaxAlpha = if (isLight) 0.45f else 0.30f
    val strokeColor = if (isLight) AccentRed else Color.White
    val strokeMaxAlpha = if (isLight) 0.42f else 0.38f
    DisposableEffect(host, target) { onDispose { host.forget(target) } }
    return onGloballyPositioned { host.anchor(target, it) }
        .drawWithCache {
            // Built once per size; the draw below only reads the shimmer state.
            val strokeWidth = 1.5.dp.toPx()
            val strokeStyle = Stroke(strokeWidth)
            val cornerRadius = CornerRadius(14.dp.toPx()) // GroupShape's corners
            val roundPath = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, cornerRadius)) }
            val band = size.width * 0.35f
            val sheenBrush = Brush.linearGradient(
                listOf(Color.Transparent, sheenTint, Color.Transparent),
                start = Offset.Zero,
                end = Offset(band * 2f, size.height),
            )
            onDrawWithContent {
                drawContent()
                // Read in draw only, so the shimmer redraws without recomposing the page.
                if (host.activeTarget != target) return@onDrawWithContent
                val progress = host.shimmerProgress
                val phase = progress - floor(progress)
                val pulse = sin(PI.toFloat() * phase)
                if (pulse <= 0f) return@onDrawWithContent
                drawRoundRect(
                    color = tintColor,
                    alpha = tintMaxAlpha * pulse,
                    cornerRadius = cornerRadius,
                )
                clipPath(roundPath) {
                    translate(left = -band + (size.width + 2f * band) * phase) {
                        drawRect(
                            brush = sheenBrush,
                            topLeft = Offset.Zero,
                            size = Size(band * 2f, size.height),
                            alpha = sheenMaxAlpha * pulse,
                        )
                    }
                }
                drawRoundRect(
                    color = strokeColor,
                    alpha = strokeMaxAlpha * pulse,
                    topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f),
                    size = Size(size.width - strokeWidth, size.height - strokeWidth),
                    cornerRadius = cornerRadius,
                    style = strokeStyle,
                )
            }
        }
}

/** A searchable row, wrapped whole (every sub-row of it) when it is a spotlight target. */
@Composable
internal fun SettingsSpotlightEntry(focus: SettingsFocus?, content: @Composable () -> Unit) {
    if (focus == null) content() else Column(Modifier.fillMaxWidth().settingsSpotlight(focus)) { content() }
}

@Composable
internal fun SettingsSpotlightEffect(
    host: SettingsSpotlightHost,
    scrollState: ScrollState,
    contentPadding: PaddingValues,
    jumpTargets: SettingsJumpTargets?,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    // Keyed on the page only: consume() clears pending, and keying on it would cancel this very run.
    LaunchedEffect(host.category) {
        SettingsSpotlight.pending.filterNotNull().collect { req ->
            if (req.target.category != host.category) return@collect
            // Wait for the rows to be laid out; a row shown only on a condition may come a frame late,
            // so the fallback is settled for only after a few frames without the row itself.
            var resolved: Pair<SettingsFocus, Boolean>? = null
            for (frame in 0 until 45) {
                withFrameNanos {}
                if (host.viewport?.isAttached != true) continue
                val found = SettingsSpotlight.resolveTarget(req, host.availableKeys()) ?: continue
                resolved = found
                if (!found.second || frame >= 3) break
            }
            if (resolved == null) {
                // Not on this page: drop it, or a later visit would shimmer out of nowhere.
                SettingsSpotlight.consume(req.id)
                return@collect
            }
            val (target, usedFallback) = resolved
            if (!SettingsSpotlight.consume(req.id)) return@collect
            if (usedFallback && req.missingNoticeRes != null) KoNotice.show(context.getString(req.missingNoticeRes))
            // Let the page's slide-in settle first.
            delay(220L)
            val viewport = host.viewport?.takeIf { it.isAttached } ?: return@collect
            val (top, height) = host.bounds(target) ?: return@collect
            // The chip row pins under the bar once scrolled past; keep the row clear of it.
            val pinnedChips = jumpTargets?.takeIf { it.names.size >= 2 }?.inPageRow?.takeIf { it.isAttached }?.size?.height ?: 0
            val delta = with(density) {
                SettingsSpotlight.computeScrollDelta(
                    itemTopY = top,
                    itemHeight = height,
                    viewportTopY = viewport.positionInRoot().y,
                    viewportHeight = viewport.size.height.toFloat(),
                    topInsetPx = contentPadding.calculateTopPadding().toPx() + pinnedChips + 8.dp.toPx(),
                    bottomInsetPx = contentPadding.calculateBottomPadding().toPx(),
                )
            }
            val targetScroll = (scrollState.value + delta).roundToInt().coerceIn(0, scrollState.maxValue)
            try {
                scrollState.animateScrollTo(targetScroll, tween(420, easing = FastOutSlowInEasing))
            } catch (_: CancellationException) {
                // A user's drag takes the scroll over; still shimmer. Leaving the page rethrows here.
                currentCoroutineContext().ensureActive()
            }
            host.activeTarget = target
            try {
                Animatable(0f).animateTo(2f, tween(1600, easing = LinearEasing)) { host.shimmerProgress = value }
            } finally {
                host.activeTarget = null
                host.shimmerProgress = 0f
            }
        }
    }
}
