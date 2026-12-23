package com.example

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import com.example.data.SecurityConfigState
import com.example.data.SystemPermissionStatus
import com.example.security.SafeLaunchResult
import com.example.security.createSafeChooserPickerIntent
import com.example.security.extractPickedUris
import com.example.security.safeLaunchDetailed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PickerAndAppGuardTest {

    private class FakeLauncher<I>(
        private val onLaunch: (I) -> Unit
    ) : ActivityResultLauncher<I>() {
        override fun launch(input: I, options: ActivityOptionsCompat?) {
            onLaunch(input)
        }

        override fun unregister() {}

        override val contract: ActivityResultContract<I, *>
            get() = throw UnsupportedOperationException("Not needed in FakeLauncher")
    }

    @Test
    fun fragmentActivityAllowsHighBitRequestCodesWithoutOverflowException() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        // androidx.activity:activity-compose ActivityResultRegistry allocates requestCodes >= 65536.
        // With fragment:1.2.5 this threw: IllegalArgumentException: Can only use lower 16 bits for requestCode
        @Suppress("DEPRECATION")
        activity.startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("*/*"), 0x0001_2345, null)
        // Reaching here without IllegalArgumentException proves fragment:1.5.7 fix is active.
        assertTrue(true)
    }

    @Test
    fun safeLaunchDetailedDistinguishesNotFoundSecurityAndInvalidArgument() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()

        val okLauncher = FakeLauncher<String> { /* success */ }
        assertEquals(SafeLaunchResult.Launched, okLauncher.safeLaunchDetailed(activity, "*/*", "TestOk"))

        val notFoundLauncher = FakeLauncher<String> {
            throw ActivityNotFoundException("no picker")
        }
        val notFoundResult = notFoundLauncher.safeLaunchDetailed(activity, "*/*", "TestNotFound")
        assertTrue(notFoundResult is SafeLaunchResult.NotFound)

        val invalidArgLauncher = FakeLauncher<String> {
            throw IllegalArgumentException("Can only use lower 16 bits for requestCode")
        }
        val invalidArgResult = invalidArgLauncher.safeLaunchDetailed(activity, "*/*", "TestInvalidArg")
        assertTrue(invalidArgResult is SafeLaunchResult.InvalidArgument)

        val securityLauncher = FakeLauncher<String> {
            throw SecurityException("denied")
        }
        val securityResult = securityLauncher.safeLaunchDetailed(activity, "*/*", "TestSecurity")
        assertTrue(securityResult is SafeLaunchResult.SecurityDenied)
    }

    @Test
    fun systemPermissionStatusExposesLiveServiceHealthFlags() {
        val defaultStatus = SystemPermissionStatus()
        assertFalse(defaultStatus.accessibilityServiceConnected)
        assertFalse(defaultStatus.monitorServiceRunning)

        val healthy = SystemPermissionStatus(
            usageAccessGranted = true,
            overlayGranted = true,
            accessibilityEnabled = true,
            accessibilityServiceConnected = true,
            monitorServiceRunning = true,
            batteryOptimizationIgnored = true
        )
        assertTrue(healthy.accessibilityServiceConnected)
        assertTrue(healthy.monitorServiceRunning)
    }

    @Test
    fun createSafeChooserPickerIntentWrapsGetContentWithOpenableAndMultiple() {
        val chooser = createSafeChooserPickerIntent(
            mimeType = "video/*",
            allowMultiple = true,
            chooserTitle = "Select videos"
        )
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals("Select videos", chooser.getStringExtra(Intent.EXTRA_TITLE))
        @Suppress("DEPRECATION")
        val target = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertTrue(target != null)
        assertEquals(Intent.ACTION_GET_CONTENT, target!!.action)
        assertEquals("video/*", target.type)
        assertTrue(target.hasCategory(Intent.CATEGORY_OPENABLE))
        assertTrue(target.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    }

    @Test
    fun extractPickedUrisHandlesNullSingleAndDeduplicatedClipData() {
        assertEquals(emptyList<Uri>(), extractPickedUris(null))

        val uri1 = Uri.parse("content://com.example.provider/media/1")
        val uri2 = Uri.parse("content://com.example.provider/media/2")

        val singleIntent = Intent().apply { data = uri1 }
        assertEquals(listOf(uri1), extractPickedUris(singleIntent))

        val multiIntent = Intent().apply {
            data = uri1
            clipData = ClipData.newRawUri("selected", uri1).apply {
                addItem(ClipData.Item(uri2))
                addItem(ClipData.Item(Uri.EMPTY))
            }
        }
        assertEquals(listOf(uri1, uri2), extractPickedUris(multiIntent))
    }

    @Test
    fun securityDefaultsAreOptInForCameraAndFlagSecure() {
        val defaults = SecurityConfigState()
        assertFalse(defaults.intruderSelfieEnabled)
        assertFalse(defaults.flagSecureEnabled)
    }
}
