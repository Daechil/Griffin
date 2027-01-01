package com.music.bitchord

import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** BitChord #2729: reopened from Recents, the app ran the link it was first opened with again. */
class LaunchLinkTest {

    @Test
    fun `a tapped link is followed on a real start`() {
        assertTrue(shouldConsumeLaunchLink(hasSavedState = false, intentFlags = 0))
        assertTrue(shouldConsumeLaunchLink(hasSavedState = false, intentFlags = Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Test
    fun `coming back from Recents does not follow it again`() {
        val fromRecents = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
        assertFalse(shouldConsumeLaunchLink(hasSavedState = false, intentFlags = fromRecents))
    }

    @Test
    fun `nor does a screen the system rebuilt`() {
        assertFalse(shouldConsumeLaunchLink(hasSavedState = true, intentFlags = 0))
    }
}
