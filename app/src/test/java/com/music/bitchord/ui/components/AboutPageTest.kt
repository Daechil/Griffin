package com.music.bitchord.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutPageTest {

    @Test
    fun `About Griffin opens Griffin, and the original project its own page`() {
        assertEquals("https://github.com/Daechil/Griffin", GRIFFIN_SOURCE_URL)
        assertEquals("https://github.com/TeamBitChord/BitChord", UPSTREAM_SOURCE_URL)
    }

    /** At rest the title starts 24dp below the back button: the bar's 4, the gap's 12 and its own 8. */
    @Test
    fun `a page's title is whole at rest and gone before it reaches the back button`() {
        val room = 24f
        assertEquals(1f, titleAlpha(room, room), 0f)
        assertEquals("pulled further down", 1f, titleAlpha(room * 2, room), 0f)
        assertTrue(titleAlpha(room / 2, room) in 0.1f..0.9f)
        for (gap in listOf(0f, -8f, -40f, -400f)) assertEquals("$gap", 0f, titleAlpha(gap, room), 0f)
    }

    @Test
    fun `before it has been laid out it is whole`() {
        assertEquals(1f, titleAlpha(Float.POSITIVE_INFINITY, 24f), 0f)
    }
}
