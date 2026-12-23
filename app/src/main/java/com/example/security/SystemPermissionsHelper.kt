package com.example.security

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.text.TextUtils
import androidx.core.content.ContextCompat
import com.example.data.SystemPermissionStatus

object SystemPermissionsHelper {

    fun getStatus(context: Context): SystemPermissionStatus {
        return SystemPermissionStatus(
            usageAccessGranted = hasUsageStatsPermission(context),
            overlayGranted = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false),
            accessibilityEnabled = isAccessibilityServiceEnabled(context),
            accessibilityServiceConnected = AppLockAccessibilityService.isServiceConnected(),
            monitorServiceRunning = AppLockMonitorService.isServiceRunning(),
            deviceAdminEnabled = isDeviceAdminActive(context),
            batteryOptimizationIgnored = isIgnoringBatteryOptimizations(context),
            cameraGranted = runCatching {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false),
            biometricHardwareReady = runCatching {
                BiometricAuthHelper.isBiometricAvailable(context)
            }.getOrDefault(false)
        )
    }

    fun hasUsageStatsPermission(context: Context): Boolean {
        return runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        return runCatching {
            val expectedComponent = ComponentName(context, AppLockAccessibilityService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabledServices)
            while (splitter.hasNext()) {
                val componentName = ComponentName.unflattenFromString(splitter.next())
                if (componentName == expectedComponent) return true
            }
            false
        }.getOrDefault(false)
    }

    fun isDeviceAdminActive(context: Context): Boolean {
        return runCatching {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            val component = ComponentName(context, SmartLockDeviceAdminReceiver::class.java)
            dpm.isAdminActive(component)
        }.getOrDefault(false)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
            pm.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrDefault(false)
    }

    fun openUsageAccessSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        return launchFirstAvailable(
            context = context,
            intents = candidates,
            tag = "UsageAccessSettings",
            unavailableMessage = "Usage Access settings screen is unavailable on this device."
        )
    }

    fun openOverlaySettings(context: Context): Boolean {
        val packageUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri),
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        )
        return launchFirstAvailable(
            context = context,
            intents = candidates,
            tag = "OverlaySettings",
            unavailableMessage = "Display Over Other Apps settings screen is unavailable on this device."
        )
    }

    fun openAccessibilitySettings(context: Context): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        return launchFirstAvailable(
            context = context,
            intents = candidates,
            tag = "AccessibilitySettings",
            unavailableMessage = "Accessibility settings screen is unavailable on this device."
        )
    }

    @SuppressLint("BatteryLife")
    fun openBatteryOptimizationSettings(context: Context): Boolean {
        val packageUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        )
        return launchFirstAvailable(
            context = context,
            intents = candidates,
            tag = "BatterySettings",
            unavailableMessage = "Battery optimization settings screen is unavailable on this device."
        )
    }

    fun openOemAutoStartSettings(context: Context): Boolean {
        val packageUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            // Transsion / Infinix XOS / Tecno HiOS
            Intent().setComponent(
                ComponentName(
                    "com.transsion.phonemaster",
                    "com.cyin.himgr.autostart.AutoStartActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.transsion.phonemaster",
                    "com.transsion.phonemaster.MainActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.transsion.power",
                    "com.transsion.power.PowerMainActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.iqoo.secure",
                    "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"
                )
            ),
            Intent().setComponent(
                ComponentName(
                    "com.samsung.android.lool",
                    "com.samsung.android.sm.ui.battery.BatteryActivity"
                )
            ),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
            Intent(Settings.ACTION_SETTINGS)
        )
        return launchFirstAvailable(
            context = context,
            intents = candidates,
            tag = "OemAutoStartSettings",
            unavailableMessage = "Auto-start settings unavailable on this device."
        )
    }

    fun createDeviceAdminIntent(context: Context): Intent {
        val component = ComponentName(context, SmartLockDeviceAdminReceiver::class.java)
        return Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component)
            putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Protects SmartAi Locker from unauthorized uninstallation."
            )
        }
    }

    fun openConnectivitySettings(context: Context, action: String): Boolean {
        val candidates = listOf(
            Intent(action),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        return launchFirstAvailable(
            context = context,
            intents = candidates,
            tag = "ConnectivitySettings",
            unavailableMessage = "System settings page unavailable on this device."
        )
    }

    private fun launchFirstAvailable(
        context: Context,
        intents: List<Intent>,
        tag: String,
        unavailableMessage: String
    ): Boolean {
        for (candidate in intents) {
            if (context.startActivitySafely(candidate, tag = tag, errorMessage = null)) {
                return true
            }
        }
        context.showToastSafe(unavailableMessage)
        return false
    }
}
