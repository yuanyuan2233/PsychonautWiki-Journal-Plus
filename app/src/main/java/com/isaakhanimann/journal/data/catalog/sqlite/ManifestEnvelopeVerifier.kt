package com.isaakhanimann.journal.data.catalog.sqlite

import com.google.crypto.tink.subtle.Ed25519Verify
import com.isaakhanimann.journal.BuildConfig
import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64

@Serializable
data class SignedManifestEnvelope(
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("key_id") val keyId: String,
    @SerialName("payload_utf8") val payloadUtf8: String,
    @SerialName("signature_base64") val signatureBase64: String
)

@Serializable
data class ManifestPayload(
    @SerialName("manifest_version") val manifestVersion: Int,
    @SerialName("issued_at") val issuedAt: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("pack_schema_version") val packSchemaVersion: Int,
    @SerialName("min_app_version") val minAppVersion: Int,
    @SerialName("max_app_version") val maxAppVersion: Int? = null,
    @SerialName("revoked_versions") val revokedVersions: Map<String, List<Int>> = emptyMap(),
    val packs: List<DataPackDescriptorDto> = emptyList()
)

@Serializable
data class DataPackDescriptorDto(
    @SerialName("pack_id") val packId: String,
    @SerialName("pack_type") val packType: String,
    @SerialName("city_code") val cityCode: String? = null,
    @SerialName("data_version") val dataVersion: Int,
    val requires: Map<String, String> = emptyMap(),
    val artifacts: List<PackArtifactDto> = emptyList(),
    val patches: List<PackPatchDto> = emptyList(),
    @SerialName("golden_check") val goldenCheck: GoldenCheckSpecDto
)

@Serializable
data class PackArtifactDto(
    val encoding: String,
    val url: String,
    val sha256: String,
    val size: Long,
    @SerialName("uncompressed_size") val uncompressedSize: Long
)

@Serializable
data class PackPatchDto(
    @SerialName("from_version") val fromVersion: Int,
    @SerialName("from_sha256") val fromSha256: String,
    @SerialName("to_sha256") val toSha256: String,
    val url: String,
    val size: Long
)

@Serializable
data class GoldenCheckSpecDto(
    @SerialName("min_table_rows") val minTableRows: Map<String, Int> = emptyMap(),
    @SerialName("required_probe_ids") val requiredProbeIds: List<String> = emptyList()
)

/**
 * 清单语义安全校验策略（在 Ed25519 验签通过后强制执行）。
 */
data class ManifestValidationPolicy(
    val currentAppVersion: Int = BuildConfig.VERSION_CODE,
    val expectedPackSchemaVersion: Int = DEFAULT_PACK_SCHEMA_VERSION,
    val minAcceptedManifestVersion: Int = 1,
    val allowedClockSkewSeconds: Long = 300L,
    val enforceTimeWindow: Boolean = true,
    val allowedPackTypes: Set<String> = DEFAULT_ALLOWED_PACK_TYPES,
    val nowProvider: () -> Instant = Instant::now
) {
    companion object {
        const val DEFAULT_PACK_SCHEMA_VERSION = 2
        val DEFAULT_ALLOWED_PACK_TYPES: Set<String> = setOf(
            "CORE_PHARMA",
            "PHARMA_EXTENSION",
            "PHARMA_OVERLAY",
            "REGION_PHARMACY",
            "OCR_MODEL"
        )
    }
}

sealed interface ManifestVerifyResult {
    data class Valid(
        val keyId: String,
        val payload: ManifestPayload
    ) : ManifestVerifyResult

    data class Invalid(
        val reason: String,
        val causeClassName: String? = null,
        val code: DomainMessageCode = DomainMessageCode.MANIFEST_PARSE_FAILED
    ) : ManifestVerifyResult
}

/**
 * 单文件签名信封验签器：
 * 1. 按构建变体隔离公钥（Release 默认不信任 Demo 测试公钥）；
 * 2. 先用 Tink Ed25519Verify 校验 64B 裸签名，精准捕获密码学异常不吞 Error；
 * 3. 验签通过后解析 ManifestPayload，并强制校验有效期、App 版本门槛、pack_schema_version、
 *    manifest_version 防回滚、吊销列表及 pack_type 白名单。
 */
