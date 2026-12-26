package com.music.bitchord.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.lyrics.sync.AppliedLyricsSync
import com.music.bitchord.data.lyrics.sync.SongOffset
import com.music.bitchord.data.lyrics.sync.SyncOffsets
import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.components.PillSegmentedControl
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import dev.chrisbanes.haze.HazeState
import org.jetbrains.compose.resources.stringResource
import java.util.Locale
import kotlin.math.roundToInt

/**
 * KO: one tab of the sheet: the one layer it shows, and the only one it can
 * change. A layer is never handed the sum, so what a song adds cannot end up in
 * the value for all songs.
 */
internal sealed interface SyncLayer {
    val valueMs: Int
    val range: IntRange

    /** Whether there is something to take back; for a song, a value of 0 set by hand counts. */
    val canReset: Boolean

    fun set(ms: Int, into: PlayerSettingsSource)
    fun reset(into: PlayerSettingsSource)

    /** One press of − or +. */
    fun step(by: Int, into: PlayerSettingsSource) = set(valueMs + by * SyncOffsets.STEP_MS, into)

    val fraction: Float
        get() = ((valueMs - range.first).toFloat() / (range.last - range.first)).coerceIn(0f, 1f)

    fun setFraction(fraction: Float, into: PlayerSettingsSource) =
        set(range.first + (fraction.coerceIn(0f, 1f) * (range.last - range.first)).roundToInt(), into)

    class Song(sync: AppliedLyricsSync, private val trackKey: String) : SyncLayer {
        private val middleMs = SyncOffsets.manualMiddleMs(sync.record?.manual, sync.lyricsId, sync.now.carry)

        /** Starts from what is in force for the song, wherever that comes from. */
        override val valueMs = SyncOffsets.roundTo(sync.song.songMs, SyncOffsets.STEP_MS)
        override val range = middleMs - SyncOffsets.MAX_MANUAL_MS..middleMs + SyncOffsets.MAX_MANUAL_MS
        override val canReset = sync.record?.manual != null

        /** What the song goes back to once its manual value is gone. */
        val withoutManualMs = SyncOffsets.songOffset(sync.record?.copy(manual = null), sync.now).songMs

        override fun set(ms: Int, into: PlayerSettingsSource) = into.setSongLyricsSync(trackKey, tidy(ms))
        override fun reset(into: PlayerSettingsSource) = into.setSongLyricsSync(trackKey, null)
    }

    class Global(sync: AppliedLyricsSync) : SyncLayer {
        override val valueMs = sync.globalMs
        override val range = MIN_LYRICS_OFFSET_MS..MAX_LYRICS_OFFSET_MS
        override val canReset = valueMs != 0

        override fun set(ms: Int, into: PlayerSettingsSource) = into.setGlobalLyricsSync(tidy(ms))
        override fun reset(into: PlayerSettingsSource) = into.setGlobalLyricsSync(0)
    }
}

/** To a tenth of a second, within the layer's own range. */
private fun SyncLayer.tidy(ms: Int): Int = SyncOffsets.roundTo(ms, SyncOffsets.STEP_MS).coerceIn(range)

/** "+1.3", to a tenth; what rounds to nothing is "0.0". */
internal fun syncSeconds(ms: Int): String =
    if (ms in -49..49) String.format(Locale.getDefault(), "%.1f", 0f) else String.format(Locale.getDefault(), "%+.1f", ms / 1_000f)

/** The song's own part, for the end of the Stats for nerds line; nothing when it has none. */
@Composable
internal fun songLayerSuffix(sync: AppliedLyricsSync): String =
    if (sync.song.songMs == 0) "" else " (${stringResource(Res.string.lyrics_sync_part_song, syncSeconds(sync.song.songMs))})"

/**
 * KO: the drawer for moving the synced lyrics: this song's, or every song's.
 * It follows the song playing, so left open across a change it shows and sets
 * the new song's value.
 */
@Composable
internal fun LyricsSyncSheet(hazeState: HazeState, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    PlayerDrawer(
        hazeState = hazeState,
        title = stringResource(Res.string.lyrics_offset),
        onDismiss = onDismiss,
        titleGap = 3.dp,
        modifier = modifier,
    ) {
        LyricsSyncControls()
    }
}

