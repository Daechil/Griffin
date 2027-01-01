package com.music.bitchord.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.music.bitchord.BuildConfig
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.screens.RowDivider
import com.music.bitchord.ui.screens.SettingsFocus
import com.music.bitchord.ui.screens.SettingsGroup
import com.music.bitchord.ui.screens.SettingsRow
import com.music.bitchord.ui.tips.ScreenTips
import kotlinx.coroutines.launch

/** One subject on the help page: a few lines, and the way to the place they are about. */
internal class HelpTopic(
    val icon: ImageVector,
    @param:StringRes val title: Int,
    val lines: List<Int>,
    val shortcut: GuideShortcut,
    val focus: SettingsFocus? = null,
    /** The AIs whose "how to get a key" is offered here. */
    val keyGuides: List<AiProviderId> = emptyList(),
)

internal val helpTopics = listOf(
    HelpTopic(
        SfIcons.Translate, R.string.help_lyrics_title,
        listOf(R.string.help_lyrics_1, R.string.help_lyrics_2, R.string.help_lyrics_3, R.string.help_lyrics_4),
        GuideShortcut.LYRICS_SETTINGS,
    ),
    HelpTopic(
        SfIcons.AutoAwesome, R.string.help_ai_title,
        listOf(R.string.help_ai_1, R.string.help_ai_2, R.string.help_ai_3, R.string.help_ai_4),
        GuideShortcut.CLAUDE_SETTINGS,
        keyGuides = listOf(AiProviderId.GEMINI, AiProviderId.CLAUDE),
    ),
    HelpTopic(
        SfIcons.GraphicEq, R.string.help_sound_title,
        listOf(R.string.help_sound_1, R.string.help_sound_2, R.string.help_sound_3, R.string.help_sound_4),
        GuideShortcut.SOURCES,
    ),
    HelpTopic(
        SfIcons.LibraryMusic, R.string.help_music_title,
        listOf(R.string.help_music_1, R.string.help_music_2, R.string.help_music_3),
        GuideShortcut.SPOTIFY,
    ),
    HelpTopic(
        SfIcons.Groups, R.string.help_together_title,
        listOf(R.string.help_together_1, R.string.help_together_2, R.string.help_together_3),
        GuideShortcut.LISTEN_TOGETHER,
    ),
    HelpTopic(
        SfIcons.Phone, R.string.help_outside_title,
        listOf(R.string.help_outside_1, R.string.help_outside_2, R.string.help_outside_3, R.string.help_outside_4),
        GuideShortcut.LYRICS_SETTINGS,
        SettingsFocus.FLOATING_LYRICS,
    ),
)

/** KO: Settings › 도움말과 안내: the guide and the tips again, what is set up, and a card per subject. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HelpPage(signedIn: Boolean, onShortcut: (GuideShortcut, SettingsFocus?) -> Unit) {
    val scope = rememberCoroutineScope()
    var keyGuide by remember { mutableStateOf<AiProviderId?>(null) }
    val tipsDone = stringResource(R.string.help_tips_again_done)
    val newsFailed = stringResource(R.string.help_whats_new_failed)
    SettingsGroup(topSpacing = 0.dp) {
        SettingsRow(icon = SfIcons.MusicNote, title = stringResource(R.string.help_guide_again), onClick = WelcomeGuide::openFresh)
        RowDivider()
        SettingsRow(
            icon = SfIcons.SmartButton,
            title = stringResource(R.string.help_tips_again),
            onClick = {
                AppSettings.showTipsAgain(AppSettings.claudeApiKey.value.isNotBlank() || AppSettings.geminiApiKey.value.isNotBlank())
                ScreenTips.startOver()
                KoNotice.show(tipsDone)
            },
        )
        RowDivider()
        Fold(SfIcons.Check, stringResource(R.string.guide_check_title)) { SetupChecklist(signedIn, onShortcut) }
    }
    SettingsGroup(header = stringResource(R.string.help_topics)) {
        helpTopics.forEachIndexed { index, topic ->
            if (index > 0) RowDivider()
            Fold(topic.icon, stringResource(topic.title)) {
                Column(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    topic.lines.forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            GuideBullet()
                            Text(
                                text = stringResource(line),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GuidePillButton(stringResource(R.string.guide_go), trailingIcon = SfIcons.ChevronRight) {
                            onShortcut(topic.shortcut, topic.focus)
                        }
                        topic.keyGuides.forEach { ai ->
                            val label = if (ai == AiProviderId.GEMINI) R.string.help_gemini_key else R.string.help_claude_key
                            GuidePillButton(stringResource(label)) { keyGuide = ai }
                        }
                    }
                }
            }
        }
    }
    var loading by remember { mutableStateOf(false) }
    SettingsGroup {
        SettingsRow(
            icon = SfIcons.Upgrade,
            title = stringResource(R.string.help_whats_new),
            enabled = !loading,
            onClick = {
                loading = true
                scope.launch {
                    if (!WhatsNew.openAgain()) KoNotice.show(newsFailed)
                    loading = false
                }
            },
        )
        if (BuildConfig.DEBUG) {
            RowDivider()
            SettingsRow(
                icon = SfIcons.DeleteSweep,
                title = stringResource(R.string.help_debug_reset),
                subtitle = stringResource(R.string.help_debug_reset_detail),
                onClick = {
                    AppSettings.restartGuide()
                    ScreenTips.startOver()
                },
            )
        }
    }
    keyGuide?.let { KeyGuideWindow(it, onDismiss = { keyGuide = null }) }
}

/** A row that unfolds in place, and is still unfolded on coming back from a shortcut. */
@Composable
private fun Fold(icon: ImageVector, title: String, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (open) R.string.guide_expanded else R.string.guide_collapsed)
    Column {
        SettingsRow(
            icon = icon,
            title = title,
            trailing = { Box(Modifier.semantics { contentDescription = state }) { GuideExpandArrow(open) } },
            onClick = { open = !open },
        )
        if (open) content()
    }
}
