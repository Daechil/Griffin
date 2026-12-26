package com.music.bitchord.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp


/** Settings' "waveform seek bar" switch: its own composable, so Settings' long body gains a call rather than the row. */
@androidx.compose.runtime.Composable
fun WaveformSeekBarRow(title: String) {
    val on by com.music.bitchord.data.settings.AppSettings.waveformSeekBar.collectAsStateWithLifecycle()
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.AutoAwesome,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.waveform_seek_bar_subtitle),
        trailing = {
            IosSwitch(checked = on, onCheckedChange = com.music.bitchord.data.settings.AppSettings::setWaveformSeekBar)
        },
        onClick = { com.music.bitchord.data.settings.AppSettings.setWaveformSeekBar(!on) },
    )
}

/** "Also songs I've heard": waveforms worked out from the cache. Greyed out while the waveform is off. */
@androidx.compose.runtime.Composable
fun WaveformPlayedRow(title: String) {
    val waveform by com.music.bitchord.data.settings.AppSettings.waveformSeekBar.collectAsStateWithLifecycle()
    val on by com.music.bitchord.data.settings.AppSettings.waveformPlayed.collectAsStateWithLifecycle()
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.AutoAwesome,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.waveform_played_subtitle),
        enabled = waveform,
        trailing = {
            IosSwitch(
                checked = on && waveform,
                onCheckedChange = if (waveform) com.music.bitchord.data.settings.AppSettings::setWaveformPlayed else null,
            )
        },
        onClick = { com.music.bitchord.data.settings.AppSettings.setWaveformPlayed(!on) },
    )
}

/**
 * Settings' "Live Update" switch for translating ahead (Android 16+). When it
 * is on but the system has Live Updates off for this app, it says so, and a
 * tap opens the page where they are turned on.
 */
@androidx.annotation.RequiresApi(36)
@androidx.compose.runtime.Composable
fun AheadLiveUpdatesRow(title: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val on by com.music.bitchord.data.settings.AppSettings.aheadLiveUpdates.collectAsStateWithLifecycle()
    // Asked again each time the screen comes back: the listener may have just
    // changed it on the system's page.
    var resumed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        resumed++
        onPauseOrDispose { }
    }
    val allowed = androidx.compose.runtime.remember(resumed) {
        runCatching {
            context.getSystemService(android.app.NotificationManager::class.java).canPostPromotedNotifications()
        }.getOrDefault(true)
    }
    val openSystemPage = {
        runCatching {
            context.startActivity(
                android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        Unit
    }
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.AutoAwesome,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(
            if (on && !allowed) com.music.bitchord.R.string.ahead_live_updates_blocked else com.music.bitchord.R.string.ahead_live_updates_subtitle,
        ),
        trailing = {
            IosSwitch(checked = on, onCheckedChange = com.music.bitchord.data.settings.AppSettings::setAheadLiveUpdates)
        },
        onClick = {
            if (on && !allowed) openSystemPage() else com.music.bitchord.data.settings.AppSettings.setAheadLiveUpdates(!on)
        },
    )
}

/**
 * "Check again", shown while Claude refuses the key: forgets the refusal, so
 * the next translation tries the key again — after a top-up, say. Sends
 * nothing itself.
 */
@androidx.compose.runtime.Composable
fun ClaudeKeyRecheckRow(title: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.AutoAwesome,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.claude_key_recheck_subtitle),
        onClick = {
            com.music.bitchord.data.lyrics.LyricsTranslation.clearClaudeKeyRejection()
            ClaudeKeyCheck.forget(context)
            android.widget.Toast.makeText(
                context,
                context.getString(com.music.bitchord.R.string.claude_key_recheck_done),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        },
    )
}

/** Clears Gemini's independent rejection flag without touching Claude's key state. */
@androidx.compose.runtime.Composable
fun GeminiKeyRecheckRow(title: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.AutoAwesome,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.gemini_key_recheck_subtitle),
        onClick = {
            com.music.bitchord.data.lyrics.GeminiClient.clearKeyRejection()
            ClaudeKeyCheck.forgetGemini(context)
            android.widget.Toast.makeText(
                context,
                context.getString(com.music.bitchord.R.string.gemini_key_recheck_done),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        },
    )
}

