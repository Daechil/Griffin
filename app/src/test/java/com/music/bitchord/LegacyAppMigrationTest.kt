package com.music.bitchord

import com.music.bitchord.ui.components.LegacyAppMigration
import com.music.bitchord.ui.components.WelcomeGuide
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyAppMigrationTest {

    @Test
    fun `shows once after onboarding and welcome guide when old package is installed`() {
        assertTrue(
            LegacyAppMigration.shouldShow(
                ownPackage = "com.griffin.music",
                oldInstalled = true,
                dismissed = false,
                onboarded = true,
                guideState = WelcomeGuide.DONE,
            ),
        )
        assertTrue(
            LegacyAppMigration.shouldShow(
                ownPackage = "com.griffin.music.dev",
                oldInstalled = true,
                dismissed = false,
                onboarded = true,
                guideState = WelcomeGuide.DONE,
            ),
        )
    }

    @Test
    fun `suppressed when dismissed, not installed, still onboarding, or running old package`() {
        assertFalse(LegacyAppMigration.shouldShow("com.griffin.music", oldInstalled = false, dismissed = false, onboarded = true, guideState = WelcomeGuide.DONE))
        assertFalse(LegacyAppMigration.shouldShow("com.griffin.music", oldInstalled = true, dismissed = true, onboarded = true, guideState = WelcomeGuide.DONE))
        assertFalse(LegacyAppMigration.shouldShow("com.griffin.music", oldInstalled = true, dismissed = false, onboarded = false, guideState = WelcomeGuide.DONE))
        assertFalse(LegacyAppMigration.shouldShow("com.griffin.music", oldInstalled = true, dismissed = false, onboarded = true, guideState = WelcomeGuide.PENDING))
        assertFalse(LegacyAppMigration.shouldShow("com.music.bitchord.ko", oldInstalled = true, dismissed = false, onboarded = true, guideState = WelcomeGuide.DONE))
    }
}
