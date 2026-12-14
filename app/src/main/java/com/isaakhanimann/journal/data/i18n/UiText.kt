package com.isaakhanimann.journal.data.i18n

import androidx.annotation.StringRes

/**
 * 语言无关的领域/UI 文案契约（纯 JVM，不依赖 Android Context）。
 *
 * - [Resource]：直接引用 Android 字符串资源 ID 与可选格式化参数；
 * - [Code]：通过 [DomainMessageCode] 将纯 JVM 领域层结果/错误映射到客户端本地化资源；
 * - [Literal]：透传用户自定义文本、药物专名或无需翻译的原文。
 */
sealed interface UiText {
    data class Resource(
        @StringRes val resId: Int,
        val args: List<Any> = emptyList(),
    ) : UiText

    data class Code(
        val code: DomainMessageCode,
        val args: List<Any> = emptyList(),
    ) : UiText

    data class Literal(
        val text: String,
    ) : UiText
}

/**
 * 纯 JVM 领域层结构化消息与错误码。
 * 按模块前缀分组，由 UI 层 [UiTextResolver] 通过穷尽 when 映射到对应字符串资源。
 */
enum class DomainMessageCode {
    // DataPack manager
    DATAPACK_NO_REMOTE_MANIFEST,
    DATAPACK_PACK_NOT_FOUND,
    DATAPACK_LOCAL_FILE_MISSING,
    DATAPACK_INVALID_PATH,
    DATAPACK_UNSIGNED_REJECTED,
    DATAPACK_VERIFICATION_FAILED,
    DATAPACK_FILE_EMPTY,
    DATAPACK_FORMAT_UNSUPPORTED,
    DATAPACK_IMPORT_FAILED,
    DATAPACK_REMOVE_FAILED,

    // Manifest verification
    MANIFEST_PARSE_FAILED,
    MANIFEST_UNSUPPORTED_ENVELOPE_VERSION,
    MANIFEST_KEY_ID_EMPTY,
    MANIFEST_UNKNOWN_KEY,
    MANIFEST_INVALID_SIGNATURE_FORMAT,
    MANIFEST_SIGNATURE_INVALID,
    MANIFEST_VERSION_ROLLBACK,
    MANIFEST_SCHEMA_INCOMPATIBLE,
    MANIFEST_APP_VERSION_OUT_OF_RANGE,
    MANIFEST_EXPIRED_OR_NOT_YET_VALID,
    MANIFEST_REVOKED,

    // Golden SQLite validation
    GOLDEN_FILE_MISSING,
    GOLDEN_NOT_SQLITE,
    GOLDEN_USER_VERSION_MISMATCH,
    GOLDEN_INTEGRITY_CHECK_FAILED,
    GOLDEN_ROW_COUNT_BELOW_THRESHOLD,
    GOLDEN_PROBE_MISSING,
    GOLDEN_PROBE_INVALID_IDENTIFIER,

    // Backup crypto
    CRYPTO_PASSPHRASE_EMPTY,
    CRYPTO_INVALID_PAYLOAD,
    CRYPTO_DECRYPT_FAILED,

    // Prescription photo vault
    VAULT_EMPTY_IMAGE,
    VAULT_SAVE_FAILED,
    VAULT_READ_FAILED,

    // Medication action coordinator
    COORDINATOR_INBOUND_SUCCESS,
    COORDINATOR_DEDUCT_SUCCESS,
    COORDINATOR_LATE_TAKE_SUCCESS,
    COORDINATOR_BATCH_SUCCESS,
    COORDINATOR_VALIDATION_FAILED,
    COORDINATOR_DUPLICATE_TRACE_CODE,
    COORDINATOR_BATCH_NOT_FOUND,
    COORDINATOR_NEGATIVE_QTY,
    COORDINATOR_CONCURRENT_CONFLICT,
    COORDINATOR_ILLEGAL_TRANSITION,
    COORDINATOR_RECORD_NOT_FOUND,

    // Memory & reminders
    MEMORY_GRACE_PERIOD_EXPIRED,
    MEMORY_LATE_TAKE_REFERENCE_HINT,
    MEMORY_REPLENISHMENT_ALERT,
    MEMORY_REMINDER_CHANNEL_TITLE,
}
