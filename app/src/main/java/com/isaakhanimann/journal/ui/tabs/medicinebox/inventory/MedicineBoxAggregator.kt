package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.memory.ConsumptionRateMode
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertDto
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.data.memory.ReplenishmentEvaluationInput
import com.isaakhanimann.journal.data.memory.ReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryReplenishmentPolicy
import com.isaakhanimann.journal.data.room.v2.PolicyMetaCodec
import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

enum class MedicineBoxFilter {
    ALL,
    NEEDS_REFILL,
    EXPIRING_OR_EXPIRED
}

enum class BatchExpiryStatus {
    NORMAL,
    EXPIRING_SOON,
    EXPIRED,
    UNKNOWN
}

data class BatchDisplayItem(
    val batch: InventoryBatch,
    val displayName: String,
    val releaseMechanism: ReleaseMechanism,
    val dosageForm: String?,
    val expiryStatus: BatchExpiryStatus,
    val daysUntilExpiry: Long?,
    val snapshot: BatchOcrSnapshot?
)

/**
 * 二级子菜单中按释药工艺（IR/ER/CR/EC/ODT/DEPOT/OTHER）拆分的制剂分区。
 */
data class ReleaseSectionSummary(
    val releaseMechanism: ReleaseMechanism,
    val totalCurrentQty: Double,
    val totalInitialQty: Double,
    val qtyUnit: String,
    val hasMixedUnits: Boolean,
    val massSummary: MassTotalsSummary?,
    val batches: List<BatchDisplayItem>
)

data class MedicineBoxGroupSummary(
    val groupKey: String,
    val displayName: String,
    val isCompound: Boolean,
    val totalCurrentQty: Double,
    val totalInitialQty: Double,
    val qtyUnit: String,
    val hasMixedUnits: Boolean,
    val massSummary: MassTotalsSummary?,
    val compoundComponentMasses: List<CompoundComponentMass>,
    val activeBatchCount: Int,
    val nearestExpiryEpochDay: Long?,
    val nearestDaysUntilExpiry: Long?,
    val worstExpiryStatus: BatchExpiryStatus,
    val replenishmentAlert: ReplenishmentAlertDto,
    val policy: InventoryReplenishmentPolicy?,
    val releaseSections: List<ReleaseSectionSummary>,
    val sortedBatches: List<BatchDisplayItem>,
    val primaryFormulationId: String?
) {
    val needsRefill: Boolean
        get() = (policy?.notifyEnabled != false) &&
            !replenishmentAlert.isSnoozed &&
            replenishmentAlert.alertLevel != ReplenishmentAlertLevel.OK

    val hasExpiryAlert: Boolean
        get() = worstExpiryStatus == BatchExpiryStatus.EXPIRED ||
            worstExpiryStatus == BatchExpiryStatus.EXPIRING_SOON
}

data class MedicineBoxOverview(
    val allGroups: List<MedicineBoxGroupSummary>,
    val filteredGroups: List<MedicineBoxGroupSummary>,
    val totalCount: Int,
    val needsRefillCount: Int,
    val expiringOrExpiredCount: Int
)

/**
 * 药箱大表单纯 Kotlin 聚合引擎：
 * - 单方按 moiety:<id> 合并 IR/ER，复方按 compound:<sorted> 绝对隔离；
 * - 二级子菜单按释药工艺分区，每个分区内严格按 FEFO（先到期先用）排序；
 * - 单方总质量统一折算 mcg/mg/g 并标注部分缺失，复方严禁跨成分相加而改在二级页分成分汇总。
 */
object MedicineBoxAggregator {

    private val RELEASE_DISPLAY_ORDER = listOf(
        ReleaseMechanism.IR,
        ReleaseMechanism.ER,
        ReleaseMechanism.CR,
        ReleaseMechanism.EC,
        ReleaseMechanism.ODT,
        ReleaseMechanism.DEPOT,
        ReleaseMechanism.OTHER
    )

