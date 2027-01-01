package com.music.bitchord.ui.tips

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** KO: whose turn it is among the one-time screen tips. */
class ScreenTipsTest {
    private val turns = ScreenTipTurns()

    /** What a tip on screen does: asks, and counts as shown once it is its turn. */
    private fun open(tip: ScreenTip, inPlayer: Boolean = false): Any {
        val token = Any()
        turns.want(token, tip, inPlayer)
        if (turns.showing(token)) turns.shown(tip)
        return token
    }

    @Test
    fun `one at a time and the one there stays`() {
        val chart = open(ScreenTip.CHART)
        val sources = open(ScreenTip.SOURCES)
        assertTrue(turns.showing(chart))
        assertFalse(turns.showing(sources))
        turns.drop(chart)
        assertTrue(turns.showing(sources))
    }

    @Test
    fun `of those waiting the more important goes first`() {
        val first = open(ScreenTip.PARTY)
        val chart = open(ScreenTip.CHART)
        val upNext = open(ScreenTip.UP_NEXT)
        turns.drop(first)
        assertTrue(turns.showing(upNext))
        assertFalse(turns.showing(chart))
    }

    @Test
    fun `a session shows two new ones and the next start counts afresh`() {
        turns.drop(open(ScreenTip.CHART))
        turns.drop(open(ScreenTip.SOURCES))
        val third = open(ScreenTip.PARTY)
        assertFalse(turns.showing(third))
        turns.drop(third)
        // Left without "Got it": the same one again is not a new one.
        val again = open(ScreenTip.CHART)
        assertTrue(turns.showing(again))
        turns.drop(again)
        turns.startOver()
        assertTrue(turns.showing(open(ScreenTip.PARTY)))
    }

    @Test
    fun `a page's tip waits under the player`() {
        val page = open(ScreenTip.SOURCES)
        turns.playerUp()
        assertFalse(turns.showing(page))
        val inPlayer = open(ScreenTip.UP_NEXT, inPlayer = true)
        assertTrue(turns.showing(inPlayer))
        turns.drop(inPlayer)
        turns.playerDown()
        assertTrue(turns.showing(page))
    }

    @Test
    fun `a dialog hides the tip without counting it`() {
        turns.blocked = true
        val hidden = open(ScreenTip.CHART)
        assertFalse(turns.showing(hidden))
        turns.drop(hidden)
        turns.blocked = false
        turns.drop(open(ScreenTip.SOURCES))
        assertTrue(turns.showing(open(ScreenTip.PARTY)), "only one has been shown")
    }

    @Test
    fun `a tip in two places shows in one`() {
        val one = open(ScreenTip.LYRICS_AI, inPlayer = false)
        val two = open(ScreenTip.LYRICS_AI, inPlayer = false)
        assertEquals(listOf(true, false), listOf(one, two).map(turns::showing))
    }
}
