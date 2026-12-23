package com.example.security

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.SecurityConfigState
import com.example.data.SecurityPreferences
import com.example.data.VaultDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AppLockMonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null
    private var observerJob: Job? = null

    @Volatile
    private var cachedLockedPackages: Set<String> = emptySet()

    @Volatile
    private var cachedConfig: SecurityConfigState = SecurityConfigState()

    @Volatile
    private var lastQueriedForegroundPackage: String? = null

    @Volatile
    private var hasHydratedState: Boolean = false

    @Volatile
    private var screenInteractive: Boolean = true

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    AppLockEngine.clearUnlockedSessions()
                    lastQueriedForegroundPackage = null
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    screenInteractive = true
                    AppLockEngine.resetPromptCooldown()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val notification = buildNotification()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to promote monitor service to foreground: ${err.message}")
            isRunning = false
            stopSelf()
            return
        }
        isRunning = true

        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        screenInteractive = powerManager?.isInteractive != false

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(
            this,
            screenStateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        startStateObservers()
    }

    private fun startStateObservers() {
        observerJob?.cancel()
        observerJob = scope.launch {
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
                        hasHydratedState = true
                    }
            }
        }
    }

    private suspend fun hydrateStateIfNeeded() {
        if (hasHydratedState) return
        runCatching {
            cachedConfig = SecurityPreferences(applicationContext).configFlow.first()
            cachedLockedPackages = VaultDatabase.getInstance(applicationContext)
                .vaultDao()
                .getLockedAppsOnce()
                .filter { it.isLocked }
                .map { it.packageName }
                .toSet()
            hasHydratedState = true
        }.onFailure { err ->
            Log.w(TAG, "Cold-start monitor hydration failed: ${err.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startMonitoringLoop()
        return START_STICKY
    }

    private fun startMonitoringLoop() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            while (isActive) {
                if (screenInteractive) {
                    runCatching { checkForegroundApp() }
                    delay(POLL_INTERVAL_INTERACTIVE_MS)
                } else {
                    delay(POLL_INTERVAL_IDLE_MS)
                }
            }
        }
    }

    private suspend fun checkForegroundApp() {
        hydrateStateIfNeeded()
        val cfg = cachedConfig
        if (!cfg.onboardingCompleted || !cfg.hasMasterPin) return
        if (!SystemPermissionsHelper.hasUsageStatsPermission(applicationContext)) return
        // Suppress polling only when AccessibilityService is actively connected & bound.
        // If an OEM battery killer froze/unbound the service, keep polling as resilient backup.
        if (AppLockAccessibilityService.isServiceConnected()) return

        val lockedSet = cachedLockedPackages
        if (lockedSet.isEmpty() && !cfg.settingsAppLocked) return

        val pkg = queryRecentForegroundPackage() ?: lastQueriedForegroundPackage ?: return
        lastQueriedForegroundPackage = pkg

        val decision = AppLockEngine.evaluateForegroundTransition(
            foregroundPackage = pkg,
            ownPackageName = packageName,
            lockedPackages = lockedSet,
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
                putExtra(EXTRA_LOCKED_TARGET_PACKAGE, decision.targetPackage)
            }
            runCatching {
                startActivity(lockIntent)
            }.onFailure { err ->
                Log.w(TAG, "Unable to present lock challenge from monitor service: ${err.message}")
            }
        }
    }

    private fun queryRecentForegroundPackage(): String? {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val end = System.currentTimeMillis()
        val lookback = if (lastQueriedForegroundPackage == null) INITIAL_LOOKBACK_MS else RECENT_LOOKBACK_MS
        val events = usm.queryEvents(end - lookback, end)
        val event = UsageEvents.Event()
        var latestPkg: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            @Suppress("DEPRECATION")
            val isResumed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
            } else {
                event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            }
            if (isResumed && !event.packageName.isNullOrBlank()) {
                latestPkg = event.packageName
            }
        }
        return latestPkg
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "SmartAi App Guard",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.monitor_service_description)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("App & Vault guard running locally")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        runCatching { unregisterReceiver(screenStateReceiver) }
        monitorJob?.cancel()
        observerJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AppLockMonitorService"
        private const val CHANNEL_ID = "smartai_app_guard_channel"
        private const val NOTIFICATION_ID = 7021
        private const val POLL_INTERVAL_INTERACTIVE_MS = 300L
        private const val POLL_INTERVAL_IDLE_MS = 1_500L
        private const val RECENT_LOOKBACK_MS = 10_000L
        private const val INITIAL_LOOKBACK_MS = 60_000L
        const val EXTRA_LOCKED_TARGET_PACKAGE = "EXTRA_LOCKED_TARGET_PACKAGE"

        @Volatile
        private var isRunning: Boolean = false

        fun isServiceRunning(): Boolean = isRunning

        fun startIfPermitted(context: Context) {
            if (!SystemPermissionsHelper.hasUsageStatsPermission(context)) return
            val intent = Intent(context, AppLockMonitorService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { err ->
                Log.w(TAG, "Background FGS start deferred: ${err.message}")
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, AppLockMonitorService::class.java))
            }
        }
    }
}
