package com.music.bitchord.connect

/**
 * Whose turn the phone's player is: each song or queue started here, and each
 * time the music changes hands with a computer, takes the next one. Whatever
 * was still being looked up or built for an earlier turn is out of date.
 */
internal class HandOvers {
    @Volatile
    var turn = 0
        private set

    /** Computers acting as this phone's remote (having sent a [Load] or a targeted [Control]). */
    private val remotes = HashSet<String>()

    /** The computer that has the music. */
    private var output: String? = null

    /** The listener started something on this phone. */
    fun played(): Int = ++turn

    fun loaded(from: String): Int {
        remotes += from
        return ++turn
    }

    /** [from] sent a playback control to this phone, so it is acting as its remote without needing a [Load]. */
    fun controlled(from: String) {
        if (from != output) remotes += from
    }

    /** [from] says it is done with this phone, which means something only if it had a part in the music. */
    fun released(from: String) {
        if (remotes.remove(from) || from == output) turn++
    }

    /** [from] left the network, so it is no longer this phone's remote. */
    fun peerGone(from: String) {
        remotes.remove(from)
    }

    /** The music plays on [peer] now, or, null, on no computer. */
    fun outputChanged(peer: String?) {
        if (peer != null) remotes.remove(peer)
        if (peer != null && peer != output) turn++
        output = peer
    }
}
