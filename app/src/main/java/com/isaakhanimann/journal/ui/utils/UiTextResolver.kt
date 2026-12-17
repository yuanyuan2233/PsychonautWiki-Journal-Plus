package com.isaakhanimann.journal.ui.utils

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import com.isaakhanimann.journal.data.i18n.UiText

/**
 * 将 [DomainMessageCode] 穷尽映射到 Android 字符串资源 ID。
 * 编译期强制覆盖全部枚举项，避免新增领域消息码遗漏资源配置。
 */
@StringRes
fun DomainMessageCode.toStringRes(): Int = when (this) {
    // DataPack manager
    DomainMessageCode.DATAPACK_NO_REMOTE_MANIFEST -> R.string.domain_datapack_no_remote_manifest
    DomainMessageCode.DATAPACK_PACK_NOT_FOUND -> R.string.domain_datapack_pack_not_found
    DomainMessageCode.DATAPACK_LOCAL_FILE_MISSING -> R.string.domain_datapack_local_file_missing
    DomainMessageCode.DATAPACK_INVALID_PATH -> R.string.domain_datapack_invalid_path
    DomainMessageCode.DATAPACK_UNSIGNED_REJECTED -> R.string.datapack_err_unsigned_rejected
    DomainMessageCode.DATAPACK_VERIFICATION_FAILED -> R.string.datapack_err_integrity_failed
    DomainMessageCode.DATAPACK_FILE_EMPTY -> R.string.datapack_err_file_empty
    DomainMessageCode.DATAPACK_FORMAT_UNSUPPORTED -> R.string.datapack_err_format_unsupported
    DomainMessageCode.DATAPACK_IMPORT_FAILED -> R.string.datapack_err_import_failed
    DomainMessageCode.DATAPACK_REMOVE_FAILED -> R.string.datapack_err_remove_failed

    // Manifest verification
    DomainMessageCode.MANIFEST_PARSE_FAILED -> R.string.domain_manifest_parse_failed
    DomainMessageCode.MANIFEST_UNSUPPORTED_ENVELOPE_VERSION -> R.string.domain_manifest_unsupported_envelope
    DomainMessageCode.MANIFEST_KEY_ID_EMPTY -> R.string.domain_manifest_key_id_empty
    DomainMessageCode.MANIFEST_UNKNOWN_KEY -> R.string.domain_manifest_unknown_key
    DomainMessageCode.MANIFEST_INVALID_SIGNATURE_FORMAT -> R.string.domain_manifest_invalid_signature_format
    DomainMessageCode.MANIFEST_SIGNATURE_INVALID -> R.string.datapack_err_signature_invalid
    DomainMessageCode.MANIFEST_VERSION_ROLLBACK -> R.string.domain_manifest_version_rollback
    DomainMessageCode.MANIFEST_SCHEMA_INCOMPATIBLE -> R.string.domain_manifest_schema_incompatible
    DomainMessageCode.MANIFEST_APP_VERSION_OUT_OF_RANGE -> R.string.domain_manifest_app_version_out_of_range
    DomainMessageCode.MANIFEST_EXPIRED_OR_NOT_YET_VALID -> R.string.domain_manifest_time_window_invalid
    DomainMessageCode.MANIFEST_REVOKED -> R.string.domain_manifest_revoked

    // Golden SQLite validation
    DomainMessageCode.GOLDEN_FILE_MISSING -> R.string.domain_golden_file_missing
    DomainMessageCode.GOLDEN_NOT_SQLITE -> R.string.domain_golden_not_sqlite
    DomainMessageCode.GOLDEN_USER_VERSION_MISMATCH -> R.string.domain_golden_user_version_mismatch
    DomainMessageCode.GOLDEN_INTEGRITY_CHECK_FAILED -> R.string.domain_golden_integrity_check_failed
    DomainMessageCode.GOLDEN_ROW_COUNT_BELOW_THRESHOLD -> R.string.domain_golden_row_count_below_threshold
    DomainMessageCode.GOLDEN_PROBE_MISSING -> R.string.domain_golden_probe_missing
    DomainMessageCode.GOLDEN_PROBE_INVALID_IDENTIFIER -> R.string.domain_golden_probe_invalid_identifier

    // Backup crypto
    DomainMessageCode.CRYPTO_PASSPHRASE_EMPTY -> R.string.domain_crypto_passphrase_empty
    DomainMessageCode.CRYPTO_INVALID_PAYLOAD -> R.string.domain_crypto_invalid_payload
    DomainMessageCode.CRYPTO_DECRYPT_FAILED -> R.string.domain_crypto_decrypt_failed

    // Prescription photo vault
    DomainMessageCode.VAULT_EMPTY_IMAGE -> R.string.domain_vault_empty_image
    DomainMessageCode.VAULT_SAVE_FAILED -> R.string.domain_vault_save_failed
    DomainMessageCode.VAULT_READ_FAILED -> R.string.domain_vault_read_failed

    // Medication action coordinator
    DomainMessageCode.COORDINATOR_INBOUND_SUCCESS -> R.string.domain_coordinator_inbound_success
    DomainMessageCode.COORDINATOR_DEDUCT_SUCCESS -> R.string.domain_coordinator_deduct_success
    DomainMessageCode.COORDINATOR_LATE_TAKE_SUCCESS -> R.string.domain_coordinator_late_take_success
    DomainMessageCode.COORDINATOR_BATCH_SUCCESS -> R.string.domain_coordinator_batch_success
    DomainMessageCode.COORDINATOR_VALIDATION_FAILED -> R.string.domain_coordinator_validation_failed
    DomainMessageCode.COORDINATOR_DUPLICATE_TRACE_CODE -> R.string.medicine_box_err_duplicate_trace
    DomainMessageCode.COORDINATOR_BATCH_NOT_FOUND -> R.string.medicine_box_err_batch_not_found
    DomainMessageCode.COORDINATOR_NEGATIVE_QTY -> R.string.medicine_box_err_negative_qty
    DomainMessageCode.COORDINATOR_CONCURRENT_CONFLICT -> R.string.memory_dialog_err_conflict
    DomainMessageCode.COORDINATOR_ILLEGAL_TRANSITION -> R.string.memory_dialog_err_transition
    DomainMessageCode.COORDINATOR_RECORD_NOT_FOUND -> R.string.memory_dialog_err_not_found

    // Memory & reminders
    DomainMessageCode.MEMORY_GRACE_PERIOD_EXPIRED -> R.string.domain_memory_grace_period_expired
    DomainMessageCode.MEMORY_LATE_TAKE_REFERENCE_HINT -> R.string.domain_memory_late_take_reference_hint
    DomainMessageCode.MEMORY_REPLENISHMENT_ALERT -> R.string.domain_memory_replenishment_alert
    DomainMessageCode.MEMORY_REMINDER_CHANNEL_TITLE -> R.string.domain_memory_reminder_channel_title
}

/**
 * 使用 [Context] 解析 [UiText] 为本地化展示字符串，支持参数中嵌套 [UiText]。
 */
fun UiText.asString(context: Context): String {
    return when (this) {
        is UiText.Literal -> text
        is UiText.Resource -> formatRes(context, resId, args)
        is UiText.Code -> formatRes(context, code.toStringRes(), args)
    }
}

/**
 * 在 Composable 作用域中解析 [UiText] 为本地化展示字符串。
 */
@Composable
fun UiText.asString(): String {
    val context = LocalContext.current
    return asString(context)
}

private fun formatRes(context: Context, @StringRes resId: Int, args: List<Any>): String {
    if (args.isEmpty()) {
        return context.getString(resId)
    }
    val resolvedArgs = args.map { arg ->
        if (arg is UiText) arg.asString(context) else arg
    }.toTypedArray()
    return context.getString(resId, *resolvedArgs)
}
