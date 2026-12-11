package com.example.security

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log

/**
 * Play-compliant (zero broad storage permissions) helper that deletes the original public source
 * file after it has been encrypted into SmartAi Locker's private sandbox, and refreshes MediaStore
 * / Gallery when files are hidden or restored.
 */
object MediaSourceDeleter {

    private const val TAG = "MediaSourceDeleter"

    sealed interface SourceDeleteResult {
        data object Deleted : SourceDeleteResult
        data class RequiresSystemConfirmation(
            val intentSender: IntentSender,
            val mediaUri: Uri
        ) : SourceDeleteResult
        data class Failed(val reason: String) : SourceDeleteResult
    }

    fun deleteOriginalSource(context: Context, sourceUri: Uri): SourceDeleteResult {
        val resolver = context.contentResolver
        val resolvedMediaUri = resolveMediaStoreUri(context, sourceUri)

        // 1. Try SAF DocumentsContract.deleteDocument first (works seamlessly for Downloads, Internal Storage, SD documents)
        if (DocumentsContract.isDocumentUri(context, sourceUri)) {
            val supportsDelete = supportsDocumentDelete(context, sourceUri)
            if (supportsDelete || resolvedMediaUri == null) {
                try {
                    val deleted = DocumentsContract.deleteDocument(resolver, sourceUri)
                    if (deleted) {
                        resolvedMediaUri?.let { notifyMediaChanged(context, it) }
                        notifyMediaChanged(context, sourceUri)
                        return SourceDeleteResult.Deleted
                    }
                } catch (e: SecurityException) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is RecoverableSecurityException) {
                        return SourceDeleteResult.RequiresSystemConfirmation(
                            intentSender = e.userAction.actionIntent.intentSender,
                            mediaUri = resolvedMediaUri ?: sourceUri
                        )
                    }
                    Log.w(TAG, "DocumentsContract.deleteDocument security fallback: ${e.message}")
                } catch (e: Exception) {
                    Log.w(TAG, "DocumentsContract.deleteDocument failed: ${e.message}")
                }
            }
        }

        // 2. If we have a MediaStore URI, remove via MediaStore API (with Android 11+ system delete dialog)
        if (resolvedMediaUri != null) {
            // Try direct ContentResolver delete first (succeeds for app-owned media & Android <= 10)
            try {
                val rowsDeleted = resolver.delete(resolvedMediaUri, null, null)
                if (rowsDeleted > 0) {
                    notifyMediaChanged(context, resolvedMediaUri)
                    return SourceDeleteResult.Deleted
                }
            } catch (e: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    return createSystemDeleteRequest(context, resolvedMediaUri)
                }
                if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && e is RecoverableSecurityException) {
                    return SourceDeleteResult.RequiresSystemConfirmation(
                        intentSender = e.userAction.actionIntent.intentSender,
                        mediaUri = resolvedMediaUri
                    )
                }
                Log.w(TAG, "MediaStore direct delete SecurityException: ${e.message}")
            } catch (e: Exception) {
                Log.w(TAG, "MediaStore direct delete error: ${e.message}")
            }

            // On Android 11+, request explicit OS delete consent so Gallery removes the original file cleanly
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return createSystemDeleteRequest(context, resolvedMediaUri)
            }
        }

        // 3. Last resort: try direct resolver.delete on the original URI if it belongs to a registered provider
        val authority = sourceUri.authority
        val hasRegisteredProvider = !authority.isNullOrBlank() &&
            context.packageManager.resolveContentProvider(authority, 0) != null
        if (sourceUri.scheme == "content" && hasRegisteredProvider) {
            try {
                val rows = resolver.delete(sourceUri, null, null)
                if (rows > 0) {
                    notifyMediaChanged(context, sourceUri)
                    return SourceDeleteResult.Deleted
                }
            } catch (e: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is RecoverableSecurityException) {
                    return SourceDeleteResult.RequiresSystemConfirmation(
                        intentSender = e.userAction.actionIntent.intentSender,
                        mediaUri = sourceUri
                    )
                }
            } catch (_: Exception) {
            }
        }

        return SourceDeleteResult.Failed(
            "Original file could not be removed from Gallery/storage because the selected provider is read-only. " +
                "Please select the file from local Device Storage (Pictures, Movies, DCIM, or Downloads)."
        )
    }

    private fun createSystemDeleteRequest(context: Context, mediaUri: Uri): SourceDeleteResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return SourceDeleteResult.Failed("System delete confirmation requires Android 11 or higher.")
        }
        return try {
            val pendingIntent = MediaStore.createDeleteRequest(
                context.contentResolver,
                listOf(mediaUri)
            )
            SourceDeleteResult.RequiresSystemConfirmation(
                intentSender = pendingIntent.intentSender,
                mediaUri = mediaUri
            )
        } catch (e: Exception) {
            Log.w(TAG, "MediaStore.createDeleteRequest failed for $mediaUri: ${e.message}")
            SourceDeleteResult.Failed(
                "Could not request Gallery deletion for this item (${e.localizedMessage ?: "unsupported URI"})."
            )
        }
    }

    internal fun resolveMediaStoreUri(context: Context, uri: Uri): Uri? {
        if (uri.authority == MediaStore.AUTHORITY) return uri

        // Android 10+ official mapping from MediaDocumentsProvider URI -> MediaStore URI
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()?.let { return it }
        }

        // Fallback parser for com.android.providers.media.documents (e.g., video:1234, image:5678, audio:90)
        if (uri.authority == "com.android.providers.media.documents") {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                ?: uri.pathSegments.lastOrNull()
                ?: return null
            val parts = docId.split(":")
            if (parts.size == 2) {
                val id = parts[1].toLongOrNull() ?: return null
                val baseUri = when (parts[0]) {
                    "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    "document" -> MediaStore.Files.getContentUri("external")
                    else -> null
                }
                if (baseUri != null) {
                    return ContentUris.withAppendedId(baseUri, id)
                }
            }
        }
        return null
    }

    private fun supportsDocumentDelete(context: Context, uri: Uri): Boolean {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    val flags = cursor.getInt(0)
                    (flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0
                } else {
                    false
                }
            } ?: false
        }.getOrDefault(false)
    }

    fun notifyMediaChanged(context: Context, uri: Uri) {
        runCatching {
            context.contentResolver.notifyChange(uri, null)
        }
    }

    fun scanRestoredFile(context: Context, absolutePath: String, mimeType: String?) {
        runCatching {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(absolutePath),
                mimeType?.let { arrayOf(it) },
                null
            )
        }
    }
}