/** Single-choice AI provider picker (Claude / Gemini); switching keeps both saved API keys intact. */
@androidx.compose.runtime.Composable
fun AiProviderSelectorRow(title: String) {
    val provider by com.music.bitchord.data.settings.AppSettings.aiProvider.collectAsStateWithLifecycle()
    val providers = listOf(
        com.music.bitchord.data.lyrics.AiProviderId.CLAUDE,
        com.music.bitchord.data.lyrics.AiProviderId.GEMINI,
    )
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.AutoAwesome,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.ai_provider_subtitle),
    )
    com.music.bitchord.ui.screens.SegmentedControl(
        options = providers.map { it.displayName },
        selectedIndex = providers.indexOf(provider).coerceAtLeast(0),
        onSelect = { idx -> com.music.bitchord.data.settings.AppSettings.setAiProvider(providers[idx]) },
        modifier = androidx.compose.ui.Modifier.padding(
            start = com.music.bitchord.ui.screens.TEXT_INSET,
            end = com.music.bitchord.ui.screens.ROW_INSET,
            bottom = 14.dp,
        ),
    )
}

/** Gemini free-tier switch: ON shows $0 + PT-day requests, OFF shows paid-only USD estimate + PT-day requests. */
@androidx.compose.runtime.Composable
fun GeminiFreeTierRow(title: String) {
    val freeTier by com.music.bitchord.data.settings.AppSettings.geminiFreeTier.collectAsStateWithLifecycle()
    val todayReqs by com.music.bitchord.data.settings.AppSettings.geminiTodayRequests.collectAsStateWithLifecycle()
    val paidUsage by com.music.bitchord.data.settings.AppSettings.geminiPaidUsage.collectAsStateWithLifecycle()
    var quotaDayTick by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(com.music.bitchord.data.settings.AppSettings.millisUntilNextGeminiQuotaReset())
            quotaDayTick++
        }
    }
    val countToday = androidx.compose.runtime.remember(todayReqs, quotaDayTick) {
        com.music.bitchord.data.settings.AppSettings.geminiRequestsToday()
    }
    val format = koFormat()
    val context = androidx.compose.ui.platform.LocalContext.current
    val setFreeTier = { on: Boolean ->
        val before = com.music.bitchord.data.settings.AppSettings.geminiModel.value
        com.music.bitchord.data.settings.AppSettings.setGeminiFreeTier(on)
        if (com.music.bitchord.data.settings.AppSettings.geminiModel.value != before) {
            KoNotice.show(context.getString(com.music.bitchord.R.string.gemini_free_tier_model_switched))
        }
    }
    val subtitle = if (freeTier) {
        androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.gemini_free_tier_subtitle_on, countToday)
    } else {
        // Trigger recomposition when paid usage changes.
        val usd = androidx.compose.runtime.remember(paidUsage, freeTier) {
            com.music.bitchord.data.settings.AppSettings.geminiEstimatedUsdThisMonth()
        }
        androidx.compose.ui.res.stringResource(
            com.music.bitchord.R.string.gemini_free_tier_subtitle_off,
            format.money(usd),
            countToday,
        )
    }
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Tune,
        title = title,
        subtitle = subtitle,
        trailing = {
            IosSwitch(
                checked = freeTier,
                onCheckedChange = setFreeTier,
            )
        },
        onClick = { setFreeTier(!freeTier) },
    )
}

