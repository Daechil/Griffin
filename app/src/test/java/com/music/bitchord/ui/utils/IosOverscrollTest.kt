package com.music.bitchord.ui.utils

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IosOverscrollTest {
    private val effect = IosOverscrollEffect()
    private val clock = BroadcastFrameClock()

    private fun pullDown() {
        effect.applyToScroll(Offset(0f, 400f), NestedScrollSource.UserInput) { Offset.Zero }
        assertTrue(effect.isInProgress)
    }

    private suspend fun TestScope.frames(ms: Long) {
        val until = currentTime + ms
        while (currentTime < until) {
            delay(16)
            clock.sendFrame(currentTime * 1_000_000)
        }
    }

    @Test
    fun `a pull let go of comes back`() = runTest {
        pullDown()
        launch(clock) { effect.applyToFling(Velocity(0f, 900f)) { Velocity.Zero } }
        frames(2_000)
        assertFalse(effect.isInProgress)
    }

    /** Pull-to-refresh animates as the finger lifts, and the refresh starting or ending then cuts that short. */
    @Test
    fun `a pull comes back even when what follows the finger is cut short`() = runTest {
        pullDown()
        launch(clock) { effect.applyToFling(Velocity(0f, 900f)) { throw CancellationException("another animation took over") } }
        frames(2_000)
        assertFalse(effect.isInProgress)
    }

    @Test
    fun `a page that goes away takes its pull with it without an animation`() = runTest {
        pullDown()
        val fling = launch(clock) { effect.applyToFling(Velocity(0f, 900f)) { awaitCancellation() } }
        frames(32)
        fling.cancel()
        frames(32)
        assertTrue(fling.isCancelled && fling.isCompleted)
    }

    @Test
    fun `a new drag takes the content from a pull that is coming back`() = runTest {
        pullDown()
        launch(clock) { effect.applyToFling(Velocity.Zero) { throw CancellationException("a new drag") } }
        frames(48)
        effect.applyToScroll(Offset(0f, 10f), NestedScrollSource.UserInput) { Offset.Zero }
        frames(2_000)
        assertTrue("still under the finger", effect.isInProgress)
    }
}
