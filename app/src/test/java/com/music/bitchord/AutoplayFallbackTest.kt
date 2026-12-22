package com.music.bitchord

import androidx.media3.common.Player
import com.music.bitchord.playback.ACTION_SET_AUTOPLAY
import com.music.bitchord.playback.ACTION_TOGGLE_AUTOPLAY
import com.music.bitchord.playback.AutoplayToggleDecision
import com.music.bitchord.playback.EMPTY_SEED_COOLDOWN_MS
import com.music.bitchord.playback.EmptySeedCooldown
import com.music.bitchord.playback.RepeatAutoplayAction
import com.music.bitchord.playback.autoplayFailureDelayMs
import com.music.bitchord.playback.autoplayQueueNeedsRefresh
import com.music.bitchord.playback.isAutoplayPausedByRepeat
import com.music.bitchord.playback.repeatAutoplayAction
import com.music.bitchord.playback.resolveAutoplayCommand
import com.music.bitchord.playback.resolveAutoplaySet
import com.music.bitchord.playback.resolveAutoplayToggle
import com.music.bitchord.playback.shouldRearmAutoplayAfterSwap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplayFallbackTest {
    @Test
    fun `enabled autoplay refreshes when current track has no queue after it`() {
        assertTrue(
            autoplayQueueNeedsRefresh(
                enabled = true,
                repeatAll = false,
                currentIndex = 2,
                itemCount = 3,
                loadInProgress = false,
            ),
        )
    }

    @Test
    fun `an existing queue or active load does not start a duplicate refresh`() {
        assertFalse(autoplayQueueNeedsRefresh(true, false, 1, 3, false))
        assertFalse(autoplayQueueNeedsRefresh(true, false, 2, 3, true))
    }

    @Test
    fun `disabled autoplay repeat modes and a missing current track do not refresh`() {
        assertFalse(autoplayQueueNeedsRefresh(false, false, 0, 1, false))
        assertFalse(autoplayQueueNeedsRefresh(true, isAutoplayPausedByRepeat(Player.REPEAT_MODE_ALL), 0, 1, false))
        assertFalse(autoplayQueueNeedsRefresh(true, isAutoplayPausedByRepeat(Player.REPEAT_MODE_ONE), 0, 1, false))
        assertFalse(autoplayQueueNeedsRefresh(true, false, -1, 0, false))
    }

    @Test
    fun `both repeat all and repeat one pause autoplay`() {
        assertFalse(isAutoplayPausedByRepeat(Player.REPEAT_MODE_OFF))
        assertTrue(isAutoplayPausedByRepeat(Player.REPEAT_MODE_ALL))
        assertTrue(isAutoplayPausedByRepeat(Player.REPEAT_MODE_ONE))
    }

    @Test
    fun `repeat mode cycle OFF to ALL to ONE to OFF stashes once and restores without losing tracks`() {
        val queueAutoplay = mutableListOf("ap1", "ap2", "ap3")
        val stash = mutableListOf<String>()
        var stashCalls = 0
        var restoreCalls = 0

        fun applyTransition(from: Int, to: Int) {
            when (repeatAutoplayAction(from, to)) {
                RepeatAutoplayAction.STASH -> {
                    stashCalls++
                    if (stash.isEmpty() && queueAutoplay.isNotEmpty()) {
                        stash += queueAutoplay
                        queueAutoplay.clear()
                    }
                }
                RepeatAutoplayAction.RESTORE -> {
                    restoreCalls++
                    queueAutoplay += stash
                    stash.clear()
                }
                RepeatAutoplayAction.NONE -> Unit
            }
        }

        // OFF -> ALL: stash tracks
        applyTransition(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL)
        assertEquals(1, stashCalls)
        assertEquals(0, restoreCalls)
        assertTrue(queueAutoplay.isEmpty())
        assertEquals(listOf("ap1", "ap2", "ap3"), stash)

        // ALL -> ONE: must NOT double-stash or restore
        applyTransition(Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE)
        assertEquals(1, stashCalls)
        assertEquals(0, restoreCalls)
        assertTrue(queueAutoplay.isEmpty())
        assertEquals(listOf("ap1", "ap2", "ap3"), stash)

        // ONE -> OFF: restore original tracks intact
        applyTransition(Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF)
        assertEquals(1, stashCalls)
        assertEquals(1, restoreCalls)
        assertEquals(listOf("ap1", "ap2", "ap3"), queueAutoplay)
        assertTrue(stash.isEmpty())
    }

    @Test
    fun `direct repeat one and ONE to ALL to OFF transitions preserve stash`() {
        assertEquals(RepeatAutoplayAction.STASH, repeatAutoplayAction(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE))
        assertEquals(RepeatAutoplayAction.NONE, repeatAutoplayAction(Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL))
        assertEquals(RepeatAutoplayAction.RESTORE, repeatAutoplayAction(Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_OFF))
        assertEquals(RepeatAutoplayAction.RESTORE, repeatAutoplayAction(Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF))
    }

    @Test
    fun `tapping autoplay while repeat is active clears repeat and enables autoplay`() {
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = true, clearRepeat = true),
            resolveAutoplayToggle(currentlyEnabled = true, repeatMode = Player.REPEAT_MODE_ALL),
        )
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = true, clearRepeat = true),
            resolveAutoplayToggle(currentlyEnabled = false, repeatMode = Player.REPEAT_MODE_ALL),
        )
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = true, clearRepeat = true),
            resolveAutoplayToggle(currentlyEnabled = true, repeatMode = Player.REPEAT_MODE_ONE),
        )
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = false, clearRepeat = false),
            resolveAutoplayToggle(currentlyEnabled = true, repeatMode = Player.REPEAT_MODE_OFF),
        )
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = true, clearRepeat = false),
            resolveAutoplayToggle(currentlyEnabled = false, repeatMode = Player.REPEAT_MODE_OFF),
        )
    }

    @Test
    fun `P2-3 remote set autoplay sets exact value without clearing repeat while local toggle keeps repeat-clear behavior`() {
        // Remote "set AutoPlay to false" while REPEAT_MODE_ALL or REPEAT_MODE_ONE is active:
        // must end with autoplayEnabled = false and clearRepeat = false (repeat untouched).
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = false, clearRepeat = false),
            resolveAutoplayCommand(
                action = ACTION_SET_AUTOPLAY,
                requestedEnabled = false,
                currentlyEnabled = true,
                repeatMode = Player.REPEAT_MODE_ALL,
            ),
        )
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = false, clearRepeat = false),
            resolveAutoplayCommand(
                action = ACTION_SET_AUTOPLAY,
                requestedEnabled = false,
                currentlyEnabled = true,
                repeatMode = Player.REPEAT_MODE_ONE,
            ),
        )
        // Remote "set AutoPlay to true" while repeat is active: enables AutoPlay without clearing repeat.
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = true, clearRepeat = false),
            resolveAutoplayCommand(
                action = ACTION_SET_AUTOPLAY,
                requestedEnabled = true,
                currentlyEnabled = false,
                repeatMode = Player.REPEAT_MODE_ALL,
            ),
        )
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = false, clearRepeat = false),
            resolveAutoplaySet(false),
        )

        // Local player tap (ACTION_TOGGLE_AUTOPLAY) still clears repeat and leaves AutoPlay enabled.
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = true, clearRepeat = true),
            resolveAutoplayCommand(
                action = ACTION_TOGGLE_AUTOPLAY,
                requestedEnabled = null,
                currentlyEnabled = true,
                repeatMode = Player.REPEAT_MODE_ALL,
            ),
        )
        assertEquals(
            AutoplayToggleDecision(autoplayEnabled = true, clearRepeat = true),
            resolveAutoplayCommand(
                action = ACTION_TOGGLE_AUTOPLAY,
                requestedEnabled = null,
                currentlyEnabled = true,
                repeatMode = Player.REPEAT_MODE_ONE,
            ),
        )
    }

    @Test
    fun `version swap to another media id rearms autoplay while same id upgrade keeps existing load`() {
        assertTrue(
            shouldRearmAutoplayAfterSwap(
                currentMediaId = "audio-version-id",
                lastSeed = "music-video-id",
            ),
        )
        assertTrue(
            shouldRearmAutoplayAfterSwap(
                currentMediaId = "audio-version-id",
                lastSeed = null,
            ),
        )
        assertFalse(
            shouldRearmAutoplayAfterSwap(
                currentMediaId = "same-id",
                lastSeed = "same-id",
            ),
        )
        assertFalse(
            shouldRearmAutoplayAfterSwap(
                currentMediaId = null,
                lastSeed = "music-video-id",
            ),
        )
    }

    @Test
    fun `empty radio answer pauses that seed for 10 minutes until expiry or user reset`() {
        val cooldown = EmptySeedCooldown()
        val t0 = 1_000_000L
        assertFalse(cooldown.isCoolingDown("seedA", t0))

        cooldown.markEmpty("seedA", t0)
        assertTrue(cooldown.isCoolingDown("seedA", t0 + 1_000L))
        assertTrue(cooldown.isCoolingDown("seedA", t0 + EMPTY_SEED_COOLDOWN_MS - 1L))
        // Another song is unaffected.
        assertFalse(cooldown.isCoolingDown("seedB", t0 + 1_000L))
        // Expires cleanly after 10 minutes.
        assertFalse(cooldown.isCoolingDown("seedA", t0 + EMPTY_SEED_COOLDOWN_MS))

        // Pressing Start Radio clears that seed immediately.
        cooldown.markEmpty("seedA", t0)
        cooldown.clear("seedA")
        assertFalse(cooldown.isCoolingDown("seedA", t0 + 1_000L))

        // Toggling AutoPlay on clears all paused seeds.
        cooldown.markEmpty("seedA", t0)
        cooldown.markEmpty("seedB", t0)
        cooldown.clearAll()
        assertFalse(cooldown.isCoolingDown("seedA", t0 + 1_000L))
        assertFalse(cooldown.isCoolingDown("seedB", t0 + 1_000L))
    }

    @Test
    fun `network failure retry pauses grow and stay bounded`() {
        assertEquals(15_000L, autoplayFailureDelayMs(1))
        assertEquals(30_000L, autoplayFailureDelayMs(2))
        assertEquals(60_000L, autoplayFailureDelayMs(3))
        assertEquals(120_000L, autoplayFailureDelayMs(4))
        assertEquals(240_000L, autoplayFailureDelayMs(5))
        assertEquals(300_000L, autoplayFailureDelayMs(6))
        assertEquals(300_000L, autoplayFailureDelayMs(20))
    }
}
