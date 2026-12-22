package com.example

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.example.config.WebsiteConfig
import com.example.security.findActivity
import com.example.security.findFragmentActivity
import com.example.security.startActivitySafely
import com.example.update.AppUpdateManifest
import com.example.update.AppUpdateRepository
import com.example.update.UpdateCheckResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdateRepositoryTest {

    @Test
    fun parseManifestHandlesAllFieldsAndUnknownKeys() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = AppUpdateRepository(app)

        val json = """
            {
              "latestVersionCode": 5,
              "latestVersionName": "1.2.0",
              "apkUrl": "https://example.com/app.apk",
              "storeUrl": "https://play.google.com/store/apps/details?id=com.aistudio.smartailocker.kxmpzq",
              "forceUpdate": true,
              "releaseNotes": "Security hardening and faster video vault.",
              "sha256": "abc123",
              "extraFutureKey": "ignored"
            }
        """.trimIndent()

        val manifest = repo.parseManifest(json)
        assertEquals(5, manifest.latestVersionCode)
        assertEquals("1.2.0", manifest.latestVersionName)
        assertEquals("https://example.com/app.apk", manifest.apkUrl)
        assertTrue(manifest.forceUpdate)
        assertEquals("abc123", manifest.sha256)
        assertTrue(manifest.hasValidUpdateTarget())
    }

    @Test
    fun evaluateVersionDetectsUpgradeAndUpToDateStates() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = AppUpdateRepository(app)

        val newerManifest = AppUpdateManifest(
            latestVersionCode = 2,
            latestVersionName = "1.0.1",
            storeUrl = "https://play.google.com/store/apps/details?id=com.aistudio.smartailocker.kxmpzq",
            forceUpdate = false,
            releaseNotes = "Bug fixes"
        )
        val upgradeResult = repo.evaluateVersion(newerManifest, currentVersionCode = 1, currentVersionName = "1.0.0")
        assertTrue(upgradeResult is UpdateCheckResult.UpdateAvailable)

        val sameResult = repo.evaluateVersion(newerManifest, currentVersionCode = 2, currentVersionName = "1.0.1")
        assertTrue(sameResult is UpdateCheckResult.UpToDate)

        val noUrlManifest = newerManifest.copy(storeUrl = "", apkUrl = "")
        val invalidTargetResult = repo.evaluateVersion(noUrlManifest, currentVersionCode = 1, currentVersionName = "1.0.0")
        assertTrue(invalidTargetResult is UpdateCheckResult.UpToDate)
    }

    @Test
    fun computeSha256AndFileProviderResolveForCachedApk() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = AppUpdateRepository(app)
        val updatesDir = File(app.cacheDir, "updates").apply { mkdirs() }
        val dummyApk = File(updatesDir, "test_update.apk")
        val content = "smartai-locker-apk-payload".toByteArray()
        dummyApk.writeBytes(content)

        val expectedHex = MessageDigest.getInstance("SHA-256")
            .digest(content)
            .joinToString("") { "%02x".format(it) }
        assertEquals(expectedHex, repo.computeSha256Hex(dummyApk))

        val contentUri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", dummyApk)
        assertTrue(contentUri.toString().contains("app_updates/test_update.apk"))
        dummyApk.delete()
    }

    @Test
    fun buildConfigVersioningAndManifestUrlAreValid() {
        assertTrue(BuildConfig.VERSION_CODE >= 1)
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())
        assertEquals(WebsiteConfig.VERSION_MANIFEST_URL, BuildConfig.UPDATE_MANIFEST_URL)
        assertEquals("https://ikrambaigcc1505.github.io/SmartAi-Locker/version.json", BuildConfig.UPDATE_MANIFEST_URL)
    }

    @Test
    fun contextSafetyHelpersNeverCrashOnApplicationContextOrUnresolvableIntent() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val wrapped = ContextWrapper(app)
        assertNull(wrapped.findActivity())
        assertNull(wrapped.findFragmentActivity())

        val throwingWrapper = object : ContextWrapper(app) {
            override fun getApplicationContext(): android.content.Context = this
            override fun startActivity(intent: Intent?) {
                throw android.content.ActivityNotFoundException("No handler")
            }
        }
        val bogusIntent = Intent("com.example.NON_EXISTENT_ACTION_99999")
        assertFalse(throwingWrapper.startActivitySafely(bogusIntent, tag = "Test", errorMessage = ""))
    }
}
