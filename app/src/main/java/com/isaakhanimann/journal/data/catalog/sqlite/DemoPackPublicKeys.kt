package com.isaakhanimann.journal.data.catalog.sqlite

import com.isaakhanimann.journal.BuildConfig
import java.util.Base64

/**
 * 本地 Demo / 测试用双 Ed25519 32 字节裸公钥（与 tools/pharma_db/build_pharma_packs.py 对齐）。
 * 严禁用于真实生产环境签名；Release 构建默认不会信任本对象。
 */
object DemoPackPublicKeys {
    const val PRIMARY_KEY_ID = "demo-ed25519-primary-v1"
    const val BACKUP_KEY_ID = "demo-ed25519-backup-v1"

    val rawPublicKeysBase64: Map<String, String> = mapOf(
        PRIMARY_KEY_ID to "Ft9NL1ahNKq8TC0BrfLLZmvdLqSgcfRpxg1mZt2VM7Q=",
        BACKUP_KEY_ID to "ZmwoZPHw6vy3lYtadStExVZ6ySrwm+JrKwamaKrw0Sk="
    )

    fun resolveRawPublicKey(keyId: String): ByteArray? = decodeRawEd25519Key(rawPublicKeysBase64[keyId])
}

/**
 * 构建变体隔离的数据包验签公钥注册表：
 * - Release 构建默认仅信任显式注入的生产公钥（未配置生产公钥时一律拒绝，绝不回退到 Demo 测试公钥）；
 * - Debug 构建或单测环境可回退至 [DemoPackPublicKeys]。
 */
object PackPublicKeyRegistry {
    const val PRODUCTION_PRIMARY_KEY_ID = "prod-ed25519-primary-v1"

    /** 生产环境 Ed25519 32B 裸公钥（Base64），对应离线私钥保管于发布机 ~/.ssh/ */
    val productionRawPublicKeysBase64: Map<String, String> = mapOf(
        PRODUCTION_PRIMARY_KEY_ID to "2qfxD1AJ62O5iK+FFdz2+j8MqN1CAh5Qa0H5PA+l2sM="
    )

    fun resolveForBuild(
        keyId: String,
        allowDemoKeys: Boolean = BuildConfig.DEBUG,
        additionalProductionKeysBase64: Map<String, String> = emptyMap()
    ): ByteArray? {
        val prodKey = additionalProductionKeysBase64[keyId] ?: productionRawPublicKeysBase64[keyId]
        if (prodKey != null) {
            return decodeRawEd25519Key(prodKey)
        }
        if (!allowDemoKeys) {
            return null
        }
        return DemoPackPublicKeys.resolveRawPublicKey(keyId)
    }

    fun defaultKeyLookup(allowDemoKeys: Boolean = BuildConfig.DEBUG): (String) -> ByteArray? = { keyId ->
        resolveForBuild(keyId = keyId, allowDemoKeys = allowDemoKeys)
    }
}

private fun decodeRawEd25519Key(b64: String?): ByteArray? {
    if (b64.isNullOrBlank()) return null
    return try {
        Base64.getDecoder().decode(b64).takeIf { it.size == 32 }
    } catch (_: IllegalArgumentException) {
        null
    }
}
