package com.music.bitchord.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.BuildConfig
import com.music.bitchord.R
import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.settings.AppSettings
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * KO: what this build brought, shown once after updating to it — the same
 * release notes the update window showed, a page per section — with "don't
 * show again". A fresh install is not an update and shows nothing.
 */
object WhatsNew {

    /** [asked] from the help page rather than brought by an update. */
    internal class Window(val notes: String, val asked: Boolean)

    /** What the window shows now; null while it is closed. */
    internal val open = MutableStateFlow<Window?>(null)

    /** This build's notes, whether or not they were shown before; false when they could not be read. */
    internal suspend fun openAgain(): Boolean {
        val notes = AppUpdateChecker.notesFor(BuildConfig.VERSION_NAME) ?: return false
        open.value = Window(notes, asked = true)
        return true
    }

    /** The notes to show for this build, or null: shown already, switched off, a fresh install, or unreachable. */
    suspend fun pending(context: Context): String? {
        val version = BuildConfig.VERSION_NAME
        if (AppSettings.whatsNewNever.value || AppSettings.whatsNewSeen.value == version) return null
        if (AppSettings.whatsNewSeen.value.isEmpty() && freshInstall(context)) {
            AppSettings.setWhatsNewSeen(version)
            return null
        }
        // Every release since the one last shown here, so a skipped beta is not lost.
        // Unreachable now: tried again on the next launch.
        val includeBeta = AppSettings.betaUpdates.value || com.music.bitchord.data.AppUpdateChecker.isBeta(version)
        return AppUpdateChecker.notesSince(AppSettings.whatsNewSeen.value, version, includeBeta)
    }

    private fun freshInstall(context: Context): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.firstInstallTime == info.lastUpdateTime
    }.getOrDefault(false)
}

/** Hosted from [KoHealthAlerts]: once onboarding is done, the window if this build has one to show. */
@Composable
internal fun WhatsNewAlerts(hazeState: HazeState) {
    val context = LocalContext.current
    val onboarded by AppSettings.onboardingComplete.collectAsStateWithLifecycle()
    // KO: and after the first-use guide, which a new install sees first; the two never stack.
    val guide by AppSettings.welcomeGuideState.collectAsStateWithLifecycle()
    val migrationVisible by LegacyAppMigration.visible.collectAsStateWithLifecycle()
    LaunchedEffect(onboarded, guide, migrationVisible) {
        if (onboarded && guide == WelcomeGuide.DONE && !migrationVisible) {
            WhatsNew.pending(context)?.let { WhatsNew.open.value = WhatsNew.Window(it, asked = false) }
        }
    }
    val window by WhatsNew.open.collectAsStateWithLifecycle()
    val shown = window ?: return
    var never by remember { mutableStateOf(false) }
    val close = {
        AppSettings.setWhatsNewSeen(BuildConfig.VERSION_NAME)
        if (never) AppSettings.setWhatsNewNever(true)
        WhatsNew.open.value = null
    }
    // KO: the whole screen, not an alert: a release's notes run long, and an alert showed a few lines.
    UpdateNewsWindow(
        title = stringResource(R.string.whats_new_title),
        subtitle = if (shown.asked) null else stringResource(R.string.whats_new_updated_to, BuildConfig.VERSION_NAME),
        notes = shown.notes,
        onClose = close,
    ) {
        if (!shown.asked) {
            AheadOptionRow(
                label = stringResource(R.string.whats_new_never),
                detail = stringResource(R.string.whats_new_never_detail),
                checked = never,
                checkbox = true,
                onClick = { never = !never },
            )
        }
        AlertAction(label = stringResource(R.string.whats_new_ok), emphasised = true, onClick = close)
    }
}

/** Settings' "what's new after an update" switch: on unless "don't show again" was ticked. */
@Composable
fun WhatsNewRow(title: String) {
    val never by AppSettings.whatsNewNever.collectAsStateWithLifecycle()
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Upgrade,
        title = title,
        subtitle = stringResource(R.string.whats_new_row_subtitle),
        trailing = { IosSwitch(checked = !never, onCheckedChange = { on -> AppSettings.setWhatsNewNever(!on) }) },
        onClick = { AppSettings.setWhatsNewNever(!never) },
    )
}
