package com.isaakhanimann.journal.data.memory

import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import kotlinx.serialization.Serializable

/**
 * 8 种服药记忆状态（Stage 0 冻结契约，供 Room Entity、TypeConverter、MIGRATION_11_12 与状态机引擎共享）。
 */
@Serializable
enum class MedicationMemoryState {
    /** 计划待触发（未到提醒时间窗，列默认值） */
    SCHEDULED,

    /** 已到点/已提醒，正常等待用户确认 */
    DUE_NOTIFIED,

    /** 超时未响应或主动点「记不清吃没吃」，待盘点核对 */
    UNCERTAIN_MEMORY,

    /** 准时确认已服药 */
    TAKEN_ON_TIME,

    /** 超时补服确认（关联非指令性补服间隔参考提示） */
    LATE_TAKEN,

    /** 用户主动跳过本次服药（不扣库存） */
    SKIPPED_INTENTIONAL,

    /** 超过整个周期有效补服窗口未服，归档为漏服 */
    MISSED_EXPIRED,

    /** 已确认服药（TAKEN_ON_TIME / LATE_TAKEN）后撤回冲销 */
    REVERTED;

    companion object {
        /**
         * 与 MIGRATION_11_12 严格等价的旧版 RoutineOccurrenceStatus 回填映射纯函数。
         */
        fun fromLegacyOccurrenceStatus(status: RoutineOccurrenceStatus): MedicationMemoryState {
            return when (status) {
                RoutineOccurrenceStatus.CONFIRMED -> TAKEN_ON_TIME
                RoutineOccurrenceStatus.SKIPPED -> SKIPPED_INTENTIONAL
                RoutineOccurrenceStatus.RECORDED_UNCONFIRMED -> DUE_NOTIFIED
            }
        }
    }
}
