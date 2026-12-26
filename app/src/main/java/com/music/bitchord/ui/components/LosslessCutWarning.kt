package com.music.bitchord.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.music.bitchord.R
import com.music.bitchord.data.sources.SourceKind
import dev.chrisbanes.haze.HazeState

/**
 * Holds a built-in lossless source's "on" back until [LosslessCutWarningAlert]
 * is answered. Every other tap, and any once the warning is off, goes straight
 * through. Keeps the source's id rather than a callback, so it survives rotation.
 */
internal class LosslessCutGate(waiting: String? = null) {
    /** The source waiting to be switched on, while the warning is up. */
    var waiting by mutableStateOf(waiting)
        private set

    fun toggle(id: String, kind: SourceKind, on: Boolean, warn: Boolean, apply: (id: String, on: Boolean) -> Unit) {
        if (on && warn && kind.isLossless) waiting = id else apply(id, on)
    }

    /** The warning was answered. Cancelling leaves everything as it was, a ticked "don't show again" included. */
    fun answer(confirmed: Boolean, dontShowAgain: Boolean, stopWarning: () -> Unit, apply: (id: String, on: Boolean) -> Unit) {
        val id = waiting ?: return
        waiting = null
        if (!confirmed) return
        if (dontShowAgain) stopWarning()
        apply(id, true)
    }

    companion object {
        val Saver: Saver<LosslessCutGate, String> = Saver(save = { it.waiting }, restore = { LosslessCutGate(it) })
    }
}

/** In a window of its own, so it can be opened from inside the settings page. */
@Composable
internal fun LosslessCutWarningAlert(onAnswer: (confirmed: Boolean, dontShowAgain: Boolean) -> Unit) {
    var dontShowAgain by rememberSaveable { mutableStateOf(false) }
    val cancel = { onAnswer(false, dontShowAgain) }
    val hazeState = remember { HazeState() }
    Dialog(
        onDismissRequest = cancel,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        // The scaffold draws its own flat scrim; the platform's would double it.
        SideEffect { window?.setDimAmount(0f) }
        AlertScaffold(hazeState = hazeState, onDismiss = cancel, frosted = false, actions = {
            AlertRule()
            AlertAction(
                label = stringResource(R.string.lossless_cut_warning_confirm),
                emphasised = true,
                onClick = { onAnswer(true, dontShowAgain) },
            )
            AlertRule()
            AlertAction(label = stringResource(R.string.cancel), emphasised = false, onClick = cancel)
        }) {
            AlertHeading(
                title = stringResource(R.string.lossless_cut_warning_title),
                message = stringResource(R.string.lossless_cut_warning_body),
                messageAlign = TextAlign.Start,
            )
            AlertRule()
            AheadOptionRow(
                label = stringResource(R.string.lossless_cut_warning_dont_show),
                detail = null,
                checked = dontShowAgain,
                checkbox = true,
                onClick = { dontShowAgain = !dontShowAgain },
            )
        }
    }
}