/** What is in the drawer. */
@Composable
internal fun LyricsSyncControls() {
    val sync by PlayerSettings.appliedLyricsSync.collectAsStateWithLifecycle()
    var allSongs by remember { mutableStateOf(false) }
    val trackKey = sync.trackKey
    val song = remember(sync) { trackKey?.let { SyncLayer.Song(sync, it) } }
    val layer = song?.takeIf { !allSongs } ?: remember(sync) { SyncLayer.Global(sync) }
    val haptics = rememberHaptics()

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(Res.string.lyrics_offset_description),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 14.dp),
        )
        // The drawer is dark under either theme, and the tabs take their colours from the theme.
        MaterialTheme(colorScheme = darkColorScheme(), typography = MaterialTheme.typography) {
            PillSegmentedControl(
                options = listOf(stringResource(Res.string.lyrics_sync_tab_song), stringResource(Res.string.lyrics_sync_tab_all)),
                selectedIndex = if (layer is SyncLayer.Song) 0 else 1,
                onSelect = { allSongs = it == 1 },
                disabled = if (song == null) setOf(0) else emptySet(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(12.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(Res.string.lyrics_sync_seconds, syncSeconds(layer.valueMs)),
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
            )
            // Tells a 0 set by hand from no value; blank otherwise, so the slider stays put.
            val byHand = layer is SyncLayer.Song && sync.song.source == SongOffset.Source.MANUAL
            SmallLine(if (byHand) stringResource(Res.string.lyrics_sync_by_hand) else "")
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StepButton("−", stringResource(Res.string.decrease_lyrics_offset), layer.valueMs > layer.range.first) {
                    haptics.play(Haptic.Select)
                    layer.step(-1, PlayerSettings)
                }
                ThinSlider(
                    value = layer.fraction,
                    onValueChange = { layer.setFraction(it, PlayerSettings) },
                    idleHeight = 6.dp,
                    activeHeight = 10.dp,
                    modifier = Modifier.weight(1f),
                )
                StepButton("+", stringResource(Res.string.increase_lyrics_offset), layer.valueMs < layer.range.last) {
                    haptics.play(Haptic.Select)
                    layer.step(1, PlayerSettings)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        SmallLine(inForce(sync))
        if (layer is SyncLayer.Song) {
            when (sync.song.notice) {
                SongOffset.Notice.OTHER_LYRICS -> SmallLine(stringResource(Res.string.lyrics_sync_other_lyrics, syncSeconds(sync.song.songMs)))
                SongOffset.Notice.OTHER_AUDIO -> SmallLine(stringResource(Res.string.lyrics_sync_other_audio, syncSeconds(sync.song.songMs)))
                null -> Unit
            }
        }
        Text(
            text = when (layer) {
                is SyncLayer.Song -> stringResource(Res.string.lyrics_sync_clear, syncSeconds(layer.withoutManualMs))
                is SyncLayer.Global -> stringResource(Res.string.lyrics_offset_reset)
            },
            style = MaterialTheme.typography.labelLarge,
            color = Color.White.copy(alpha = if (layer.canReset) 0.8f else 0.35f),
            modifier = Modifier
                .padding(top = 6.dp)
                .clip(CircleShape)
                .clickable(enabled = layer.canReset) {
                    haptics.play(Haptic.Tap)
                    layer.reset(PlayerSettings)
                }
                .padding(horizontal = 18.dp, vertical = 9.dp),
        )
    }
}

/** The sum the words are moved by, and the parts it is made of when it has any. */
@Composable
private fun inForce(sync: AppliedLyricsSync): String {
    val parts = listOfNotNull(
        sync.song.songMs.takeIf { it != 0 }?.let { stringResource(Res.string.lyrics_sync_part_song, syncSeconds(it)) },
        sync.globalMs.takeIf { it != 0 }?.let { stringResource(Res.string.lyrics_sync_part_all, syncSeconds(it)) },
    )
    val sum = stringResource(Res.string.lyrics_sync_in_force, syncSeconds(sync.appliedMs))
    return if (parts.isEmpty()) sum else "$sum (${parts.joinToString(" · ")})"
}

@Composable
private fun SmallLine(text: String) = Text(
    text = text,
    style = MaterialTheme.typography.bodySmall,
    color = Color.White.copy(alpha = 0.55f),
    textAlign = TextAlign.Center,
    modifier = Modifier.padding(vertical = 2.dp),
)

@Composable
private fun StepButton(label: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = description }) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleLarge,
            color = Color.White.copy(alpha = if (enabled) 0.85f else 0.25f),
        )
    }
}
