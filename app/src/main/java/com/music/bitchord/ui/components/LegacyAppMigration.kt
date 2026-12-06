package com.music.bitchord.ui.components

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import dev.chrisbanes.haze.HazeState

/**
 * KO: one-time notice shown on `com.griffin.music` (and dev) when the previous
 * package (`com.music.bitchord.ko`) is still installed, guiding the user to
 * move their backup over and uninstall the old app afterwards.
 *
 * Hosted from [KoHealthAlerts] so BitChordApp in MainActivity.kt gains nothing.
 */
object LegacyAppMigration {

    const val LEGACY_PACKAGE = "com.music.bitchord.ko"

    fun isOldAppInstalled(context: Context): Boolean {
        if (context.packageName == LEGACY_PACKAGE) return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(LEGACY_PACKAGE, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(LEGACY_PACKAGE, 0)
            }
        }.isSuccess
    }

    fun openOldApp(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(LEGACY_PACKAGE) ?: return false
        return runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    /**
     * Shown on a fresh install right away (over onboarding) so migrating users know to
     * export/import their backup first, and also after onboarding once the welcome guide
     * is out of the way so two full-screen windows never stack.
     */
    internal fun shouldShow(
        ownPackage: String,
        oldInstalled: Boolean,
        dismissed: Boolean,
        onboarded: Boolean,
        guideState: Int,
        guideOpen: Boolean = false,
    ): Boolean = ownPackage != LEGACY_PACKAGE &&
        oldInstalled &&
        !dismissed &&
        !guideOpen &&
        !(onboarded && guideState == WelcomeGuide.PENDING)

    @Composable
    fun Host(hazeState: HazeState) {
        val context = LocalContext.current
        val onboarded by AppSettings.onboardingComplete.collectAsStateWithLifecycle()
        val guide by AppSettings.welcomeGuideState.collectAsStateWithLifecycle()
        val guideOpen by WelcomeGuide.open.collectAsStateWithLifecycle()
        val dismissed by AppSettings.legacyMigrationDismissed.collectAsStateWithLifecycle()
        var oldInstalled by remember { mutableStateOf(false) }

        LaunchedEffect(dismissed) {
            if (!dismissed) {
                oldInstalled = isOldAppInstalled(context)
            }
        }

        if (!shouldShow(context.packageName, oldInstalled, dismissed, onboarded, guide, guideOpen)) return

        val dismiss = { AppSettings.setLegacyMigrationDismissed(true) }
        Dialog(
            onDismissRequest = dismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect { window?.setDimAmount(0f) }
            AlertScaffold(hazeState = hazeState, onDismiss = dismiss, frosted = false) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 19.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.legacy_migration_title),
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.W600),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.legacy_migration_body),
                        modifier = Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                }
                AlertRule()
                AlertAction(
                    label = stringResource(R.string.legacy_migration_open_old),
                    emphasised = false,
                    onClick = { openOldApp(context) },
                )
                AlertRule()
                AlertAction(
                    label = stringResource(R.string.close),
                    emphasised = true,
                    onClick = dismiss,
                )
            }
        }
    }
}
