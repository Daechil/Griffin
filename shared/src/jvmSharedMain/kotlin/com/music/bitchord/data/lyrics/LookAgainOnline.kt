package com.music.bitchord.data.lyrics

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/**
 * KO: [look]s a song's lyrics up, and again once there is internet when the lookup found nothing
 * for want of it. A source that could not be reached and one that has nothing both answer with
 * nothing, so "no lyrics" stood for as long as the song played. [look] says whether it found
 * any; what it shows meanwhile is its own. With internet all along, a miss is the answer.
 */
suspend fun lookAgainOnline(online: StateFlow<Boolean>, look: suspend () -> Boolean) {
    while (true) {
        val before = online.value
        if (look() || (before && online.value)) return
        online.first { it }
    }
}
