package com.isaakhanimann.journal.data.memory

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * 库存基准计算模式。
 */
@Serializable
enum class StockBaselineMode {
    ACTIVE_BATCHES_INITIAL,
    USER_TARGET_STOCK
}

/**
 * 消耗速率估算模式。
 */
@Serializable
enum class ConsumptionRateMode {
    SCHEDULE_BASED,
    RECENT_PRN_WINDOW,
    AUTO_HYBRID
}

enum class ReplenishmentAlertLevel {
    OK,
    LOW_STOCK,
    URGENT_REPLENISH,
    OUT_OF_STOCK
}

data class ReplenishmentEvaluationInput(
    val profileId: String,
    val targetKey: String,
    val substanceName: String,
    val conceptId: String? = null,
    val unit: String,
    val currentRemainingQuantity: Double,
    val activeBatchesInitialQuantity: Double,
    val baselineMode: StockBaselineMode = StockBaselineMode.ACTIVE_BATCHES_INITIAL,
    val userTargetStockQuantity: Double? = null,
    val thresholdPercent: Double = 0.25,
    val leadTimeDays: Int = 7,
    val rateMode: ConsumptionRateMode = ConsumptionRateMode.AUTO_HYBRID,
    val scheduledDailyRate: Double? = null,
    val recentPrnDailyRate: Double? = null,
    val snoozedUntilEpochMillis: Long? = null,
    val isAlertEnabled: Boolean = true
)

data class ReplenishmentAlertDto(
    val profileId: String,
    val targetKey: String,
    val substanceName: String,
    val conceptId: String? = null,
    val unit: String,
    val remainingQuantity: Double,
    val baselineQuantity: Double,
    val remainingRatio: Double,
    val estimatedDailyRate: Double? = null,
    val estimatedDaysRemaining: Double? = null,
    val alertLevel: ReplenishmentAlertLevel = ReplenishmentAlertLevel.OK,
    val isSnoozed: Boolean = false
)

/**
 * 补药预警与消耗速率评估引擎契约。
 */
interface ReplenishmentMemoryEngine {
    fun evaluateSingle(
        input: ReplenishmentEvaluationInput,
        now: Instant = Instant.now()
    ): ReplenishmentAlertDto

    fun observeActiveAlerts(profileId: String): Flow<List<ReplenishmentAlertDto>>
}
