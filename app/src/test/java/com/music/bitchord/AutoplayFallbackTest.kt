package com.music.bitchord

import androidx.media3.common.Player
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.ACTION_SET_AUTOPLAY
import com.music.bitchord.playback.ACTION_TOGGLE_AUTOPLAY
import com.music.bitchord.playback.AutoplayToggleDecision
import com.music.bitchord.playback.EMPTY_SEED_COOLDOWN_MS
import com.music.bitchord.playback.EmptySeedCooldown
import com.music.bitchord.playback.RepeatAutoplayAction
import com.music.bitchord.playback.autoplayFailureDelayMs
import com.music.bitchord.playback.autoplayQueueNeedsRefresh
import com.music.bitchord.playback.isAutoplayPausedByRepeat
import com.music.bitchord.playback.isRadioSeedableId
import com.music.bitchord.playback.loadAutoplayTracksWith
import com.music.bitchord.playback.nextAutoplayFailureStep
import com.music.bitchord.playback.repeatAutoplayAction
import com.music.bitchord.playback.resolveAutoplayCommand
import com.music.bitchord.playback.resolveAutoplaySet
import com.music.bitchord.playback.resolveAutoplayToggle
import com.music.bitchord.playback.shouldRearmAutoplayAfterSwap
import com.music.bitchord.playback.shouldRearmAutoplayOnPlay
import kotlinx.coroutines.runBlocking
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

    @Test
    fun `A2 failed addon song search is a failure while no match stays empty`() = runBlocking {
        val addonSong = Song(
            videoId = "src:tidal::track-99",
            title = "Dramaturgy",
            artist = "Eve",
            thumbnailUrl = "",
        )
        var radioCalls = 0

        val searchFailed = loadAutoplayTracksWith(
            existing = listOf(addonSong),
            seedSong = addonSong,
            searchSongs = { Result.failure(IllegalStateException("offline")) },
            fetchRadio = { _, _ ->
                radioCalls++
                Result.success(emptyList())
            },
        )
        assertTrue(searchFailed.isFailure)
        assertEquals(0, radioCalls)

        val noMatch = loadAutoplayTracksWith(
            existing = listOf(addonSong),
            seedSong = addonSong,
            searchSongs = { Result.success(emptyList()) },
            fetchRadio = { _, _ ->
                radioCalls++
                Result.success(emptyList())
            },
        )
        assertTrue(noMatch.isSuccess)
        assertEquals(emptyList<Song>(), noMatch.getOrNull())
        assertEquals(0, radioCalls)
    }

    @Test
    fun `A3 non-YouTube device and webdav ids are never radio seeds and failing twice steps back under growing pause`() = runBlocking {
        assertTrue(isRadioSeedableId("dEfl-ObuapA"))
        assertTrue(isRadioSeedableId("src:tidal::123"))
        assertFalse(isRadioSeedableId(""))
        assertFalse(isRadioSeedableId("content://media/external/audio/media/7"))
        assertFalse(isRadioSeedableId("file:///storage/emulated/0/song.flac"))
        assertFalse(isRadioSeedableId("webdav:https://nas.local/music/song.flac"))
        assertFalse(isRadioSeedableId("disk:local.mp3"))

        var radioCalls = 0
        val skipped = loadAutoplayTracksWith(
            existing = emptyList(),
            seedSong = Song("webdav:https://nas.local/a.flac", "A", "B", ""),
            fetchRadio = { _, _ ->
                radioCalls++
                Result.failure(IllegalStateException("should not call"))
            },
        )
        assertTrue(skipped.isSuccess)
        assertEquals(emptyList<Song>(), skipped.getOrNull())
        assertEquals(0, radioCalls)

        // First failure keeps the current seed at 15s; second failure moves to the earlier seed at 30s (never faster).
        val f1 = nextAutoplayFailureStep(consecutiveFailures = 0, seedFailures = 0, seedBack = 0, hasEarlierCandidate = true)
        assertEquals(1, f1.consecutiveFailures)
        assertEquals(1, f1.seedFailures)
        assertEquals(0, f1.seedBack)
        assertEquals(15_000L, f1.delayMs)

        val f2 = nextAutoplayFailureStep(f1.consecutiveFailures, f1.seedFailures, f1.seedBack, hasEarlierCandidate = true)
        assertEquals(2, f2.consecutiveFailures)
        assertEquals(0, f2.seedFailures)
        assertEquals(1, f2.seedBack)
        assertEquals(30_000L, f2.delayMs)

        // When no earlier candidate exists, wraps to 0 without shrinking the growing pause.
        val f3 = nextAutoplayFailureStep(f2.consecutiveFailures, f2.seedFailures, f2.seedBack, hasEarlierCandidate = false)
        assertEquals(3, f3.consecutiveFailures)
        assertEquals(1, f3.seedFailures)
        assertEquals(1, f3.seedBack)
        assertEquals(60_000L, f3.delayMs)

        val f4 = nextAutoplayFailureStep(f3.consecutiveFailures, f3.seedFailures, f3.seedBack, hasEarlierCandidate = false)
        assertEquals(4, f4.consecutiveFailures)
        assertEquals(0, f4.seedFailures)
        assertEquals(0, f4.seedBack)
        assertEquals(120_000L, f4.delayMs)
    }

    @Test
    fun `A4 track end wakes a backoff-waiting load once without interrupting an in-flight request`() {
        // Real request under way at track end: must NOT cancel/duplicate it.
        assertFalse(
            autoplayQueueNeedsRefresh(
                enabled = true,
                repeatAll = false,
                currentIndex = 2,
                itemCount = 3,
                loadInProgress = true,
                waitingInBackoff = false,
                fromTrackEnded = true,
            ),
        )
        // Sleeping in backoff at track end: MUST wake and ask immediately.
        assertTrue(
            autoplayQueueNeedsRefresh(
                enabled = true,
                repeatAll = false,
                currentIndex = 2,
                itemCount = 3,
                loadInProgress = true,
                waitingInBackoff = true,
                fromTrackEnded = true,
            ),
        )
        // Sleeping in backoff during normal playback (not track end): keep waiting.
        assertFalse(
            autoplayQueueNeedsRefresh(
                enabled = true,
                repeatAll = false,
                currentIndex = 2,
                itemCount = 3,
                loadInProgress = true,
                waitingInBackoff = true,
                fromTrackEnded = false,
            ),
        )
    }

    @Test
    fun `N2 replaying the same track after a failed end-of-track retry rearms autoplay once`() {
        // After STATE_ENDED failure clears autoplaySeed (lastSeed = null) and exits:
        assertTrue(
            shouldRearmAutoplayOnPlay(
                enabled = true,
                repeatAll = false,
                currentMediaId = "songA",
                lastSeed = null,
                loadInProgress = false,
            ),
        )
        // Once armed (lastSeed set) or while loading, pause/resume must NOT re-ask.
        assertFalse(
            shouldRearmAutoplayOnPlay(
                enabled = true,
                repeatAll = false,
                currentMediaId = "songA",
                lastSeed = "songA",
                loadInProgress = false,
            ),
        )
        assertFalse(
            shouldRearmAutoplayOnPlay(
                enabled = true,
                repeatAll = false,
                currentMediaId = "songA",
                lastSeed = null,
                loadInProgress = true,
            ),
        )
        // Disabled AutoPlay, repeat active, or no media item must not re-arm.
        assertFalse(shouldRearmAutoplayOnPlay(false, false, "songA", null, false))
        assertFalse(shouldRearmAutoplayOnPlay(true, true, "songA", null, false))
        assertFalse(shouldRearmAutoplayOnPlay(true, false, null, null, false))
    }
}
