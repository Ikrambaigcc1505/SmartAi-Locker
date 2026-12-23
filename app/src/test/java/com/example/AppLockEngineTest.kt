package com.example

import com.example.security.AppLockEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppLockEngineTest {

    private val ownPackage = "com.aistudio.smartailocker.kxmpzq"
    private val targetApp = "com.whatsapp"
    private val launcherPkg = "com.android.launcher3"

    @Before
    fun setUp() {
        AppLockEngine.clearUnlockedSessions()
        AppLockEngine.resetPromptCooldown()
        // Move foreground tracker to launcher so tests start from a clean baseline
        AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = launcherPkg,
            ownPackageName = ownPackage,
            lockedPackages = emptySet(),
            settingsLocked = false,
            autoLockSeconds = 0,
            nowMs = 1L
        )
    }

    @Test
    fun lockedAppIsBlockedOnLaunchAndAllowedAfterAuthUntilUserLeaves() {
        val locked = setOf(targetApp)

        // 1. Opening a locked app triggers immediate challenge
        val firstDecision = AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = targetApp,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 0,
            nowMs = 1_000L
        )
        assertEquals(AppLockEngine.EnforcementDecision.Block(targetApp), firstDecision)

        // 2. Passing authentication marks targetApp temporarily unlocked
        AppLockEngine.markPackageTemporarilyUnlocked(targetApp, nowMs = 1_500L)
        assertTrue(AppLockEngine.isPackageTemporarilyUnlocked(targetApp, autoLockSeconds = 0, nowMs = 1_500L))

        val whileActiveDecision = AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = targetApp,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 0,
            nowMs = 2_000L
        )
        assertEquals(AppLockEngine.EnforcementDecision.Allow, whileActiveDecision)

        // 3. Leaving to Home/Recents immediately revokes unlock when autoLockSeconds == 0
        val leaveDecision = AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = launcherPkg,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 0,
            nowMs = 2_300L
        )
        assertEquals(AppLockEngine.EnforcementDecision.Allow, leaveDecision)
        assertFalse(AppLockEngine.isPackageTemporarilyUnlocked(targetApp, autoLockSeconds = 0, nowMs = 2_400L))

        // 4. Quick re-entry (even 200ms later!) MUST challenge again — zero bypass window!
        val reentryDecision = AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = targetApp,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 0,
            nowMs = 2_500L
        )
        assertEquals(AppLockEngine.EnforcementDecision.Block(targetApp), reentryDecision)
    }

    @Test
    fun timedAutoLockAllowsGraceWindowThenRelocksStrictly() {
        val locked = setOf(targetApp)
        AppLockEngine.markPackageTemporarilyUnlocked(targetApp, nowMs = 5_000L)

        // Enter locked app while unlocked
        assertEquals(
            AppLockEngine.EnforcementDecision.Allow,
            AppLockEngine.evaluateForegroundTransition(
                foregroundPackage = targetApp,
                ownPackageName = ownPackage,
                lockedPackages = locked,
                settingsLocked = false,
                autoLockSeconds = 10,
                nowMs = 5_000L
            )
        )

        // Leave to launcher at t = 6_000ms
        AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = launcherPkg,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 10,
            nowMs = 6_000L
        )

        // Return after 5s (within 10s window) -> allowed
        assertEquals(
            AppLockEngine.EnforcementDecision.Allow,
            AppLockEngine.evaluateForegroundTransition(
                foregroundPackage = targetApp,
                ownPackageName = ownPackage,
                lockedPackages = locked,
                settingsLocked = false,
                autoLockSeconds = 10,
                nowMs = 11_000L
            )
        )

        // Leave again at t = 12_000ms and return at t = 23_000ms (> 10s) -> must challenge!
        AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = launcherPkg,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 10,
            nowMs = 12_000L
        )
        assertEquals(
            AppLockEngine.EnforcementDecision.Block(targetApp),
            AppLockEngine.evaluateForegroundTransition(
                foregroundPackage = targetApp,
                ownPackageName = ownPackage,
                lockedPackages = locked,
                settingsLocked = false,
                autoLockSeconds = 10,
                nowMs = 23_000L
            )
        )
    }

    @Test
    fun settingsLockEnforcesStockAndOemSettingsPackages() {
        val oemPackages = listOf(
            "com.android.settings",
            "com.samsung.android.settings",
            "com.coloros.settings",
            "com.oplus.settings",
            "com.transsion.settings",
            "com.amazon.settings"
        )
        for (pkg in oemPackages) {
            AppLockEngine.clearUnlockedSessions()
            AppLockEngine.resetPromptCooldown()
            assertTrue(AppLockEngine.isSettingsPackage(pkg))
            val blocked = AppLockEngine.evaluateForegroundTransition(
                foregroundPackage = pkg,
                ownPackageName = ownPackage,
                lockedPackages = emptySet(),
                settingsLocked = true,
                autoLockSeconds = 0,
                nowMs = 1_000L
            )
            assertEquals(AppLockEngine.EnforcementDecision.Block(pkg), blocked)

            AppLockEngine.clearUnlockedSessions()
            AppLockEngine.resetPromptCooldown()
            val allowed = AppLockEngine.evaluateForegroundTransition(
                foregroundPackage = pkg,
                ownPackageName = ownPackage,
                lockedPackages = emptySet(),
                settingsLocked = false,
                autoLockSeconds = 0,
                nowMs = 2_000L
            )
            assertEquals(AppLockEngine.EnforcementDecision.Allow, allowed)
        }
    }

    @Test
    fun screenOffOrManualRelockRevokesUnlockedSessionImmediately() {
        val locked = setOf(targetApp)
        AppLockEngine.markPackageTemporarilyUnlocked(targetApp, nowMs = 1_000L)
        assertTrue(AppLockEngine.isPackageTemporarilyUnlocked(targetApp, autoLockSeconds = 60, nowMs = 1_000L))

        // Screen off clears all sessions
        AppLockEngine.clearUnlockedSessions()
        assertFalse(AppLockEngine.isPackageTemporarilyUnlocked(targetApp, autoLockSeconds = 60, nowMs = 1_100L))

        val decision = AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = targetApp,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 60,
            nowMs = 1_200L
        )
        assertEquals(AppLockEngine.EnforcementDecision.Block(targetApp), decision)

        // Unlocking and then re-toggling lock revokes unlock immediately
        AppLockEngine.markPackageTemporarilyUnlocked(targetApp, nowMs = 1_250L)
        AppLockEngine.revokePackageUnlock(targetApp)
        assertFalse(AppLockEngine.isPackageTemporarilyUnlocked(targetApp, autoLockSeconds = 60, nowMs = 1_300L))
    }

    @Test
    fun temporaryGuardSuppressionAllowsTransientViewersAndResumesStrictLocking() {
        val locked = setOf(targetApp)

        // When transient suppression is active (e.g., SAF picker or FileProvider doc handoff), allow
        AppLockEngine.setTemporaryGuardSuppression(true)
        assertTrue(AppLockEngine.isTemporaryGuardSuppressed())
        val suppressedDecision = AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = targetApp,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 0,
            nowMs = 3_000L
        )
        assertEquals(AppLockEngine.EnforcementDecision.Allow, suppressedDecision)

        // Clearing suppression restores strict blocking immediately
        AppLockEngine.setTemporaryGuardSuppression(false)
        assertFalse(AppLockEngine.isTemporaryGuardSuppressed())
        val resumedDecision = AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = targetApp,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 0,
            nowMs = 3_100L
        )
        assertEquals(AppLockEngine.EnforcementDecision.Block(targetApp), resumedDecision)
    }

    @Test
    fun postUnlockGracePreventsDismissRelaunchLoopAndClearsOnExpiryOrScreenOff() {
        val locked = setOf(targetApp)

        // Unlock with 8s post-unlock transition grace window (used by MainViewModel.completeUnlock)
        AppLockEngine.markPackageTemporarilyUnlocked(
            packageName = targetApp,
            nowMs = 10_000L,
            postUnlockGraceMs = AppLockEngine.DEFAULT_POST_UNLOCK_GRACE_MS
        )

        // Transient switch to launcher/recents during moveTaskToBack transition must NOT cause loop
        AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = launcherPkg,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 0,
            nowMs = 10_300L
        )
        assertTrue(
            AppLockEngine.isPackageTemporarilyUnlocked(
                targetApp,
                autoLockSeconds = 0,
                nowMs = 10_600L
            )
        )
        assertEquals(
            AppLockEngine.EnforcementDecision.Allow,
            AppLockEngine.evaluateForegroundTransition(
                foregroundPackage = targetApp,
                ownPackageName = ownPackage,
                lockedPackages = locked,
                settingsLocked = false,
                autoLockSeconds = 0,
                nowMs = 10_700L
            )
        )

        // After grace window expires (> 8s), leaving immediately revokes unlock in Instant mode
        AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = launcherPkg,
            ownPackageName = ownPackage,
            lockedPackages = locked,
            settingsLocked = false,
            autoLockSeconds = 0,
            nowMs = 18_500L
        )
        assertFalse(
            AppLockEngine.isPackageTemporarilyUnlocked(
                targetApp,
                autoLockSeconds = 0,
                nowMs = 18_600L
            )
        )
        assertEquals(
            AppLockEngine.EnforcementDecision.Block(targetApp),
            AppLockEngine.evaluateForegroundTransition(
                foregroundPackage = targetApp,
                ownPackageName = ownPackage,
                lockedPackages = locked,
                settingsLocked = false,
                autoLockSeconds = 0,
                nowMs = 18_700L
            )
        )

        // Screen off immediately clears even an active post-unlock grace window
        AppLockEngine.markPackageTemporarilyUnlocked(
            packageName = targetApp,
            nowMs = 20_000L,
            postUnlockGraceMs = AppLockEngine.DEFAULT_POST_UNLOCK_GRACE_MS
        )
        AppLockEngine.clearUnlockedSessions()
        assertFalse(
            AppLockEngine.isPackageTemporarilyUnlocked(
                targetApp,
                autoLockSeconds = 0,
                nowMs = 20_100L
            )
        )
    }

    @Test
    fun transientKeyboardAndSystemUiDoNotRevokeUnlockedSession() {
        val locked = setOf(targetApp)
        AppLockEngine.markPackageTemporarilyUnlocked(targetApp, nowMs = 3_000L)

        val transientPackages = listOf(
            "com.android.systemui",
            "com.google.android.inputmethod.latin",
            "com.transsion.keyboard"
        )
        for (pkg in transientPackages) {
            assertTrue("Expected $pkg to be treated as transient overlay", AppLockEngine.isTransientOverlayPackage(pkg))
            val decision = AppLockEngine.evaluateForegroundTransition(
                foregroundPackage = pkg,
                ownPackageName = ownPackage,
                lockedPackages = locked,
                settingsLocked = false,
                autoLockSeconds = 0,
                nowMs = 3_200L
            )
            assertEquals(AppLockEngine.EnforcementDecision.Allow, decision)
            assertTrue(
                "Unlocked session for $targetApp must survive transient $pkg",
                AppLockEngine.isPackageTemporarilyUnlocked(targetApp, autoLockSeconds = 0, nowMs = 3_250L)
            )
        }
    }
}
