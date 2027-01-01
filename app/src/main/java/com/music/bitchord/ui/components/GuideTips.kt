package com.music.bitchord.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.CrashRecord
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.GuideState
import com.music.bitchord.data.sources.LosslessAutoVerify
import com.music.bitchord.playback.PlaybackTrouble
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.tips.ScreenTip
import com.music.bitchord.ui.tips.ScreenTips
import com.music.bitchord.ui.tips.rememberTipTurn

/** KO: [tip] on its own screen, once: while [wanted] holds, until "Got it", and only in its turn (see [ScreenTips]). */
@Composable
internal fun GuideTipBanner(tip: ScreenTip, title: String, body: String, modifier: Modifier = Modifier, wanted: Boolean = true) {
    val dismissed by AppSettings.dismissedGuideTips.collectAsStateWithLifecycle()
    if (!rememberTipTurn(tip, wanted && tip.key !in dismissed)) return
    GuideTipCard(title, body, stringResource(R.string.guide_tip_dismiss), onButton = { AppSettings.dismissGuideTip(tip.key) }, modifier)
}

@Composable
internal fun GuideTipCard(title: String, body: String, button: String, onButton: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = SfIcons.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.W700),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 4.dp, end = 12.dp),
            )
            TextButton(onClick = onButton, modifier = Modifier.align(Alignment.End)) { Text(button) }
        }
    }
}

/** Hosted from [KoHealthAlerts]: tips stay hidden while the guide or anything more pressing is up. */
@Composable
internal fun ScreenTipsGate(suspended: Boolean) {
    val onboarded by AppSettings.onboardingComplete.collectAsStateWithLifecycle()
    val guide by AppSettings.welcomeGuideState.collectAsStateWithLifecycle()
    val guideOpen by WelcomeGuide.open.collectAsStateWithLifecycle()
    val guideReturn by WelcomeGuide.pendingReturn.collectAsStateWithLifecycle()
    val updateOpen by KoAlerts.openUpdate.collectAsStateWithLifecycle()
    val update by AppUpdateChecker.available.collectAsStateWithLifecycle()
    val moving by LegacyAppMigration.visible.collectAsStateWithLifecycle()
    val whatsNew by WhatsNew.open.collectAsStateWithLifecycle()
    val verifying by LosslessAutoVerify.dialogVisible.collectAsStateWithLifecycle()
    val stopped by PlaybackTrouble.stopped.collectAsStateWithLifecycle()
    val crashed by CrashRecord.pending.collectAsStateWithLifecycle()
    val choosingAi by KoAlerts.aiChooser.collectAsStateWithLifecycle()
    val blocked = suspended || !onboarded || guide != GuideState.DONE || guideOpen || guideReturn != null ||
        (updateOpen && update != null) || moving || whatsNew != null || verifying.isNotEmpty() ||
        stopped != null || crashed != null || choosingAi
    SideEffect { ScreenTips.blocked = blocked }
}