/** Gemini monthly usage row in Settings, refreshed at Pacific Time midnight and on paid usage updates. */
@androidx.compose.runtime.Composable
fun GeminiUsageSettingsRow(title: String, onClick: () -> Unit) {
    val freeTier by com.music.bitchord.data.settings.AppSettings.geminiFreeTier.collectAsStateWithLifecycle()
    val todayReqs by com.music.bitchord.data.settings.AppSettings.geminiTodayRequests.collectAsStateWithLifecycle()
    val paidUsage by com.music.bitchord.data.settings.AppSettings.geminiPaidUsage.collectAsStateWithLifecycle()
    var quotaDayTick by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(com.music.bitchord.data.settings.AppSettings.millisUntilNextGeminiQuotaReset())
            quotaDayTick++
        }
    }
    val todayCount = androidx.compose.runtime.remember(todayReqs, quotaDayTick) {
        com.music.bitchord.data.settings.AppSettings.geminiRequestsToday()
    }
    val geminiUsd = androidx.compose.runtime.remember(paidUsage, freeTier) {
        com.music.bitchord.data.settings.AppSettings.geminiEstimatedUsdThisMonth()
    }
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.BarChart,
        title = title,
        subtitle = if (freeTier) {
            androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.gemini_usage_free_subtitle, todayCount)
        } else {
            androidx.compose.ui.res.stringResource(
                com.music.bitchord.R.string.gemini_usage_paid_subtitle,
                com.music.bitchord.ui.screens.compactTokens(paidUsage.inputTokens),
                com.music.bitchord.ui.screens.compactTokens(paidUsage.outputTokens),
                koFormat().money(geminiUsd),
                todayCount,
            )
        },
        trailing = { com.music.bitchord.ui.screens.Chevron() },
        onClick = onClick,
    )
}

/** The size of the translation and pronunciation lines under each lyric: small, normal, large. */
@androidx.compose.runtime.Composable
fun LyricsSubSizeRow(title: String) {
    val size by com.music.bitchord.data.settings.AppSettings.lyricsSubLineSize.collectAsStateWithLifecycle()
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Language,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.lyrics_sub_size_subtitle),
    )
    com.music.bitchord.ui.screens.SegmentedControl(
        options = listOf(
            androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.lyrics_sub_size_small),
            androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.lyrics_sub_size_normal),
            androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.lyrics_sub_size_large),
        ),
        selectedIndex = size.coerceIn(0, 2),
        onSelect = com.music.bitchord.data.settings.AppSettings::setLyricsSubLineSize,
        modifier = androidx.compose.ui.Modifier.padding(
            start = com.music.bitchord.ui.screens.TEXT_INSET,
            end = com.music.bitchord.ui.screens.ROW_INSET,
            bottom = 14.dp,
        ),
    )
}

/**
 * How much of Android's 25 MB Auto Backup this app's data takes, worked out
 * when the row is shown. Past the limit Android backs up nothing for the app.
 */
@androidx.compose.runtime.Composable
fun AutoBackupSizeRow(title: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val bytes by androidx.compose.runtime.produceState<Long?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.music.bitchord.data.BackupBudget.estimate(context)
        }
    }
    val size = bytes
    val megabytes = size?.let { String.format(java.util.Locale.ROOT, "%.1f MB", it / (1024.0 * 1024.0)) }
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.FileUpload,
        title = title,
        subtitle = when {
            megabytes == null -> androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.auto_backup_size_counting)
            size >= com.music.bitchord.data.BackupBudget.LIMIT_BYTES * 9 / 10 ->
                androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.auto_backup_size_near, megabytes)
            else -> androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.auto_backup_size_subtitle, megabytes)
        },
    )
}

internal fun songBackgroundGeminiDetailRes(geminiModel: String, geminiFreeTier: Boolean): Int = when {
    !com.music.bitchord.data.lyrics.GeminiClient.supportsGoogleSearch(geminiModel, geminiFreeTier) ->
        com.music.bitchord.R.string.song_background_gemini_free35_unavailable
    geminiFreeTier -> com.music.bitchord.R.string.song_background_cost_gemini_free
    else -> com.music.bitchord.R.string.song_background_cost_gemini_paid
}

/**
 * "Song background": each song looked up on the web once, for its
 * translation and explanation; and, under it while it is on, whether to try
 * the whole web when the wikis have nothing. Shows how many are kept.
 */
