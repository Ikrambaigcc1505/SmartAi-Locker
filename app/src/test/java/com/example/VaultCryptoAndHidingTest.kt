package com.example

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.SmartAiClassifier
import com.example.data.VaultRepository
import com.example.security.MediaSourceDeleter
import com.example.security.VaultCryptoManager
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultCryptoAndHidingTest {

    private fun generateTestAesKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun svstream3EnvelopeEncryptionRoundTripHandlesMultiChunkMediaAndReportsProgress() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val destFile = File(context.cacheDir, "test_svstream3.enc")
        val masterKey = generateTestAesKey()
        // 1.3 MB payload exercises 3 full 512 KB envelope AES-GCM chunks
        val payload = ByteArray(1_300_000) { idx -> ((idx * 17 + 13) and 0xFF).toByte() }
        val progressEvents = mutableListOf<Long>()

        val encryptedPlainLen = VaultCryptoManager.encryptStreamToFileWithMasterKey(
            inputStream = ByteArrayInputStream(payload),
            destFile = destFile,
            masterKey = masterKey,
            keyStoreRandomIv = false,
            onProgress = { progressEvents += it }
        )

        assertEquals(payload.size.toLong(), encryptedPlainLen)
        assertTrue("Expected SVSTREAM3 encrypted file to exist", destFile.exists())
        assertTrue("Expected incremental progress callbacks", progressEvents.size >= 3)
        assertEquals(payload.size.toLong(), progressEvents.last())

        val decryptedOut = ByteArrayOutputStream()
        val decryptedLen = VaultCryptoManager.decryptFileToStreamWithMasterKey(
            sourceFile = destFile,
            outputStream = decryptedOut,
            masterKey = masterKey
        )

        assertEquals(payload.size.toLong(), decryptedLen)
        assertArrayEquals(payload, decryptedOut.toByteArray())

        VaultCryptoManager.secureDeleteFile(destFile)
        assertFalse(destFile.exists())
    }

    @Test
    fun svstream3CancellationThrowsAndWipesPartialOutputFile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val destFile = File(context.cacheDir, "test_cancelled.enc")
        val masterKey = generateTestAesKey()
        val payload = ByteArray(1_200_000) { 0x5A }
        var chunksSeen = 0
        var cancelled = false

        try {
            VaultCryptoManager.encryptStreamToFileWithMasterKey(
                inputStream = ByteArrayInputStream(payload),
                destFile = destFile,
                masterKey = masterKey,
                keyStoreRandomIv = false,
                onProgress = {
                    chunksSeen++
                },
                isCancelled = { chunksSeen >= 1 }
            )
        } catch (_: CancellationException) {
            cancelled = true
        }

        assertTrue("Expected CancellationException when transfer is cancelled", cancelled)
        assertFalse("Partial encrypted file must be wiped on cancellation", destFile.exists())
    }

    @Test
    fun duplicateFileNamesAreDeduplicatedCleanly() {
        val existing = setOf("holiday.mp4", "holiday (1).mp4", "notes")
        assertEquals("holiday (2).mp4", VaultRepository.deduplicateFileName("holiday.mp4", existing))
        assertEquals("notes (1)", VaultRepository.deduplicateFileName("notes", existing))
        assertEquals("unique.pdf", VaultRepository.deduplicateFileName("unique.pdf", existing))
    }

    @Test
    fun mediaSourceDeleterResolvesMediaDocumentsUrisAndFailsSafelyOnUnwritableSources() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoDocUri = Uri.parse("content://com.android.providers.media.documents/document/video%3A42")
        val resolvedVideo = MediaSourceDeleter.resolveMediaStoreUri(context, videoDocUri)
        assertNotNull(resolvedVideo)
        assertEquals(
            Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "42"),
            resolvedVideo
        )

        val imageDocUri = Uri.parse("content://com.android.providers.media.documents/document/image%3A99")
        val resolvedImage = MediaSourceDeleter.resolveMediaStoreUri(context, imageDocUri)
        assertEquals(
            Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "99"),
            resolvedImage
        )

        // Read-only unknown content URI cannot be deleted -> must return Failed so repository rolls back
        val readOnlyUri = Uri.parse("content://com.example.readonly.provider/item/1")
        val result = MediaSourceDeleter.deleteOriginalSource(context, readOnlyUri)
        assertTrue(
            "Expected Failed result on unwritable provider, got $result",
            result is MediaSourceDeleter.SourceDeleteResult.Failed
        )
    }

    @Test
    fun restoreSubfolderMatchesSmartAiLockerStandardAndStreamCacheWipesCleanly() {
        assertEquals("SmartAiLocker", VaultRepository.RESTORE_SUBFOLDER)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val streamDir = File(context.cacheDir, "vault_stream").apply { mkdirs() }
        val tempPreview = File(streamDir, "preview_doc.pdf").apply {
            writeBytes(ByteArray(2048) { 0x33 })
        }
        assertTrue(tempPreview.exists())
        VaultCryptoManager.secureDeleteFile(tempPreview)
        assertFalse("Temp preview file must be securely wiped on close", tempPreview.exists())
    }

    @Test
    fun sanitizeDisplayNameStripsPathSeparatorsAndIllegalChars() {
        assertEquals(
            "secret_id.jpg",
            VaultRepository.sanitizeDisplayName("../../dcim/secret:id.jpg", "fallback")
        )
        assertEquals(
            "photo_1.png",
            VaultRepository.sanitizeDisplayName("folder\\photo?1.png", "fallback")
        )
        assertEquals(
            "fallback",
            VaultRepository.sanitizeDisplayName(".../..", "fallback")
        )
        assertEquals(
            "fallback",
            VaultRepository.sanitizeDisplayName("   ", "fallback")
        )
    }

    @Test
    fun mediaSourceDeleterOnlyAllowsMediaCollectionItemUrisForDeleteRequest() {
        val imageItem = Uri.parse("content://media/external/images/media/1234")
        val videoItem = Uri.parse("content://media/external/video/media/5678")
        val audioItem = Uri.parse("content://media/external/audio/media/90")
        val filesCollectionItem = Uri.parse("content://media/external/file/42")
        val safDocUri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2Fdoc.pdf")

        assertTrue(MediaSourceDeleter.isSupportedMediaDeleteUri(imageItem))
        assertTrue(MediaSourceDeleter.isSupportedMediaDeleteUri(videoItem))
        assertTrue(MediaSourceDeleter.isSupportedMediaDeleteUri(audioItem))
        assertFalse(MediaSourceDeleter.isSupportedMediaDeleteUri(filesCollectionItem))
        assertFalse(MediaSourceDeleter.isSupportedMediaDeleteUri(safDocUri))
    }

    @Test
    fun smartAiClassifierInspectUriHandlesThrowingProviderWithoutCrashing() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authority = "com.example.blocked.provider"
        val throwingProvider = object : android.content.ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?
            ): android.database.Cursor? {
                throw SecurityException("Provider blocked query")
            }

            override fun getType(uri: Uri): String? {
                throw IllegalArgumentException("Unsupported URI")
            }

            override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            override fun update(
                uri: Uri,
                values: android.content.ContentValues?,
                selection: String?,
                selectionArgs: Array<out String>?
            ): Int = 0
        }
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(authority, throwingProvider)

        val uri = Uri.parse("content://$authority/doc/99")
        val candidate = SmartAiClassifier.inspectUriForSuggestion(context, uri)
        assertEquals(uri.toString(), candidate.sourceUriString)
        assertTrue(candidate.displayName.startsWith("document_"))
    }

    @Test
    fun biometricHelperFailsSafelyWithoutHardwareOrEnrollment() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(com.example.security.BiometricAuthHelper.hasBiometricHardware(context))
        assertFalse(com.example.security.BiometricAuthHelper.isBiometricAvailable(context))

        val activity = org.robolectric.Robolectric.buildActivity(androidx.fragment.app.FragmentActivity::class.java)
            .setup()
            .get()
        var errorMessage: String? = null
        var succeeded = false
        com.example.security.BiometricAuthHelper.authenticate(
            activity = activity,
            onSuccess = { succeeded = true },
            onError = { errorMessage = it }
        )
        assertFalse(succeeded)
        assertNotNull(errorMessage)
    }

    @Test
    fun flagSecureDefaultsToFalseForOnboardingAndReviewScreenshots() {
        val defaultConfig = com.example.data.SecurityConfigState()
        assertFalse(
            "FLAG_SECURE must default to false so Create Vault / Onboarding screenshots are not black",
            defaultConfig.flagSecureEnabled
        )
    }

    @Test
    fun versionMetadataMatchesAmazonResubmissionBump() {
        assertEquals(2, BuildConfig.VERSION_CODE)
        assertEquals("1.1", BuildConfig.VERSION_NAME)
    }
}
