package com.music.bitchord.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * What to call an output on screen.
 *
 * Bluetooth and USB devices carry their own name and keep it. The phone's own
 * speaker and a pair of wired headphones do not — `productName` gives the
 * *phone's* model for both, which is why the caption used to read "SM-S911B"
 * — so those get a label from here instead.
 */
@Composable
internal fun outputLabel(device: AudioOutputDevice, accountName: String?): String {
    val firstName = accountName?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.takeIf { it.isNotBlank() }
    return when {
        device.name.isNotBlank() -> device.name
        device.kind == AudioOutputKind.WIRED -> stringResource(Res.string.wired_headphones)
        device.kind == AudioOutputKind.USB -> stringResource(Res.string.usb_audio)
        device.kind == AudioOutputKind.HDMI -> stringResource(Res.string.hdmi_output)
        firstName != null -> stringResource(Res.string.personal_phone, firstName)
        else -> stringResource(Res.string.this_phone)
    }
}

internal const val DEFAULT_CAST_OUTPUT_NAME = "Cast"

/** Shared output-source priority so glyph and caption always point at the same target. */
internal enum class ActiveOutputSource {
    CAST,
    WATCH,
    CONNECT,
    LOCAL,
}

/** Whether Cast currently owns playback, decoupled from whether its name is blank. */
internal fun isCastOutputConnected(cast: CastUi): Boolean = cast.connectedName != null

/** Connected Cast display name, defaulting to [defaultName] ("Cast") when blank, or null if not casting. */
internal fun castOutputDisplayName(
    cast: CastUi,
    defaultName: String = DEFAULT_CAST_OUTPUT_NAME,
): String? {
    if (!isCastOutputConnected(cast)) return null
    return cast.connectedName?.trim()?.takeIf { it.isNotEmpty() } ?: defaultName
}

internal fun selectActiveOutputSource(
    cast: CastUi,
    watch: WatchOutputUi,
    hasActiveConnect: Boolean,
): ActiveOutputSource = when {
    isCastOutputConnected(cast) -> ActiveOutputSource.CAST
    watch.active -> ActiveOutputSource.WATCH
    hasActiveConnect -> ActiveOutputSource.CONNECT
    else -> ActiveOutputSource.LOCAL
}

internal fun resolveActiveOutputCaption(
    cast: CastUi,
    watch: WatchOutputUi,
    activeConnectName: String?,
    localLabel: String,
    defaultCastName: String = DEFAULT_CAST_OUTPUT_NAME,
    defaultWatchName: String = "Watch",
): String = when (selectActiveOutputSource(cast, watch, activeConnectName != null)) {
    ActiveOutputSource.CAST -> castOutputDisplayName(cast, defaultCastName) ?: defaultCastName
    ActiveOutputSource.WATCH -> watch.name?.trim()?.takeIf { it.isNotEmpty() } ?: defaultWatchName
    ActiveOutputSource.CONNECT -> activeConnectName.orEmpty()
    ActiveOutputSource.LOCAL -> localLabel
}

/**
 * The name of whatever is playing the music, for the line under the transport.
 *
 * Derived from the same list the picker shows, so the two can never disagree —
 * which they did constantly when this read `android.media.MediaRouter`'s
 * selected route and the picker read the audio devices.
 */
@Composable
internal fun rememberAudioOutputName(accountName: String?): String {
    val cast by PlayerPlatform.host.castState.collectAsStateWithLifecycle()
    val watch by PlayerPlatform.host.watchOutput.collectAsStateWithLifecycle()
    val connectOutputs by PlayerPlatform.host.connectOutputs.collectAsStateWithLifecycle()
    val activeConnectName = connectOutputs.firstOrNull { it.active }?.name
    val outputs = rememberAudioOutputs()
    val active = outputs.firstOrNull { it.isActive }
    val localLabel = if (active != null) {
        outputLabel(active, accountName)
    } else if (accountName.isNullOrBlank()) {
        stringResource(Res.string.this_phone)
    } else {
        stringResource(
            Res.string.personal_phone,
            accountName.trim().split(Regex("\\s+")).first(),
        )
    }
    return resolveActiveOutputCaption(
        cast = cast,
        watch = watch,
        activeConnectName = activeConnectName,
        localLabel = localLabel,
        defaultCastName = DEFAULT_CAST_OUTPUT_NAME,
        defaultWatchName = stringResource(Res.string.watch_output),
    )
}
