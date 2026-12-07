package com.isaakhanimann.journal.data.room.v2

import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import kotlinx.serialization.Serializable

/**
 * 药物记忆 8 态枚举（严格沿用初版设计）。
 */
@Serializable
enum class MedicationMemoryState {
    SCHEDULED,
    DUE,
    SNOOZED,
    UNCERTAIN_MEMORY,
    TAKEN_CONFIRMED,
    MISSED_WINDOW,
    LATE_TAKEN,
    SKIPPED;

    companion object {
        fun fromLegacyStatus(status: RoutineOccurrenceStatus): MedicationMemoryState {
            return when (status) {
                RoutineOccurrenceStatus.CONFIRMED -> TAKEN_CONFIRMED
                RoutineOccurrenceStatus.SKIPPED -> SKIPPED
                RoutineOccurrenceStatus.RECORDED_UNCONFIRMED -> DUE
            }
        }
    }
}

/**
 * 定时锚点模式：本地墙上时钟 vs 固定 UTC 间隔（如严格 q12h）。
 */
@Serializable
enum class TimeAnchorMode {
    LOCAL_WALL_CLOCK,
    FIXED_INTERVAL_UTC
}

/**
 * 库存账本不可变流水类型。
 */
@Serializable
enum class InventoryTxType {
    PURCHASE,
    CONSUME,
    ADJUST,
    DISCARD,
    REVERT
}

/**
 * 药盒入库识别/赋码类型（拍药盒 OCR 为主，保留 20 位国家流转码及各条码通道）。
 */
@Serializable
enum class BatchCodeType {
    OCR_BOX,
    OCR_PRESCRIPTION,
    CN_TRACE_20,
    EAN_13,
    GS1_DM,
    NDC,
    JAN,
    MANUAL
}

/**
 * 有效期字段来源。
 */
@Serializable
enum class ExpirySource {
    OCR,
    MANUAL,
    GS1_LOCAL,
    TRACE_API
}

/**
 * 20 位国家流转码联网异步补全效期/批号同步状态。
 */
@Serializable
enum class TraceSyncState {
    NOT_NEEDED,
    PENDING,
    SYNCED,
    FAILED
}

/**
 * 补药策略作用域（大类组 / 精确制剂）。
 */
@Serializable
enum class ReplenishScope {
    GROUP,
    FORMULATION
}

/**
 * 补药百分比分母基准模式。
 */
@Serializable
enum class StockBaselineMode {
    ACTIVE_BATCHES_INITIAL,
    USER_TARGET_STOCK
}

/**
 * 状态机流转触发源。
 */
@Serializable
enum class MemoryTriggerSource {
    ALARM,
    USER,
    BOOT_RECOVERY,
    TIMEOUT
}

/**
 * 匿名脱敏上报类型。
 */
@Serializable
enum class OutboxReportType {
    PHARMACY_STOCK_SIGHTING,
    DRUG_SPEC_CORRECTION
}

/**
 * 匿名上报草稿/队列状态。
 */
@Serializable
enum class OutboxStatus {
    DRAFT,
    QUEUED,
    UPLOADED,
    FAILED
}
