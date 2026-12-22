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

    /** The computer whose queue was last handed to this phone. */
    private var loadedFrom: String? = null

    /** The computer that has the music. */
    private var output: String? = null

    /** The listener started something on this phone. */
    fun played(): Int = ++turn

    fun loaded(from: String): Int {
        loadedFrom = from
        return ++turn
    }

    /** [from] says it is done with this phone, which means something only if it had a part in the music. */
    fun released(from: String) {
        if (from == loadedFrom || from == output) turn++
    }

    /** The music plays on [peer] now, or, null, on no computer. */
    fun outputChanged(peer: String?) {
        if (peer != null && peer != output) turn++
        output = peer
    }
}
