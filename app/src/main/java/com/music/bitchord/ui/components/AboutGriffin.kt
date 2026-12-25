package com.music.bitchord.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.music.bitchord.BuildConfig
import com.music.bitchord.R

/** Where Griffin comes from: BitChord, whose GPL-3.0 licence this app carries on. */
const val UPSTREAM_SOURCE_URL = "https://github.com/TeamBitChord/BitChord"

/**
 * KO: Settings › 기타 › 그리핀 정보 — this build's version (Griffin's own, the BitChord version
 * it is built on, the build number), and the credit the GPL
 * asks for: what Griffin is built on, under which licence, and where its source is.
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
        onClick = {
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(UPSTREAM_SOURCE_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        },
    )
}
