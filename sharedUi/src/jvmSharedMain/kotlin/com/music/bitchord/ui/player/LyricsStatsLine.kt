package com.music.bitchord.ui.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.lyrics.sync.AppliedLyricsSync
import com.music.bitchord.data.lyrics.sync.LyricsSyncStats
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.lyrics_stats
import com.music.bitchord.sharedui.resources.lyrics_stats_in_file
import com.music.bitchord.sharedui.resources.lyrics_stats_stated
import com.music.bitchord.sharedui.resources.lyrics_sync_seconds
import org.jetbrains.compose.resources.stringResource
import java.util.Locale

/**
 * KO: the lyrics' line under Stats for nerds: where they came from and how long a cut they were timed to, how long the
 * song goes on after the last line, and the listener's own offset. Styled as
 * the Automix line above it.
 */
@Composable
internal fun LyricsStatsLine(trackKey: String, source: LyricsSource?, lyrics: List<LyricLine>?, durationMs: Long) {
    Text(
        text = lyricsStatsText(trackKey, source, lyrics, durationMs),
        style = MaterialTheme.typography.labelSmall.copy(
            shadow = Shadow(color = Color.Black.copy(alpha = 0.55f), offset = Offset(0f, 1f), blurRadius = 4f),
        ),
        color = Color.White.copy(alpha = 0.5f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
    )
}

/** [LyricsStatsLine]'s place on the player, empty unless its own setting is on. */
@Composable
internal fun LyricsStatsSlot(line: @Composable () -> Unit) {
    val shown by PlayerSettings.showLyricsSyncStats.collectAsStateWithLifecycle()
    if (shown) line()
}

/** Every time in it reads in the same unit. Right after a track change the sync is still the last song's: only the global part of it holds for [trackKey]. */
@Composable
internal fun lyricsStatsText(trackKey: String, source: LyricsSource?, lyrics: List<LyricLine>?, durationMs: Long): String {
    val applied by PlayerSettings.appliedLyricsSync.collectAsStateWithLifecycle()
    val sync = applied.takeIf { it.trackKey == trackKey } ?: AppliedLyricsSync(globalMs = applied.globalMs)
    val stats = remember(source, lyrics, durationMs, sync.appliedMs) {
        LyricsSyncStats.of(source, lyrics, durationMs, sync.appliedMs)
    }
    val from = when {
        !stats.hasLyrics -> LyricsSyncStats.NONE
        else -> stats.source?.label ?: stringResource(Res.string.lyrics_stats_in_file)
    } + stats.statedSeconds?.let { " (" + stringResource(Res.string.lyrics_stats_stated, String.format(Locale.getDefault(), "%.1f", it)) + ")" }.orEmpty()
    val tail = stats.tailMs?.let { stringResource(Res.string.lyrics_sync_seconds, syncSeconds(it.toInt())) } ?: LyricsSyncStats.NONE
    val offset = stringResource(Res.string.lyrics_sync_seconds, syncSeconds(stats.offsetMs))
    return stringResource(Res.string.lyrics_stats, from, tail, offset + songLayerSuffix(sync))
}
