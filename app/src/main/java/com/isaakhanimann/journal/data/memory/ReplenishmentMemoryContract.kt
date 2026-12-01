package com.isaakhanimann.journal.data.memory

import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.time.Instant

@Serializable
enum class ConsumptionRateMode {
    SCHEDULE_BASED,
    RECENT_PRN_WINDOW,
    AUTO_HYBRID
}

@Serializable
enum class ReplenishmentAlertLevel {
    OK,
    LOW_SOON,
    LOW_URGENT,
    EMPTY
}

@Serializable
data class ReplenishmentEvaluationInput(
    val profileId: String,
    val scope: ReplenishScope = ReplenishScope.GROUP,
    val targetKey: String,
    val displayName: String,
    val formulationId: String? = null,
    val unit: String,
    val baselineMode: StockBaselineMode = StockBaselineMode.ACTIVE_BATCHES_INITIAL,
    val activeBatchesInitialQty: Double,
    val userTargetStockQty: Double? = null,
    val currentRemainingQty: Double,
    val lowThresholdRatio: Double = 0.25,
    val leadTimeDays: Int = 5,
    val rateMode: ConsumptionRateMode = ConsumptionRateMode.AUTO_HYBRID,
    val scheduledDailyQty: Double? = null,
    val recentPrnConsumedQty: Double = 0.0,
    val recentPrnWindowDays: Int = 30,
    val snoozedUntilEpochMillis: Long? = null
)

@Serializable
data class ReplenishmentAlertDto(
    val profileId: String,
    val targetKey: String,
    val displayName: String,
    val formulationId: String? = null,
    val unit: String,
    val remainingQty: Double,
    val baselineQty: Double,
    val remainingRatio: Double,
    val estimatedDailyConsumption: Double? = null,
    val estimatedDaysRemaining: Double? = null,
    val alertLevel: ReplenishmentAlertLevel,
    val isSnoozed: Boolean = false
)

/**
 * 引擎 A：补药记忆双基准 + 消耗速率预测引擎契约（纯 Kotlin，零 Android UI 依赖）。
 */
interface ReplenishmentMemoryEngine {
    fun evaluateSingle(
        input: ReplenishmentEvaluationInput,
        now: Instant = Instant.now()
    ): ReplenishmentAlertDto

    fun observeActiveAlerts(profileId: String): Flow<List<ReplenishmentAlertDto>>
}
