package com.isaakhanimann.journal.data.memory.impl

import com.isaakhanimann.journal.data.memory.ConsumptionRateMode
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertDto
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.data.memory.ReplenishmentEvaluationInput
import com.isaakhanimann.journal.data.memory.ReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.data.room.experiences.entities.MedicationSchedule
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.room.v2.InventoryReplenishmentPolicy
import com.isaakhanimann.journal.data.room.v2.InventoryTransaction
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import com.isaakhanimann.journal.data.room.v2.PolicyMetaCodec
import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import com.isaakhanimann.journal.data.routine.RecurrenceCalculator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * 引擎 A：补药记忆双基准（活跃批次初始量 / 用户目标常备量）+ 消耗速率预测引擎真实实现。
 *
 * - 严格对齐冻结 [ReplenishmentAlertLevel]（OK / LOW_SOON / LOW_URGENT / EMPTY）；
 * - 正确换算 [InventoryReplenishmentPolicy.lowPercent]（0.0..100.0 百分数 → 0.0..1.0 比例）；
 * - 支持 lowDays、lookbackDays（PRN 滚动回看）、lowAbsQty、expiryWarnDays、baselineMode、notifyEnabled、mutedUntil；
 * - 按 groupKey / formulationId 严格分桶聚合，绝不混算不同 groupKey（如单方与复方）。
 */
