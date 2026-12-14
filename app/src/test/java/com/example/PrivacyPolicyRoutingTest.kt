package com.example

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.config.SITE_CONFIG
import com.example.config.WebsiteConfig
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
    fun websiteConfigAndPrivacyRoutesMatchHostedSite() {
        assertEquals("https://ikrambaigcc1505.github.io/SmartAi-Locker", SITE_CONFIG.WEBSITE_BASE_URL)
        assertEquals("https://ikrambaigcc1505.github.io/SmartAi-Locker/", SITE_CONFIG.WEBSITE_URL)
        assertEquals("https://ikrambaigcc1505.github.io/SmartAi-Locker/features.html", SITE_CONFIG.FEATURES_URL)
        assertEquals("https://ikrambaigcc1505.github.io/SmartAi-Locker/about.html", SITE_CONFIG.ABOUT_URL)
        assertEquals("https://ikrambaigcc1505.github.io/SmartAi-Locker/privacy-policy.html", SITE_CONFIG.PRIVACY_POLICY_URL)
        assertEquals("https://ikrambaigcc1505.github.io/SmartAi-Locker/privacy-policy", SITE_CONFIG.PRIVACY_POLICY_CLEAN_URL)
        assertEquals("https://ikrambaigcc1505.github.io/SmartAi-Locker/terms.html", SITE_CONFIG.TERMS_URL)
        assertEquals("https://ikrambaigcc1505.github.io/SmartAi-Locker/terms", SITE_CONFIG.TERMS_CLEAN_URL)
        assertEquals("https://ikrambaigcc1505.github.io/SmartAi-Locker/contact.html", SITE_CONFIG.CONTACT_URL)

        assertEquals(WebsiteConfig.PRIVACY_POLICY_URL, PrivacyPolicyConfig.PUBLIC_PRIVACY_POLICY_URL)
        assertEquals("smartailocker://privacy-policy", PrivacyPolicyConfig.DEEP_LINK_PRIVACY_POLICY_URI)
        assertEquals("/privacy-policy", VaultRoute.ROUTE_PRIVACY_POLICY)

        val deepLinkPrivacy = Intent(Intent.ACTION_VIEW, Uri.parse(WebsiteConfig.DEEP_LINK_PRIVACY_POLICY_URI))
        val webHtmlPrivacy = Intent(Intent.ACTION_VIEW, Uri.parse(WebsiteConfig.PRIVACY_POLICY_URL))
        val webCleanPrivacy = Intent(Intent.ACTION_VIEW, Uri.parse(WebsiteConfig.PRIVACY_POLICY_CLEAN_URL))
        val deepLinkTerms = Intent(Intent.ACTION_VIEW, Uri.parse(WebsiteConfig.DEEP_LINK_TERMS_URI))
        val webHtmlTerms = Intent(Intent.ACTION_VIEW, Uri.parse(WebsiteConfig.TERMS_URL))
        val webCleanTerms = Intent(Intent.ACTION_VIEW, Uri.parse(WebsiteConfig.TERMS_CLEAN_URL))
        val unrelatedIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://ikrambaigcc1505.github.io/Other-Repo/privacy-policy.html"))

        assertTrue(PrivacyPolicyConfig.isPrivacyPolicyIntent(deepLinkPrivacy))
        assertTrue(PrivacyPolicyConfig.isPrivacyPolicyIntent(webHtmlPrivacy))
        assertTrue(PrivacyPolicyConfig.isPrivacyPolicyIntent(webCleanPrivacy))
        assertFalse(PrivacyPolicyConfig.isPrivacyPolicyIntent(unrelatedIntent))
        assertFalse(PrivacyPolicyConfig.isPrivacyPolicyIntent(deepLinkTerms))

        assertTrue(WebsiteConfig.isTermsIntent(deepLinkTerms))
        assertTrue(WebsiteConfig.isTermsIntent(webHtmlTerms))
        assertTrue(WebsiteConfig.isTermsIntent(webCleanTerms))
        assertFalse(WebsiteConfig.isTermsIntent(unrelatedIntent))
        assertFalse(WebsiteConfig.isTermsIntent(deepLinkPrivacy))
    }

    @Test
    fun manifestResolvesPublicPrivacyAndTermsIntentsToMainActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager

        val testUris = listOf(
            WebsiteConfig.DEEP_LINK_PRIVACY_POLICY_URI,
            WebsiteConfig.PRIVACY_POLICY_URL,
            WebsiteConfig.PRIVACY_POLICY_CLEAN_URL,
            WebsiteConfig.DEEP_LINK_TERMS_URI,
            WebsiteConfig.TERMS_URL,
            WebsiteConfig.TERMS_CLEAN_URL
        )

        testUris.forEach { uri ->
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            val matches = pm.queryIntentActivities(intent, 0)
            assertTrue(
                "Expected $uri to resolve to MainActivity",
                matches.any { it.activityInfo.name.endsWith("MainActivity") }
            )
        }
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
