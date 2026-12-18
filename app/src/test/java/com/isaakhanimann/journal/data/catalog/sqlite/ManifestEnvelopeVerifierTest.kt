package com.isaakhanimann.journal.data.catalog.sqlite

import com.google.crypto.tink.subtle.Ed25519Sign
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64

class ManifestEnvelopeVerifierTest {

    private val json = Json { encodeDefaults = true }

    private fun demoPrimarySeed(): ByteArray =
        MessageDigest.getInstance("SHA-256")
            .digest("journal-v2-demo-primary-key-seed".toByteArray(Charsets.UTF_8))

    private fun signPayload(
        payload: ManifestPayload,
        keyId: String = DemoPackPublicKeys.PRIMARY_KEY_ID,
        seed: ByteArray = demoPrimarySeed()
    ): String {
        val payloadUtf8 = json.encodeToString(payload)
        val sig = Ed25519Sign(seed).sign(payloadUtf8.toByteArray(Charsets.UTF_8))
        val envelope = SignedManifestEnvelope(
            schemaVersion = 1,
            keyId = keyId,
            payloadUtf8 = payloadUtf8,
            signatureBase64 = Base64.getEncoder().encodeToString(sig)
        )
        return json.encodeToString(envelope)
    }

    private fun samplePayload(
        manifestVersion: Int = 2,
        issuedAt: String = "2026-12-01T00:00:00Z",
        expiresAt: String = "2027-12-01T00:00:00Z",
        packSchemaVersion: Int = 2,
        minAppVersion: Int = 73,
        maxAppVersion: Int? = 200,
        revokedVersions: Map<String, List<Int>> = emptyMap(),
        packType: String = "PHARMA_EXTENSION",
        dataVersion: Int = 1
    ): ManifestPayload = ManifestPayload(
        manifestVersion = manifestVersion,
        issuedAt = issuedAt,
        expiresAt = expiresAt,
        packSchemaVersion = packSchemaVersion,
        minAppVersion = minAppVersion,
        maxAppVersion = maxAppVersion,
        revokedVersions = revokedVersions,
        packs = listOf(
            DataPackDescriptorDto(
                packId = "pharma-ext-tcm-common",
                packType = packType,
                dataVersion = dataVersion,
                artifacts = listOf(
                    PackArtifactDto(
                        encoding = "gzip",
                        url = "https://mirror.example.cn/pharma-ext-tcm-common.db.gz",
                        sha256 = "a".repeat(64),
                        size = 1024,
                        uncompressedSize = 4096
                    )
                ),
                goldenCheck = GoldenCheckSpecDto(
                    minTableRows = mapOf("clinical_formulation" to 1),
                    requiredProbeIds = listOf("frm:demo")
                )
            )
        )
    )