@androidx.compose.runtime.Composable
fun SongBackgroundRows(title: String) {
    val provider by com.music.bitchord.data.settings.AppSettings.aiProvider.collectAsStateWithLifecycle()
    val geminiModel by com.music.bitchord.data.settings.AppSettings.geminiModel.collectAsStateWithLifecycle()
    val geminiFreeTier by com.music.bitchord.data.settings.AppSettings.geminiFreeTier.collectAsStateWithLifecycle()
    val on by com.music.bitchord.data.settings.AppSettings.songBackground.collectAsStateWithLifecycle()
    val widen by com.music.bitchord.data.settings.AppSettings.songBackgroundWiden.collectAsStateWithLifecycle()
    val sonnet by com.music.bitchord.data.settings.AppSettings.songBackgroundSonnet.collectAsStateWithLifecycle()
    val stored = androidx.compose.runtime.produceState(0, on) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.music.bitchord.data.lyrics.SongBackgrounds.storedCount().first
        }
    }.value
    val isGemini = provider == com.music.bitchord.data.lyrics.AiProviderId.GEMINI
    val searchUnavailable = isGemini && !com.music.bitchord.data.lyrics.GeminiClient.supportsGoogleSearch(geminiModel, geminiFreeTier)
    val cost = if (isGemini) {
        androidx.compose.ui.res.stringResource(songBackgroundGeminiDetailRes(geminiModel, geminiFreeTier))
    } else {
        androidx.compose.ui.res.stringResource(
            com.music.bitchord.R.string.song_background_cost,
            androidx.compose.ui.res.stringResource(if (sonnet) com.music.bitchord.R.string.song_background_cost_sonnet else com.music.bitchord.R.string.song_background_cost_haiku),
            if (sonnet) "Sonnet" else "Haiku",
        )
    }
    val storedSuffix = if (stored > 0) {
        (if (searchUnavailable) "\n" else " · ") +
            androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.song_background_stored, stored)
    } else {
        ""
    }
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Language,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.song_background_subtitle) + "\n" + cost + storedSuffix,
        trailing = {
            IosSwitch(checked = on, onCheckedChange = com.music.bitchord.data.settings.AppSettings::setSongBackground)
        },
        onClick = { com.music.bitchord.data.settings.AppSettings.setSongBackground(!on) },
    )
    if (on && !isGemini) {
        com.music.bitchord.ui.screens.SettingsSubRow(
            title = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.song_background_widen),
            subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.song_background_widen_subtitle),
            checked = widen,
            onCheckedChange = com.music.bitchord.data.settings.AppSettings::setSongBackgroundWiden,
            aligned = true,
        )
        com.music.bitchord.ui.screens.SettingsSubRow(
            title = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.song_background_sonnet),
            subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.song_background_sonnet_subtitle),
            checked = sonnet,
            onCheckedChange = com.music.bitchord.data.settings.AppSettings::setSongBackgroundSonnet,
            aligned = true,
        )
    }
}

/** Settings' "tidy radio songs automatically": a switch with its cost; see [com.music.bitchord.playback.QueueAutoTidy]. */
@androidx.compose.runtime.Composable
fun QueueTidyAutoRow(title: String) {
    val on by com.music.bitchord.data.settings.AppSettings.queueTidyAuto.collectAsStateWithLifecycle()
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Radio,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.queue_tidy_auto_subtitle),
        trailing = {
            IosSwitch(checked = on, onCheckedChange = com.music.bitchord.data.settings.AppSettings::setQueueTidyAuto)
        },
        onClick = { com.music.bitchord.data.settings.AppSettings.setQueueTidyAuto(!on) },
    )
}

/**
 * Settings' "fewer songs heard lately": how far back radio and AutoPlay hold
 * heard songs back, and whether they go last or out; see
 * [com.music.bitchord.playback.RecentRadio].
 */
@androidx.compose.runtime.Composable
fun RadioFreshRows(title: String) {
    val days by com.music.bitchord.data.settings.AppSettings.radioFreshDays.collectAsStateWithLifecycle()
    val drop by com.music.bitchord.data.settings.AppSettings.radioFreshDrop.collectAsStateWithLifecycle()
    val choices = com.music.bitchord.data.settings.AppSettings.RADIO_FRESH_DAY_CHOICES
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Radio,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.radio_fresh_subtitle),
    )
    com.music.bitchord.ui.screens.SegmentedControl(
        options = choices.map { day ->
            if (day == 0) {
                androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.radio_fresh_off)
            } else {
                androidx.compose.ui.res.pluralStringResource(com.music.bitchord.R.plurals.radio_fresh_days, day, day)
            }
        },
        selectedIndex = choices.indexOf(days).coerceAtLeast(0),
        onSelect = { index -> com.music.bitchord.data.settings.AppSettings.setRadioFreshDays(choices[index]) },
        modifier = androidx.compose.ui.Modifier.padding(
            start = com.music.bitchord.ui.screens.TEXT_INSET,
            end = com.music.bitchord.ui.screens.ROW_INSET,
            bottom = 14.dp,
        ),
    )
    if (days > 0) {
        com.music.bitchord.ui.screens.SettingsSubRow(
            title = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.radio_fresh_drop),
            subtitle = androidx.compose.ui.res.stringResource(
                if (drop) com.music.bitchord.R.string.radio_fresh_drop_on else com.music.bitchord.R.string.radio_fresh_drop_off,
            ),
            checked = drop,
            onCheckedChange = com.music.bitchord.data.settings.AppSettings::setRadioFreshDrop,
            aligned = true,
        )
    }
}

