package com.isaakhanimann.journal.ui.tabs.settings

import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class EncryptedJournalBackupContainer(
    @EncodeDefault val format: String = JournalBackupCrypto.FORMAT_V1,
    @EncodeDefault val version: Int = 1,
    @EncodeDefault val kdf: String = JournalBackupCrypto.KDF_ALGORITHM,
    @EncodeDefault val iterations: Int = JournalBackupCrypto.DEFAULT_ITERATIONS,
    val saltBase64: String,
    val ivBase64: String,
    val ciphertextBase64: String
)

class InvalidBackupPassphraseException(
    message: String,
    cause: Throwable? = null,
    val code: DomainMessageCode = DomainMessageCode.CRYPTO_DECRYPT_FAILED
) : GeneralSecurityException(message, cause)

/**
 * 基于口令的 AES-256-GCM 本地备份加密容器：
 * - 使用 PBKDF2WithHmacSHA256（120,000 次迭代，16B 随机盐）+ AES/GCM/NoPadding（12B 随机 IV，128-bit 认证标签）；
 * - 密钥材料与口令字符数组在 finally 块即时清零，严禁写入日志；
 * - 对旧版明文 JSON 备份保持导入自动识别与向后兼容。
 */
object JournalBackupCrypto {

    const val FORMAT_V1 = "journal-encrypted-backup-v1"
    const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    const val DEFAULT_ITERATIONS = 120_000
    private const val MIN_ITERATIONS = 10_000
    private const val MAX_ITERATIONS = 1_000_000
    private const val KEY_LENGTH_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private val secureRandom = SecureRandom()
    private val json = Json { ignoreUnknownKeys = true }

    fun isEncryptedBackupEnvelope(rawText: String): Boolean {
        val trimmed = rawText.trimStart()
        if (!trimmed.startsWith("{") || !trimmed.contains(FORMAT_V1)) return false
        return runCatching {
            val container = json.decodeFromString<EncryptedJournalBackupContainer>(trimmed)
            container.format == FORMAT_V1 &&
                container.saltBase64.isNotBlank() &&
                container.ivBase64.isNotBlank() &&
                container.ciphertextBase64.isNotBlank()
        }.getOrDefault(false)
    }

    fun encrypt(plaintextUtf8: String, passphrase: CharArray): String {
        var keyBytes: ByteArray? = null
        return try {
            require(passphrase.isNotEmpty()) { "Passphrase must not be empty" }
            val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
            val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
            val derivedKey = deriveAesKey(passphrase, salt, DEFAULT_ITERATIONS)
            keyBytes = derivedKey
            val keySpec = SecretKeySpec(derivedKey, "AES")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
            val ciphertext = cipher.doFinal(plaintextUtf8.toByteArray(Charsets.UTF_8))
            val encoder = Base64.getEncoder()
            val container = EncryptedJournalBackupContainer(
                format = FORMAT_V1,
                version = 1,
                kdf = KDF_ALGORITHM,
                iterations = DEFAULT_ITERATIONS,
                saltBase64 = encoder.encodeToString(salt),
                ivBase64 = encoder.encodeToString(iv),
                ciphertextBase64 = encoder.encodeToString(ciphertext)
            )
            json.encodeToString(container)
        } finally {
            passphrase.fill('\u0000')
            keyBytes?.fill(0)
        }
    }

    fun decrypt(envelopeJson: String, passphrase: CharArray): String {
        var keyBytes: ByteArray? = null
        return try {
            if (passphrase.isEmpty()) {
                throw InvalidBackupPassphraseException(
                    message = "Backup passphrase must not be empty",
                    code = DomainMessageCode.CRYPTO_PASSPHRASE_EMPTY
                )
            }
            val container = try {
                json.decodeFromString<EncryptedJournalBackupContainer>(envelopeJson.trim())
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid encrypted backup container format", e)
            }
            require(container.format == FORMAT_V1 && container.version == 1) {
                "Unsupported encrypted backup version: ${container.format} v${container.version}"
            }
            require(container.kdf == KDF_ALGORITHM) {
                "Unsupported key derivation algorithm: ${container.kdf}"
            }
            require(container.iterations in MIN_ITERATIONS..MAX_ITERATIONS) {
                "Invalid KDF iteration count: ${container.iterations}"
            }

            val decoder = Base64.getDecoder()
            val salt = decoder.decode(container.saltBase64)
            val iv = decoder.decode(container.ivBase64)
            val ciphertext = decoder.decode(container.ciphertextBase64)
            require(salt.size >= 8 && iv.size == IV_BYTES && ciphertext.size > GCM_TAG_BITS / 8) {
                "Corrupted encrypted backup header parameters"
            }

            val derivedKey = deriveAesKey(passphrase, salt, container.iterations)
            keyBytes = derivedKey
            val keySpec = SecretKeySpec(derivedKey, "AES")
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
                val plainBytes = cipher.doFinal(ciphertext)
                String(plainBytes, Charsets.UTF_8)
            } catch (e: AEADBadTagException) {
                throw InvalidBackupPassphraseException(
                    message = "Incorrect backup passphrase or tampered ciphertext",
                    cause = e,
                    code = DomainMessageCode.CRYPTO_DECRYPT_FAILED
                )
            }
        } finally {
            passphrase.fill('\u0000')
            keyBytes?.fill(0)
        }
    }

    private fun deriveAesKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_LENGTH_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
