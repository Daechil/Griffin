package com.music.bitchord.widget

import org.junit.Assert.assertEquals
import org.junit.Test

/** BitChord #2753, #2096: the widget and the watch showed play for pause, and pause for play. */
class SettledPublishTest {

    private val looper = ArrayDeque<Runnable>()
    private var sessionPlaying = true
    private val drawn = mutableListOf<Boolean>()
    private val settled = SettledPublish(
        post = { looper.addLast(it) },
        cancel = { gone -> looper.removeAll { it === gone } },
        publish = { drawn += sessionPlaying },
    )

    private fun runLooper() {
        while (looper.isNotEmpty()) looper.removeFirst().run()
    }

    @Test
    fun `a pause is drawn as the session player has it afterwards, never as before`() {
        // The player's listener runs first, the session player follows in its own onEvents.
        settled.soon()
        sessionPlaying = false
        runLooper()
        assertEquals(listOf(false), drawn)
    }

    @Test
    fun `asked for twice in one turn it draws once`() {
        settled.soon()
        settled.soon()
        runLooper()
        assertEquals(1, drawn.size)
    }

    @Test
    fun `a publish made meanwhile, or the service going, drops it`() {
        settled.soon()
        settled.drop()
        runLooper()
        assertEquals(emptyList<Boolean>(), drawn)
    }
}