/**
 * Settings' "lyrics over Bluetooth": the playing line in the title's place on
 * a car's or speaker's display, and what it shows; see
 * [com.music.bitchord.playback.BluetoothLyrics].
 */
@androidx.compose.runtime.Composable
fun BluetoothLyricsRows(title: String) {
    val on by com.music.bitchord.data.settings.AppSettings.bluetoothLyrics.collectAsStateWithLifecycle()
    val show by com.music.bitchord.data.settings.AppSettings.bluetoothLyricsShow.collectAsStateWithLifecycle()
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.Bluetooth,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.bluetooth_lyrics_subtitle),
        trailing = {
            IosSwitch(checked = on, onCheckedChange = com.music.bitchord.data.settings.AppSettings::setBluetoothLyrics)
        },
        onClick = { com.music.bitchord.data.settings.AppSettings.setBluetoothLyrics(!on) },
    )
    if (on) {
        val earphones by com.music.bitchord.data.settings.AppSettings.bluetoothLyricsEarphones.collectAsStateWithLifecycle()
        com.music.bitchord.ui.screens.SettingsSubRow(
            title = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.bluetooth_lyrics_earphones),
            subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.bluetooth_lyrics_earphones_subtitle),
            checked = earphones,
            onCheckedChange = com.music.bitchord.data.settings.AppSettings::setBluetoothLyricsEarphones,
            aligned = true,
        )
        com.music.bitchord.ui.screens.SegmentedControl(
            options = listOf(
                androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.bluetooth_lyrics_original),
                androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.bluetooth_lyrics_translation),
                androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.bluetooth_lyrics_either),
            ),
            selectedIndex = show.coerceIn(0, 2),
            onSelect = com.music.bitchord.data.settings.AppSettings::setBluetoothLyricsShow,
            modifier = androidx.compose.ui.Modifier.padding(
                start = com.music.bitchord.ui.screens.TEXT_INSET,
                end = com.music.bitchord.ui.screens.ROW_INSET,
                bottom = 6.dp,
            ),
        )
        androidx.compose.material3.Text(
            text = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.bluetooth_lyrics_note),
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = androidx.compose.ui.Modifier.padding(
                start = com.music.bitchord.ui.screens.TEXT_INSET,
                end = com.music.bitchord.ui.screens.ROW_INSET,
                bottom = 14.dp,
            ),
        )
    }
}

/** Settings' "find Spotify songs with Claude"; see [com.music.bitchord.data.spotify.SpotifyClaudeMatch]. */
@androidx.compose.runtime.Composable
fun SpotifyClaudeMatchRow(title: String) {
    val on by com.music.bitchord.data.settings.AppSettings.spotifyClaudeMatch.collectAsStateWithLifecycle()
    com.music.bitchord.ui.screens.SettingsRow(
        icon = com.music.bitchord.ui.icons.SfIcons.PlaylistPlay,
        title = title,
        subtitle = androidx.compose.ui.res.stringResource(com.music.bitchord.R.string.spotify_claude_match_subtitle),
        trailing = {
            IosSwitch(checked = on, onCheckedChange = com.music.bitchord.data.settings.AppSettings::setSpotifyClaudeMatch)
        },
        onClick = { com.music.bitchord.data.settings.AppSettings.setSpotifyClaudeMatch(!on) },
    )
}

