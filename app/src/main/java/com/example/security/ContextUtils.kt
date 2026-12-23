package com.example.security

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.fragment.app.FragmentActivity

/**
 * Unwraps any ContextThemeWrapper layers to obtain the host Activity, or null for non-Activity contexts.
 */
tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Unwraps any ContextThemeWrapper layers to obtain the host FragmentActivity (required for BiometricPrompt).
 */
tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}

fun Context.showToastSafe(message: String, duration: Int = Toast.LENGTH_SHORT) {
    val appCtx = applicationContext ?: this
    val show = Runnable {
        runCatching {
            Toast.makeText(appCtx, message, duration).show()
        }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) {
        show.run()
    } else {
        Handler(Looper.getMainLooper()).post(show)
    }
}

/**
 * Typed outcome of launching an [ActivityResultLauncher] so callers can display
 * accurate, actionable messages instead of blaming a missing picker for unrelated errors.
 */
sealed interface SafeLaunchResult {
    data object Launched : SafeLaunchResult
    data class NotFound(val cause: ActivityNotFoundException) : SafeLaunchResult
    data class SecurityDenied(val cause: SecurityException) : SafeLaunchResult
    data class InvalidArgument(val cause: IllegalArgumentException) : SafeLaunchResult
    data class InvalidState(val reason: String, val cause: Throwable? = null) : SafeLaunchResult
    data class Failed(val cause: Throwable) : SafeLaunchResult

    val isLaunched: Boolean
        get() = this is Launched
}

/**
 * Safely launches an ActivityResultLauncher using standard [ActivityResultLauncher.launch]
 * (zero custom requestCode math), returning a typed [SafeLaunchResult] with accurate logs.
 */
fun <I> ActivityResultLauncher<I>.safeLaunchDetailed(
    context: Context,
    input: I,
    tag: String = "SafeLauncher"
): SafeLaunchResult {
    val hostActivity = context.findActivity()
    if (hostActivity == null) {
        val reason = "Host Activity unavailable for launcher.launch"
        Log.w(tag, reason)
        return SafeLaunchResult.InvalidState(reason)
    }
    if (hostActivity.isFinishing || hostActivity.isDestroyed) {
        val reason = "Skipped launcher.launch because host Activity is finishing/destroyed"
        Log.w(tag, reason)
        return SafeLaunchResult.InvalidState(reason)
    }
    if (hostActivity is FragmentActivity && hostActivity.supportFragmentManager.isStateSaved) {
        val reason = "Skipped launcher.launch because Activity state is already saved"
        Log.w(tag, reason)
        return SafeLaunchResult.InvalidState(reason)
    }
    return try {
        launch(input)
        SafeLaunchResult.Launched
    } catch (e: ActivityNotFoundException) {
        Log.w(tag, "ActivityNotFoundException during launcher.launch: ${e.message}", e)
        SafeLaunchResult.NotFound(e)
    } catch (e: SecurityException) {
        Log.w(tag, "SecurityException during launcher.launch: ${e.message}", e)
        SafeLaunchResult.SecurityDenied(e)
    } catch (e: IllegalArgumentException) {
        Log.e(tag, "IllegalArgumentException during launcher.launch: ${e.message}", e)
        SafeLaunchResult.InvalidArgument(e)
    } catch (e: IllegalStateException) {
        Log.w(tag, "IllegalStateException during launcher.launch: ${e.message}", e)
        SafeLaunchResult.InvalidState(e.message ?: "Launcher not registered or inactive", e)
    } catch (t: Throwable) {
        Log.e(tag, "Unexpected exception during launcher.launch: ${t.message}", t)
        SafeLaunchResult.Failed(t)
    }
}

/**
 * Safely launches an ActivityResultLauncher with lifecycle validation and exception guards
 * so missing document providers, restricted MIME filters, or invalid Activity states never crash.
 */
