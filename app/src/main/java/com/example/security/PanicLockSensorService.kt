package com.example.security

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

object PanicLockEventBus {
    private val _events = MutableSharedFlow<PanicTriggerReason>(extraBufferCapacity = 4)
    val events: SharedFlow<PanicTriggerReason> = _events.asSharedFlow()

    private val _isMonitoring = MutableStateFlow(false)
    val isMonitoring: StateFlow<Boolean> = _isMonitoring.asStateFlow()

    fun notifyTriggered(reason: PanicTriggerReason) {
        _events.tryEmit(reason)
    }

    fun setMonitoring(active: Boolean) {
        _isMonitoring.value = active
    }
}

/**
 * Central immediate session-clearing routine triggered by PanicLockSensorService
 * and PanicGestureBroadcastReceiver when a shake or face-down gesture is detected.
 */
object PanicSessionClearer {
    fun clearImmediateSession(context: Context) {
        AppLockAccessibilityService.clearUnlockedSessions()
        runCatching {
            val streamDir = File(context.applicationContext.cacheDir, "vault_stream")
            streamDir.listFiles()?.forEach { VaultCryptoManager.secureDeleteFile(it) }
            streamDir.deleteRecursively()
        }
    }
}

/**
 * Package-scoped, non-exported BroadcastReceiver that listens for panic gesture
 * broadcasts from PanicLockSensorService and immediately clears active sessions
 * and triggers the lock callback.
 */
class PanicGestureBroadcastReceiver(
    private val onPanicGestureDetected: (PanicTriggerReason) -> Unit
) : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != PanicLockSensorService.ACTION_PANIC_GESTURE_DETECTED) return
        val reason = intent.getStringExtra(PanicLockSensorService.EXTRA_PANIC_REASON)
            ?.let { name -> PanicTriggerReason.entries.firstOrNull { it.name == name } }
            ?: PanicTriggerReason.FACE_DOWN
        PanicSessionClearer.clearImmediateSession(context)
        onPanicGestureDetected(reason)
    }

    companion object {
        fun createIntentFilter(): IntentFilter =
            IntentFilter(PanicLockSensorService.ACTION_PANIC_GESTURE_DETECTED)
    }
}

/**
 * Android Foreground Service backed by SensorManager that monitors accelerometer
 * and orientation sensors for firm shaking or face-down positioning, broadcasting
 * a panic gesture event, clearing unlocked sessions, and launching the lock screen
 * immediately when the gesture threshold is reached.
 */
class PanicLockSensorService : Service() {

    private var sensorManager: PanicLockSensorManager? = null
    private var isForegroundActive = false

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        sensorManager = PanicLockSensorManager(applicationContext) { reason ->
            handlePanicThresholdReached(reason)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMonitoringAndSelf()
            return START_NOT_STICKY
        }

        promoteToForeground()
        val active = sensorManager?.start() == true
        PanicLockEventBus.setMonitoring(active)
        if (!active) {
            stopMonitoringAndSelf()
        }
        return START_NOT_STICKY
    }

    private fun promoteToForeground() {
        if (isForegroundActive) return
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
            isForegroundActive = true
        }.onFailure { err ->
            Log.w(TAG, "Unable to promote panic sensor service to foreground: ${err.message}")
        }
    }

    private fun handlePanicThresholdReached(reason: PanicTriggerReason) {
        // 1. Disarm sensor monitoring immediately
        sensorManager?.stop()
        PanicLockEventBus.setMonitoring(false)

        // 2. Immediately clear active app-lock sessions and securely wipe decrypted stream cache
        PanicSessionClearer.clearImmediateSession(applicationContext)

        // 3. Emit on in-process event bus AND send package-scoped non-exported broadcast
        PanicLockEventBus.notifyTriggered(reason)
        runCatching {
            val panicBroadcast = Intent(ACTION_PANIC_GESTURE_DETECTED).apply {
                setPackage(applicationContext.packageName)
                putExtra(EXTRA_PANIC_LOCK_TRIGGERED, true)
                putExtra(EXTRA_PANIC_REASON, reason.name)
            }
            applicationContext.sendBroadcast(panicBroadcast)
        }.onFailure { err ->
            Log.w(TAG, "Unable to send panic gesture broadcast: ${err.message}")
        }

        // 4. Bring up the lock screen cleanly even if another protected app was in foreground
        runCatching {
            val lockIntent = Intent(applicationContext, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                putExtra(EXTRA_PANIC_LOCK_TRIGGERED, true)
                putExtra(EXTRA_PANIC_REASON, reason.name)
            }
            startActivity(lockIntent)
        }.onFailure { err ->
            Log.w(TAG, "Unable to launch lock screen activity from service: ${err.message}")
        }

        // 5. Remove foreground notification and stop service until next authenticated unlock
        stopMonitoringAndSelf()
    }

    private fun stopMonitoringAndSelf() {
        sensorManager?.stop()
        PanicLockEventBus.setMonitoring(false)
        if (isForegroundActive) {
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            isForegroundActive = false
        }
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.panic_sensor_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.panic_sensor_channel_description)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = Intent(this, PanicLockSensorService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(getString(R.string.panic_sensor_notification_title))
            .setContentText(getString(R.string.panic_sensor_notification_text))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Pause", stopPendingIntent)
            .build()
    }

    override fun onDestroy() {
        sensorManager?.stop()
        PanicLockEventBus.setMonitoring(false)
        if (isForegroundActive) {
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            isForegroundActive = false
        }
        sensorManager = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "PanicLockSensorService"
        const val CHANNEL_ID = "smartai_panic_sensor_channel"
        const val NOTIFICATION_ID = 7022
        const val ACTION_STOP = "com.example.security.ACTION_STOP_PANIC_SENSOR"
        const val ACTION_PANIC_GESTURE_DETECTED = "com.example.security.ACTION_PANIC_GESTURE_DETECTED"
        const val EXTRA_PANIC_LOCK_TRIGGERED = "EXTRA_PANIC_LOCK_TRIGGERED"
        const val EXTRA_PANIC_REASON = "EXTRA_PANIC_REASON"

        fun start(context: Context) {
            val intent = Intent(context, PanicLockSensorService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { err ->
                Log.w(TAG, "Foreground panic sensor service start fallback: ${err.message}")
                runCatching { context.startService(intent) }
            }
        }

        fun stop(context: Context) {
            PanicLockEventBus.setMonitoring(false)
            runCatching {
                context.stopService(Intent(context, PanicLockSensorService::class.java))
            }.onFailure { err ->
                Log.w(TAG, "Panic sensor service stop skipped: ${err.message}")
            }
        }
    }
}
