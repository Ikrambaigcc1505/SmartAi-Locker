package com.example.security

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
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
 * Safely launches an ActivityResultLauncher with lifecycle validation and exception guards
 * so missing document providers, restricted MIME filters, or invalid Activity states never crash.
 */
fun <I> ActivityResultLauncher<I>.safeLaunch(
    context: Context,
    input: I,
    tag: String = "SafeLauncher",
    unavailableMessage: String? = "No compatible system picker or handler found on this device."
): Boolean {
    val hostActivity = context.findActivity()
    if (hostActivity != null && (hostActivity.isFinishing || hostActivity.isDestroyed)) {
        Log.w(tag, "Skipped launcher.launch because host Activity is finishing/destroyed")
        return false
    }
    return try {
        launch(input)
        true
    } catch (e: ActivityNotFoundException) {
        Log.w(tag, "ActivityNotFoundException during launcher.launch", e)
        if (!unavailableMessage.isNullOrBlank()) context.showToastSafe(unavailableMessage)
        false
    } catch (e: SecurityException) {
        Log.w(tag, "SecurityException during launcher.launch", e)
        if (!unavailableMessage.isNullOrBlank()) context.showToastSafe(unavailableMessage)
        false
    } catch (e: IllegalStateException) {
        Log.w(tag, "IllegalStateException during launcher.launch", e)
        if (!unavailableMessage.isNullOrBlank()) context.showToastSafe(unavailableMessage)
        false
    } catch (t: Throwable) {
        Log.w(tag, "Unexpected exception during launcher.launch", t)
        if (!unavailableMessage.isNullOrBlank()) context.showToastSafe(unavailableMessage)
        false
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