class ManifestEnvelopeVerifier(
    private val keyLookup: (String) -> ByteArray? = PackPublicKeyRegistry.defaultKeyLookup(),
    private val defaultPolicy: ManifestValidationPolicy = ManifestValidationPolicy()
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun verifyAndParse(
        envelopeJson: String,
        policy: ManifestValidationPolicy = defaultPolicy
    ): ManifestVerifyResult {
        val envelope = try {
            json.decodeFromString<SignedManifestEnvelope>(envelopeJson)
        } catch (e: SerializationException) {
            return ManifestVerifyResult.Invalid(
                reason = "Manifest envelope JSON parse failed: ${e.message}",
                causeClassName = e::class.java.simpleName,
                code = DomainMessageCode.MANIFEST_PARSE_FAILED
            )
        } catch (e: IllegalArgumentException) {
            return ManifestVerifyResult.Invalid(
                reason = "Invalid manifest envelope JSON argument: ${e.message}",
                causeClassName = e::class.java.simpleName,
                code = DomainMessageCode.MANIFEST_PARSE_FAILED
            )
        }

        if (envelope.schemaVersion != 1) {
            return ManifestVerifyResult.Invalid(
                reason = "Unsupported manifest envelope schema_version: ${envelope.schemaVersion}",
                code = DomainMessageCode.MANIFEST_UNSUPPORTED_ENVELOPE_VERSION
            )
        }
        if (envelope.keyId.isBlank()) {
            return ManifestVerifyResult.Invalid(
                reason = "Manifest signing key_id must not be blank",
                code = DomainMessageCode.MANIFEST_KEY_ID_EMPTY
            )
        }
        val pubKey = keyLookup(envelope.keyId)
            ?: return ManifestVerifyResult.Invalid(
                reason = "Unknown or unauthorized signing public key: ${envelope.keyId}",
                code = DomainMessageCode.MANIFEST_UNKNOWN_KEY
            )
        if (pubKey.size != 32) {
            return ManifestVerifyResult.Invalid(
                reason = "Invalid Ed25519 public key length: ${pubKey.size}",
                code = DomainMessageCode.MANIFEST_UNKNOWN_KEY
            )
        }

        val sigBytes = try {
            Base64.getDecoder().decode(envelope.signatureBase64)
        } catch (e: IllegalArgumentException) {
            return ManifestVerifyResult.Invalid(
                reason = "Signature Base64 decode failed: ${e.message}",
                causeClassName = e::class.java.simpleName,
                code = DomainMessageCode.MANIFEST_INVALID_SIGNATURE_FORMAT
            )
        }
        if (sigBytes.size != 64) {
            return ManifestVerifyResult.Invalid(
                reason = "Invalid Ed25519 signature length: ${sigBytes.size}",
                code = DomainMessageCode.MANIFEST_INVALID_SIGNATURE_FORMAT
            )
        }

        try {
            Ed25519Verify(pubKey).verify(sigBytes, envelope.payloadUtf8.toByteArray(Charsets.UTF_8))
        } catch (e: GeneralSecurityException) {
            return ManifestVerifyResult.Invalid(
                reason = "Ed25519 signature verification failed (keyId=${envelope.keyId}): ${e.message ?: "signature mismatch"}",
                causeClassName = e::class.java.simpleName,
                code = DomainMessageCode.MANIFEST_SIGNATURE_INVALID
            )
        } catch (e: IllegalArgumentException) {
            return ManifestVerifyResult.Invalid(
                reason = "Invalid Ed25519 verification parameter (keyId=${envelope.keyId}): ${e.message}",
                causeClassName = e::class.java.simpleName,
                code = DomainMessageCode.MANIFEST_SIGNATURE_INVALID
            )
        }

        val payload = try {
            json.decodeFromString<ManifestPayload>(envelope.payloadUtf8)
        } catch (e: SerializationException) {
            return ManifestVerifyResult.Invalid(
                reason = "Manifest payload parse failed: ${e.message}",
                causeClassName = e::class.java.simpleName,
                code = DomainMessageCode.MANIFEST_PARSE_FAILED
            )
        } catch (e: IllegalArgumentException) {
            return ManifestVerifyResult.Invalid(
                reason = "Invalid manifest payload argument: ${e.message}",
                causeClassName = e::class.java.simpleName,
                code = DomainMessageCode.MANIFEST_PARSE_FAILED
            )
        }

        validatePayload(payload, policy)?.let { return it }
        return ManifestVerifyResult.Valid(keyId = envelope.keyId, payload = payload)
    }

    private fun validatePayload(
        payload: ManifestPayload,
        policy: ManifestValidationPolicy
    ): ManifestVerifyResult.Invalid? {
        if (payload.manifestVersion < 1) {
            return ManifestVerifyResult.Invalid(
                reason = "Invalid manifest_version: ${payload.manifestVersion}",
                code = DomainMessageCode.MANIFEST_PARSE_FAILED
            )
        }
        if (payload.manifestVersion < policy.minAcceptedManifestVersion) {
            return ManifestVerifyResult.Invalid(
                reason = "Manifest version rollback detected: actual ${payload.manifestVersion} < min ${policy.minAcceptedManifestVersion}",
                code = DomainMessageCode.MANIFEST_VERSION_ROLLBACK
            )
        }
        if (payload.packSchemaVersion != policy.expectedPackSchemaVersion) {
            return ManifestVerifyResult.Invalid(
                reason = "Incompatible pack_schema_version: expected ${policy.expectedPackSchemaVersion}, actual ${payload.packSchemaVersion}",
                code = DomainMessageCode.MANIFEST_SCHEMA_INCOMPATIBLE
            )
        }
        if (payload.minAppVersion < 1) {
            return ManifestVerifyResult.Invalid(
                reason = "Invalid min_app_version: ${payload.minAppVersion}",
                code = DomainMessageCode.MANIFEST_APP_VERSION_OUT_OF_RANGE
            )
        }
        val maxAppVersion = payload.maxAppVersion
        if (maxAppVersion != null && maxAppVersion < payload.minAppVersion) {
            return ManifestVerifyResult.Invalid(
                reason = "Invalid app version range: min_app_version=${payload.minAppVersion} > max_app_version=$maxAppVersion",
                code = DomainMessageCode.MANIFEST_APP_VERSION_OUT_OF_RANGE
            )
        }
        if (policy.currentAppVersion < payload.minAppVersion) {
            return ManifestVerifyResult.Invalid(
                reason = "Current app version too low: ${policy.currentAppVersion} < min_app_version=${payload.minAppVersion}",
                code = DomainMessageCode.MANIFEST_APP_VERSION_OUT_OF_RANGE
            )
        }
        if (maxAppVersion != null && policy.currentAppVersion > maxAppVersion) {
            return ManifestVerifyResult.Invalid(
                reason = "Current app version exceeds manifest upper bound: ${policy.currentAppVersion} > max_app_version=$maxAppVersion",
                code = DomainMessageCode.MANIFEST_APP_VERSION_OUT_OF_RANGE
            )
        }

        val issuedAt = try {
            Instant.parse(payload.issuedAt)
        } catch (e: DateTimeParseException) {
            return ManifestVerifyResult.Invalid(
                reason = "Invalid issued_at timestamp: ${payload.issuedAt}",
                causeClassName = e::class.java.simpleName,
                code = DomainMessageCode.MANIFEST_PARSE_FAILED
            )
        }
        val expiresAt = try {
            Instant.parse(payload.expiresAt)
        } catch (e: DateTimeParseException) {
            return ManifestVerifyResult.Invalid(
                reason = "Invalid expires_at timestamp: ${payload.expiresAt}",
                causeClassName = e::class.java.simpleName,
                code = DomainMessageCode.MANIFEST_PARSE_FAILED
            )
        }
        if (expiresAt.isBefore(issuedAt)) {
            return ManifestVerifyResult.Invalid(
                reason = "Manifest validity window inverted: expires_at($expiresAt) before issued_at($issuedAt)",
                code = DomainMessageCode.MANIFEST_EXPIRED_OR_NOT_YET_VALID
            )
        }
        if (policy.enforceTimeWindow) {
            val now = policy.nowProvider()
            val skew = policy.allowedClockSkewSeconds.coerceAtLeast(0L)
            if (now.isAfter(expiresAt.plusSeconds(skew))) {
                return ManifestVerifyResult.Invalid(
                    reason = "Manifest expired: expires_at=$expiresAt, now=$now",
                    code = DomainMessageCode.MANIFEST_EXPIRED_OR_NOT_YET_VALID
                )
            }
            if (issuedAt.isAfter(now.plusSeconds(skew))) {
                return ManifestVerifyResult.Invalid(
                    reason = "Manifest issued_at is ahead of current clock: issued_at=$issuedAt, now=$now",
                    code = DomainMessageCode.MANIFEST_EXPIRED_OR_NOT_YET_VALID
                )
            }
        }

        for ((packId, revokedList) in payload.revokedVersions) {
            if (packId.isBlank()) {
                return ManifestVerifyResult.Invalid(
                    reason = "revoked_versions contains blank pack_id",
                    code = DomainMessageCode.MANIFEST_PARSE_FAILED
                )
            }
            if (revokedList.any { it < 1 }) {
                return ManifestVerifyResult.Invalid(
                    reason = "revoked_versions[$packId] contains invalid version number",
                    code = DomainMessageCode.MANIFEST_PARSE_FAILED
                )
            }
        }

        for (pack in payload.packs) {
            if (pack.packId.isBlank()) {
                return ManifestVerifyResult.Invalid(
                    reason = "Manifest contains blank pack_id",
                    code = DomainMessageCode.MANIFEST_PARSE_FAILED
                )
            }
            if (pack.packType !in policy.allowedPackTypes) {
                return ManifestVerifyResult.Invalid(
                    reason = "Unsupported pack_type: ${pack.packType} (packId=${pack.packId})",
                    code = DomainMessageCode.MANIFEST_PARSE_FAILED
                )
            }
            if (pack.dataVersion < 1) {
                return ManifestVerifyResult.Invalid(
                    reason = "Invalid data_version for pack(${pack.packId}): ${pack.dataVersion}",
                    code = DomainMessageCode.MANIFEST_PARSE_FAILED
                )
            }
            if (pack.artifacts.isEmpty()) {
                return ManifestVerifyResult.Invalid(
                    reason = "Pack(${pack.packId}) has no available artifacts",
                    code = DomainMessageCode.MANIFEST_PARSE_FAILED
                )
            }
            if (isPackVersionRevoked(payload, pack.packId, pack.dataVersion)) {
                return ManifestVerifyResult.Invalid(
                    reason = "Pack version is revoked: packId=${pack.packId}, dataVersion=${pack.dataVersion}",
                    code = DomainMessageCode.MANIFEST_REVOKED
                )
            }
        }
        return null
    }

    companion object {
        fun isPackVersionRevoked(payload: ManifestPayload, packId: String, dataVersion: Int): Boolean {
            return dataVersion in payload.revokedVersions[packId].orEmpty()
        }
    }
}
