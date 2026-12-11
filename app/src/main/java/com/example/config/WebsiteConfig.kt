package com.example.config

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/**
 * Centralized App-to-Website URL and deep-link configuration for SmartAi Locker.
 * Updating [WEBSITE_BASE_URL] automatically updates all Dashboard, Settings,
 * Privacy Policy, Terms & Conditions, and Play Store/App Store metadata references.
 */
object WebsiteConfig {

    const val WEBSITE_BASE_URL = "https://smartailocker.app"

    const val WEBSITE_URL = WEBSITE_BASE_URL
    const val FEATURES_URL = "$WEBSITE_BASE_URL/features.html"
    const val ABOUT_URL = "$WEBSITE_BASE_URL/about.html"
    const val PRIVACY_POLICY_URL = "$WEBSITE_BASE_URL/privacy-policy.html"
    const val PRIVACY_POLICY_CLEAN_URL = "$WEBSITE_BASE_URL/privacy-policy"
    const val TERMS_URL = "$WEBSITE_BASE_URL/terms.html"
    const val TERMS_CLEAN_URL = "$WEBSITE_BASE_URL/terms"
    const val CONTACT_URL = "$WEBSITE_BASE_URL/contact.html"

    const val DEEP_LINK_SCHEME = "smartailocker"
    const val DEEP_LINK_PRIVACY_POLICY_URI = "$DEEP_LINK_SCHEME://privacy-policy"
    const val DEEP_LINK_TERMS_URI = "$DEEP_LINK_SCHEME://terms"

    const val EFFECTIVE_DATE = "December 11, 2026"
    const val SUPPORT_EMAIL = "support@smartailocker.app"
    const val PRIVACY_EMAIL = "privacy@smartailocker.app"

    fun openExternalUrl(context: Context, url: String): Boolean {
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrElse {
            Toast.makeText(context, "No browser found to open $url", Toast.LENGTH_SHORT).show()
            false
        }
    }

    fun isPrivacyPolicyIntent(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        val scheme = data.scheme?.lowercase().orEmpty()
        val host = data.host?.lowercase().orEmpty()
        val path = data.path?.lowercase().orEmpty()

        if (scheme == DEEP_LINK_SCHEME &&
            (host == "privacy-policy" || path.contains("privacy-policy"))
        ) {
            return true
        }
        if ((scheme == "https" || scheme == "http") &&
            host == "smartailocker.app" &&
            (path == "/privacy-policy" || path == "/privacy-policy/" || path == "/privacy-policy.html")
        ) {
            return true
        }
        return false
    }

    fun isTermsIntent(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        val scheme = data.scheme?.lowercase().orEmpty()
        val host = data.host?.lowercase().orEmpty()
        val path = data.path?.lowercase().orEmpty()

        if (scheme == DEEP_LINK_SCHEME && (host == "terms" || path.contains("terms"))) {
            return true
        }
        if ((scheme == "https" || scheme == "http") &&
            host == "smartailocker.app" &&
            (path == "/terms" || path == "/terms/" || path == "/terms.html")
        ) {
            return true
        }
        return false
    }
}