    const val DEFAULT_EXPIRY_WARN_DAYS = 30
    const val DEFAULT_LOW_PERCENT = 20.0
    const val DEFAULT_LOW_DAYS = 7
    const val DEFAULT_LOOKBACK_DAYS = 30

    fun aggregate(
        batches: List<InventoryBatch>,
        policies: List<InventoryReplenishmentPolicy>,
        detailsByFormulationId: Map<String, ClinicalFormulationDetailDto>,
        replenishmentEngine: ReplenishmentMemoryEngine,
        filter: MedicineBoxFilter = MedicineBoxFilter.ALL,
        searchQuery: String = "",
        preferEnglish: Boolean = false,
        now: Instant = Instant.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        scheduledDailyRateByGroupKey: Map<String, Double> = emptyMap()
    ): MedicineBoxOverview {
        val activeBatches = batches.filter { !it.isArchived }
        val todayEpochDay = LocalDate.ofInstant(now, zoneId).toEpochDay()
        val policyByGroupKey = policies
            .filter { it.targetScope == ReplenishScope.GROUP }
            .associateBy { it.targetKey }

        // 统一按规范 groupKey 分组：若 formulationId 在 L2 详情中存在，重新按规范公式计算以防旧数据漂移
        val groupedBatches = LinkedHashMap<String, MutableList<InventoryBatch>>()
        for (batch in activeBatches) {
            val detail = batch.formulationId?.let { detailsByFormulationId[it] }
            val canonicalKey = if (detail != null) {
                MedicineBoxGroupKeyResolver.resolveGroupKey(detail = detail, fallbackName = batch.legacyName)
            } else {
                batch.groupKey.trim().ifEmpty {
                    MedicineBoxGroupKeyResolver.buildLegacyGroupKey(batch.legacyName)
                }
            }
            groupedBatches.getOrPut(canonicalKey) { mutableListOf() }.add(batch)
        }

        val allGroups = groupedBatches.entries.map { (groupKey, groupBatchList) ->
            buildGroupSummary(
                groupKey = groupKey,
                groupBatches = groupBatchList,
                policy = policyByGroupKey[groupKey],
                detailsByFormulationId = detailsByFormulationId,
                replenishmentEngine = replenishmentEngine,
                todayEpochDay = todayEpochDay,
                preferEnglish = preferEnglish,
                now = now,
                scheduledDailyQtyOverride = scheduledDailyRateByGroupKey[groupKey]
            )
        }.sortedWith(
            compareByDescending<MedicineBoxGroupSummary> { it.needsRefill }
                .thenByDescending { it.worstExpiryStatus == BatchExpiryStatus.EXPIRED }
                .thenByDescending { it.worstExpiryStatus == BatchExpiryStatus.EXPIRING_SOON }
                .thenBy { it.displayName.lowercase(Locale.ROOT) }
        )

        val trimmedQuery = searchQuery.trim().lowercase(Locale.ROOT)
        val searchedGroups = if (trimmedQuery.isEmpty()) {
            allGroups
        } else {
            allGroups.filter { group -> matchesSearch(group, trimmedQuery) }
        }

        val filteredGroups = when (filter) {
            MedicineBoxFilter.ALL -> searchedGroups
            MedicineBoxFilter.NEEDS_REFILL -> searchedGroups.filter { it.needsRefill }
            MedicineBoxFilter.EXPIRING_OR_EXPIRED -> searchedGroups.filter { it.hasExpiryAlert }
        }

        return MedicineBoxOverview(
            allGroups = allGroups,
            filteredGroups = filteredGroups,
            totalCount = searchedGroups.size,
            needsRefillCount = searchedGroups.count { it.needsRefill },
            expiringOrExpiredCount = searchedGroups.count { it.hasExpiryAlert }
        )
    }

