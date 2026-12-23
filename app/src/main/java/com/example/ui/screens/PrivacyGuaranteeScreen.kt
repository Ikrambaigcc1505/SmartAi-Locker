package com.example.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ads.AdManager
import com.example.config.WebsiteConfig
import com.example.security.findActivity
import com.example.security.showToastSafe
import com.example.ui.components.GlassCard
import com.example.ui.theme.LocalVaultColors

object PrivacyPolicyConfig {
    const val PUBLIC_PRIVACY_POLICY_URL = WebsiteConfig.PRIVACY_POLICY_URL
    const val PUBLIC_PRIVACY_POLICY_CLEAN_URL = WebsiteConfig.PRIVACY_POLICY_CLEAN_URL
    const val PUBLIC_TERMS_URL = WebsiteConfig.TERMS_URL
    const val DEEP_LINK_PRIVACY_POLICY_URI = WebsiteConfig.DEEP_LINK_PRIVACY_POLICY_URI
    const val IN_APP_PRIVACY_ROUTE = "/privacy-policy"
    const val PRIVACY_ASSET_FILE = "privacy-policy.html"
    const val EFFECTIVE_DATE = WebsiteConfig.EFFECTIVE_DATE
    const val CONTACT_EMAIL = WebsiteConfig.PRIVACY_EMAIL

