package com.example.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

object BiometricAuthHelper {

    private const val TAG = "BiometricAuthHelper"

    private const val ALLOWED_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK

    /**
     * Checks declared biometric hardware features defensively so devices without
     * fingerprint/face/iris sensors (such as Amazon Fire tablets or emulators) fail gracefully.
     */
    fun hasBiometricHardware(context: Context): Boolean {
        return runCatching {
            val pm = context.packageManager ?: return false
            val hasFingerprint = pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
            val hasFace = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                pm.hasSystemFeature(PackageManager.FEATURE_FACE)
            } else {
                false
            }
            val hasIris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                pm.hasSystemFeature(PackageManager.FEATURE_IRIS)
            } else {
                false
            }
            hasFingerprint || hasFace || hasIris
        }.getOrDefault(false)
    }

    fun isBiometricAvailable(context: Context): Boolean {
        return try {
            if (!hasBiometricHardware(context)) return false
            val manager = BiometricManager.from(context.applicationContext ?: context)
            val result = manager.canAuthenticate(ALLOWED_AUTHENTICATORS)
            result == BiometricManager.BIOMETRIC_SUCCESS
        } catch (t: Throwable) {
            Log.w(TAG, "Biometric availability check failed safely: ${t.message}")
            false
        }
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String = "Unlock SmartAi Locker",
        subtitle: String = "Verify with your fingerprint or face biometric",
        negativeButtonText: String = "Use PIN / Pattern",
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            onError("Unlock screen is unavailable right now. Please try again.")
            return
        }
        if (!isBiometricAvailable(activity)) {
            onError("Biometric hardware is not available or not enrolled on this device.")
            return
        }
        if (activity.supportFragmentManager.isStateSaved) {
            onError("Unable to start biometric scan right now. Use your PIN or Pattern.")
            return
        }

        try {
            val executor = ContextCompat.getMainExecutor(activity)
            val prompt = BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        super.onAuthenticationSucceeded(result)
                        onSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        super.onAuthenticationError(errorCode, errString)
                        if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                            errorCode != BiometricPrompt.ERROR_USER_CANCELED
                        ) {
                            onError(errString.toString().ifBlank { "Biometric authentication failed." })
                        }
                    }

                    override fun onAuthenticationFailed() {
                        super.onAuthenticationFailed()
                        onError("Biometric not recognized. Try again or use PIN.")
                    }
                }
            )

            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setNegativeButtonText(negativeButtonText)
                .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
                .setConfirmationRequired(false)
                .build()

            prompt.authenticate(promptInfo)
        } catch (t: Throwable) {
            Log.w(TAG, "BiometricPrompt failed safely: ${t.message}", t)
            val message = "Biometric scan is unavailable on this device. Please use your PIN or Pattern."
            activity.showToastSafe(message)
            onError(message)
        }
    }
}