    fun evaluateExpiryStatus(
        expiryEpochDay: Long?,
        todayEpochDay: Long,
        warnDays: Int = DEFAULT_EXPIRY_WARN_DAYS
    ): Pair<BatchExpiryStatus, Long?> {
        if (expiryEpochDay == null) return BatchExpiryStatus.UNKNOWN to null
        val daysLeft = expiryEpochDay - todayEpochDay
        val status = when {
            daysLeft < 0L -> BatchExpiryStatus.EXPIRED
            daysLeft <= warnDays.toLong() -> BatchExpiryStatus.EXPIRING_SOON
            else -> BatchExpiryStatus.NORMAL
        }
        return status to daysLeft
    }

    private fun buildGroupSummary(
        groupKey: String,
        groupBatches: List<InventoryBatch>,
        policy: InventoryReplenishmentPolicy?,
        detailsByFormulationId: Map<String, ClinicalFormulationDetailDto>,
        replenishmentEngine: ReplenishmentMemoryEngine,
        todayEpochDay: Long,
        preferEnglish: Boolean,
        now: Instant,
        scheduledDailyQtyOverride: Double? = null
    ): MedicineBoxGroupSummary {
        val warnDays = policy?.expiryWarnDays ?: DEFAULT_EXPIRY_WARN_DAYS
        val details = groupBatches.mapNotNull { it.formulationId?.let(detailsByFormulationId::get) }
            .distinctBy { it.formulation.formulationId }
        val isCompound = MedicineBoxGroupKeyResolver.isCompoundGroup(groupKey, details)
        val displayName = MedicineBoxGroupKeyResolver.resolveGroupDisplayName(
            groupKey = groupKey,
            details = details,
            fallbackName = groupBatches.firstNotNullOfOrNull { it.legacyName?.takeIf(String::isNotBlank) },
            preferEnglish = preferEnglish
        )

        // FEFO 排序：有效效期升序，无效期排在最后，同效期按 id 升序
        val fefoBatches = groupBatches.sortedWith(
            compareBy<InventoryBatch> { it.expiryEpochDay == null }
                .thenBy { it.expiryEpochDay ?: Long.MAX_VALUE }
                .thenBy { it.id }
        )

        val displayItems = fefoBatches.map { batch ->
            val detail = batch.formulationId?.let { detailsByFormulationId[it] }
            val snapshot = MedicineBoxSnapshotCodec.decode(batch.snapshotJson)
            val release = resolveReleaseMechanism(detail, snapshot)
            val (status, daysLeft) = evaluateExpiryStatus(batch.expiryEpochDay, todayEpochDay, warnDays)
            val batchName = resolveBatchDisplayName(batch, detail, snapshot, preferEnglish)
            BatchDisplayItem(
                batch = batch,
                displayName = batchName,
                releaseMechanism = release,
                dosageForm = detail?.formulation?.dosageForm,
                expiryStatus = status,
                daysUntilExpiry = daysLeft,
                snapshot = snapshot
            )
        }

        val totalCurrentQty = fefoBatches.sumOf { it.currentQty.coerceAtLeast(0.0) }
        val totalInitialQty = fefoBatches.sumOf { it.initialQty.coerceAtLeast(0.0) }
        val distinctUnits = fefoBatches.map { it.qtyUnit.trim() }.filter { it.isNotEmpty() }.distinct()
        val primaryUnit = distinctUnits.firstOrNull().orEmpty()
        val hasMixedUnits = distinctUnits.size > 1

        // 单方计算总质量；复方严禁将不同活性成分质量相加
        val massSummary = if (isCompound) {
            null
        } else {
            MedicineBoxMassFormatter.aggregateSingleMoietyMass(fefoBatches)
        }
        val compoundComponentMasses = if (isCompound) {
            MedicineBoxMassFormatter.aggregateCompoundComponentMasses(
                batches = fefoBatches,
                detailsByFormulationId = detailsByFormulationId,
                preferEnglish = preferEnglish
            )
        } else {
            emptyList()
        }

        // 按释药工艺拆分二级子菜单分区
        val sectionsByRelease = displayItems.groupBy { it.releaseMechanism }
        val releaseSections = RELEASE_DISPLAY_ORDER
            .mapNotNull { release ->
                val items = sectionsByRelease[release] ?: return@mapNotNull null
                val rawBatches = items.map { it.batch }
                val secUnits = rawBatches.map { it.qtyUnit.trim() }.filter { it.isNotEmpty() }.distinct()
                ReleaseSectionSummary(
                    releaseMechanism = release,
                    totalCurrentQty = rawBatches.sumOf { it.currentQty.coerceAtLeast(0.0) },
                    totalInitialQty = rawBatches.sumOf { it.initialQty.coerceAtLeast(0.0) },
                    qtyUnit = secUnits.firstOrNull() ?: primaryUnit,
                    hasMixedUnits = secUnits.size > 1,
                    massSummary = if (isCompound) null else MedicineBoxMassFormatter.aggregateSingleMoietyMass(rawBatches),
                    batches = items
                )
            }

        val nearestItem = displayItems.firstOrNull { it.batch.expiryEpochDay != null }
        val worstStatus = when {
            displayItems.any { it.expiryStatus == BatchExpiryStatus.EXPIRED } -> BatchExpiryStatus.EXPIRED
            displayItems.any { it.expiryStatus == BatchExpiryStatus.EXPIRING_SOON } -> BatchExpiryStatus.EXPIRING_SOON
            displayItems.any { it.expiryStatus == BatchExpiryStatus.NORMAL } -> BatchExpiryStatus.NORMAL
            else -> BatchExpiryStatus.UNKNOWN
        }

        val primaryFormulationId = fefoBatches.firstNotNullOfOrNull { it.formulationId }
        val evalInput = ReplenishmentEvaluationInput(
            profileId = fefoBatches.first().profileId,
            scope = ReplenishScope.GROUP,
            targetKey = groupKey,
            displayName = displayName,
            formulationId = primaryFormulationId,
            unit = primaryUnit,
            baselineMode = policy?.baselineMode ?: StockBaselineMode.ACTIVE_BATCHES_INITIAL,
            activeBatchesInitialQty = totalInitialQty,
            userTargetStockQty = policy?.targetQty,
            currentRemainingQty = totalCurrentQty,
            lowThresholdRatio = ((policy?.lowPercent ?: DEFAULT_LOW_PERCENT) / 100.0).coerceIn(0.0, 1.0),
            leadTimeDays = policy?.lowDays ?: DEFAULT_LOW_DAYS,
            rateMode = ConsumptionRateMode.AUTO_HYBRID,
            scheduledDailyQty = scheduledDailyQtyOverride?.takeIf { it.isFinite() && it > 0.0 }
                ?: PolicyMetaCodec.decodePrescribedDailyQty(policy?.metaJson),
            recentPrnWindowDays = policy?.lookbackDays ?: DEFAULT_LOOKBACK_DAYS,
            snoozedUntilEpochMillis = policy?.mutedUntil
        )

        val engineAlert = replenishmentEngine.evaluateSingle(evalInput, now)
        val effectiveAlert = applyPolicyOverrides(
            alert = engineAlert,
            policy = policy,
            totalCurrentQty = totalCurrentQty,
            nowMillis = now.toEpochMilli()
        )

        return MedicineBoxGroupSummary(
            groupKey = groupKey,
            displayName = displayName,
            isCompound = isCompound,
            totalCurrentQty = totalCurrentQty,
            totalInitialQty = totalInitialQty,
            qtyUnit = primaryUnit,
            hasMixedUnits = hasMixedUnits,
            massSummary = massSummary,
            compoundComponentMasses = compoundComponentMasses,
            activeBatchCount = fefoBatches.size,
            nearestExpiryEpochDay = nearestItem?.batch?.expiryEpochDay,
            nearestDaysUntilExpiry = nearestItem?.daysUntilExpiry,
            worstExpiryStatus = worstStatus,
            replenishmentAlert = effectiveAlert,
            policy = policy,
            releaseSections = releaseSections,
            sortedBatches = displayItems,
            primaryFormulationId = primaryFormulationId
        )
    }

