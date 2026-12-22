package com.music.bitchord.playback

import androidx.media3.common.Player
import com.music.bitchord.connect.LanConnect

/**
 * KO: a station being looked up for the player: wanted until something else is
 * played, or the music changes hands, since then it would land on top of what
 * was handed over.
 */
internal class PlayRequest(private val number: Int) {
    private val turn = LanConnect.handOvers.turn

    fun stillWanted(latest: Int): Boolean = number == latest && turn == LanConnect.handOvers.turn
}

/** Whether [failed] is still what this phone is playing: not once the queue, or the music, has moved on. */
internal fun failureStillMatters(failed: String, current: String?, remote: Boolean): Boolean =
    !remote && failed == current

/** Prepares this phone's player unless it stands silent; the take-back prepares it then. */
internal fun Player.prepareHere(remote: Boolean) {
    if (!remote) prepare()
}
