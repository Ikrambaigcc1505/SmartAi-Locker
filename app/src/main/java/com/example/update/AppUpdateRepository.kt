package com.example.update

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.security.startActivitySafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

class AppUpdateRepository(private val context: Context) {

    private val appContext = context.applicationContext

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun isNetworkAvailable(): Boolean {
        return runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeNetwork = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(false)
    }

    fun parseManifest(rawJson: String): AppUpdateManifest {
        return json.decodeFromString(AppUpdateManifest.serializer(), rawJson)
    }

    fun evaluateVersion(
        manifest: AppUpdateManifest,
        currentVersionCode: Int,
        currentVersionName: String
    ): UpdateCheckResult {
        if (manifest.latestVersionCode <= 0 || manifest.latestVersionName.isBlank()) {
            return UpdateCheckResult.Error("Invalid update manifest received from server.")
        }
        return if (manifest.latestVersionCode > currentVersionCode && manifest.hasValidUpdateTarget()) {
            UpdateCheckResult.UpdateAvailable(
                manifest = manifest,
                currentVersionCode = currentVersionCode,
                currentVersionName = currentVersionName
            )
        } else {
            UpdateCheckResult.UpToDate(
                currentVersionCode = currentVersionCode,
                currentVersionName = currentVersionName
            )
        }
    }

