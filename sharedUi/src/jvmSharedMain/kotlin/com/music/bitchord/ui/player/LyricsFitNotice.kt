package com.music.bitchord.ui.player

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.sync.LyricsFit
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.lyrics_fit_picked
import com.music.bitchord.sharedui.resources.lyrics_fit_untimed
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Says so when [lines] are timed to another cut: shown without their times, or with them where the source was picked by hand. */
internal fun fitNoticeOf(lines: List<LyricLine>): StringResource? =
    (lines as? LyricsFit.DoubtedLines)?.let { if (it.timed) Res.string.lyrics_fit_picked else Res.string.lyrics_fit_untimed }

/**
 * KO: that notice, inside the lyric sheet's first row and above its words: it keeps to the
 * sheet's margins and scrolls away with them, and the list's rows stay as many as its lines.
 */
@Composable
internal fun LyricsFitNotice(lines: List<LyricLine>, modifier: Modifier = Modifier) {
    val notice = fitNoticeOf(lines) ?: return
    Text(
        text = stringResource(notice),
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 18.sp),
        color = Color.White.copy(alpha = 0.65f),
        modifier = modifier.fillMaxWidth().padding(vertical = 8.dp),
    )
}
