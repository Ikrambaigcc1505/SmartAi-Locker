package com.example.update

import androidx.annotation.Keep
import kotlinx.serialization.Serializable
import java.io.File

@Keep
@Serializable
data class AppUpdateManifest(
    val latestVersionCode: Int = 0,
    val latestVersionName: String = "",
    val apkUrl: String = "",
    val storeUrl: String = "",
    val forceUpdate: Boolean = false,
    val releaseNotes: String = "",
    val sha256: String = ""
) {
    fun hasValidUpdateTarget(): Boolean = storeUrl.isNotBlank() || apkUrl.isNotBlank()
}

sealed interface UpdateCheckResult {
    data class UpdateAvailable(
        val manifest: AppUpdateManifest,
        val currentVersionCode: Int,
        val currentVersionName: String
    ) : UpdateCheckResult

    data class UpToDate(
        val currentVersionCode: Int,
        val currentVersionName: String
    ) : UpdateCheckResult

    data class Error(
        val message: String,
        val isOffline: Boolean = false
    ) : UpdateCheckResult
}

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState

    data class Downloading(
        val progressFraction: Float?,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : UpdateDownloadState

    data class Verifying(val fileName: String) : UpdateDownloadState

    data class ReadyToInstall(
        val apkFile: File,
        val fileName: String
    ) : UpdateDownloadState

    data class NeedsUnknownSourcesPermission(
        val apkFile: File,
        val fileName: String,
        val fallbackUrl: String
    ) : UpdateDownloadState

    data class Failed(val message: String) : UpdateDownloadState
}

enum class UpdateInstallLaunchOutcome {
    LAUNCHED_INSTALLER,
    NEEDS_UNKNOWN_SOURCES_PERMISSION,
    FAILED
}
