package com.music.bitchord.data.settings

/**
 * KO: who is shown the first-use guide and the newer screen tips without asking: someone new
 * to the app. Anyone updating it, or bringing their settings back from a backup, already knows
 * their way around and finds both in Settings › 도움말과 안내.
 */
internal object GuideState {
    const val UNDECIDED = 0
    const val PENDING = 1
    const val DONE = 2

    /** The tips that came with this guide; see ScreenTip. */
    val NEW_TIPS = setOf("lyrics_ai", "music_sources", "up_next", "connect_pc")

    /**
     * Where the guide stands from this version on, by how things were as the app started.
     * Stopping at the name page and updating before finishing it is still being new, which
     * install times alone would miss.
     */
    fun decide(state: Int, onboarded: Boolean, freshInstall: Boolean): Int = when {
        state == DONE -> DONE
        !onboarded || freshInstall -> PENDING
        else -> DONE
    }
}