@Singleton
class DefaultReplenishmentMemoryEngine private constructor(
    private val inventoryDao: InventoryDao,
    private val routineDao: RoutineDao,
    private val clock: Clock
) : ReplenishmentMemoryEngine {

    @Inject
    constructor(
        inventoryDao: InventoryDao,
        routineDao: RoutineDao
    ) : this(
        inventoryDao = inventoryDao,
        routineDao = routineDao,
        clock = Clock.systemDefaultZone()
    )

    /**
     * 供纯 JVM 单元测试传入确定性 [Clock] 的构造函数。
     */
    constructor(
        inventoryDao: InventoryDao,
        routineDao: RoutineDao,
        clock: Clock,
        forTest: Boolean
    ) : this(
        inventoryDao = inventoryDao,
        routineDao = routineDao,
        clock = clock
    )

    override fun evaluateSingle(
        input: ReplenishmentEvaluationInput,
        now: Instant
    ): ReplenishmentAlertDto {
        return evaluateSingleInternal(
            input = input,
            now = now,
            lowAbsQty = null,
            notifyEnabled = true,
            earliestExpiryDaysRemaining = null,
            expiryWarnDays = DEFAULT_EXPIRY_WARN_DAYS
        )
    }

    /**
     * 完整评估入口（支持绝对余量阈值 [lowAbsQty]、策略开关 [notifyEnabled] 及近效期提前预警 [expiryWarnDays]）。
     */
    fun evaluateSingleWithPolicy(
        input: ReplenishmentEvaluationInput,
        lowAbsQty: Double? = null,
        notifyEnabled: Boolean = true,
        earliestExpiryDaysRemaining: Long? = null,
        expiryWarnDays: Int = DEFAULT_EXPIRY_WARN_DAYS,
        now: Instant = clock.instant()
    ): ReplenishmentAlertDto {
        return evaluateSingleInternal(
            input = input,
            now = now,
            lowAbsQty = lowAbsQty,
            notifyEnabled = notifyEnabled,
            earliestExpiryDaysRemaining = earliestExpiryDaysRemaining,
            expiryWarnDays = expiryWarnDays
        )
    }

    private fun evaluateSingleInternal(
        input: ReplenishmentEvaluationInput,
        now: Instant,
        lowAbsQty: Double?,
        notifyEnabled: Boolean,
        earliestExpiryDaysRemaining: Long?,
        expiryWarnDays: Int
    ): ReplenishmentAlertDto {
        val remaining = input.currentRemainingQty
            .takeIf { it.isFinite() && it > 0.0 } ?: 0.0

        val baselineQty = resolveBaselineQty(input)
        val remainingRatio = when {
            remaining <= 0.0 -> 0.0
            baselineQty <= 0.0 -> 1.0
            else -> (remaining / baselineQty).coerceAtLeast(0.0)
        }

        val prnWindowDays = input.recentPrnWindowDays.coerceAtLeast(1)
        val prnConsumed = input.recentPrnConsumedQty.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val recentPrnDailyRate = (prnConsumed / prnWindowDays.toDouble()).takeIf { it > 0.0 }
        val scheduledDailyRate = input.scheduledDailyQty?.takeIf { it.isFinite() && it > 0.0 }

        val estimatedDailyConsumption = when (input.rateMode) {
            ConsumptionRateMode.SCHEDULE_BASED -> scheduledDailyRate
            ConsumptionRateMode.RECENT_PRN_WINDOW -> recentPrnDailyRate
            ConsumptionRateMode.AUTO_HYBRID -> scheduledDailyRate ?: recentPrnDailyRate
        }

        val estimatedDaysRemaining = if (estimatedDailyConsumption != null && estimatedDailyConsumption > 0.0) {
            remaining / estimatedDailyConsumption
        } else {
            null
        }

        val isSnoozed = !notifyEnabled ||
            (input.snoozedUntilEpochMillis != null && input.snoozedUntilEpochMillis > now.toEpochMilli())

        val thresholdRatio = input.lowThresholdRatio
            .takeIf { it.isFinite() && it >= 0.0 }
            ?.coerceIn(0.0, 1.0)
            ?: DEFAULT_LOW_THRESHOLD_RATIO

        val validLowAbs = lowAbsQty?.takeIf { it.isFinite() && it > 0.0 }
        val leadDays = input.leadTimeDays.coerceAtLeast(0)

        val alertLevel = when {
            remaining <= 0.0 -> ReplenishmentAlertLevel.EMPTY

            // 紧急补药：已过期/当日过期、剩余天数 <= 提前天数、比例 <= 阈值一半、或绝对余量 <= 绝对阈值一半
            (earliestExpiryDaysRemaining != null && earliestExpiryDaysRemaining <= 0L) ||
                (estimatedDaysRemaining != null && leadDays > 0 && estimatedDaysRemaining <= leadDays.toDouble()) ||
                (baselineQty > 0.0 && thresholdRatio > 0.0 && remainingRatio <= thresholdRatio * URGENT_THRESHOLD_MULTIPLIER) ||
                (validLowAbs != null && remaining <= validLowAbs * URGENT_THRESHOLD_MULTIPLIER) ->
                ReplenishmentAlertLevel.LOW_URGENT

            // 即将不足：比例 <= 阈值、绝对余量 <= 绝对阈值、剩余天数 <= 1.5x 提前天数、或近效期预警
            (baselineQty > 0.0 && thresholdRatio > 0.0 && remainingRatio <= thresholdRatio) ||
                (validLowAbs != null && remaining <= validLowAbs) ||
                (estimatedDaysRemaining != null && leadDays > 0 && estimatedDaysRemaining <= leadDays.toDouble() * SOON_LEAD_TIME_MULTIPLIER) ||
                (earliestExpiryDaysRemaining != null && expiryWarnDays > 0 && earliestExpiryDaysRemaining <= expiryWarnDays.toLong()) ->
                ReplenishmentAlertLevel.LOW_SOON

            else -> ReplenishmentAlertLevel.OK
        }

        return ReplenishmentAlertDto(
            profileId = input.profileId,
            targetKey = input.targetKey,
            displayName = input.displayName,
            formulationId = input.formulationId,
            unit = input.unit,
            remainingQty = remaining,
            baselineQty = baselineQty,
            remainingRatio = remainingRatio,
            estimatedDailyConsumption = estimatedDailyConsumption,
            estimatedDaysRemaining = estimatedDaysRemaining,
            alertLevel = alertLevel,
            isSnoozed = isSnoozed
        )
    }

    override fun observeActiveAlerts(profileId: String): Flow<List<ReplenishmentAlertDto>> {
        return combine(
            inventoryDao.getActiveBatchesFlow(profileId),
            inventoryDao.getPoliciesFlow(profileId),
            routineDao.getAllSchedulesFlow(),
            inventoryDao.getTransactionsForProfileFlow(profileId)
        ) { activeBatches, policies, allSchedules, profileTransactions ->
            val now = clock.instant()
            val todayEpochDay = now.atZone(clock.zone).toLocalDate().toEpochDay()
            val profileSchedules = allSchedules.filter { it.profileId == profileId && it.isEnabled }

            val formulationPolicies = policies.filter { it.targetScope == ReplenishScope.FORMULATION }
            val groupPoliciesByKey = policies
                .filter { it.targetScope == ReplenishScope.GROUP }
                .associateBy { it.targetKey }

            val buckets = ArrayList<EvaluationBucket>()
            val claimedBatchIds = HashSet<Long>()

            // 1. 先处理显式 FORMULATION 作用域策略（按精确 formulationId 聚合）
            for (policy in formulationPolicies) {
                val matched = activeBatches.filter { it.formulationId == policy.targetKey }
                matched.forEach { claimedBatchIds += it.id }
                buckets += EvaluationBucket(
                    scope = ReplenishScope.FORMULATION,
                    targetKey = policy.targetKey,
                    batches = matched,
                    policy = policy
                )
            }

            // 2. 其余活跃批次按 groupKey 严格分桶（绝不把不同 groupKey 混算）
            val remainingByGroupKey = activeBatches
                .filter { it.id !in claimedBatchIds }
                .groupBy { it.groupKey }

            val allGroupKeys = LinkedHashSet<String>()
            allGroupKeys += remainingByGroupKey.keys
            allGroupKeys += groupPoliciesByKey.keys

            for (groupKey in allGroupKeys) {
                buckets += EvaluationBucket(
                    scope = ReplenishScope.GROUP,
                    targetKey = groupKey,
                    batches = remainingByGroupKey[groupKey].orEmpty(),
                    policy = groupPoliciesByKey[groupKey]
                )
            }

            buckets.mapNotNull { bucket ->
                val policy = bucket.policy
                if (policy != null && !policy.notifyEnabled) {
                    return@mapNotNull null
                }
                if (bucket.batches.isEmpty() && policy == null) {
                    return@mapNotNull null
                }

                val usableBatches = bucket.batches.filter { batch ->
                    batch.expiryEpochDay == null || batch.expiryEpochDay >= todayEpochDay
                }
                val currentRemaining = usableBatches.sumOf {
                    it.currentQty.takeIf { q -> q.isFinite() && q > 0.0 } ?: 0.0
                }
                val baselineSourceBatches = if (usableBatches.isNotEmpty()) usableBatches else bucket.batches
                val activeInitialQty = baselineSourceBatches.sumOf {
                    it.initialQty.takeIf { q -> q.isFinite() && q > 0.0 } ?: 0.0
                }

                val bucketFormulationId = when (bucket.scope) {
                    ReplenishScope.FORMULATION -> bucket.targetKey
                    ReplenishScope.GROUP -> bucket.batches.firstNotNullOfOrNull { it.formulationId }
                }
                val matchingSchedules = findMatchingSchedules(
                    schedules = profileSchedules,
                    scope = bucket.scope,
                    targetKey = bucket.targetKey,
                    formulationId = bucketFormulationId,
                    batches = bucket.batches
                )
                val displayName = bucket.batches.firstNotNullOfOrNull { it.legacyName?.takeIf(String::isNotBlank) }
                    ?: matchingSchedules.firstOrNull()?.substanceName?.takeIf(String::isNotBlank)
                    ?: bucket.targetKey
                val primaryUnit = bucket.batches.firstOrNull { it.qtyUnit.isNotBlank() }?.qtyUnit.orEmpty()
                val referenceBatch = usableBatches.firstOrNull() ?: bucket.batches.firstOrNull()

                val scheduledDailyQty = computeScheduledDailyQty(
                    schedules = matchingSchedules,
                    referenceBatch = referenceBatch,
                    now = now
                ) ?: PolicyMetaCodec.decodePrescribedDailyQty(policy?.metaJson)

                val lookbackDays = (policy?.lookbackDays ?: DEFAULT_LOOKBACK_DAYS).coerceAtLeast(1)
                val prnConsumedQty = computeRecentPrnConsumedQty(
                    batches = bucket.batches,
                    profileTransactions = profileTransactions,
                    lookbackDays = lookbackDays,
                    now = now
                )

                // 关键量纲转换：InventoryReplenishmentPolicy.lowPercent 是 0.0..100.0 百分数！
                val lowThresholdRatio = policy?.lowPercent
                    ?.takeIf { it.isFinite() }
                    ?.let { (it / 100.0).coerceIn(0.0, 1.0) }
                    ?: DEFAULT_LOW_THRESHOLD_RATIO

                val earliestExpiryDaysRemaining = usableBatches
                    .filter { it.currentQty > 0.0 && it.expiryEpochDay != null }
                    .minOfOrNull { it.expiryEpochDay!! - todayEpochDay }

                val input = ReplenishmentEvaluationInput(
                    profileId = profileId,
                    scope = bucket.scope,
                    targetKey = bucket.targetKey,
                    displayName = displayName,
                    formulationId = bucketFormulationId,
                    unit = primaryUnit,
                    baselineMode = policy?.baselineMode ?: StockBaselineMode.ACTIVE_BATCHES_INITIAL,
                    activeBatchesInitialQty = activeInitialQty,
                    userTargetStockQty = policy?.targetQty,
                    currentRemainingQty = currentRemaining,
                    lowThresholdRatio = lowThresholdRatio,
                    leadTimeDays = (policy?.lowDays ?: DEFAULT_LOW_DAYS).coerceAtLeast(0),
                    rateMode = ConsumptionRateMode.AUTO_HYBRID,
                    scheduledDailyQty = scheduledDailyQty,
                    recentPrnConsumedQty = prnConsumedQty,
                    recentPrnWindowDays = lookbackDays,
                    snoozedUntilEpochMillis = policy?.mutedUntil
                )

                val dto = evaluateSingleWithPolicy(
                    input = input,
                    lowAbsQty = policy?.lowAbsQty,
                    notifyEnabled = policy?.notifyEnabled ?: true,
                    earliestExpiryDaysRemaining = earliestExpiryDaysRemaining,
                    expiryWarnDays = policy?.expiryWarnDays ?: DEFAULT_EXPIRY_WARN_DAYS,
                    now = now
                )

                dto.takeIf { it.alertLevel != ReplenishmentAlertLevel.OK && !it.isSnoozed }
            }.sortedWith(
                compareByDescending<ReplenishmentAlertDto> { severityRank(it.alertLevel) }
                    .thenBy { it.estimatedDaysRemaining ?: Double.MAX_VALUE }
                    .thenBy { it.remainingRatio }
                    .thenBy { it.targetKey }
            )
        }.distinctUntilChanged()
    }

    private fun resolveBaselineQty(input: ReplenishmentEvaluationInput): Double {
        val activeInitial = input.activeBatchesInitialQty.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val targetStock = input.userTargetStockQty?.takeIf { it.isFinite() && it > 0.0 }
        return when (input.baselineMode) {
            StockBaselineMode.ACTIVE_BATCHES_INITIAL -> activeInitial
            StockBaselineMode.USER_TARGET_STOCK -> targetStock ?: activeInitial
        }
    }

    private fun findMatchingSchedules(
        schedules: List<MedicationSchedule>,
        scope: ReplenishScope,
        targetKey: String,
        formulationId: String?,
        batches: List<InventoryBatch>
    ): List<MedicationSchedule> {
        val batchFormulationIds = batches.mapNotNull { it.formulationId?.takeIf(String::isNotBlank) }.toSet()
        val batchLegacyNames = batches.mapNotNull { it.legacyName?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty) }.toSet()
        val normalizedTargetKey = targetKey.trim().lowercase(Locale.ROOT)

        return schedules.filter { schedule ->
            val schedFormId = schedule.formulationId?.takeIf(String::isNotBlank)
            when (scope) {
                ReplenishScope.FORMULATION -> schedFormId == targetKey
                ReplenishScope.GROUP -> {
                    when {
                        schedFormId != null && (schedFormId in batchFormulationIds || schedFormId == formulationId) -> true
                        schedFormId != null && batchFormulationIds.isNotEmpty() -> false
                        else -> {
                            val normSub = schedule.substanceName.trim().lowercase(Locale.ROOT)
                            normSub == normalizedTargetKey || normSub in batchLegacyNames
                        }
                    }
                }
            }
        }
    }

    private fun computeScheduledDailyQty(
        schedules: List<MedicationSchedule>,
        referenceBatch: InventoryBatch?,
        now: Instant
    ): Double? {
        if (schedules.isEmpty()) return null
        val windowEnd = now.plus(SCHEDULE_PROJECTION_DAYS, ChronoUnit.DAYS)
        var totalUnits = 0.0

        for (schedule in schedules) {
            val occurrences = RecurrenceCalculator.getOccurrencesInRange(
                schedule = schedule,
                fromInclusive = now,
                toInclusive = windowEnd,
                zoneId = clock.zone
            )
            for (occ in occurrences) {
                totalUnits += resolveUnitsPerDose(
                    slotDose = occ.slot.dose,
                    slotUnits = occ.slot.units,
                    referenceBatch = referenceBatch
                )
            }
        }

        val daily = totalUnits / SCHEDULE_PROJECTION_DAYS.toDouble()
        return daily.takeIf { it.isFinite() && it > 0.0 }
    }

    private fun resolveUnitsPerDose(
        slotDose: Double?,
        slotUnits: String?,
        referenceBatch: InventoryBatch?
    ): Double {
        val dose = slotDose?.takeIf { it.isFinite() && it > 0.0 } ?: return 1.0
        val batch = referenceBatch ?: return dose
        val rawSlotUnit = slotUnits?.trim()?.lowercase(Locale.ROOT)
        val rawQtyUnit = batch.qtyUnit.trim().lowercase(Locale.ROOT)
        val rawStrengthUnit = batch.strengthUnit?.trim()?.lowercase(Locale.ROOT)
        val cleanSlotUnit = rawSlotUnit?.takeIf { it.isNotEmpty() }?.let {
            UnitAndProfileLocalization.normalizeUnitCode(it).ifBlank { it }
        }
        val cleanQtyUnit = rawQtyUnit.takeIf { it.isNotEmpty() }?.let {
            UnitAndProfileLocalization.normalizeUnitCode(it).ifBlank { it }
        }.orEmpty()
        val cleanStrengthUnit = rawStrengthUnit?.takeIf { it.isNotEmpty() }?.let {
            UnitAndProfileLocalization.normalizeUnitCode(it).ifBlank { it }
        }
        val strengthPerUnit = batch.strengthPerUnit?.takeIf { it.isFinite() && it > 0.0 }

        return when {
            cleanSlotUnit.isNullOrEmpty() -> dose
            cleanQtyUnit.isNotEmpty() && cleanSlotUnit == cleanQtyUnit -> dose
            strengthPerUnit != null && cleanStrengthUnit != null && cleanSlotUnit == cleanStrengthUnit ->
                dose / strengthPerUnit
            else -> {
                val doseMg = convertToMgOrNull(dose, cleanSlotUnit)
                val strengthMg = if (strengthPerUnit != null && cleanStrengthUnit != null) {
                    convertToMgOrNull(strengthPerUnit, cleanStrengthUnit)
                } else {
                    null
                }
                if (doseMg != null && strengthMg != null && strengthMg > 0.0) {
                    doseMg / strengthMg
                } else {
                    1.0
                }
            }
        }
    }

    private fun computeRecentPrnConsumedQty(
        batches: List<InventoryBatch>,
        profileTransactions: List<InventoryTransaction>,
        lookbackDays: Int,
        now: Instant
    ): Double {
        if (batches.isEmpty() || profileTransactions.isEmpty()) return 0.0
        val batchIds = batches.map { it.id }.toSet()
        val nowMillis = now.toEpochMilli()
        val windowStartMillis = now.minus(lookbackDays.toLong(), ChronoUnit.DAYS).toEpochMilli()

        var consumed = 0.0
        var reverted = 0.0
        for (tx in profileTransactions) {
            if (tx.batchId !in batchIds) continue
            if (tx.createdAt < windowStartMillis || tx.createdAt > nowMillis) continue
            when (tx.txType) {
                InventoryTxType.CONSUME -> {
                    if (tx.deltaQty.isFinite() && tx.deltaQty < 0.0) {
                        consumed += abs(tx.deltaQty)
                    }
                }
                InventoryTxType.REVERT -> {
                    if (tx.deltaQty.isFinite() && tx.deltaQty > 0.0) {
                        reverted += tx.deltaQty
                    }
                }
                InventoryTxType.PURCHASE,
                InventoryTxType.ADJUST,
                InventoryTxType.DISCARD -> Unit
            }
        }
        return (consumed - reverted).coerceAtLeast(0.0)
    }

    private fun convertToMgOrNull(value: Double, normalizedUnit: String): Double? {
        return when (UnitAndProfileLocalization.normalizeUnitCode(normalizedUnit)) {
            "mg" -> value
            "g" -> value * 1000.0
            "mcg" -> value / 1000.0
            else -> null
        }
    }

    private fun severityRank(level: ReplenishmentAlertLevel): Int {
        return when (level) {
            ReplenishmentAlertLevel.EMPTY -> 3
            ReplenishmentAlertLevel.LOW_URGENT -> 2
            ReplenishmentAlertLevel.LOW_SOON -> 1
            ReplenishmentAlertLevel.OK -> 0
        }
    }

    private data class EvaluationBucket(
        val scope: ReplenishScope,
        val targetKey: String,
        val batches: List<InventoryBatch>,
        val policy: InventoryReplenishmentPolicy?
    )

    companion object {
        const val DEFAULT_LOW_THRESHOLD_RATIO: Double = 0.20
        const val DEFAULT_LOW_DAYS: Int = 7
        const val DEFAULT_LOOKBACK_DAYS: Int = 30
        const val DEFAULT_EXPIRY_WARN_DAYS: Int = 30
        const val URGENT_THRESHOLD_MULTIPLIER: Double = 0.5
        const val SOON_LEAD_TIME_MULTIPLIER: Double = 1.5
        private const val SCHEDULE_PROJECTION_DAYS: Long = 28L
    }
}
