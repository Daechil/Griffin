package com.music.bitchord.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.chrisbanes.haze.HazeState

/** KO: what the player opens to move the lyrics; all of it is [LyricsSyncSheet]. */
@Composable
internal fun LyricsOffsetSheet(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) = LyricsSyncSheet(hazeState, onDismiss, modifier)
