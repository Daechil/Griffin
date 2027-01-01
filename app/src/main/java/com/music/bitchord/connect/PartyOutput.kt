package com.music.bitchord.connect

import com.music.bitchord.data.listentogether.ListenTogether

/**
 * Keeps a party's sound on this phone. A party follows this phone's own player, which is held paused while
 * a computer, a Cast receiver or the watch has the sound: the next seek or skip would pause the party for
 * everyone, and the party's own pauses would never reach the other device. Taking the sound back to the
 * phone is always allowed.
 */
internal object PartyOutput {
    /** Says why, when the sound is asked to leave in a party. */
    @Volatile var notice: () -> Unit = {}

    /** Whether the sound has to stay here, saying so if it does. */
    fun refused(): Boolean {
        if (!ListenTogether.state.value.inParty) return false
        notice()
        return true
    }
}
