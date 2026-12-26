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
import com.music.bitchord.data.lyrics.sync.LyricsSyncStats
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.lyrics_stats
import com.music.bitchord.sharedui.resources.lyrics_stats_in_file
import org.jetbrains.compose.resources.stringResource

/**
 * KO: the lyrics' line in Stats for nerds: where they came from, how long the
 * song goes on after the last line, and the listener's own offset. Styled as
 * the Automix line above it.
 */
@Composable
internal fun LyricsStatsLine(source: LyricsSource?, lyrics: List<LyricLine>?, durationMs: Long) {
    val sync by PlayerSettings.appliedLyricsSync.collectAsStateWithLifecycle()
    val stats = remember(source, lyrics, durationMs, sync) {
        LyricsSyncStats.of(source, lyrics, durationMs, sync.appliedMs)
    }
    val from = when {
        !stats.hasLyrics -> LyricsSyncStats.NONE
        else -> stats.source?.label ?: stringResource(Res.string.lyrics_stats_in_file)
    }
    Text(
        text = stringResource(Res.string.lyrics_stats, from, stats.tailText, stats.offsetText + songLayerSuffix(sync)),
        style = MaterialTheme.typography.labelSmall.copy(
            shadow = Shadow(color = Color.Black.copy(alpha = 0.55f), offset = Offset(0f, 1f), blurRadius = 4f),
        ),
        color = Color.White.copy(alpha = 0.5f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
    )
}
