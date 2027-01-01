package com.music.bitchord.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.music.bitchord.BuildConfig
import com.music.bitchord.R

/** This app's own source. */
const val GRIFFIN_SOURCE_URL = "https://github.com/Daechil/Griffin"

/** Where Griffin comes from: BitChord, whose GPL-3.0 licence this app carries on. */
const val UPSTREAM_SOURCE_URL = "https://github.com/TeamBitChord/BitChord"

/**
 * KO: Settings › 앱 정보 — this build's version (Griffin's own, the BitChord version
 * it is built on, the build number), its licence, and where its source is.
 */
@Composable
fun AboutGriffinRow(title: String) {
    val context = LocalContext.current
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Info,
        title = title,
        subtitle = stringResource(
            R.string.about_griffin_subtitle,
            BuildConfig.VERSION_NAME,
            BuildConfig.UPSTREAM_VERSION_NAME,
            BuildConfig.KO_BUILD,
        ),
        onClick = { context.openPage(GRIFFIN_SOURCE_URL) },
    )
}

/** KO: the credit the GPL asks for, on a row of its own: what Griffin is built on, and where that source is. */
@Composable
fun UpstreamProjectRow(title: String) {
    val context = LocalContext.current
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Info,
        title = title,
        subtitle = stringResource(R.string.upstream_project_subtitle),
        onClick = { context.openPage(UPSTREAM_SOURCE_URL) },
    )
}

private fun Context.openPage(url: String) {
    runCatching {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
