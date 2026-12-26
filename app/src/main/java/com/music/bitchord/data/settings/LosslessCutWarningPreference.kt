package com.music.bitchord.data.settings

import android.content.SharedPreferences

/**
 * KO: whether switching Tidal or Qobuz on first explains the brief cut as a
 * track moves from Opus to FLAC. Off once the listener confirms with "don't show again" ticked.
 *
 * Separate from [AppSettings] for the reason [SmartBufferingPreference] is.
 */
internal object LosslessCutWarningPreference {

    const val KEY = "ko_lossless_cut_warning"

    const val DEFAULT = true

    fun read(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY, DEFAULT)

    fun write(prefs: SharedPreferences, value: Boolean) {
        prefs.edit().putBoolean(KEY, value).apply()
    }
}