    suspend fun checkForUpdates(
        manifestUrl: String = BuildConfig.UPDATE_MANIFEST_URL,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
        currentVersionName: String = BuildConfig.VERSION_NAME
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        if (!isNetworkAvailable()) {
            return@withContext UpdateCheckResult.Error(
                message = "No internet connection. Connect to check for updates.",
                isOffline = true
            )
        }
        val parsedUrl = runCatching { URL(manifestUrl.trim()) }.getOrNull()
        if (parsedUrl == null || (parsedUrl.protocol != "https" && parsedUrl.protocol != "http")) {
            return@withContext UpdateCheckResult.Error("Update manifest URL is not configured.")
        }

        var connection: HttpURLConnection? = null
        try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "SmartAiLocker/$currentVersionName (Android)")
            }

            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext UpdateCheckResult.Error(
                    message = "Update check returned HTTP $code."
                )
            }

            val body = BufferedInputStream(connection.inputStream).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buf)
                    if (read == -1) break
                    total += read
                    if (total > MAX_MANIFEST_BYTES) {
                        throw IOException("Version manifest exceeded maximum allowed size.")
                    }
                    out.write(buf, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }

            val manifest = parseManifest(body)
            evaluateVersion(
                manifest = manifest,
                currentVersionCode = currentVersionCode,
                currentVersionName = currentVersionName
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            UpdateCheckResult.Error("Update check timed out. Please try again.", isOffline = false)
        } catch (_: UnknownHostException) {
            UpdateCheckResult.Error("Unable to reach update server.", isOffline = true)
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed: ${e.message}")
            UpdateCheckResult.Error("Unable to check for updates right now.")
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    fun openStoreOrWebUpdate(uiContext: Context, manifest: AppUpdateManifest): Boolean {
        val storeTarget = manifest.storeUrl.trim()
        if (storeTarget.isNotEmpty()) {
            // Try native market:// Play Store intent if storeUrl points to Play Store and Store app exists
            val playId = Uri.parse(storeTarget).getQueryParameter("id")
            if (!playId.isNullOrBlank() && storeTarget.contains("play.google.com", ignoreCase = true)) {
                val marketIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=$playId")
                ).apply {
                    setPackage("com.android.vending")
                }
                val canResolvePlay = runCatching {
                    marketIntent.resolveActivity(uiContext.packageManager) != null
                }.getOrDefault(false)
                if (canResolvePlay && uiContext.startActivitySafely(
                        intent = marketIntent,
                        tag = TAG,
                        errorMessage = ""
                    )
                ) {
                    return true
                }
            }

            val webStoreIntent = Intent(Intent.ACTION_VIEW, Uri.parse(storeTarget))
            if (uiContext.startActivitySafely(
                    intent = webStoreIntent,
                    tag = TAG,
                    errorMessage = "No browser or store app available to open update link."
                )
            ) {
                return true
            }
        }

        val apkFallback = manifest.apkUrl.trim()
        if (apkFallback.isNotEmpty()) {
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(apkFallback))
            return uiContext.startActivitySafely(
                intent = browserIntent,
                tag = TAG,
                errorMessage = "No browser available to download update."
            )
        }
        return false
    }

    suspend fun downloadApk(
        manifest: AppUpdateManifest,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
        onVerifying: (fileName: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val apkUrl = manifest.apkUrl.trim()
        val parsedUrl = runCatching { URL(apkUrl) }.getOrNull()
        if (parsedUrl == null || (parsedUrl.protocol != "https" && parsedUrl.protocol != "http")) {
            return@withContext Result.failure(IllegalArgumentException("Invalid APK download URL."))
        }

        val updatesDir = File(appContext.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        // Clean stale APKs before downloading
        updatesDir.listFiles()?.forEach { old -> runCatching { old.delete() } }

        val safeVersion = manifest.latestVersionName
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { manifest.latestVersionCode.toString() }
        val finalFileName = "SmartAiLocker-v$safeVersion-${manifest.latestVersionCode}.apk"
        val partFile = File(updatesDir, "$finalFileName.part")
        val finalFile = File(updatesDir, finalFileName)

        var connection: HttpURLConnection? = null
        try {
            connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = DOWNLOAD_READ_TIMEOUT_MS
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", "SmartAiLocker/${BuildConfig.VERSION_NAME} (Android)")
            }

            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext Result.failure(IOException("APK download failed with HTTP $code."))
            }

            val totalBytes = connection.contentLengthLong
            var downloadedBytes = 0L
            var lastReportedBytes = 0L

            BufferedInputStream(connection.inputStream).use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (downloadedBytes - lastReportedBytes >= 64 * 1024 || read < buffer.size) {
                            lastReportedBytes = downloadedBytes
                            onProgress(downloadedBytes, totalBytes)
                        }
                    }
                    output.flush()
                }
            }

            if (!partFile.exists() || partFile.length() <= 0L) {
                runCatching { partFile.delete() }
                return@withContext Result.failure(IOException("Downloaded APK file is empty."))
            }

            val expectedSha = manifest.sha256.trim()
            if (expectedSha.isNotEmpty()) {
                onVerifying(finalFileName)
                val actualSha = computeSha256Hex(partFile)
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    runCatching { partFile.delete() }
                    return@withContext Result.failure(
                        SecurityException("SHA-256 verification failed for downloaded APK.")
                    )
                }
            }

            if (finalFile.exists()) {
                runCatching { finalFile.delete() }
            }
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                runCatching { partFile.delete() }
            }
            Result.success(finalFile)
        } catch (ce: CancellationException) {
            runCatching { partFile.delete() }
            throw ce
        } catch (e: Exception) {
            runCatching { partFile.delete() }
            Log.w(TAG, "APK download failed: ${e.message}", e)
            Result.failure(e)
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    fun computeSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun canInstallUnknownApps(uiContext: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return runCatching {
            uiContext.packageManager.canRequestPackageInstalls()
        }.getOrDefault(false)
    }

    fun openUnknownAppSourcesSettings(uiContext: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manageIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${uiContext.packageName}")
            )
            if (uiContext.startActivitySafely(intent = manageIntent, tag = TAG, errorMessage = "")) {
                return true
            }
        }
        val appDetailsIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${uiContext.packageName}")
        )
        return uiContext.startActivitySafely(
            intent = appDetailsIntent,
            tag = TAG,
            errorMessage = "Unable to open Install Unknown Apps settings on this device."
        )
    }

    fun launchApkInstaller(uiContext: Context, apkFile: File): UpdateInstallLaunchOutcome {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return UpdateInstallLaunchOutcome.FAILED
        }
        if (!canInstallUnknownApps(uiContext)) {
            return UpdateInstallLaunchOutcome.NEEDS_UNKNOWN_SOURCES_PERMISSION
        }

        val apkUri = runCatching {
            FileProvider.getUriForFile(
                uiContext,
                "${uiContext.packageName}.fileprovider",
                apkFile
            )
        }.getOrElse { err ->
            Log.w(TAG, "FileProvider URI failed for APK: ${err.message}", err)
            return UpdateInstallLaunchOutcome.FAILED
        }

        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return if (uiContext.startActivitySafely(
                intent = installIntent,
                tag = TAG,
                errorMessage = "Unable to open Android package installer."
            )
        ) {
            UpdateInstallLaunchOutcome.LAUNCHED_INSTALLER
        } else {
            UpdateInstallLaunchOutcome.FAILED
        }
    }

    companion object {
        private const val TAG = "AppUpdateRepository"
        private const val UPDATES_SUBDIR = "updates"
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 8_000
        private const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
        private const val MAX_MANIFEST_BYTES = 256 * 1024
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
