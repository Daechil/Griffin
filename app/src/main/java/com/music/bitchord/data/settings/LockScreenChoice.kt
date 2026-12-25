package com.music.bitchord.data.settings

import android.content.SharedPreferences

/**
 * KO: what stands over the lock screen — the lock screen player, Griffin's lock
 * screen lyrics, or neither.
 *
 * Both are activities started over the keyguard as the screen goes off, so with
 * both on they would open on top of each other. Turning one on therefore turns
 * the other off, in the same write.
 *
 * Separate from [AppSettings] for the reason [SmartBufferingPreference] is: a
 * plain-JVM test can exercise it with a fake [SharedPreferences].
 */
internal object LockScreenChoice {

    const val KEY_PLAYER = "lock_screen_player"
    const val KEY_LYRICS = "ko_lock_screen_lyrics"

    /** At most one of the two is ever on. */
    data class State(val player: Boolean, val lyrics: Boolean)

    /**
     * Both stored on is not something this app writes, but a backup or an older
     * build's file can hold it: the lyrics win, being what was there first.
     */
    fun read(prefs: SharedPreferences): State {
        val lyrics = prefs.getBoolean(KEY_LYRICS, false)
        return State(player = prefs.getBoolean(KEY_PLAYER, false) && !lyrics, lyrics = lyrics)
    }

    fun setPlayer(prefs: SharedPreferences, on: Boolean): State =
        write(prefs, read(prefs).let { State(player = on, lyrics = it.lyrics && !on) })

    fun setLyrics(prefs: SharedPreferences, on: Boolean): State =
        write(prefs, read(prefs).let { State(player = it.player && !on, lyrics = on) })

    private fun write(prefs: SharedPreferences, state: State): State {
        prefs.edit()
            .putBoolean(KEY_PLAYER, state.player)
            .putBoolean(KEY_LYRICS, state.lyrics)
            .apply()
        return state
    }
}