    private fun applyPolicyOverrides(
        alert: ReplenishmentAlertDto,
        policy: InventoryReplenishmentPolicy?,
        totalCurrentQty: Double,
        nowMillis: Long
    ): ReplenishmentAlertDto {
        val isSnoozed = alert.isSnoozed ||
            (policy?.mutedUntil != null && policy.mutedUntil > nowMillis)
        if (policy?.notifyEnabled == false) {
            return alert.copy(alertLevel = ReplenishmentAlertLevel.OK, isSnoozed = isSnoozed)
        }
        var level = alert.alertLevel
        if (level == ReplenishmentAlertLevel.OK && !isSnoozed) {
            val lowAbs = policy?.lowAbsQty
            if (totalCurrentQty <= 0.0) {
                level = ReplenishmentAlertLevel.EMPTY
            } else if (lowAbs != null && lowAbs > 0.0 && totalCurrentQty <= lowAbs) {
                level = ReplenishmentAlertLevel.LOW_SOON
            }
        }
        return alert.copy(alertLevel = level, isSnoozed = isSnoozed)
    }

    private fun resolveReleaseMechanism(
        detail: ClinicalFormulationDetailDto?,
        snapshot: BatchOcrSnapshot?
    ): ReleaseMechanism {
        detail?.formulation?.releaseMechanism?.let { return it }
        val snapName = snapshot?.releaseMechanism?.trim()?.uppercase(Locale.ROOT)
        if (!snapName.isNullOrEmpty()) {
            ReleaseMechanism.entries.firstOrNull { it.name == snapName }?.let { return it }
        }
        return ReleaseMechanism.OTHER
    }

