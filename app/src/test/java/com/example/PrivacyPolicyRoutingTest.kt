package com.example

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.ui.navigation.VaultRoute
import com.example.ui.screens.PrivacyPolicyConfig
import com.example.viewmodel.AppLockPhase
import com.example.viewmodel.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrivacyPolicyRoutingTest {

    @Test
    fun privacyPolicyRoutesAndIntentMatchingAreAccurate() {
        assertEquals("https://smartailocker.app/privacy-policy", PrivacyPolicyConfig.PUBLIC_PRIVACY_POLICY_URL)
        assertEquals("smartailocker://privacy-policy", PrivacyPolicyConfig.DEEP_LINK_PRIVACY_POLICY_URI)
        assertEquals("/privacy-policy", VaultRoute.ROUTE_PRIVACY_POLICY)

        val deepLinkIntent = Intent(Intent.ACTION_VIEW, Uri.parse(PrivacyPolicyConfig.DEEP_LINK_PRIVACY_POLICY_URI))
        val webUrlIntent = Intent(Intent.ACTION_VIEW, Uri.parse(PrivacyPolicyConfig.PUBLIC_PRIVACY_POLICY_URL))
        val unrelatedIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/other"))

        assertTrue(PrivacyPolicyConfig.isPrivacyPolicyIntent(deepLinkIntent))
        assertTrue(PrivacyPolicyConfig.isPrivacyPolicyIntent(webUrlIntent))
        assertFalse(PrivacyPolicyConfig.isPrivacyPolicyIntent(unrelatedIntent))
    }

    @Test
    fun manifestResolvesPublicPrivacyPolicyIntentsToMainActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager

        val deepLinkIntent = Intent(Intent.ACTION_VIEW, Uri.parse(PrivacyPolicyConfig.DEEP_LINK_PRIVACY_POLICY_URI))
        val deepLinkMatches = pm.queryIntentActivities(deepLinkIntent, 0)
        assertTrue(
            "Expected smartailocker://privacy-policy to resolve to MainActivity",
            deepLinkMatches.any { it.activityInfo.name.endsWith("MainActivity") }
        )

        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(PrivacyPolicyConfig.PUBLIC_PRIVACY_POLICY_URL))
        val webMatches = pm.queryIntentActivities(webIntent, 0)
        assertTrue(
            "Expected https://smartailocker.app/privacy-policy to resolve to MainActivity",
            webMatches.any { it.activityInfo.name.endsWith("MainActivity") }
        )
    }

    @Test
    fun bundledOfflinePrivacyPolicyHtmlAssetExistsWithRequiredDisclosures() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val html = app.assets.open(PrivacyPolicyConfig.PRIVACY_ASSET_FILE).bufferedReader().use { it.readText() }
        assertTrue(html.contains("SmartAi Locker Privacy Policy"))
        assertTrue(html.contains("No Login Required"))
        assertTrue(html.contains("AES-256-GCM"))
        assertTrue(html.contains("PACKAGE_USAGE_STATS"))
        assertTrue(html.contains("AdMob"))
    }

    @Test
    fun privacyPolicyOpensWithoutAuthenticationOrLogin() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(app)

        // Initially unauthenticated (SPLASH / not UNLOCKED)
        assertFalse(vm.lockPhase.value == AppLockPhase.UNLOCKED)
        assertFalse(vm.isPublicPrivacyPolicyOpen.value)

        // Opening public Privacy Policy succeeds immediately without unlocking vault
        vm.openPublicPrivacyPolicy()
        assertTrue(vm.isPublicPrivacyPolicyOpen.value)
        assertFalse(vm.lockPhase.value == AppLockPhase.UNLOCKED)

        vm.closePublicPrivacyPolicy()
        assertFalse(vm.isPublicPrivacyPolicyOpen.value)
    }
}
