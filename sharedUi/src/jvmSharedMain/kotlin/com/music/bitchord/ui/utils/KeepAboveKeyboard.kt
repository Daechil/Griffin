package com.music.bitchord.ui.utils

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.flow.collectLatest

/**
 * KO: while something inside has the focus, scrolls all of this clear of the keyboard as it comes up, in a page
 * that ends where the keyboard begins (`imePadding`). A text field asks for its cursor's line only, which
 * leaves the rest of its box and the button under it behind the keyboard. So does a line added in between with
 * the keyboard already up, what is wrong with a key say, and it scrolls for that too. [keyboard] is its height now.
 */
@Composable
fun Modifier.keepAboveKeyboard(keyboard: () -> Int): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    var tall by remember { mutableIntStateOf(0) }
    val height by rememberUpdatedState(keyboard)
    LaunchedEffect(focused) {
        if (!focused) return@LaunchedEffect
        snapshotFlow { height() to tall }.collectLatest {
            // The page is laid out above it by the next frame, and not before.
            withFrameNanos {}
            requester.bringIntoView()
        }
    }
    return bringIntoViewRequester(requester).onFocusChanged { focused = it.hasFocus }.onSizeChanged { tall = it.height }
}
