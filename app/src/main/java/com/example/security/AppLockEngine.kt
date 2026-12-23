package com.example.security

import java.util.concurrent.ConcurrentHashMap

/**
 * Centralized, thread-safe App Lock enforcement engine shared by
 * AppLockAccessibilityService, AppLockMonitorService, BootCompletedReceiver, and MainViewModel.
 *
 * Prevents bypass via Recent Apps, quick re-entry, screen-off resume, or settings toggles.
 */
object AppLockEngine {

    data class UnlockedSession(
        val packageName: String,
        val unlockedAtMs: Long,
        val graceUntilMs: Long = 0L,
        @Volatile var leftForegroundAtMs: Long? = null
    )

    sealed interface EnforcementDecision {
        data object Allow : EnforcementDecision
        data class Block(val targetPackage: String) : EnforcementDecision
    }

    const val DEFAULT_POST_UNLOCK_GRACE_MS = 8_000L
    private const val PROMPT_DEBOUNCE_MS = 650L

    private val settingsPackages = setOf(
        "com.android.settings",
        "com.samsung.android.settings",
        "com.coloros.settings",
        "com.oplus.settings",
        "com.transsion.settings",
        "com.amazon.settings"
    )

    private val transientOverlayPackages = setOf(
        "com.android.systemui",
        "com.google.android.inputmethod.latin",
        "com.android.inputmethod.latin",
        "com.samsung.android.honeyboard",
        "com.touchtype.swiftkey",
        "com.transsion.keyboard",
        "com.emoji.keyboard.touchpal",
        "com.xinshuru.inputmethod",
        "com.facemoji.lite.xiaomi"
    )

    private val unlockedSessions = ConcurrentHashMap<String, UnlockedSession>()

    @Volatile
    private var lastObservedForegroundPackage: String? = null

    @Volatile
    private var lastPromptPackage: String? = null

    @Volatile
    private var lastPromptAtMs: Long = 0L

    @Volatile
    private var temporaryGuardSuppressed: Boolean = false

    fun setTemporaryGuardSuppression(suppressed: Boolean) {
        temporaryGuardSuppressed = suppressed
    }

    fun isTemporaryGuardSuppressed(): Boolean = temporaryGuardSuppressed

    fun isTransientOverlayPackage(packageName: String): Boolean {
        if (packageName in transientOverlayPackages) return true
        val lower = packageName.lowercase()
        return lower.contains(".inputmethod") ||
            lower.endsWith(".keyboard") ||
            lower == "android"
    }

    fun markPackageTemporarilyUnlocked(
        packageName: String,
        nowMs: Long = System.currentTimeMillis(),
        postUnlockGraceMs: Long = 0L
    ) {
        val graceUntil = if (postUnlockGraceMs > 0L) nowMs + postUnlockGraceMs else 0L
        unlockedSessions[packageName] = UnlockedSession(
            packageName = packageName,
            unlockedAtMs = nowMs,
            graceUntilMs = graceUntil,
            leftForegroundAtMs = null
        )
        lastObservedForegroundPackage = packageName
        if (lastPromptPackage == packageName) {
            lastPromptPackage = null
            lastPromptAtMs = 0L
        }
    }

    fun revokePackageUnlock(packageName: String) {
        unlockedSessions.remove(packageName)
        if (lastPromptPackage == packageName) {
            lastPromptPackage = null
            lastPromptAtMs = 0L
        }
    }

    fun isPackageTemporarilyUnlocked(
        packageName: String,
        autoLockSeconds: Int = 0,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val session = unlockedSessions[packageName] ?: return false
        if (nowMs < session.graceUntilMs) return true
        val leftAt = session.leftForegroundAtMs ?: return true
        if (autoLockSeconds <= 0) {
            unlockedSessions.remove(packageName)
            return false
        }
        val elapsedMs = nowMs - leftAt
        return if (elapsedMs >= autoLockSeconds * 1000L) {
            unlockedSessions.remove(packageName)
            false
        } else {
            true
        }
    }

    fun clearUnlockedSessions() {
        unlockedSessions.clear()
        lastPromptPackage = null
        lastPromptAtMs = 0L
        temporaryGuardSuppressed = false
    }

