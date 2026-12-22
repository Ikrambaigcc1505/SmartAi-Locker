package com.example.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.CancellationException
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object VaultCryptoManager {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val MASTER_KEY_ALIAS = "SmartAIVaultMasterKey_AES256"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val GCM_TAG_LENGTH_BYTES = 16
    private const val GCM_IV_LENGTH_BYTES = 12
    private const val PBKDF2_ITERATIONS = 100_000

    private const val STREAM_CHUNK_BYTES_V2 = 64 * 1024
    private const val STREAM_CHUNK_BYTES_V3 = 512 * 1024
    private const val BACKUP_CHUNK_BYTES = 256 * 1024
    private const val MAX_ALLOWED_CHUNK_CIPHER_BYTES = 1024 * 1024 + 64

    private val STREAM_FILE_MAGIC_V2 = "SVSTREAM2".toByteArray(Charsets.US_ASCII)
    private val STREAM_FILE_MAGIC_V3 = "SVSTREAM3".toByteArray(Charsets.US_ASCII)
    const val BACKUP_MAGIC_V1 = "SMARTVAULT_AES256_V1"
    const val BACKUP_MAGIC_V2 = "SMARTVAULT_STREAM_V2"

    private val secureRandom = SecureRandom()
    private val keyStoreLock = Any()

    private fun getPbkdf2Factory(): SecretKeyFactory {
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        } catch (_: java.security.NoSuchAlgorithmException) {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
        }
    }

    fun generateSaltBase64(): String {
        val salt = ByteArray(16)
        secureRandom.nextBytes(salt)
        return Base64.encodeToString(salt, Base64.NO_WRAP)
    }

    fun hashSecret(secret: String, saltBase64: String): String {
        val salt = Base64.decode(saltBase64, Base64.NO_WRAP)
        val spec = PBEKeySpec(secret.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val factory = getPbkdf2Factory()
        val derived = factory.generateSecret(spec).encoded
        return Base64.encodeToString(derived, Base64.NO_WRAP)
    }

    fun verifySecret(candidate: String, saltBase64: String, expectedHashBase64: String): Boolean {
        if (candidate.isEmpty()) return false
        val actual = Base64.decode(hashSecret(candidate, saltBase64), Base64.NO_WRAP)
        val expected = Base64.decode(expectedHashBase64, Base64.NO_WRAP)
        return MessageDigest.isEqual(actual, expected)
    }

    private fun getOrCreateMasterKey(): SecretKey = synchronized(keyStoreLock) {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = try {
            keyStore.getKey(MASTER_KEY_ALIAS, null) as? SecretKey
        } catch (t: Throwable) {
            throw IllegalStateException(
                "Android Keystore master key is temporarily unavailable or invalidated (${t.javaClass.simpleName}).",
                t
            )
        }
        if (existing != null) return@synchronized existing

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            KEYSTORE_PROVIDER
        )
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return@synchronized keyGenerator.generateKey()
    }

    fun encryptBytesWithKeystore(plainBytes: ByteArray): ByteArray {
        return encryptBytesWithKey(plainBytes, getOrCreateMasterKey(), keyStoreRandomIv = true)
    }

    fun decryptBytesWithKeystore(encryptedPayload: ByteArray): ByteArray {
        return decryptBytesWithKey(encryptedPayload, getOrCreateMasterKey())
    }

    internal fun encryptBytesWithKey(
        plainBytes: ByteArray,
        key: SecretKey,
        keyStoreRandomIv: Boolean = false
    ): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        val iv: ByteArray
        if (keyStoreRandomIv) {
            cipher.init(Cipher.ENCRYPT_MODE, key)
            iv = cipher.iv ?: throw IllegalStateException("Android Keystore cipher did not return an IV.")
        } else {
            iv = ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        }
        val cipherText = cipher.doFinal(plainBytes)
        return ByteBuffer.allocate(4 + iv.size + cipherText.size)
            .putInt(iv.size)
            .put(iv)
            .put(cipherText)
            .array()
    }

    internal fun decryptBytesWithKey(encryptedPayload: ByteArray, key: SecretKey): ByteArray {
        val buffer = ByteBuffer.wrap(encryptedPayload)
        val ivLen = buffer.int
        require(ivLen in 12..16) { "Invalid encrypted file header" }
        val iv = ByteArray(ivLen)
        buffer.get(iv)
        val cipherText = ByteArray(buffer.remaining())
        buffer.get(cipherText)

        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
        )
        return cipher.doFinal(cipherText)
    }

    fun encryptToFile(plainBytes: ByteArray, destFile: File) {
        destFile.parentFile?.mkdirs()
        if (plainBytes.size <= STREAM_CHUNK_BYTES_V2) {
            destFile.writeBytes(encryptBytesWithKeystore(plainBytes))
        } else {
            ByteArrayInputStream(plainBytes).use { input ->
                encryptStreamToFile(input, destFile)
            }
        }
    }

    /**
     * High-throughput envelope encryption (SVSTREAM3):
     * Wraps a fresh 256-bit random DEK ONCE with the AndroidKeyStore Master Key, then encrypts
     * arbitrary-size streams (including 4K videos) in 512 KB hardware-accelerated AES-256-GCM chunks
     * directly via Cipher.doFinal(). Eliminates per-chunk Keystore Binder IPC overhead (20x-50x faster).
     */
    fun encryptStreamToFile(
        inputStream: InputStream,
        destFile: File,
        onProgress: ((Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): Long {
        return encryptStreamToFileWithMasterKey(
            inputStream = inputStream,
            destFile = destFile,
            masterKey = getOrCreateMasterKey(),
            keyStoreRandomIv = true,
            onProgress = onProgress,
            isCancelled = isCancelled
        )
    }

    internal fun encryptStreamToFileWithMasterKey(
        inputStream: InputStream,
        destFile: File,
        masterKey: SecretKey,
        keyStoreRandomIv: Boolean,
        onProgress: ((Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): Long {
        destFile.parentFile?.mkdirs()
        val dekBytes = ByteArray(32).also { secureRandom.nextBytes(it) }
        val dekKey = SecretKeySpec(dekBytes, "AES")
        val wrappedDek = encryptBytesWithKey(dekBytes, masterKey, keyStoreRandomIv = keyStoreRandomIv)
        dekBytes.fill(0)

        var totalPlainBytes = 0L
        try {
            FileOutputStream(destFile).use { fos ->
                val dos = DataOutputStream(fos)
                dos.write(STREAM_FILE_MAGIC_V3)
                dos.writeInt(wrappedDek.size)
                dos.write(wrappedDek)
                ChunkedGcmOutputStream(
                    underlying = dos,
                    key = dekKey,
                    keyStoreRandomIv = false,
                    chunkSizeBytes = STREAM_CHUNK_BYTES_V3
                ).use { gcmOut ->
                    val buffer = ByteArray(STREAM_CHUNK_BYTES_V3)
                    while (true) {
                        if (isCancelled()) throw CancellationException("Vault encryption cancelled")
                        val read = inputStream.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            gcmOut.write(buffer, 0, read)
                            totalPlainBytes += read
                            onProgress?.invoke(totalPlainBytes)
                        }
                    }
                }
            }
            return totalPlainBytes
        } catch (t: Throwable) {
            secureDeleteFile(destFile)
            throw t
        }
    }

    /**
     * Streams decrypted bytes from SVSTREAM3 (envelope DEK), legacy SVSTREAM2 (64 KB Keystore chunks),
     * or legacy single-block .enc files directly to [outputStream].
     */
    fun decryptFileToStream(
        sourceFile: File,
        outputStream: OutputStream,
        onProgress: ((Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): Long {
        return decryptFileToStreamWithMasterKey(
            sourceFile = sourceFile,
            outputStream = outputStream,
            masterKey = getOrCreateMasterKey(),
            onProgress = onProgress,
            isCancelled = isCancelled
        )
    }

    internal fun decryptFileToStreamWithMasterKey(
        sourceFile: File,
        outputStream: OutputStream,
        masterKey: SecretKey,
        onProgress: ((Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): Long {
        require(sourceFile.exists()) { "Encrypted vault payload is missing." }
        FileInputStream(sourceFile).use { fis ->
            val bis = BufferedInputStream(fis, 16 * 1024)
            bis.mark(STREAM_FILE_MAGIC_V3.size + 4)
            val probe = ByteArray(STREAM_FILE_MAGIC_V3.size)
            val probeRead = bis.read(probe)

            return when {
                probeRead == STREAM_FILE_MAGIC_V3.size && probe.contentEquals(STREAM_FILE_MAGIC_V3) -> {
                    val dis = DataInputStream(bis)
                    val wrappedDekLen = dis.readInt()
                    require(wrappedDekLen in 32..512) { "Corrupted envelope key header" }
                    val wrappedDek = ByteArray(wrappedDekLen)
                    dis.readFully(wrappedDek)
                    val dekBytes = decryptBytesWithKey(wrappedDek, masterKey)
                    val dekKey = SecretKeySpec(dekBytes, "AES")
                    dekBytes.fill(0)
                    streamDecryptChunks(dis, dekKey, outputStream, STREAM_CHUNK_BYTES_V3, onProgress, isCancelled)
                }

                probeRead == STREAM_FILE_MAGIC_V2.size && probe.contentEquals(STREAM_FILE_MAGIC_V2) -> {
                    streamDecryptChunks(bis, masterKey, outputStream, STREAM_CHUNK_BYTES_V2, onProgress, isCancelled)
                }

                else -> {
                    bis.reset()
                    if (isCancelled()) throw CancellationException("Vault decryption cancelled")
                    val legacyBytes = decryptBytesWithKey(bis.readBytes(), masterKey)
                    outputStream.write(legacyBytes)
                    outputStream.flush()
                    onProgress?.invoke(legacyBytes.size.toLong())
                    legacyBytes.size.toLong()
                }
            }
        }
    }

    private fun streamDecryptChunks(
        input: InputStream,
        key: SecretKey,
        outputStream: OutputStream,
        bufferSize: Int,
        onProgress: ((Long) -> Unit)?,
        isCancelled: () -> Boolean
    ): Long {
        var total = 0L
        ChunkedGcmInputStream(input, key).use { gcmIn ->
            val buffer = ByteArray(bufferSize)
            while (true) {
                if (isCancelled()) throw CancellationException("Vault decryption cancelled")
                val read = gcmIn.read(buffer)
                if (read < 0) break
                if (read > 0) {
                    outputStream.write(buffer, 0, read)
                    total += read
                    onProgress?.invoke(total)
                }
            }
        }
        outputStream.flush()
        return total
    }

    fun decryptFromFile(sourceFile: File): ByteArray {
        val out = ByteArrayOutputStream()
        decryptFileToStream(sourceFile, out)
        return out.toByteArray()
    }

    /**
     * Overwrites the header and tail of a file with zeros using a small reusable 32 KB buffer
     * before unlinking so wiping large temporary playback files stays fast with minimal RAM.
     */
    fun secureDeleteFile(file: File) {
        if (!file.exists()) return
        runCatching {
            val fileLength = file.length()
            if (fileLength > 0L) {
                RandomAccessFile(file, "rw").use { raf ->
                    val zeroBuf = ByteArray(32 * 1024)
                    val headBytes = minOf(fileLength, 128L * 1024L)
                    var written = 0L
                    raf.seek(0L)
                    while (written < headBytes) {
                        val step = minOf(zeroBuf.size.toLong(), headBytes - written).toInt()
                        raf.write(zeroBuf, 0, step)
                        written += step
                    }
                    if (fileLength > headBytes) {
                        val tailStart = maxOf(headBytes, fileLength - 64L * 1024L)
                        raf.seek(tailStart)
                        var remaining = fileLength - tailStart
                        while (remaining > 0L) {
                            val step = minOf(zeroBuf.size.toLong(), remaining).toInt()
                            raf.write(zeroBuf, 0, step)
                            remaining -= step
                        }
                    }
                }
            }
        }
        file.delete()
    }

    /**
     * Opens a streaming AES-256-GCM .smartvault V2 encrypted output stream backed by PBKDF2 key derivation.
     */
    fun openStreamingBackupOutput(rawOut: OutputStream, passphrase: String): OutputStream {
        require(passphrase.length >= 4) { "Passphrase must be at least 4 characters." }
        val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val key = deriveAes256Key(passphrase, salt)
        val dataOut = DataOutputStream(rawOut)
        val magic = BACKUP_MAGIC_V2.toByteArray(Charsets.UTF_8)
        dataOut.writeInt(magic.size)
        dataOut.write(magic)
        dataOut.writeInt(salt.size)
        dataOut.write(salt)
        dataOut.flush()
        return ChunkedGcmOutputStream(
            underlying = dataOut,
            key = key,
            keyStoreRandomIv = false,
            chunkSizeBytes = BACKUP_CHUNK_BYTES
        )
    }

    /**
     * Inspects a .smartvault backup header and opens either a V2 streaming InputStream or reports V1.
     */
    sealed interface BackupStreamHandle {
        data class StreamingV2(val decryptedStream: InputStream) : BackupStreamHandle
        data class LegacyV1(val magicAlreadyConsumedInStream: InputStream) : BackupStreamHandle
    }

    fun openBackupInput(rawIn: InputStream, passphrase: String): BackupStreamHandle {
        val bis = BufferedInputStream(rawIn, BACKUP_CHUNK_BYTES)
        val dataIn = DataInputStream(bis)
        val magicLen = dataIn.readInt()
        require(magicLen in 1..64) { "Corrupted backup file" }
        val magicBytes = ByteArray(magicLen)
        dataIn.readFully(magicBytes)
        val magic = String(magicBytes, Charsets.UTF_8)

        return when (magic) {
            BACKUP_MAGIC_V2 -> {
                val saltLen = dataIn.readInt()
                require(saltLen == 16) { "Invalid backup salt" }
                val salt = ByteArray(saltLen)
                dataIn.readFully(salt)
                val key = deriveAes256Key(passphrase, salt)
                BackupStreamHandle.StreamingV2(ChunkedGcmInputStream(dataIn, key))
            }
            BACKUP_MAGIC_V1 -> BackupStreamHandle.LegacyV1(dataIn)
            else -> throw IllegalArgumentException("Not a valid SmartAI .smartvault backup file")
        }
    }

    fun decryptLegacyV1PayloadAfterMagic(dataIn: InputStream, passphrase: String): ByteArray {
        val dis = DataInputStream(dataIn)
        val saltLen = dis.readInt()
        require(saltLen == 16) { "Invalid backup salt" }
        val salt = ByteArray(saltLen)
        dis.readFully(salt)

        val ivLen = dis.readInt()
        require(ivLen in 12..16) { "Invalid backup IV" }
        val iv = ByteArray(ivLen)
        dis.readFully(iv)

        val cipherText = dis.readBytes()
        val key = deriveAes256Key(passphrase, salt)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        return cipher.doFinal(cipherText)
    }

    fun encryptBackupStream(plainIn: InputStream, cipherOut: OutputStream, passphrase: String) {
        openStreamingBackupOutput(cipherOut, passphrase).use { encOut ->
            val buf = ByteArray(BACKUP_CHUNK_BYTES)
            while (true) {
                val read = plainIn.read(buf)
                if (read < 0) break
                if (read > 0) encOut.write(buf, 0, read)
            }
        }
    }

    fun decryptBackupStream(cipherIn: InputStream, plainOut: OutputStream, passphrase: String) {
        when (val handle = openBackupInput(cipherIn, passphrase)) {
            is BackupStreamHandle.StreamingV2 -> {
                handle.decryptedStream.use { decIn ->
                    val buf = ByteArray(BACKUP_CHUNK_BYTES)
                    while (true) {
                        val read = decIn.read(buf)
                        if (read < 0) break
                        if (read > 0) plainOut.write(buf, 0, read)
                    }
                    plainOut.flush()
                }
            }
            is BackupStreamHandle.LegacyV1 -> {
                val bytes = decryptLegacyV1PayloadAfterMagic(handle.magicAlreadyConsumedInStream, passphrase)
                plainOut.write(bytes)
                plainOut.flush()
            }
        }
    }

    /**
     * Encrypts portable .smartvault V1 bytes (kept for compatibility and unit-level checks).
     */
    fun encryptBackupWithPassphrase(plainBytes: ByteArray, passphrase: String): ByteArray {
        val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val key = deriveAes256Key(passphrase, salt)

        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val cipherText = cipher.doFinal(plainBytes)

        val magicBytes = BACKUP_MAGIC_V1.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(4 + magicBytes.size + 4 + salt.size + 4 + iv.size + cipherText.size)
            .putInt(magicBytes.size)
            .put(magicBytes)
            .putInt(salt.size)
            .put(salt)
            .putInt(iv.size)
            .put(iv)
            .put(cipherText)
            .array()
    }

    fun decryptBackupWithPassphrase(encryptedBytes: ByteArray, passphrase: String): ByteArray {
        val out = ByteArrayOutputStream()
        decryptBackupStream(ByteArrayInputStream(encryptedBytes), out, passphrase)
        return out.toByteArray()
    }

    private fun deriveAes256Key(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val factory = getPbkdf2Factory()
        val keyBytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(keyBytes, "AES")
    }

    private class ChunkedGcmOutputStream(
        underlying: OutputStream,
        private val key: SecretKey,
        private val keyStoreRandomIv: Boolean,
        chunkSizeBytes: Int = STREAM_CHUNK_BYTES_V3
    ) : OutputStream() {
        private val dataOut = DataOutputStream(underlying)
        private val buffer = ByteArray(chunkSizeBytes)
        private val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        private val reusableIv = ByteArray(GCM_IV_LENGTH_BYTES)
        private var pos = 0
        private var chunkIndex = 0L
        private var closed = false

        override fun write(b: Int) {
            if (closed) throw IllegalStateException("Stream is closed")
            buffer[pos++] = b.toByte()
            if (pos == buffer.size) flushChunk()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed) throw IllegalStateException("Stream is closed")
            var offset = off
            var remaining = len
            while (remaining > 0) {
                val space = buffer.size - pos
                val toCopy = minOf(space, remaining)
                System.arraycopy(b, offset, buffer, pos, toCopy)
                pos += toCopy
                offset += toCopy
                remaining -= toCopy
                if (pos == buffer.size) {
                    flushChunk()
                }
            }
        }

        private fun flushChunk() {
            if (pos == 0) return
            val iv: ByteArray
            if (keyStoreRandomIv) {
                cipher.init(Cipher.ENCRYPT_MODE, key)
                iv = cipher.iv ?: throw IllegalStateException("Android Keystore cipher did not return an IV.")
            } else {
                secureRandom.nextBytes(reusableIv)
                iv = reusableIv
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            }
            cipher.updateAAD(longToBytes(chunkIndex++))
            val encryptedChunk = cipher.doFinal(buffer, 0, pos)
            dataOut.writeInt(encryptedChunk.size)
            dataOut.writeInt(iv.size)
            dataOut.write(iv)
            dataOut.write(encryptedChunk)
            pos = 0
        }

        override fun flush() {
            dataOut.flush()
        }

        override fun close() {
            if (closed) return
            try {
                flushChunk()
                dataOut.writeInt(0) // explicit EOF marker to detect truncation
                dataOut.flush()
            } finally {
                closed = true
                dataOut.close()
            }
        }
    }

    private class ChunkedGcmInputStream(
        underlying: InputStream,
        private val key: SecretKey
    ) : InputStream() {
        private val dataIn = DataInputStream(underlying)
        private val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        private var currentPlain: ByteArray = ByteArray(0)
        private var currentPos = 0
        private var currentLen = 0
        private var chunkIndex = 0L
        private var eof = false

        override fun read(): Int {
            val one = ByteArray(1)
            val count = read(one, 0, 1)
            return if (count == -1) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!ensureChunk()) return -1
            val avail = currentLen - currentPos
            val toCopy = minOf(avail, len)
            System.arraycopy(currentPlain, currentPos, b, off, toCopy)
            currentPos += toCopy
            return toCopy
        }

        private fun ensureChunk(): Boolean {
            if (currentPos < currentLen) return true
            if (eof) return false

            val cipherLen = dataIn.readInt()
            if (cipherLen == 0) {
                eof = true
                return false
            }
            require(cipherLen in GCM_TAG_LENGTH_BYTES..MAX_ALLOWED_CHUNK_CIPHER_BYTES) {
                "Corrupted encrypted chunk size: $cipherLen"
            }
            val ivLen = dataIn.readInt()
            require(ivLen in 12..16) { "Invalid chunk IV length" }
            val iv = ByteArray(ivLen)
            dataIn.readFully(iv)
            val cipherBytes = ByteArray(cipherLen)
            dataIn.readFully(cipherBytes)

            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            cipher.updateAAD(longToBytes(chunkIndex++))
            val decrypted = cipher.doFinal(cipherBytes)
            if (decrypted.size != cipherLen - GCM_TAG_LENGTH_BYTES) {
                throw javax.crypto.AEADBadTagException("GCM authentication tag verification failed")
            }

            currentPlain = decrypted
            currentPos = 0
            currentLen = decrypted.size
            if (currentLen == 0) {
                throw EOFException("Unexpected empty encrypted chunk")
            }
            return true
        }

        override fun close() {
            eof = true
            dataIn.close()
        }
    }

    private fun longToBytes(value: Long): ByteArray =
        ByteBuffer.allocate(8).putLong(value).array()
}
