package com.music.bitchord.ui.tips

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * KO: the one-time tips on the screens themselves, the most important first. [key] is what
 * a closed one is remembered by, so it stays as it is.
 */
enum class ScreenTip(val key: String) {
    LYRICS_TRANSLATE("translate"),
    LYRICS_READING("reading"),
    LYRICS_FURIGANA("furigana"),
    LYRICS_AI("lyrics_ai"),
    SOURCES("music_sources"),
    UP_NEXT("up_next"),
    PARTY("listen_together"),
    SPOTIFY("spotify_library"),
    CONNECT("connect_pc"),
    CHART("ko_charts"),
}

/**
 * KO: whose turn it is. A tip on screen whose condition holds asks with [want]; one at a time
 * gets to show, the one already there staying, and a session shows [MAX_NEW] new ones at most.
 * While a dialog is up ([blocked]) nothing shows and nothing counts as shown.
 */
class ScreenTipTurns {
    private class Wanted(val token: Any, val tip: ScreenTip, val inPlayer: Boolean)

    private val wanted = mutableStateListOf<Wanted>()
    private var players by mutableIntStateOf(0)
    private var active by mutableStateOf<ScreenTip?>(null)
    private val seen = mutableSetOf<ScreenTip>()

    var blocked by mutableStateOf(false)

    fun want(token: Any, tip: ScreenTip, inPlayer: Boolean) {
        wanted += Wanted(token, tip, inPlayer)
        settle()
    }

    fun drop(token: Any) {
        wanted.removeAll { it.token === token }
        settle()
    }

    /** The full-screen player is over the pages; their tips wait under it. */
    fun playerUp() {
        players++
        settle()
    }

    fun playerDown() {
        players--
        settle()
    }

    /** It is [token]'s turn and nothing is in the way. A tip wanted in two places shows in the first. */
    fun showing(token: Any): Boolean = !blocked && onTop().firstOrNull { it.tip == active }?.token === token

    fun shown(tip: ScreenTip) {
        seen += tip
    }

    /** As if the app had just started. */
    fun startOver() {
        seen.clear()
        active = null
        settle()
    }

    private fun onTop() = wanted.filter { it.inPlayer == players > 0 }

    private fun settle() {
        val may = onTop().map { it.tip }.filter { it in seen || seen.size < MAX_NEW }
        if (active !in may) active = may.minOrNull()
    }

    companion object {
        const val MAX_NEW = 2
    }
}

/** The app's own, for the life of the process. */
val ScreenTips = ScreenTipTurns()

/** Whether [tip] may show here and now, while its screen's own condition [wanted] holds. */
@Composable
fun rememberTipTurn(tip: ScreenTip, wanted: Boolean, inPlayer: Boolean = false): Boolean {
    val token = remember { Any() }
    DisposableEffect(tip, wanted, inPlayer) {
        if (wanted) ScreenTips.want(token, tip, inPlayer)
        onDispose { ScreenTips.drop(token) }
    }
    val showing = wanted && ScreenTips.showing(token)
    LaunchedEffect(showing) { if (showing) ScreenTips.shown(tip) }
    return showing
}

/** Called once from the full-screen player; see [ScreenTipTurns.playerUp]. */
@Composable
internal fun PlayerOverTips() {
    DisposableEffect(Unit) {
        ScreenTips.playerUp()
        onDispose { ScreenTips.playerDown() }
    }
}