    private fun resolveAssetFile(assetRelativePath: String): File {
        val candidates = listOf(
            File("src/main/assets/$assetRelativePath"),
            File("app/src/main/assets/$assetRelativePath")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 assets/$assetRelativePath（cwd=${File(".").absolutePath}）")
    }

    private fun resolveAssetManifest(): File = resolveAssetFile("pharma_packs/manifest.json")

    @Test
    fun assetManifestVerifiesWithProductionKeysAndContainsOnlyCorePack() {
        val manifestText = resolveAssetManifest().readText(Charsets.UTF_8)
        val verifier = ManifestEnvelopeVerifier(
            keyLookup = PackPublicKeyRegistry.defaultKeyLookup(allowDemoKeys = false),
            defaultPolicy = ManifestValidationPolicy(
                currentAppVersion = 73,
                nowProvider = { Instant.parse("2026-12-19T00:00:00Z") }
            )
        )
        val res = verifier.verifyAndParse(manifestText)
        assertTrue("资产 manifest.json 应使用生产公钥验签通过，实际：$res", res is ManifestVerifyResult.Valid)
        val valid = res as ManifestVerifyResult.Valid
        assertEquals(PackPublicKeyRegistry.PRODUCTION_PRIMARY_KEY_ID, valid.keyId)
        assertFalse(
            "稳定版内置资产不得包含测试样例区域药房包",
            valid.payload.packs.any { it.packId == "region-cn-shanghai" }
        )
        val corePack = valid.payload.packs.first { it.packId == "core-pharma" }
        assertEquals(6, corePack.dataVersion)
        assertTrue(
            "核心药理库 v6 golden_check 应启用 L3 manufactured_product_variant 下限检查（>= 1100）",
            (corePack.goldenCheck.minTableRows["manufactured_product_variant"] ?: 0) >= 1100
        )

        val assetArtifact = corePack.artifacts.first { it.url.startsWith("asset://") }
        assertEquals("内置资产必须使用 raw 编码以避免 AGP 剥离 .gz 后缀", "raw", assetArtifact.encoding)
        assertFalse("内置资产 URL 不应以 .gz 结尾", assetArtifact.url.endsWith(".gz"))

        val assetRelPath = assetArtifact.url.removePrefix("asset://")
        val assetFile = resolveAssetFile(assetRelPath)
        assertEquals(assetArtifact.size, assetFile.length())
        assertEquals(assetArtifact.uncompressedSize, assetFile.length())
        val actualSha256 = MessageDigest.getInstance("SHA-256")
            .digest(assetFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        assertEquals(assetArtifact.sha256, actualSha256)
    }

    @Test
    fun releaseKeyLookupRejectsDemoSignedManifest() {
        val demoManifestText = signPayload(samplePayload())
        val releaseLookup = PackPublicKeyRegistry.defaultKeyLookup(allowDemoKeys = false)
        val prodKey = releaseLookup(PackPublicKeyRegistry.PRODUCTION_PRIMARY_KEY_ID)
        assertNotNull("Release 构建应内置生产公钥 prod-ed25519-primary-v1", prodKey)
        assertEquals(32, prodKey!!.size)

        val releaseVerifier = ManifestEnvelopeVerifier(
            keyLookup = releaseLookup,
            defaultPolicy = ManifestValidationPolicy(
                currentAppVersion = 73,
                nowProvider = { Instant.parse("2026-12-03T00:00:00Z") }
            )
        )
        val res = releaseVerifier.verifyAndParse(demoManifestText)
        assertTrue("Release 构建默认不得信任 Demo 测试公钥", res is ManifestVerifyResult.Invalid)
    }

    @Test
    fun enforcesExpirationIssuedAtAppVersionSchemaRollbackRevocationAndPackTypes() {
        val verifier = ManifestEnvelopeVerifier(
            keyLookup = DemoPackPublicKeys::resolveRawPublicKey
        )
        val fixedNow = Instant.parse("2026-12-10T00:00:00Z")
        val basePolicy = ManifestValidationPolicy(
            currentAppVersion = 80,
            expectedPackSchemaVersion = 2,
            minAcceptedManifestVersion = 2,
            nowProvider = { fixedNow }
        )

        // 合法的 PHARMA_EXTENSION 与 PHARMA_OVERLAY 均应放行
        assertTrue(verifier.verifyAndParse(signPayload(samplePayload(packType = "PHARMA_EXTENSION")), basePolicy) is ManifestVerifyResult.Valid)
        assertTrue(verifier.verifyAndParse(signPayload(samplePayload(packType = "PHARMA_OVERLAY")), basePolicy) is ManifestVerifyResult.Valid)

        // 过期时间仍在时钟偏移容差内（-299s）应对称放行；超出容差（-301s）应被拒
        val withinSkewExpiredRes = verifier.verifyAndParse(
            signPayload(samplePayload(expiresAt = "2026-12-09T23:55:01Z")),
            basePolicy
        )
        assertTrue("时钟偏移容差内过期时间应放行", withinSkewExpiredRes is ManifestVerifyResult.Valid)

        val expiredRes = verifier.verifyAndParse(
            signPayload(samplePayload(expiresAt = "2026-12-09T23:54:59Z")),
            basePolicy
        )
        assertTrue("超出容差的过期清单应被拒绝", expiredRes is ManifestVerifyResult.Invalid)

        // 签发时间大幅超前被拒
        val futureRes = verifier.verifyAndParse(
            signPayload(samplePayload(issuedAt = "2026-12-11T00:00:00Z")),
            basePolicy
        )
        assertTrue("签发时间超前清单应被拒绝", futureRes is ManifestVerifyResult.Invalid)

        // App 版本低于 min_app_version 或高于 max_app_version 被拒
        assertTrue(
            verifier.verifyAndParse(signPayload(samplePayload(minAppVersion = 81)), basePolicy) is ManifestVerifyResult.Invalid
        )
        assertTrue(
            verifier.verifyAndParse(signPayload(samplePayload(maxAppVersion = 79)), basePolicy) is ManifestVerifyResult.Invalid
        )

        // pack_schema_version 不匹配被拒
        assertTrue(
            verifier.verifyAndParse(signPayload(samplePayload(packSchemaVersion = 3)), basePolicy) is ManifestVerifyResult.Invalid
        )

        // manifest_version 防回滚被拒
        assertTrue(
            verifier.verifyAndParse(signPayload(samplePayload(manifestVersion = 1)), basePolicy) is ManifestVerifyResult.Invalid
        )

        // 已吊销版本被拒
        val revokedRes = verifier.verifyAndParse(
            signPayload(
                samplePayload(
                    dataVersion = 5,
                    revokedVersions = mapOf("pharma-ext-tcm-common" to listOf(4, 5))
                )
            ),
            basePolicy
        )
        assertTrue("包含已吊销版本的清单应被拒绝", revokedRes is ManifestVerifyResult.Invalid)

        // 未知 pack_type 被拒
        assertTrue(
            verifier.verifyAndParse(signPayload(samplePayload(packType = "ARBITRARY_EXEC")), basePolicy) is ManifestVerifyResult.Invalid
        )

        // 签名篡改保留具体异常类型
        val tampered = signPayload(samplePayload()).replace("pharma-ext-tcm-common", "pharma-ext-tampered!!")
        val tamperedRes = verifier.verifyAndParse(tampered, basePolicy)
        assertTrue(tamperedRes is ManifestVerifyResult.Invalid)
        assertNotNull(
            "密码学验签失败应保留异常类名便于诊断",
            (tamperedRes as ManifestVerifyResult.Invalid).causeClassName
        )
    }

    @Test
    fun escapeLikePatternEscapesWildcardsAndBackslash() {
        assertEquals("50\\%\\_mg\\\\ml", SqliteReadOnlyUtils.escapeLikePattern("50%_mg\\ml"))
    }
}