    fun isPrivacyPolicyIntent(intent: Intent?): Boolean = WebsiteConfig.isPrivacyPolicyIntent(intent)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyGuaranteeScreen(
    adManager: AdManager,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val vaultColors = LocalVaultColors.current
    var consentStatus by remember { mutableStateOf(adManager.consentReadyStatus) }

    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Privacy Policy") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("privacy_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("privacy_policy_screen"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Public Route & Zero-Login Banner
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), highlightBorder = true) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Public,
                            contentDescription = null,
                            tint = vaultColors.verified
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "SmartAi Locker Privacy Policy",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "Effective ${WebsiteConfig.EFFECTIVE_DATE} • Publicly Accessible (No Login Required)",
                                style = MaterialTheme.typography.labelSmall,
                                color = vaultColors.verified
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "Hosted Policy: ${WebsiteConfig.PRIVACY_POLICY_URL}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("privacy_public_url_text")
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Terms URL: ${WebsiteConfig.TERMS_URL}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "App Deep Link: ${WebsiteConfig.DEEP_LINK_PRIVACY_POLICY_URI}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val copied = runCatching {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(
                                        ClipData.newPlainText(
                                            "SmartAi Locker Privacy Policy URL",
                                            WebsiteConfig.PRIVACY_POLICY_URL
                                        )
                                    )
                                    cm != null
                                }.getOrDefault(false)
                                context.showToastSafe(
                                    if (copied) "Privacy Policy URL copied" else "Unable to copy URL to clipboard"
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("privacy_copy_url_button")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Copy URL")
                        }
                        OutlinedButton(
                            onClick = { WebsiteConfig.openExternalUrl(context, WebsiteConfig.PRIVACY_POLICY_URL) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("privacy_open_web_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Web Policy")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { WebsiteConfig.openExternalUrl(context, WebsiteConfig.TERMS_URL) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("privacy_open_terms_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Terms of Service")
                        }
                        OutlinedButton(
                            onClick = { WebsiteConfig.openExternalUrl(context, WebsiteConfig.WEBSITE_URL) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("privacy_open_website_button")
                        ) {
                            Icon(Icons.Default.Public, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Website")
                        }
                    }
                }
            }

            // 1. Offline & Zero-Account Architecture
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.CloudOff,
                            contentDescription = null,
                            tint = vaultColors.verified
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "1. 100% Local & Serverless Vault",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "SmartAi Locker operates completely offline for all personal vault features. We do not require user accounts or logins, do not operate cloud storage servers, and never upload your hidden photos, videos, audio recordings, documents, locked-app lists, PINs, patterns, or intruder logs off your device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 2. Local Vault Encryption & Storage Handling
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "2. Local Vault Files & Encryption",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    PrivacyBullet(
                        "Envelope AES-256-GCM Media Encryption",
                        "Each hidden photo, video, audio file, or document is encrypted with a unique 256-bit Data Encryption Key wrapped by your device's hardware-backed Android Keystore Master Key, stored strictly inside SmartAi Locker's private app sandbox."
                    )
                    PrivacyBullet(
                        "Atomic Hide & Gallery Removal",
                        "When you hide a file, SmartAi Locker verifies the encrypted vault copy first and then removes the original file from public storage/Gallery via Android Storage Access Framework or MediaStore delete confirmation. If deletion is denied or fails, the hide operation rolls back cleanly."
                    )
                    PrivacyBullet(
                        "PIN, Pattern & Recovery Hashing",
                        "Master PINs, Decoy PINs, 3x3 Patterns, and offline recovery answers are hashed locally using PBKDF2-HMAC-SHA256 (100,000 iterations) with unique 128-bit cryptographic salts. Plaintext secrets are never stored."
                    )
                    PrivacyBullet(
                        "Portable .smartvault Backups & Screen Shield",
                        "Encrypted .smartvault backups are passphrase-protected locally with AES-256-GCM. Optional FLAG_SECURE blocks screenshots and blurs app previews in Recent Apps."
                    )
                }
            }

            // 3. Storage & Media Permissions
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Storage,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "3. Storage & Media Permissions",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    PrivacyBullet(
                        "Zero Broad Storage Permissions",
                        "SmartAi Locker does NOT request READ_EXTERNAL_STORAGE, WRITE_EXTERNAL_STORAGE, READ_MEDIA_IMAGES, or READ_MEDIA_VIDEO."
                    )
                    PrivacyBullet(
                        "User-Selected Files Only",
                        "Imports use Android's Storage Access Framework document picker so the app accesses only the exact files you explicitly select. Restoring (unhiding) writes decrypted files back to your device Pictures/Movies/Music/Downloads folders via MediaStore."
                    )
                }
            }

            // 4. App Lock & System Monitoring Permissions
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "4. App Lock & System Monitoring Permissions",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    PrivacyBullet(
                        "Usage Access (PACKAGE_USAGE_STATS)",
                        "Used strictly on-device to detect which installed app package moved to the foreground so SmartAi Locker can prompt for authentication before a locked app opens. App usage history is never logged or transmitted."
                    )
                    PrivacyBullet(
                        "Display Over Other Apps (SYSTEM_ALERT_WINDOW)",
                        "Allows SmartAi Locker to present your PIN, Pattern, Biometric, or optional Decoy Error Cover lock challenge over protected apps."
                    )
                    PrivacyBullet(
                        "Accessibility Guard (BIND_ACCESSIBILITY_SERVICE)",
                        "Optional instant-interception guard that observes foreground window package names only—never keystrokes, form fields, passwords, or on-screen text."
                    )
                    PrivacyBullet(
                        "Device Admin (Optional Anti-Uninstall)",
                        "Optional local safeguard preventing unauthorized uninstallation while enabled. You can revoke it anytime in Android Security Settings."
                    )
                }
            }

            // 5. Biometrics, Camera & Motion Sensors
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Fingerprint,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "5. Biometrics, Intruder Camera & Sensors",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    PrivacyBullet(
                        "Biometric Authentication (USE_BIOMETRIC)",
                        "Delegates verification to Android's system BiometricPrompt. SmartAi Locker never accesses or stores raw fingerprint or facial biometric data."
                    )
                    PrivacyBullet(
                        "Intruder Selfie Camera (CAMERA)",
                        "Optional feature requested at runtime. Activates the front camera silently only after 3 consecutive failed unlock attempts and saves the resulting photo locally on your device."
                    )
                    PrivacyBullet(
                        "Panic Gesture Sensors (Accelerometer & Orientation)",
                        "When Panic Gesture is enabled, a local foreground service monitors device shake and face-down orientation strictly on-device to immediately lock and wipe the active session. Sensor streams are never recorded or transmitted."
                    )
                }
            }

            // 6. Network, Advertising & UMP Consent
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Policy,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "6. Network, Google AdMob & Privacy Consent",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "SmartAi Locker uses INTERNET and ACCESS_NETWORK_STATE exclusively to load ads through the Google Mobile Ads SDK (AdMob). Google AdMob may process device advertising identifiers, approximate IP-based region, and ad interaction signals in accordance with Google's Privacy Policy and your consent choices. Your private vault files, locked apps, and security credentials are never accessible to advertising SDKs.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Consent Status: $consentStatus",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = {
                            adManager.requestConsentInfo(activity) { updated ->
                                consentStatus = updated
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("privacy_ump_consent_button")
                    ) {
                        Text("Manage Ad Consent Preferences (UMP)")
                    }
                }
            }

            // 7. Data Control, Retention & Contact
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Sensors,
                            contentDescription = null,
                            tint = vaultColors.verified
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            "7. Your Data Rights & Contact",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    PrivacyBullet(
                        "Full Local Control",
                        "You can unhide and restore any file back to public storage, permanently erase files or intruder logs, export encrypted local backups, or uninstall the app to remove all sandboxed data."
                    )
                    PrivacyBullet(
                        "Privacy Inquiries",
                        "For questions about this Privacy Policy, contact ${PrivacyPolicyConfig.CONTACT_EMAIL} or visit ${PrivacyPolicyConfig.PUBLIC_PRIVACY_POLICY_URL}."
                    )
                }
            }
        }
    }
}

@Composable
private fun PrivacyBullet(title: String, detail: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            text = "• $title",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
