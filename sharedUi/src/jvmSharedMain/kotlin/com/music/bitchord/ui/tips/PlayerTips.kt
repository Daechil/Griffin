package com.music.bitchord.ui.tips

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.tip_choose_ai
import com.music.bitchord.sharedui.resources.tip_got_it
import com.music.bitchord.sharedui.resources.tip_lyrics_ai
import com.music.bitchord.sharedui.resources.tip_lyrics_ai_title
import com.music.bitchord.sharedui.resources.tip_up_next_similar
import com.music.bitchord.sharedui.resources.tip_up_next_text
import com.music.bitchord.sharedui.resources.tip_up_next_title
import com.music.bitchord.ui.player.AboveAnchor
import com.music.bitchord.ui.player.LyricsHints
import com.music.bitchord.ui.player.PlayerPlatform
import com.music.bitchord.ui.player.PlayerSettings
import org.jetbrains.compose.resources.stringResource

private val Ink = Color(0xFF16161A)

/** A tip that stays until one of its [buttons]: dark on a near-white card, readable over any cover. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerTipCard(title: String, text: String, buttons: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .shadow(6.dp, shape)
            .background(Color.White.copy(alpha = 0.96f), shape)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 2.dp),
    ) {
        Text(title, style = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.W700), color = Ink)
        Text(text, Modifier.padding(top = 2.dp, end = 8.dp), style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp), color = Ink)
        FlowRow(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.End) {
            buttons.forEach { (label, onClick) ->
                Text(
                    text = label,
                    style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.W700),
                    color = Ink,
                    modifier = Modifier
                        .clickable(role = Role.Button, onClick = onClick)
                        .heightIn(min = 48.dp)
                        .wrapContentHeight()
                        .padding(horizontal = 10.dp),
                )
            }
        }
    }
}

/** Over the up-next list: songs move by dragging, and with autoplay on the music goes on after the last. */
@Composable
internal fun UpNextTip(songs: Int, autoplay: Boolean, wanted: Boolean) {
    val closed by PlayerSettings.closedTips.collectAsStateWithLifecycle()
    val due = wanted && songs >= 2 && ScreenTip.UP_NEXT.key !in closed
    if (!rememberTipTurn(ScreenTip.UP_NEXT, due, inPlayer = true)) return
    val drag = stringResource(Res.string.tip_up_next_text)
    PlayerTipCard(
        title = stringResource(Res.string.tip_up_next_title),
        text = if (autoplay) drag + " " + stringResource(Res.string.tip_up_next_similar) else drag,
        buttons = listOf(stringResource(Res.string.tip_got_it) to { PlayerSettings.closeTip(ScreenTip.UP_NEXT.key) }),
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    )
}

/**
 * Over the translate button, for someone who finished the guide without an AI: one word about
 * it, on a visit after every lyrics button has had its hint.
 */
@Composable
internal fun LyricsAiTip(enabled: Boolean) {
    val unset by PlayerSettings.aiUnset.collectAsStateWithLifecycle()
    if (!unset) return
    val closed by PlayerSettings.closedTips.collectAsStateWithLifecycle()
    val seen by PlayerSettings.lyricsHintsSeen.collectAsStateWithLifecycle()
    val karaoke by PlayerSettings.karaokeEnabled.collectAsStateWithLifecycle()
    val due = enabled && !karaoke && ScreenTip.LYRICS_AI.key !in closed && LyricsHints.allSeen(seen)
    if (!rememberTipTurn(ScreenTip.LYRICS_AI, due, inPlayer = true)) return
    val close = { PlayerSettings.closeTip(ScreenTip.LYRICS_AI.key) }
    Popup(popupPositionProvider = AboveAnchor) {
        PlayerTipCard(
            title = stringResource(Res.string.tip_lyrics_ai_title),
            text = stringResource(Res.string.tip_lyrics_ai),
            buttons = listOf(
                stringResource(Res.string.tip_got_it) to close,
                stringResource(Res.string.tip_choose_ai) to {
                    close()
                    PlayerPlatform.host.openAiChooser()
                },
            ),
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp, top = 4.dp).widthIn(max = 280.dp),
        )
    }
}
