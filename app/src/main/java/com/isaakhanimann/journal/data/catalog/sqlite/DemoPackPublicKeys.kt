package com.isaakhanimann.journal.data.catalog.sqlite

import java.util.Base64

/**
 * 本地 Demo / 测试用双 Ed25519 32 字节裸公钥（与 tools/pharma_db/build_pharma_packs.py 对齐）。
 * 严禁用于真实生产环境签名。
 */
object DemoPackPublicKeys {
    const val PRIMARY_KEY_ID = "demo-ed25519-primary-v1"
    const val BACKUP_KEY_ID = "demo-ed25519-backup-v1"

    val rawPublicKeysBase64: Map<String, String> = mapOf(
        PRIMARY_KEY_ID to "Ft9NL1ahNKq8TC0BrfLLZmvdLqSgcfRpxg1mZt2VM7Q=",
        BACKUP_KEY_ID to "ZmwoZPHw6vy3lYtadStExVZ6ySrwm+JrKwamaKrw0Sk="
    )

    fun resolveRawPublicKey(keyId: String): ByteArray? {
        val b64 = rawPublicKeysBase64[keyId] ?: return null
        return runCatching { Base64.getDecoder().decode(b64) }
            .getOrNull()
            ?.takeIf { it.size == 32 }
    }
}
