package com.example.config

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.security.startActivitySafely

/**
 * Centralized App-to-Website URL and deep-link configuration (`SITE_CONFIG` / [WebsiteConfig]).
 * Updating [WEBSITE_BASE_URL] automatically updates all Dashboard, Settings,
 * Lock Screen, Onboarding, Privacy Policy, and Terms & Conditions references.
 */
typealias SITE_CONFIG = WebsiteConfig

object WebsiteConfig {

    const val WEBSITE_BASE_URL = "https://ikrambaigcc1505.github.io/SmartAi-Locker"

    const val WEBSITE_URL = "$WEBSITE_BASE_URL/"
    const val FEATURES_URL = "$WEBSITE_BASE_URL/features.html"
    const val ABOUT_URL = "$WEBSITE_BASE_URL/about.html"
    const val PRIVACY_POLICY_URL = "$WEBSITE_BASE_URL/privacy-policy.html"
    const val PRIVACY_POLICY_CLEAN_URL = "$WEBSITE_BASE_URL/privacy-policy"
    const val TERMS_URL = "$WEBSITE_BASE_URL/terms.html"
    const val TERMS_CLEAN_URL = "$WEBSITE_BASE_URL/terms"
    const val CONTACT_URL = "$WEBSITE_BASE_URL/contact.html"
    const val VERSION_MANIFEST_URL = "$WEBSITE_BASE_URL/version.json"

    const val DEEP_LINK_SCHEME = "smartailocker"
    const val DEEP_LINK_PRIVACY_POLICY_URI = "$DEEP_LINK_SCHEME://privacy-policy"
    const val DEEP_LINK_TERMS_URI = "$DEEP_LINK_SCHEME://terms"

    const val EFFECTIVE_DATE = "December 14, 2026"
    const val SUPPORT_EMAIL = "support@smartailocker.app"
    const val PRIVACY_EMAIL = "privacy@smartailocker.app"

    private val configuredHost: String
        get() = Uri.parse(WEBSITE_BASE_URL).host?.lowercase().orEmpty()

    private val configuredBasePath: String
        get() = Uri.parse(WEBSITE_BASE_URL).path?.lowercase()?.trimEnd('/').orEmpty()

    fun openExternalUrl(context: Context, url: String): Boolean {
        val intent = runCatching {
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
        }.getOrNull() ?: return false
        return context.startActivitySafely(
            intent = intent,
            tag = "WebsiteConfig",
            errorMessage = "Opening offline policy view (no browser available)"
        )
    }

    fun openPrivacyPolicy(context: Context, onOfflineFallback: () -> Unit) {
        if (!openExternalUrl(context, PRIVACY_POLICY_URL)) {
            onOfflineFallback()
        }
    }

    fun isPrivacyPolicyIntent(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        val scheme = data.scheme?.lowercase().orEmpty()
        val host = data.host?.lowercase().orEmpty()
        val path = data.path?.lowercase().orEmpty().trimEnd('/')

        if (scheme == DEEP_LINK_SCHEME &&
            (host == "privacy-policy" || path.endsWith("privacy-policy"))
        ) {
            return true
        }
        val expectedHost = configuredHost
        val basePath = configuredBasePath
        if ((scheme == "https" || scheme == "http") &&
            expectedHost.isNotEmpty() &&
            host == expectedHost &&
            (path == "$basePath/privacy-policy" || path == "$basePath/privacy-policy.html")
        ) {
            return true
        }
        return false
    }

    fun isTermsIntent(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        val scheme = data.scheme?.lowercase().orEmpty()
        val host = data.host?.lowercase().orEmpty()
        val path = data.path?.lowercase().orEmpty().trimEnd('/')

        if (scheme == DEEP_LINK_SCHEME &&
            (host == "terms" || path.endsWith("terms"))
        ) {
            return true
        }
        val expectedHost = configuredHost
        val basePath = configuredBasePath
        if ((scheme == "https" || scheme == "http") &&
            expectedHost.isNotEmpty() &&
            host == expectedHost &&
            (path == "$basePath/terms" || path == "$basePath/terms.html")
        ) {
            return true
        }
        return false
    }
}
