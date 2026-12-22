package com.example.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class InstalledAppsRepository(private val context: Context) {

    suspend fun loadInstalledApps(lockedPackageNames: Set<String>): List<InstalledAppInfo> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }

            val resolved = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(
                        launcherIntent,
                        PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
                }
            }.getOrElse { emptyList() }

            val seen = HashSet<String>()
            val results = mutableListOf<InstalledAppInfo>()

            for (info in resolved) {
                val appInfo = info.activityInfo?.applicationInfo ?: continue
                val pkg = appInfo.packageName ?: continue
                if (pkg == context.packageName || !seen.add(pkg)) continue

                val appName = runCatching {
                    info.loadLabel(pm).toString().takeIf { it.isNotBlank() }
                }.getOrNull() ?: pkg
                val icon = runCatching { info.loadIcon(pm) }.getOrNull()
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0

                results += InstalledAppInfo(
                    packageName = pkg,
                    appName = appName,
                    icon = icon,
                    isSystemApp = isSystem,
                    isLocked = lockedPackageNames.contains(pkg)
                )
            }

            // Fallback to getInstalledApplications if queryIntentActivities returned empty on restricted OEM ROMs
            if (results.isEmpty()) {
                val installedApps = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getInstalledApplications(0)
                    }
                }.getOrElse { emptyList() }

                for (appInfo in installedApps) {
                    val pkg = appInfo.packageName ?: continue
                    if (pkg == context.packageName || !seen.add(pkg)) continue
                    val hasLaunchIntent = runCatching {
                        pm.getLaunchIntentForPackage(pkg) != null
                    }.getOrDefault(false)
                    if (!hasLaunchIntent) continue

                    val appName = runCatching {
                        pm.getApplicationLabel(appInfo).toString().takeIf { it.isNotBlank() }
                    }.getOrNull() ?: pkg
                    val icon = runCatching { pm.getApplicationIcon(appInfo) }.getOrNull()
                    val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0

                    results += InstalledAppInfo(
                        packageName = pkg,
                        appName = appName,
                        icon = icon,
                        isSystemApp = isSystem,
                        isLocked = lockedPackageNames.contains(pkg)
                    )
                }
            }

            results.sortedWith(
                compareByDescending<InstalledAppInfo> { it.isLocked }
                    .thenBy { it.appName.lowercase() }
            )
        }
}
