package com.isaakhanimann.journal.data.catalog.sqlite

import com.google.crypto.tink.subtle.Ed25519Verify
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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

sealed interface ManifestVerifyResult {
    data class Valid(
        val keyId: String,
        val payload: ManifestPayload
    ) : ManifestVerifyResult

    data class Invalid(val reason: String) : ManifestVerifyResult
}

/**
 * 单文件签名信封验签器：先用 Tink Ed25519Verify 校验 64B 裸签名，通过后才反序列化 ManifestPayload。
 */
class ManifestEnvelopeVerifier(
    private val keyLookup: (String) -> ByteArray? = DemoPackPublicKeys::resolveRawPublicKey
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun verifyAndParse(envelopeJson: String): ManifestVerifyResult {
        val envelope = runCatching {
            json.decodeFromString<SignedManifestEnvelope>(envelopeJson)
        }.getOrElse {
            return ManifestVerifyResult.Invalid("信封 JSON 解析失败：${it.message}")
        }
        if (envelope.schemaVersion != 1) {
            return ManifestVerifyResult.Invalid("不支持的信封版本：${envelope.schemaVersion}")
        }
        val pubKey = keyLookup(envelope.keyId)
            ?: return ManifestVerifyResult.Invalid("未知签名公钥：${envelope.keyId}")
        val sigBytes = runCatching {
            Base64.getDecoder().decode(envelope.signatureBase64)
        }.getOrElse {
            return ManifestVerifyResult.Invalid("签名 Base64 解码失败")
        }
        if (sigBytes.size != 64) {
            return ManifestVerifyResult.Invalid("Ed25519 签名长度非法：${sigBytes.size}")
        }

        val verified = runCatching {
            Ed25519Verify(pubKey).verify(sigBytes, envelope.payloadUtf8.toByteArray(Charsets.UTF_8))
        }.isSuccess
        if (!verified) {
            return ManifestVerifyResult.Invalid("Ed25519 验签失败（keyId=${envelope.keyId}）")
        }

        val payload = runCatching {
            json.decodeFromString<ManifestPayload>(envelope.payloadUtf8)
        }.getOrElse {
            return ManifestVerifyResult.Invalid("清单载荷解析失败：${it.message}")
        }
        return ManifestVerifyResult.Valid(keyId = envelope.keyId, payload = payload)
    }
}
