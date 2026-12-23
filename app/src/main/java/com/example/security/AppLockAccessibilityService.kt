package com.example.security

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.data.SecurityConfigState
import com.example.data.SecurityPreferences
import com.example.data.VaultDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class AppLockAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observerJob: Job? = null

    @Volatile
    private var cachedConfig: SecurityConfigState = SecurityConfigState()

    @Volatile
    private var cachedLockedPackages: Set<String> = emptySet()

    @Volatile
    private var hydrated: Boolean = false

    private val hydrateLock = Any()

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    AppLockEngine.clearUnlockedSessions()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    AppLockEngine.resetPromptCooldown()
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isConnected = true
        Log.i(TAG, "AppLockAccessibilityService connected")

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                screenStateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }

        startStateObservers()
        serviceScope.launch {
            ensureHydrated()
            if ((cachedLockedPackages.isNotEmpty() || cachedConfig.settingsAppLocked) &&
                SystemPermissionsHelper.hasUsageStatsPermission(applicationContext)
            ) {
                AppLockMonitorService.startIfPermitted(applicationContext)
            }
        }
    }

    private fun startStateObservers() {
        observerJob?.cancel()
        observerJob = serviceScope.launch {
            launch {
                SecurityPreferences(applicationContext).configFlow.collect { cfg ->
                    cachedConfig = cfg
                }
            }
            launch {
                VaultDatabase.getInstance(applicationContext)
                    .vaultDao()
                    .observeLockedApps()
                    .collect { apps ->
                        cachedLockedPackages = apps
                            .filter { it.isLocked }
                            .map { it.packageName }
                            .toSet()
                        hydrated = true
                    }
            }
        }
    }

    private fun ensureHydrated() {
        if (hydrated) return
        synchronized(hydrateLock) {
            if (hydrated) return
            runCatching {
                runBlocking(Dispatchers.IO) {
                    cachedConfig = SecurityPreferences(applicationContext).configFlow.first()
                    cachedLockedPackages = VaultDatabase.getInstance(applicationContext)
                        .vaultDao()
                        .getLockedAppsOnce()
                        .filter { it.isLocked }
                        .map { it.packageName }
                        .toSet()
                    hydrated = true
                }
            }.onFailure { err ->
                Log.w(TAG, "Cold-start hydration failed: ${err.message}")
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return
        }

        // Read only package name (never screen text or window content) to respect canRetrieveWindowContent="false".
        val eventPkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }
        val pkg = eventPkg
            ?: if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            ?: return

        if (pkg == packageName || AppLockEngine.isTransientOverlayPackage(pkg)) return

        if (!hydrated) {
            serviceScope.launch {
                ensureHydrated()
                evaluateAndBlock(pkg)
            }
        } else {
            evaluateAndBlock(pkg)
        }
    }

    private fun evaluateAndBlock(pkg: String) {
        val cfg = cachedConfig
        if (!cfg.onboardingCompleted || !cfg.hasMasterPin) return

        val decision = AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = pkg,
            ownPackageName = packageName,
            lockedPackages = cachedLockedPackages,
            settingsLocked = cfg.settingsAppLocked,
            autoLockSeconds = cfg.autoLockSeconds
        )

        if (decision is AppLockEngine.EnforcementDecision.Block) {
            val lockIntent = Intent(applicationContext, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                putExtra(AppLockMonitorService.EXTRA_LOCKED_TARGET_PACKAGE, decision.targetPackage)
            }
            runCatching {
                startActivity(lockIntent)
            }.onFailure { err ->
                Log.w(TAG, "Unable to launch lock screen for ${decision.targetPackage}: ${err.message}")
            }
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        isConnected = false
        Log.i(TAG, "AppLockAccessibilityService unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isConnected = false
        runCatching { unregisterReceiver(screenStateReceiver) }
        observerJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AppLockAccessibility"

        @Volatile
        private var isConnected: Boolean = false

        fun isServiceConnected(): Boolean = isConnected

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