fun <I> ActivityResultLauncher<I>.safeLaunch(
    context: Context,
    input: I,
    tag: String = "SafeLauncher",
    unavailableMessage: String? = "No compatible system picker or handler found on this device."
): Boolean {
    return when (val result = safeLaunchDetailed(context, input, tag)) {
        is SafeLaunchResult.Launched -> true
        is SafeLaunchResult.NotFound -> {
            if (!unavailableMessage.isNullOrBlank()) context.showToastSafe(unavailableMessage)
            false
        }
        is SafeLaunchResult.SecurityDenied -> {
            if (!unavailableMessage.isNullOrBlank()) {
                context.showToastSafe("Permission denied by system while opening handler.")
            }
            false
        }
        is SafeLaunchResult.InvalidArgument -> {
            if (!unavailableMessage.isNullOrBlank()) {
                context.showToastSafe("Unable to launch picker due to invalid request (${result.cause.localizedMessage ?: "check app update"}). Please retry.")
            }
            false
        }
        is SafeLaunchResult.InvalidState, is SafeLaunchResult.Failed -> {
            if (!unavailableMessage.isNullOrBlank()) {
                context.showToastSafe("Unable to open screen right now. Please reopen SmartAi Locker and try again.")
            }
            false
        }
    }
}

/**
 * Safely starts an external Activity/Settings Intent using a valid Activity context when present,
 * falling back to Application context with FLAG_ACTIVITY_NEW_TASK when needed.
 */
fun Context.startActivitySafely(
    intent: Intent,
    tag: String = "SafeIntent",
    errorMessage: String? = null
): Boolean {
    val hostActivity = findActivity()?.takeUnless { it.isFinishing || it.isDestroyed }
    if (hostActivity != null) {
        val directResult = try {
            hostActivity.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(tag, "No activity handles ${intent.action}", e)
            false
        } catch (e: SecurityException) {
            Log.w(tag, "SecurityException starting ${intent.action}", e)
            false
        } catch (e: Throwable) {
            Log.w(tag, "Fallback to NEW_TASK for ${intent.action}: ${e.message}")
            null
        }
        if (directResult == true) return true
        if (directResult == false) {
            if (!errorMessage.isNullOrBlank()) showToastSafe(errorMessage)
            return false
        }
    }

    val newTaskIntent = Intent(intent).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        applicationContext.startActivity(newTaskIntent)
        true
    } catch (e: ActivityNotFoundException) {
        Log.w(tag, "No activity handles ${intent.action} (NEW_TASK)", e)
        if (!errorMessage.isNullOrBlank()) showToastSafe(errorMessage)
        false
    } catch (e: SecurityException) {
        Log.w(tag, "SecurityException starting ${intent.action} (NEW_TASK)", e)
        if (!errorMessage.isNullOrBlank()) showToastSafe(errorMessage)
        false
    } catch (t: Throwable) {
        Log.w(tag, "Failed starting ${intent.action}", t)
        if (!errorMessage.isNullOrBlank()) showToastSafe(errorMessage)
        false
    }
}

/**
 * Builds a universal Intent.createChooser picker intent as a final fallback for
 * OEM / Fire OS builds where typed ActivityResultContracts fail to resolve.
 */
fun createSafeChooserPickerIntent(
    mimeType: String = "*/*",
    allowMultiple: Boolean = true,
    chooserTitle: String = "Select files"
): Intent {
    val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = mimeType.ifBlank { "*/*" }
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
    }
    return Intent.createChooser(getContentIntent, chooserTitle)
}

/**
 * Safely extracts single or multiple URIs from a chooser ActivityResult Intent.
 */
fun extractPickedUris(data: Intent?): List<Uri> {
    if (data == null) return emptyList()
    val results = LinkedHashSet<Uri>()
    data.data?.takeIf { it != Uri.EMPTY }?.let { results.add(it) }
    val clip = data.clipData
    if (clip != null) {
        for (i in 0 until clip.itemCount) {
            val uri = clip.getItemAt(i)?.uri
            if (uri != null && uri != Uri.EMPTY) {
                results.add(uri)
            }
        }
    }
    return results.toList()
}