    private fun resolveBatchDisplayName(
        batch: InventoryBatch,
        detail: ClinicalFormulationDetailDto?,
        snapshot: BatchOcrSnapshot?,
        preferEnglish: Boolean
    ): String {
        val formulation = detail?.formulation
        if (formulation != null) {
            val chosen = if (preferEnglish) {
                formulation.genericNameEn?.takeIf { it.isNotBlank() } ?: formulation.genericNameZh
            } else {
                formulation.genericNameZh.takeIf { it.isNotBlank() } ?: formulation.genericNameEn
            }
            if (!chosen.isNullOrBlank()) return chosen.trim()
        }
        return snapshot?.genericName?.takeIf { it.isNotBlank() }
            ?: batch.legacyName?.takeIf { it.isNotBlank() }
            ?: batch.groupKey
    }

    private fun matchesSearch(group: MedicineBoxGroupSummary, lowerQuery: String): Boolean {
        if (group.displayName.lowercase(Locale.ROOT).contains(lowerQuery)) return true
        if (group.groupKey.lowercase(Locale.ROOT).contains(lowerQuery)) return true
        return group.sortedBatches.any { item ->
            item.displayName.lowercase(Locale.ROOT).contains(lowerQuery) ||
                (item.batch.lotNumber?.lowercase(Locale.ROOT)?.contains(lowerQuery) == true) ||
                (item.batch.pharmacyName?.lowercase(Locale.ROOT)?.contains(lowerQuery) == true) ||
                (item.snapshot?.manufacturer?.lowercase(Locale.ROOT)?.contains(lowerQuery) == true) ||
                (item.snapshot?.brandName?.lowercase(Locale.ROOT)?.contains(lowerQuery) == true) ||
                (item.snapshot?.approvalOrNdcRaw?.lowercase(Locale.ROOT)?.contains(lowerQuery) == true)
        }
    }
}