    fun resetPromptCooldown() {
        lastPromptPackage = null
        lastPromptAtMs = 0L
    }

    /**
     * Evaluates a foreground package observation and decides whether to block with authentication.
     *
     * Security guarantees:
     * - Leaving a temporarily unlocked app (to Launcher, Recents, or another app) immediately
     *   revokes its unlock session when autoLockSeconds == 0 (unless inside the short post-unlock
     *   transition grace window that prevents dismiss/re-launch flicker loops), or starts its
     *   background countdown.
     * - Re-entering a locked app after leaving (even within < 1 second) resets the prompt cooldown
     *   so rapid re-entry can never bypass authentication.
     * - Protected system settings packages are enforced whenever settingsLocked is enabled.
     */
    @Synchronized
    fun evaluateForegroundTransition(
        foregroundPackage: String,
        ownPackageName: String,
        lockedPackages: Set<String>,
        settingsLocked: Boolean,
        autoLockSeconds: Int,
        nowMs: Long = System.currentTimeMillis()
    ): EnforcementDecision {
        if (foregroundPackage.isBlank()) return EnforcementDecision.Allow

        // SmartAi Locker itself is never intercepted as an external locked app.
        if (foregroundPackage == ownPackageName) {
            return EnforcementDecision.Allow
        }

        // Do not challenge transient system pickers, MediaStore delete confirmations,
        // or FileProvider external document viewers initiated inside an unlocked vault session.
        if (temporaryGuardSuppressed) {
            return EnforcementDecision.Allow
        }

        // Ignore transient status-bar, notification-shade, and IME/keyboard overlay events
        // so unlocked sessions aren't spuriously revoked when typing or viewing a heads-up notification.
        if (isTransientOverlayPackage(foregroundPackage)) {
            return EnforcementDecision.Allow
        }

        val previousPkg = lastObservedForegroundPackage
        if (previousPkg != null && previousPkg != foregroundPackage) {
            // The user moved away from previousPkg (e.g., to Launcher, Recents, or another app).
            val prevSession = unlockedSessions[previousPkg]
            if (prevSession != null) {
                val insidePostUnlockGrace = nowMs < prevSession.graceUntilMs
                if (autoLockSeconds <= 0 && !insidePostUnlockGrace) {
                    unlockedSessions.remove(previousPkg)
                } else if (prevSession.leftForegroundAtMs == null) {
                    prevSession.leftForegroundAtMs = nowMs
                }
            }
            // Clear prompt debounce whenever foreground changes so rapid re-entry ALWAYS blocks.
            if (lastPromptPackage == previousPkg) {
                lastPromptPackage = null
                lastPromptAtMs = 0L
            }
        }
        lastObservedForegroundPackage = foregroundPackage

        val isProtectedSettings = settingsLocked && settingsPackages.contains(foregroundPackage)
        val shouldLock = isProtectedSettings || lockedPackages.contains(foregroundPackage)
        if (!shouldLock) {
            return EnforcementDecision.Allow
        }

        // Check if package has a still-valid temporary unlock session or active post-unlock grace.
        val session = unlockedSessions[foregroundPackage]
        if (session != null) {
            if (nowMs < session.graceUntilMs) {
                session.leftForegroundAtMs = null
                return EnforcementDecision.Allow
            }
            val leftAt = session.leftForegroundAtMs
            if (leftAt == null) {
                return EnforcementDecision.Allow
            }
            if (autoLockSeconds > 0 && (nowMs - leftAt) < autoLockSeconds * 1000L) {
                session.leftForegroundAtMs = null
                return EnforcementDecision.Allow
            }
            // Expired or instant-lock mode: revoke and challenge!
            unlockedSessions.remove(foregroundPackage)
        }

        // Short debounce only while the lock screen activity is actively launching for the SAME package.
        if (lastPromptPackage == foregroundPackage && (nowMs - lastPromptAtMs) < PROMPT_DEBOUNCE_MS) {
            return EnforcementDecision.Allow
        }

        lastPromptPackage = foregroundPackage
        lastPromptAtMs = nowMs
        return EnforcementDecision.Block(foregroundPackage)
    }

    fun isSettingsPackage(packageName: String): Boolean = settingsPackages.contains(packageName)
}
