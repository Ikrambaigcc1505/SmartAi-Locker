package com.example.security

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import com.example.MainActivity
import com.example.data.SecurityPreferences
import com.example.data.VaultDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AppLockAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName || pkg == "com.android.systemui") return

        serviceScope.launch {
            val prefs = SecurityPreferences(applicationContext).configFlow.first()
            if (!prefs.onboardingCompleted || !prefs.hasMasterPin) return@launch

            val dao = VaultDatabase.getInstance(applicationContext).vaultDao()
            val lockedApps = dao.getLockedAppsOnce()
                .filter { it.isLocked }
                .map { it.packageName }
                .toSet()

            val decision = AppLockEngine.evaluateForegroundTransition(
                foregroundPackage = pkg,
                ownPackageName = packageName,
                lockedPackages = lockedApps,
                settingsLocked = prefs.settingsAppLocked,
                autoLockSeconds = prefs.autoLockSeconds
            )

            if (decision is AppLockEngine.EnforcementDecision.Block) {
                val lockIntent = Intent(applicationContext, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    )
                    putExtra(AppLockMonitorService.EXTRA_LOCKED_TARGET_PACKAGE, decision.targetPackage)
                }
                runCatching {
                    startActivity(lockIntent)
                }.onFailure { err ->
                    Log.w("AppLockAccessibility", "Unable to launch lock screen: ${err.message}")
                }
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    companion object {
        fun markPackageTemporarilyUnlocked(packageName: String) {
            AppLockEngine.markPackageTemporarilyUnlocked(packageName)
        }

        fun isPackageTemporarilyUnlocked(packageName: String): Boolean {
            return AppLockEngine.isPackageTemporarilyUnlocked(packageName)
        }

        fun clearUnlockedSessions() {
            AppLockEngine.clearUnlockedSessions()
        }
    }
}
