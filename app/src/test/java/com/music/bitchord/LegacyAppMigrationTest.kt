package com.music.bitchord

import com.music.bitchord.ui.components.LegacyAppMigration
import com.music.bitchord.ui.components.WelcomeGuide
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyAppMigrationTest {

    @Test
    fun `shows on fresh install before onboarding and after onboarding when welcome guide is not showing`() {
        assertTrue(
            LegacyAppMigration.shouldShow(
                ownPackage = "com.griffin.music",
                oldInstalled = true,
                dismissed = false,
                onboarded = false,
                guideState = WelcomeGuide.UNDECIDED,
            ),
        )
        assertTrue(
            LegacyAppMigration.shouldShow(
                ownPackage = "com.griffin.music",
                oldInstalled = true,
                dismissed = false,
                onboarded = false,
                guideState = WelcomeGuide.PENDING,
            ),
        )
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
    fun `suppressed when dismissed, hidden for session, update open, welcome guide active, not installed, or old package`() {
        assertFalse(LegacyAppMigration.shouldShow("com.griffin.music", oldInstalled = false, dismissed = false, onboarded = false, guideState = WelcomeGuide.PENDING))
        assertFalse(LegacyAppMigration.shouldShow("com.griffin.music", oldInstalled = true, dismissed = true, onboarded = false, guideState = WelcomeGuide.PENDING))
        assertFalse(LegacyAppMigration.shouldShow("com.griffin.music", oldInstalled = true, dismissed = false, onboarded = false, guideState = WelcomeGuide.PENDING, dismissedForSession = true))
        assertFalse(LegacyAppMigration.shouldShow("com.griffin.music", oldInstalled = true, dismissed = false, onboarded = true, guideState = WelcomeGuide.DONE, updateDialogOpen = true))
        assertFalse(LegacyAppMigration.shouldShow("com.griffin.music", oldInstalled = true, dismissed = false, onboarded = true, guideState = WelcomeGuide.PENDING))
        assertFalse(LegacyAppMigration.shouldShow("com.griffin.music", oldInstalled = true, dismissed = false, onboarded = true, guideState = WelcomeGuide.DONE, guideOpen = true))
        assertFalse(LegacyAppMigration.shouldShow("com.music.bitchord.ko", oldInstalled = true, dismissed = false, onboarded = false, guideState = WelcomeGuide.PENDING))
    }
}
