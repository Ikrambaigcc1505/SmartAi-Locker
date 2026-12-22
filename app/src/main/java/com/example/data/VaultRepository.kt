package com.example.data

import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.util.LruCache
import com.example.security.MediaSourceDeleter
import com.example.security.VaultCryptoManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

sealed interface VaultImportOutcome {
    data class Hidden(val entity: VaultItemEntity) : VaultImportOutcome
    data class PendingDeleteConfirmation(
        val entity: VaultItemEntity,
        val intentSender: IntentSender,
        val mediaUri: Uri
    ) : VaultImportOutcome
    data class Failed(val reason: String) : VaultImportOutcome
}

class VaultRepository(
    private val context: Context,
    private val dao: VaultDao,
    private val prefs: SecurityPreferences
) {

    private val encryptedVaultDir: File
        get() = File(context.filesDir, "vault_encrypted").apply { mkdirs() }

    private val encryptedThumbsDir: File
        get() = File(context.filesDir, "vault_thumbs").apply { mkdirs() }

    private val intruderDir: File
        get() = File(context.filesDir, "intruder_encrypted").apply { mkdirs() }

    private val streamCacheDir: File
        get() = File(context.cacheDir, "vault_stream").apply { mkdirs() }

    private val thumbnailCache = LruCache<String, Bitmap>(96)

    private val backupJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun observeActiveItems(): Flow<List<VaultItemEntity>> = dao.observeActiveItems()

    fun observeCategoryItems(category: VaultCategory): Flow<List<VaultItemEntity>> =
        dao.observeCategoryItems(category.name)

    fun observeTrashItems(): Flow<List<VaultItemEntity>> = dao.observeTrashItems()

    fun observeLockedApps(): Flow<List<LockedAppEntity>> = dao.observeLockedApps()

    fun observeIntruderLogs(): Flow<List<IntruderLogEntity>> = dao.observeIntruderLogs()

    /**
     * Encrypts and moves [uri] into SmartAi Locker's private sandbox using atomic staging (.tmp -> .enc),
     * generates an encrypted preview thumbnail, and removes the original from Gallery/MediaStore/SAF.
     *
     * Strict vault integrity guarantee:
     * - If the original file cannot be removed (or deletion is denied/cancelled), the encrypted copy
     *   is rolled back immediately and an explicit failure is returned so the user is never told a
     *   file was hidden while it remains visible in Gallery.
     */
    suspend fun importAndHideFromUri(
        uri: Uri,
        targetCategory: VaultCategory? = null,
        onProgress: ((bytesProcessed: Long, totalBytes: Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): VaultImportOutcome = withContext(Dispatchers.IO) {
        var stagingFile: File? = null
        var finalEncFile: File? = null
        var thumbFile: File? = null

        try {
            val fallbackName = "vault_${System.currentTimeMillis()}"
            var displayName = fallbackName
            var reportedSize = 0L
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = sanitizeDisplayName(cursor.getString(nameIdx), fallbackName)
                        }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            reportedSize = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                        }
                    }
                }
            }

            val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: SmartAiClassifier.guessMimeFromName(displayName)

            if (reportedSize > 0L && !hasSufficientSpace(encryptedVaultDir, reportedSize)) {
                return@withContext VaultImportOutcome.Failed(
                    "Insufficient device storage available to encrypt and hide $displayName."
                )
            }

            val id = UUID.randomUUID().toString()
            val encFileName = "$id.enc"
            stagingFile = File(encryptedVaultDir, "$id.enc.tmp")
            finalEncFile = File(encryptedVaultDir, encFileName)
            thumbFile = File(encryptedThumbsDir, "$id.thumb.enc")

            var snippet: String? = null
            val streamedSize = context.contentResolver.openInputStream(uri)?.use { rawIn ->
                val bis = BufferedInputStream(rawIn, IO_BUFFER_BYTES)
                if (mimeType.startsWith("text/") || mimeType == "application/pdf") {
                    bis.mark(4096)
                    val probe = ByteArray(4096)
                    val probeLen = bis.read(probe)
                    if (probeLen > 0) {
                        snippet = String(probe, 0, probeLen, Charsets.UTF_8)
                    }
                    bis.reset()
                }
                VaultCryptoManager.encryptStreamToFile(
                    inputStream = bis,
                    destFile = stagingFile,
                    onProgress = { bytes -> onProgress?.invoke(bytes, reportedSize) },
                    isCancelled = isCancelled
                )
            } ?: return@withContext VaultImportOutcome.Failed("Unable to open selected file for reading.")

            if (streamedSize <= 0L || !stagingFile.exists() || stagingFile.length() <= 0L) {
                VaultCryptoManager.secureDeleteFile(stagingFile)
                return@withContext VaultImportOutcome.Failed("Selected file is empty or unreadable.")
            }

            // Atomic move from .tmp to final .enc
            if (!stagingFile.renameTo(finalEncFile)) {
                stagingFile.copyTo(finalEncFile, overwrite = true)
                VaultCryptoManager.secureDeleteFile(stagingFile)
            }

            val finalSize = streamedSize
            val aiResult = SmartAiClassifier.classifyFileMetadata(
                displayName = displayName,
                mimeType = mimeType,
                snippetText = snippet,
                sizeBytes = finalSize
            )
            val resolvedCategory = targetCategory ?: aiResult.recommendedCategory

            // Deduplicate duplicate filenames in the same category cleanly without loading all rows
            val existingNames = dao.getActiveNamesByCategory(resolvedCategory.name).toSet()
            val uniqueDisplayName = deduplicateFileName(displayName, existingNames)

            // Generate encrypted 256px preview thumbnail off-UI-thread for fast list rendering
            if (resolvedCategory == VaultCategory.PHOTOS || resolvedCategory == VaultCategory.VIDEOS) {
                runCatching {
                    generateEncryptedThumbnail(uri, resolvedCategory, thumbFile)
                }
            }

            val folderHint = when (resolvedCategory) {
                VaultCategory.PHOTOS -> "${Environment.DIRECTORY_PICTURES}/$RESTORE_SUBFOLDER"
                VaultCategory.VIDEOS -> "${Environment.DIRECTORY_MOVIES}/$RESTORE_SUBFOLDER"
                VaultCategory.AUDIO -> "${Environment.DIRECTORY_MUSIC}/$RESTORE_SUBFOLDER"
                VaultCategory.DOCUMENTS -> "${Environment.DIRECTORY_DOCUMENTS}/$RESTORE_SUBFOLDER"
            }

            val entity = VaultItemEntity(
                id = id,
                category = resolvedCategory.name,
                originalName = uniqueDisplayName,
                mimeType = mimeType,
                sizeBytes = finalSize,
                encryptedFileName = encFileName,
                originalFolderHint = folderHint,
                aiCategoryTag = aiResult.aiTag,
                aiConfidence = aiResult.confidence,
                isSoftDeleted = false
            )

            // Remove original file from public Gallery / MediaStore / Documents so it is truly hidden
            when (val deleteResult = MediaSourceDeleter.deleteOriginalSource(context, uri)) {
                is MediaSourceDeleter.SourceDeleteResult.Deleted -> {
                    dao.upsertItem(entity)
                    VaultImportOutcome.Hidden(entity)
                }

                is MediaSourceDeleter.SourceDeleteResult.RequiresSystemConfirmation -> {
                    // Do NOT commit to Room until Android confirms the original file was deleted
                    VaultImportOutcome.PendingDeleteConfirmation(
                        entity = entity,
                        intentSender = deleteResult.intentSender,
                        mediaUri = deleteResult.mediaUri
                    )
                }

                is MediaSourceDeleter.SourceDeleteResult.Failed -> {
                    // Strict rollback: wipe staged vault payload & thumbnail so we never report false success
                    VaultCryptoManager.secureDeleteFile(finalEncFile)
                    VaultCryptoManager.secureDeleteFile(thumbFile)
                    VaultImportOutcome.Failed(deleteResult.reason)
                }
            }
        } catch (t: Throwable) {
            stagingFile?.let { VaultCryptoManager.secureDeleteFile(it) }
            finalEncFile?.let { VaultCryptoManager.secureDeleteFile(it) }
            thumbFile?.let { VaultCryptoManager.secureDeleteFile(it) }
            VaultImportOutcome.Failed(t.localizedMessage ?: "Failed to encrypt and hide file.")
        }
    }

    suspend fun finalizePendingImport(entity: VaultItemEntity, mediaUri: Uri) = withContext(Dispatchers.IO) {
        dao.upsertItem(entity)
        MediaSourceDeleter.notifyMediaChanged(context, mediaUri)
    }

    suspend fun rollbackPendingImport(entity: VaultItemEntity) = withContext(Dispatchers.IO) {
        VaultCryptoManager.secureDeleteFile(File(encryptedVaultDir, entity.encryptedFileName))
        VaultCryptoManager.secureDeleteFile(File(encryptedThumbsDir, "${entity.id}.thumb.enc"))
        thumbnailCache.remove(entity.id)
        dao.deleteItemPermanently(entity.id)
    }

    private fun generateEncryptedThumbnail(uri: Uri, category: VaultCategory, destThumbFile: File) {
        val rawBitmap: Bitmap? = when (category) {
            VaultCategory.PHOTOS -> {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, bounds)
                    }
                }
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, 256, 256)
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use {
                            BitmapFactory.decodeStream(it, null, opts)
                        }
                    }.getOrNull()
                } else null
            }
            VaultCategory.VIDEOS -> {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(
                            0L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            256,
                            256
                        )
                    } else {
                        retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                    frame
                } finally {
                    runCatching { retriever.release() }
                }
            }
            else -> null
        }

        if (rawBitmap != null) {
            try {
                val baos = ByteArrayOutputStream()
                rawBitmap.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                val jpegBytes = baos.toByteArray()
                if (jpegBytes.isNotEmpty()) {
                    VaultCryptoManager.encryptToFile(jpegBytes, destThumbFile)
                }
            } finally {
                rawBitmap.recycle()
            }
        }
    }

    suspend fun loadThumbnailBitmap(item: VaultItemEntity): Bitmap? = withContext(Dispatchers.IO) {
        thumbnailCache.get(item.id)?.let { return@withContext it }
        val thumbFile = File(encryptedThumbsDir, "${item.id}.thumb.enc")
        if (!thumbFile.exists()) return@withContext null
        runCatching {
            val bytes = VaultCryptoManager.decryptFromFile(thumbFile)
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bmp != null) {
                thumbnailCache.put(item.id, bmp)
            }
            bmp
        }.getOrNull()
    }

    suspend fun readDecryptedBytes(item: VaultItemEntity): ByteArray = withContext(Dispatchers.IO) {
        val file = File(encryptedVaultDir, item.encryptedFileName)
        require(file.exists()) { "Encrypted vault payload is missing." }
        VaultCryptoManager.decryptFromFile(file)
    }

    /**
     * Streams decrypted bytes in 512 KB AES-GCM chunks directly into a temp playback file
     * so 4K videos and large PDFs never load whole-file byte arrays into RAM.
     */
    suspend fun createTempStreamFile(
        item: VaultItemEntity,
        onProgress: ((Long, Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): File = withContext(Dispatchers.IO) {
        val encFile = File(encryptedVaultDir, item.encryptedFileName)
        require(encFile.exists()) { "Encrypted vault payload is missing." }
        if (item.sizeBytes > 0L && !hasSufficientSpace(streamCacheDir, item.sizeBytes)) {
            error("Insufficient temporary storage space to decrypt ${item.originalName}.")
        }
        val ext = item.originalName.substringAfterLast('.', "tmp")
            .replace(Regex("[^A-Za-z0-9]"), "")
            .ifBlank { "tmp" }
        val tempFile = File(streamCacheDir, "${item.id}.$ext")
        try {
            FileOutputStream(tempFile).use { fos ->
                BufferedOutputStream(fos, IO_BUFFER_BYTES).use { bos ->
                    VaultCryptoManager.decryptFileToStream(
                        sourceFile = encFile,
                        outputStream = bos,
                        onProgress = { bytes -> onProgress?.invoke(bytes, item.sizeBytes) },
                        isCancelled = isCancelled
                    )
                }
            }
            tempFile
        } catch (t: Throwable) {
            VaultCryptoManager.secureDeleteFile(tempFile)
            throw t
        }
    }

    suspend fun clearTempStreamCache() = withContext(Dispatchers.IO) {
        streamCacheDir.listFiles()?.forEach { VaultCryptoManager.secureDeleteFile(it) }
    }

    suspend fun unhideAndRestoreToDevice(
        item: VaultItemEntity,
        onProgress: ((Long, Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val encFile = File(encryptedVaultDir, item.encryptedFileName)
                require(encFile.exists()) { "Encrypted vault payload is missing." }
                if (item.sizeBytes > 0L && !hasSufficientSpace(context.filesDir, item.sizeBytes)) {
                    error("Insufficient storage space to restore ${item.originalName}.")
                }

                val category = VaultCategory.entries.firstOrNull { it.name == item.category }
                    ?: VaultCategory.DOCUMENTS

                val restoredLocationLabel = restoreStreamViaMediaStoreOrFallback(
                    category = category,
                    displayName = item.originalName,
                    mimeType = item.mimeType
                ) { outStream ->
                    VaultCryptoManager.decryptFileToStream(
                        sourceFile = encFile,
                        outputStream = outStream,
                        onProgress = { bytes -> onProgress?.invoke(bytes, item.sizeBytes) },
                        isCancelled = isCancelled
                    )
                }

                VaultCryptoManager.secureDeleteFile(encFile)
                VaultCryptoManager.secureDeleteFile(File(encryptedThumbsDir, "${item.id}.thumb.enc"))
                thumbnailCache.remove(item.id)
                dao.deleteItemPermanently(item.id)
                restoredLocationLabel
            }
        }

    private fun restoreStreamViaMediaStoreOrFallback(
        category: VaultCategory,
        displayName: String,
        mimeType: String,
        streamWriter: (OutputStream) -> Unit
    ): String {
        val (collectionUri, publicDirType, relativeFolder) = when (category) {
            VaultCategory.PHOTOS -> Triple(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                Environment.DIRECTORY_PICTURES,
                "${Environment.DIRECTORY_PICTURES}/$RESTORE_SUBFOLDER"
            )
            VaultCategory.VIDEOS -> Triple(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                Environment.DIRECTORY_MOVIES,
                "${Environment.DIRECTORY_MOVIES}/$RESTORE_SUBFOLDER"
            )
            VaultCategory.AUDIO -> Triple(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                Environment.DIRECTORY_MUSIC,
                "${Environment.DIRECTORY_MUSIC}/$RESTORE_SUBFOLDER"
            )
            VaultCategory.DOCUMENTS -> Triple(
                MediaStore.Files.getContentUri("external"),
                Environment.DIRECTORY_DOCUMENTS,
                "${Environment.DIRECTORY_DOCUMENTS}/$RESTORE_SUBFOLDER"
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val primaryAttempt = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativeFolder)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val targetUri = resolver.insert(collectionUri, values)
                    ?: error("MediaStore primary collection returned null")
                try {
                    resolver.openOutputStream(targetUri)?.use { out ->
                        BufferedOutputStream(out, IO_BUFFER_BYTES).use { bos ->
                            streamWriter(bos)
                        }
                    } ?: error("Could not open MediaStore output stream.")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(targetUri, values, null, null)
                    MediaSourceDeleter.notifyMediaChanged(context, targetUri)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(targetUri, null, null) }
                    throw t
                }
                relativeFolder
            }
            if (primaryAttempt.isSuccess) return primaryAttempt.getOrThrow()

            // Fallback to MediaStore.Downloads / SmartAiLocker if category MIME mismatched MediaStore validation
            val downloadsFallback = "${Environment.DIRECTORY_DOWNLOADS}/$RESTORE_SUBFOLDER"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, downloadsFallback)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val fallbackUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not restore file to device storage.")
            try {
                resolver.openOutputStream(fallbackUri)?.use { out ->
                    BufferedOutputStream(out, IO_BUFFER_BYTES).use { bos ->
                        streamWriter(bos)
                    }
                } ?: error("Could not write restored file stream.")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(fallbackUri, values, null, null)
                MediaSourceDeleter.notifyMediaChanged(context, fallbackUri)
            } catch (t: Throwable) {
                runCatching { resolver.delete(fallbackUri, null, null) }
                throw t
            }
            return downloadsFallback
        } else {
            @Suppress("DEPRECATION")
            val baseDir = Environment.getExternalStoragePublicDirectory(publicDirType)
            val outDir = File(baseDir, RESTORE_SUBFOLDER).apply { mkdirs() }
            val existing = outDir.list()?.toSet() ?: emptySet()
            val uniqueName = deduplicateFileName(displayName, existing)
            val outFile = File(outDir, uniqueName)
            try {
                FileOutputStream(outFile).use { fos ->
                    BufferedOutputStream(fos, IO_BUFFER_BYTES).use { bos ->
                        streamWriter(bos)
                    }
                }
                MediaSourceDeleter.scanRestoredFile(context, outFile.absolutePath, mimeType)
            } catch (t: Throwable) {
                VaultCryptoManager.secureDeleteFile(outFile)
                throw t
            }
            return "$publicDirType/$RESTORE_SUBFOLDER"
        }
    }

    private fun hasSufficientSpace(directory: File, neededBytes: Long): Boolean {
        val statResult = runCatching {
            directory.mkdirs()
            StatFs(directory.absolutePath).availableBytes
        }
        val available = statResult.getOrNull() ?: return true
        if (available <= 0L) return true
        return available >= neededBytes + LOW_STORAGE_SAFETY_MARGIN_BYTES
    }

    suspend fun softDeleteItem(id: String) = withContext(Dispatchers.IO) {
        dao.softDeleteItem(id)
    }

    suspend fun restoreFromTrash(id: String) = withContext(Dispatchers.IO) {
        dao.restoreFromTrash(id)
    }

    suspend fun permanentDeleteItem(item: VaultItemEntity) = withContext(Dispatchers.IO) {
        VaultCryptoManager.secureDeleteFile(File(encryptedVaultDir, item.encryptedFileName))
        VaultCryptoManager.secureDeleteFile(File(encryptedThumbsDir, "${item.id}.thumb.enc"))
        thumbnailCache.remove(item.id)
        dao.deleteItemPermanently(item.id)
    }

    suspend fun runOnDeviceVaultCategorization(): Int = withContext(Dispatchers.IO) {
        val items = dao.getAllItemsOnce().filter { !it.isSoftDeleted }
        var updated = 0
        for (item in items) {
            val result = SmartAiClassifier.classifyFileMetadata(
                displayName = item.originalName,
                mimeType = item.mimeType,
                sizeBytes = item.sizeBytes
            )
            if (result.aiTag != item.aiCategoryTag || result.confidence != item.aiConfidence) {
                dao.updateAiTag(item.id, result.aiTag, result.confidence)
                updated++
            }
        }
        updated
    }

    suspend fun toggleLockedApp(packageName: String, appName: String, locked: Boolean) =
        withContext(Dispatchers.IO) {
            dao.upsertLockedApp(
                LockedAppEntity(
                    packageName = packageName,
                    appName = appName,
                    isLocked = locked
                )
            )
        }

    suspend fun logIntruderAttempt(
        method: AuthMethod,
        failedCount: Int,
        encryptedPhotoFileName: String?,
        note: String? = null
    ) = withContext(Dispatchers.IO) {
        val base = "Failed ${method.label} attempt ($failedCount/3)"
        val summary = if (!note.isNullOrBlank()) "$base • $note" else base
        val log = IntruderLogEntity(
            attemptMethod = method.label,
            failedAttemptCount = failedCount,
            encryptedPhotoFileName = encryptedPhotoFileName,
            summary = summary
        )
        dao.insertIntruderLog(log)
    }

    suspend fun readIntruderPhotoBytes(fileName: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(intruderDir, fileName)
            if (file.exists()) VaultCryptoManager.decryptFromFile(file) else null
        }.getOrNull()
    }

    suspend fun deleteIntruderLog(log: IntruderLogEntity) = withContext(Dispatchers.IO) {
        log.encryptedPhotoFileName?.let {
            VaultCryptoManager.secureDeleteFile(File(intruderDir, it))
        }
        dao.deleteIntruderLog(log.id)
    }

    suspend fun clearAllIntruderLogs() = withContext(Dispatchers.IO) {
        intruderDir.listFiles()?.forEach { VaultCryptoManager.secureDeleteFile(it) }
        dao.clearAllIntruderLogs()
    }

    /**
     * Exports a V2 streaming AES-256-GCM .smartvault archive (ZIP inside ChunkedGcmOutputStream),
     * ensuring large 4K videos never load completely into memory.
     */
    suspend fun exportEncryptedBackupToDownloads(
        passphrase: String,
        customTargetUri: Uri? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(passphrase.length >= 4) { "Passphrase must be at least 4 characters." }
            val items = dao.getAllItemsOnce().filter {
                File(encryptedVaultDir, it.encryptedFileName).exists()
            }
            val manifestItems = items.map { entity ->
                BackupItemMetadataRecord(
                    id = entity.id,
                    categoryName = entity.category,
                    originalName = entity.originalName,
                    mimeType = entity.mimeType,
                    sizeBytes = entity.sizeBytes,
                    originalFolderHint = entity.originalFolderHint,
                    aiCategoryTag = entity.aiCategoryTag,
                    aiConfidence = entity.aiConfidence,
                    isSoftDeleted = entity.isSoftDeleted,
                    deletedAt = entity.deletedAt,
                    importedAt = entity.importedAt,
                    archiveEntryName = "items/${entity.id}.bin"
                )
            }
            val lockedApps = dao.getLockedAppsOnce().map {
                BackupAppLockRecord(it.packageName, it.appName, it.isLocked)
            }
            val cfg = prefs.configFlow.first()
            val backupSettings = BackupSettingsRecord(
                pinLength = cfg.pinLength,
                autoLockSeconds = cfg.autoLockSeconds,
                wifiLocked = cfg.wifiLocked,
                mobileDataLocked = cfg.mobileDataLocked,
                bluetoothLocked = cfg.bluetoothLocked,
                usbLocked = cfg.usbLocked,
                settingsAppLocked = cfg.settingsAppLocked,
                notificationPanelLocked = cfg.notificationPanelLocked,
                keepUnlockedDuringPlayback = cfg.keepUnlockedDuringPlayback,
                backgroundAudioPlay = cfg.backgroundAudioPlay,
                randomizeKeypad = cfg.randomizeKeypad,
                fakeCrashEnabled = cfg.fakeCrashEnabled,
                panicLockEnabled = cfg.panicLockEnabled,
                disguiseModeName = cfg.disguiseMode.name
            )
            val manifest = SmartVaultBackupManifest(
                exportedAt = System.currentTimeMillis(),
                items = manifestItems,
                lockedApps = lockedApps,
                settings = backupSettings
            )
            val manifestBytes = backupJson.encodeToString(manifest).toByteArray(Charsets.UTF_8)

            fun writeArchiveTo(rawOut: OutputStream) {
                VaultCryptoManager.openStreamingBackupOutput(rawOut, passphrase).use { encOut ->
                    ZipOutputStream(BufferedOutputStream(encOut, 256 * 1024)).use { zos ->
                        zos.putNextEntry(ZipEntry("manifest.json"))
                        zos.write(manifestBytes)
                        zos.closeEntry()

                        for (entity in items) {
                            val encFile = File(encryptedVaultDir, entity.encryptedFileName)
                            if (encFile.exists()) {
                                zos.putNextEntry(ZipEntry("items/${entity.id}.bin"))
                                VaultCryptoManager.decryptFileToStream(encFile, zos)
                                zos.closeEntry()
                            }
                        }
                        zos.finish()
                    }
                }
            }

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "SmartAI_Backup_$stamp.smartvault"

            if (customTargetUri != null) {
                context.contentResolver.openOutputStream(customTargetUri)?.use { out ->
                    writeArchiveTo(out)
                } ?: error("Unable to write to chosen location.")
                fileName
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("Could not create backup in Downloads folder.")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        writeArchiveTo(out)
                    } ?: error("Failed writing backup stream.")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                "Downloads/$fileName"
            } else {
                @Suppress("DEPRECATION")
                val downloads = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS
                ).apply { mkdirs() }
                FileOutputStream(File(downloads, fileName)).use { out ->
                    writeArchiveTo(out)
                }
                "Downloads/$fileName"
            }
        }
    }

    /**
     * Imports either a V2 streaming .smartvault backup or a legacy V1 .smartvault package.
     */
    suspend fun importEncryptedBackup(uri: Uri, passphrase: String): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { rawIn ->
                    when (val handle = VaultCryptoManager.openBackupInput(rawIn, passphrase)) {
                        is VaultCryptoManager.BackupStreamHandle.StreamingV2 -> {
                            importStreamingV2Archive(handle.decryptedStream)
                        }
                        is VaultCryptoManager.BackupStreamHandle.LegacyV1 -> {
                            val plainJsonBytes = VaultCryptoManager.decryptLegacyV1PayloadAfterMagic(
                                handle.magicAlreadyConsumedInStream,
                                passphrase
                            )
                            val payload = backupJson.decodeFromString<SmartVaultBackupPackage>(
                                String(plainJsonBytes, Charsets.UTF_8)
                            )
                            importLegacyV1Payload(payload)
                        }
                    }
                } ?: error("Could not read selected backup file.")
            }
        }

    private suspend fun importStreamingV2Archive(decryptedZipStream: InputStream): Int {
        var manifest: SmartVaultBackupManifest? = null
        val restoredFileIds = mutableSetOf<String>()

        ZipInputStream(BufferedInputStream(decryptedZipStream, 256 * 1024)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                when {
                    entry.name == "manifest.json" -> {
                        val bos = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val r = zis.read(buf)
                            if (r < 0) break
                            bos.write(buf, 0, r)
                        }
                        manifest = backupJson.decodeFromString<SmartVaultBackupManifest>(
                            bos.toString(Charsets.UTF_8.name())
                        )
                    }
                    entry.name.startsWith("items/") && entry.name.endsWith(".bin") -> {
                        val itemId = entry.name.removePrefix("items/").removeSuffix(".bin")
                        if (itemId.isNotBlank() && !itemId.contains("/") && !itemId.contains("..")) {
                            val destFile = File(encryptedVaultDir, "$itemId.enc")
                            VaultCryptoManager.encryptStreamToFile(NonClosingInputStream(zis), destFile)
                            restoredFileIds += itemId
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val parsedManifest = manifest ?: error("Backup manifest missing or corrupted.")
        var restoredCount = 0
        for (item in parsedManifest.items) {
            if (restoredFileIds.contains(item.id)) {
                dao.upsertItem(
                    VaultItemEntity(
                        id = item.id,
                        category = item.categoryName,
                        originalName = item.originalName,
                        mimeType = item.mimeType,
                        sizeBytes = item.sizeBytes,
                        encryptedFileName = "${item.id}.enc",
                        originalFolderHint = item.originalFolderHint,
                        aiCategoryTag = item.aiCategoryTag,
                        aiConfidence = item.aiConfidence,
                        isSoftDeleted = item.isSoftDeleted,
                        deletedAt = item.deletedAt,
                        importedAt = item.importedAt
                    )
                )
                restoredCount++
            }
        }
        for (app in parsedManifest.lockedApps) {
            dao.upsertLockedApp(
                LockedAppEntity(
                    packageName = app.packageName,
                    appName = app.appName,
                    isLocked = app.isLocked
                )
            )
        }
        prefs.applyBackupSettings(parsedManifest.settings)
        return restoredCount
    }

    private suspend fun importLegacyV1Payload(payload: SmartVaultBackupPackage): Int {
        var restoredCount = 0
        for (item in payload.items) {
            val rawPayload = Base64.decode(item.payloadBase64, Base64.NO_WRAP)
            val encFileName = "${item.id}.enc"
            VaultCryptoManager.encryptToFile(rawPayload, File(encryptedVaultDir, encFileName))
            dao.upsertItem(
                VaultItemEntity(
                    id = item.id,
                    category = item.categoryName,
                    originalName = item.originalName,
                    mimeType = item.mimeType,
                    sizeBytes = item.sizeBytes,
                    encryptedFileName = encFileName,
                    originalFolderHint = item.originalFolderHint,
                    aiCategoryTag = item.aiCategoryTag,
                    aiConfidence = item.aiConfidence,
                    isSoftDeleted = item.isSoftDeleted,
                    deletedAt = item.deletedAt,
                    importedAt = item.importedAt
                )
            )
            restoredCount++
        }
        for (app in payload.lockedApps) {
            dao.upsertLockedApp(
                LockedAppEntity(
                    packageName = app.packageName,
                    appName = app.appName,
                    isLocked = app.isLocked
                )
            )
        }
        prefs.applyBackupSettings(payload.settings)
        return restoredCount
    }

    private class NonClosingInputStream(private val delegate: InputStream) : InputStream() {
        override fun read(): Int = delegate.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
        override fun close() { /* Managed by outer ZipInputStream.closeEntry() */ }
    }

    companion object {
        const val RESTORE_SUBFOLDER = "SmartAiLocker"
        private const val IO_BUFFER_BYTES = 256 * 1024
        private const val LOW_STORAGE_SAFETY_MARGIN_BYTES = 4L * 1024L * 1024L

        internal fun sanitizeDisplayName(rawName: String?, fallback: String): String {
            if (rawName.isNullOrBlank()) return fallback
            val stripped = rawName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[<>:\"|?*\\u0000-\\u001F]"), "_")
                .trim()
                .trim('.')
            return stripped
                .take(180)
                .ifBlank { fallback }
        }

        internal fun deduplicateFileName(desiredName: String, existingNames: Set<String>): String {
            if (desiredName !in existingNames) return desiredName
            val dotIdx = desiredName.lastIndexOf('.')
            val base = if (dotIdx > 0) desiredName.substring(0, dotIdx) else desiredName
            val ext = if (dotIdx > 0) desiredName.substring(dotIdx) else ""
            var counter = 1
            while (true) {
                val candidate = "$base ($counter)$ext"
                if (candidate !in existingNames) return candidate
                counter++
            }
        }

        private fun calculateInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
            var inSampleSize = 1
            if (height > reqHeight || width > reqWidth) {
                val halfHeight = height / 2
                val halfWidth = width / 2
                while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                    inSampleSize *= 2
                }
            }
            return inSampleSize.coerceAtLeast(1)
        }
    }
}
