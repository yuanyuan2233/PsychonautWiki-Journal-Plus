package com.isaakhanimann.journal.data.prescription

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 处方原图私有加密存储库：
 * - 所有图片经等比压缩（长边 <= 1600px）并统一转为 JPEG 后使用 AES-256-GCM 加密写入 `filesDir/prescriptions/`；
 * - 严禁写入公共相册或 MediaStore；
 * - 严格校验单段文件名，防范路径穿越。
 */
@Singleton
class PrescriptionPhotoVault @Inject constructor(
    @ApplicationContext private val appContext: Context
) {
    private val keyMutex = Mutex()
    private val random = SecureRandom()

    @Volatile
    private var cachedSecretKey: SecretKey? = null

    private val vaultDir: File
        get() = File(appContext.filesDir, VAULT_DIR_NAME).apply { mkdirs() }

    private val fallbackKeyDir: File
        get() {
            val baseDir = runCatching { appContext.noBackupFilesDir }.getOrNull() ?: appContext.filesDir
            return File(baseDir, FALLBACK_KEY_DIR_NAME).apply {
                mkdirs()
                tightenOwnerOnlyPermissions(this, isDirectory = true)
            }
        }

    private val fallbackKeyFile: File
        get() = File(fallbackKeyDir, FALLBACK_KEY_FILE)

    private val legacyFallbackKeyFile: File
        get() = File(vaultDir, FALLBACK_KEY_FILE)

    /**
     * 解码原始拍照/相册图片，按旋转角矫正并压缩后加密保存，返回安全单段文件名。
     */
    suspend fun saveEncryptedPhoto(
        prescriptionUid: String,
        pageIndex: Int,
        rawBytes: ByteArray,
        rotationDegrees: Int = 0
    ): String = withContext(Dispatchers.IO) {
        require(rawBytes.isNotEmpty()) { "Prescription image data is empty" }
        val normalizedJpeg = compressToJpeg(rawBytes, rotationDegrees)
            ?: throw IOException("Unable to decode prescription image")
        savePrecompressedBytes(
            prescriptionUid = prescriptionUid,
            pageIndex = pageIndex,
            jpegBytes = normalizedJpeg
        )
    }

    /**
     * 将已压缩的 JPEG 字节静态加密写入私有目录（用于新拍归一化或备份导入还原）。
     */
    suspend fun savePrecompressedBytes(
        prescriptionUid: String,
        pageIndex: Int,
        jpegBytes: ByteArray
    ): String = withContext(Dispatchers.IO) {
        require(jpegBytes.isNotEmpty()) { "Prescription image bytes are empty" }
        val safeUid = sanitizeSegment(prescriptionUid)
        val fileName = "${safeUid}_p${pageIndex.coerceAtLeast(0)}.enc"
        val targetFile = resolveSafeFile(fileName)
            ?: throw SecurityException("Invalid prescription photo filename: $fileName")

        val key = getOrCreateSecretKey()
        val (iv, ciphertext) = encryptAesGcm(key, jpegBytes, random)

        val payload = ByteArray(1 + GCM_IV_LENGTH + ciphertext.size)
        payload[0] = FORMAT_VERSION_V1
        System.arraycopy(iv, 0, payload, 1, GCM_IV_LENGTH)
        System.arraycopy(ciphertext, 0, payload, 1 + GCM_IV_LENGTH, ciphertext.size)

        writeFileAtomically(
            targetFile = targetFile,
            prefix = "${safeUid.take(24)}_p${pageIndex.coerceAtLeast(0)}_",
            bytes = payload,
            ownerOnlyPermissions = true
        )
        fileName
    }

    suspend fun readDecryptedPhotoBytes(fileName: String): ByteArray? = withContext(Dispatchers.IO) {
        val file = resolveSafeFile(fileName) ?: return@withContext null
        if (!file.isFile) return@withContext null
        runCatching {
            val payload = file.readBytes()
            if (payload.size <= 1 + GCM_IV_LENGTH) return@runCatching null
            if (payload[0] != FORMAT_VERSION_V1) return@runCatching null
            val iv = payload.copyOfRange(1, 1 + GCM_IV_LENGTH)
            val ciphertext = payload.copyOfRange(1 + GCM_IV_LENGTH, payload.size)
            val primaryKey = getOrCreateSecretKey()
            try {
                decryptPayload(primaryKey, iv, ciphertext)
            } catch (primaryErr: Exception) {
                // 兼容历史上因 KeyStore 临时回退后又恢复导致的旧脑裂密文：仅尝试读取已存在的另一把密钥，绝不新建密钥
                val secondaryKey = loadSecondaryExistingKeyIfPresent(primaryKey)
                    ?: throw primaryErr
                decryptPayload(secondaryKey, iv, ciphertext)
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to decrypt prescription photo $fileName: ${err.message}")
        }.getOrNull()
    }

    private fun decryptPayload(key: SecretKey, iv: ByteArray, ciphertext: ByteArray): ByteArray =
        decryptAesGcm(key, iv, ciphertext)

    private fun loadSecondaryExistingKeyIfPresent(primaryKey: SecretKey): SecretKey? {
        val fallbackFile = migrateLegacyFallbackKeyIfNeeded()
        val isPrimaryFallback = primaryKey is SecretKeySpec
        return if (isPrimaryFallback) {
            (lookupAndroidKeyStoreKey() as? KeyStoreLookupResult.Found)?.key
        } else if (fallbackFile.isFile && fallbackFile.length() == 32L) {
            runCatching { SecretKeySpec(fallbackFile.readBytes(), "AES") }.getOrNull()
        } else {
            null
        }
    }

    suspend fun deletePhotoFiles(fileNames: List<String>) = withContext(Dispatchers.IO) {
        for (name in fileNames) {
            val file = resolveSafeFile(name) ?: continue
            if (file.isFile) {
                runCatching { file.delete() }
            }
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        val dir = File(appContext.filesDir, VAULT_DIR_NAME)
        if (!dir.isDirectory) return@withContext
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.name != FALLBACK_KEY_FILE) {
                runCatching { file.delete() }
            }
        }
    }

    private sealed interface KeyStoreLookupResult {
        data class Found(val key: SecretKey) : KeyStoreLookupResult
        data object NotFound : KeyStoreLookupResult
        data class Unavailable(val cause: Throwable) : KeyStoreLookupResult
    }

    private suspend fun getOrCreateSecretKey(): SecretKey {
        cachedSecretKey?.let { return it }
        return keyMutex.withLock {
            cachedSecretKey?.let { return@withLock it }
            val fallbackFile = migrateLegacyFallbackKeyIfNeeded()
            val hasValidFallback = fallbackFile.isFile && fallbackFile.length() == 32L
            val hasEncryptedPhotos = vaultDir.listFiles()
                ?.any { it.isFile && it.name.endsWith(".enc") } == true

            // 若此前因 AndroidKeyStore 不可用已建立 .vault_key，则持续锁定该回退密钥，
            // 严禁在 KeyStore 恢复后新生成 KeyStore 密钥导致脑裂并使既有 .enc 永久无法解密。
            val loaded = if (hasValidFallback) {
                loadExistingFallbackFileKey(fallbackFile)
            } else {
                when (val lookup = lookupAndroidKeyStoreKey()) {
                    is KeyStoreLookupResult.Found -> lookup.key
                    KeyStoreLookupResult.NotFound -> {
                        if (hasEncryptedPhotos) {
                            throw IOException("AndroidKeyStore key missing for existing encrypted prescription vault")
                        }
                        generateAndroidKeyStoreKey() ?: createFallbackFileKey(fallbackFile)
                    }
                    is KeyStoreLookupResult.Unavailable -> {
                        if (hasEncryptedPhotos) {
                            throw IOException(
                                "AndroidKeyStore unavailable for existing encrypted prescription vault",
                                lookup.cause
                            )
                        }
                        createFallbackFileKey(fallbackFile)
                    }
                }
            }
            cachedSecretKey = loaded
            loaded
        }
    }

    /**
     * 将历史版本存放在密文同目录（`filesDir/prescriptions/.vault_key`）的兜底密钥
     * 原子迁移至 `noBackupFilesDir/prescription_vault_keys/.vault_key`，并清理旧明文文件。
     */
    private fun migrateLegacyFallbackKeyIfNeeded(): File {
        return migrateLegacyFallbackKey(
            legacyFile = legacyFallbackKeyFile,
            targetFile = fallbackKeyFile,
            onFailure = { err -> Log.w(TAG, "Failed to migrate legacy fallback vault key: ${err.message}") }
        )
    }

    private fun lookupAndroidKeyStoreKey(): KeyStoreLookupResult {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) KeyStoreLookupResult.Found(existing) else KeyStoreLookupResult.NotFound
        } catch (err: Throwable) {
            Log.w(TAG, "AndroidKeyStore lookup unavailable for prescription vault: ${err.message}")
            KeyStoreLookupResult.Unavailable(err)
        }
    }

    private fun generateAndroidKeyStoreKey(): SecretKey? {
        return runCatching {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            generator.generateKey()
        }.onFailure { err ->
            Log.w(TAG, "AndroidKeyStore key generation unavailable for prescription vault, falling back to app-private key: ${err.message}")
        }.getOrNull()
    }

    private fun loadExistingFallbackFileKey(keyFile: File): SecretKey {
        val raw = keyFile.readBytes()
        if (raw.size != 32) {
            throw IOException("Corrupted fallback vault key length: ${raw.size}")
        }
        return SecretKeySpec(raw, "AES")
    }

    private fun createFallbackFileKey(keyFile: File): SecretKey {
        val raw = ByteArray(32).also { random.nextBytes(it) }
        writeFileAtomically(
            targetFile = keyFile,
            prefix = "vault_key_",
            bytes = raw,
            ownerOnlyPermissions = true
        )
        return SecretKeySpec(raw, "AES")
    }

    private fun writeFileAtomically(
        targetFile: File,
        prefix: String,
        bytes: ByteArray,
        ownerOnlyPermissions: Boolean = false
    ) {
        writeFileAtomicallyInternal(
            targetFile = targetFile,
            fallbackDir = vaultDir,
            prefix = prefix,
            bytes = bytes,
            ownerOnlyPermissions = ownerOnlyPermissions
        )
    }

    private fun compressToJpeg(rawBytes: ByteArray, rotationDegrees: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val maxSide = max(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        while (maxSide / sampleSize > MAX_IMAGE_LONG_SIDE_PX * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var working = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts) ?: return null
        try {
            val normRotation = ((rotationDegrees % 360) + 360) % 360
            if (normRotation != 0) {
                val matrix = Matrix().apply { postRotate(normRotation.toFloat()) }
                val rotated = Bitmap.createBitmap(working, 0, 0, working.width, working.height, matrix, true)
                if (rotated !== working && !working.isRecycled) {
                    working.recycle()
                }
                working = rotated
            }
            val currentMax = max(working.width, working.height)
            if (currentMax > MAX_IMAGE_LONG_SIDE_PX) {
                val scale = MAX_IMAGE_LONG_SIDE_PX.toFloat() / currentMax.toFloat()
                val targetW = (working.width * scale).roundToInt().coerceAtLeast(1)
                val targetH = (working.height * scale).roundToInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(working, targetW, targetH, true)
                if (scaled !== working && !working.isRecycled) {
                    working.recycle()
                }
                working = scaled
            }
            val out = ByteArrayOutputStream()
            working.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            return out.toByteArray()
        } finally {
            if (!working.isRecycled) {
                working.recycle()
            }
        }
    }

    private fun resolveSafeFile(fileName: String): File? {
        val trimmed = fileName.trim()
        if (!SAFE_FILENAME_REGEX.matches(trimmed)) return null
        val root = vaultDir.canonicalFile
        val target = File(root, trimmed).canonicalFile
        if (target.parentFile != root) return null
        return target
    }

    private fun sanitizeSegment(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9_\\-]"), "")
        return cleaned.take(48).ifEmpty { "rx" }
    }

    companion object {
        private const val TAG = "PrescriptionPhotoVault"
        private const val VAULT_DIR_NAME = "prescriptions"
        private const val FALLBACK_KEY_DIR_NAME = "prescription_vault_keys"
        private const val FALLBACK_KEY_FILE = ".vault_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "journal_prescription_vault_v1"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION_V1: Byte = 1
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
        private const val MAX_IMAGE_LONG_SIDE_PX = 1600
        private const val JPEG_QUALITY = 82
        private val SAFE_FILENAME_REGEX = Regex("^[A-Za-z0-9_\\-]+\\.enc$")

        fun computeSha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        internal fun encryptAesGcm(
            key: SecretKey,
            plaintext: ByteArray,
            random: SecureRandom = SecureRandom()
        ): Pair<ByteArray, ByteArray> {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            val iv: ByteArray
            if (key !is SecretKeySpec) {
                // AndroidKeyStore 密钥默认启用 setRandomizedEncryptionRequired(true)，
                // 禁止调用方传入自定义 IV；由 KeyStore 内部生成 12 字节随机 IV 并通过 cipher.iv 取回。
                cipher.init(Cipher.ENCRYPT_MODE, key)
                iv = cipher.iv?.takeIf { it.size == GCM_IV_LENGTH }
                    ?: throw IOException("AndroidKeyStore cipher did not generate a $GCM_IV_LENGTH-byte GCM IV")
            } else {
                iv = ByteArray(GCM_IV_LENGTH).also { random.nextBytes(it) }
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            }
            val ciphertext = cipher.doFinal(plaintext)
            return iv to ciphertext
        }

        internal fun decryptAesGcm(key: SecretKey, iv: ByteArray, ciphertext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(ciphertext)
        }

        internal fun migrateLegacyFallbackKey(
            legacyFile: File,
            targetFile: File,
            onFailure: (Throwable) -> Unit = {}
        ): File {
            if (!legacyFile.isFile) return targetFile
            if (targetFile.isFile && targetFile.length() == 32L) {
                runCatching { legacyFile.delete() }
                return targetFile
            }
            if (legacyFile.length() == 32L) {
                runCatching {
                    val raw = legacyFile.readBytes()
                    if (raw.size == 32) {
                        writeFileAtomicallyInternal(
                            targetFile = targetFile,
                            fallbackDir = targetFile.parentFile ?: legacyFile.parentFile ?: File("."),
                            prefix = "vault_key_mig_",
                            bytes = raw,
                            ownerOnlyPermissions = true
                        )
                        if (targetFile.isFile && targetFile.length() == 32L) {
                            legacyFile.delete()
                        }
                    }
                }.onFailure(onFailure)
            }
            return if (targetFile.isFile && targetFile.length() == 32L) targetFile else legacyFile
        }

        private fun writeFileAtomicallyInternal(
            targetFile: File,
            fallbackDir: File,
            prefix: String,
            bytes: ByteArray,
            ownerOnlyPermissions: Boolean
        ) {
            val dir = targetFile.parentFile ?: fallbackDir
            dir.mkdirs()
            val tempFile = File.createTempFile(prefix, ".tmp", dir)
            try {
                if (ownerOnlyPermissions) {
                    tightenOwnerOnlyPermissions(tempFile, isDirectory = false)
                }
                FileOutputStream(tempFile).use { fos ->
                    fos.write(bytes)
                    fos.fd.sync()
                }
                try {
                    Files.move(
                        tempFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        tempFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
                if (ownerOnlyPermissions) {
                    tightenOwnerOnlyPermissions(targetFile, isDirectory = false)
                }
            } catch (e: Exception) {
                runCatching { tempFile.delete() }
                throw e
            }
        }

        internal fun tightenOwnerOnlyPermissions(file: File, isDirectory: Boolean) {
            runCatching {
                file.setReadable(false, false)
                file.setReadable(true, true)
                file.setWritable(false, false)
                file.setWritable(true, true)
                file.setExecutable(false, false)
                if (isDirectory) {
                    file.setExecutable(true, true)
                }
            }
        }
    }
}
