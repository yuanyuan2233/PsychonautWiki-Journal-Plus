package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

enum class PhysicalDimension {
    MASS_MG,
    VOLUME_ML,
    IU
}

/**
 * 单方主条目或剂型分区的总质量/总容积汇总结果。
 * 若同组部分活跃批次缺少 strengthPerUnit，[hasPartialMissing] 为 true，
 * 上层 UI 必须显式标注“已知 X mg”，严禁静默误报。
 */
data class MassTotalsSummary(
    val totalBaseAmount: Double,
    val dimension: PhysicalDimension,
    val hasPartialMissing: Boolean,
    val batchesWithStrength: Int,
    val totalBatches: Int
) {
    fun formatValue(): String = MedicineBoxMassFormatter.formatBaseAmount(totalBaseAmount, dimension)
}

/**
 * 复方二级子菜单各活性成分独立质量汇总（绝不把不同成分质量相加）。
 */
data class CompoundComponentMass(
    val moietyId: String,
    val displayName: String,
    val totalMg: Double
) {
    fun formatMass(): String = MedicineBoxMassFormatter.formatTotalMassMg(totalMg)
}

object MedicineBoxMassFormatter {

    fun toBaseUnit(value: Double, unit: String?): Pair<Double, PhysicalDimension>? {
        if (!value.isFinite() || value <= 0.0) return null
        val normalized = unit?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when (UnitAndProfileLocalization.normalizeUnitCode(normalized)) {
            "mcg" -> (value / 1000.0) to PhysicalDimension.MASS_MG
            "mg" -> value to PhysicalDimension.MASS_MG
            "g" -> (value * 1000.0) to PhysicalDimension.MASS_MG
            "mL" -> value to PhysicalDimension.VOLUME_ML
            "L" -> (value * 1000.0) to PhysicalDimension.VOLUME_ML
            "IU" -> value to PhysicalDimension.IU
            else -> null
        }
    }

    /**
     * 单方主条目 / 释药分区的总质量或总容积汇总。
     * 仅统计未归档批次；若同组内单位维度不一致（例如混有 mg 与 mL）则安全返回 null。
     */
    fun aggregateSingleMoietyMass(batches: List<InventoryBatch>): MassTotalsSummary? {
        val activeBatches = batches.filter { !it.isArchived }
        if (activeBatches.isEmpty()) return null

        var detectedDimension: PhysicalDimension? = null
        var totalBase = 0.0
        var batchesWithStrength = 0

        for (batch in activeBatches) {
            val strength = batch.strengthPerUnit
            val unit = batch.strengthUnit
            if (strength == null || !strength.isFinite() || strength <= 0.0 || unit.isNullOrBlank()) {
                continue
            }
            val converted = toBaseUnit(strength, unit) ?: continue
            val (basePerUnit, dimension) = converted
            if (detectedDimension == null) {
                detectedDimension = dimension
            } else if (detectedDimension != dimension) {
                // 不同物理量纲禁止相加
                return null
            }
            val qty = batch.currentQty.coerceAtLeast(0.0)
            totalBase += qty * basePerUnit
            batchesWithStrength++
        }

        val finalDimension = detectedDimension ?: return null
        return MassTotalsSummary(
            totalBaseAmount = totalBase,
            dimension = finalDimension,
            hasPartialMissing = batchesWithStrength < activeBatches.size,
            batchesWithStrength = batchesWithStrength,
            totalBatches = activeBatches.size
        )
    }

    /**
     * 单个批次的剩余总质量/总容积（用于批次明细卡片）。
     */
    fun formatBatchTotalMass(batch: InventoryBatch): String? {
        val strength = batch.strengthPerUnit ?: return null
        val converted = toBaseUnit(strength, batch.strengthUnit) ?: return null
        val totalBase = batch.currentQty.coerceAtLeast(0.0) * converted.first
        return formatBaseAmount(totalBase, converted.second)
    }

    /**
     * 复方二级子菜单各活性成分独立质量汇总：
     * 严格按 FormulationComponentDto.strengthMgEquivalent 分成分累加，绝不跨成分求和。
     */
    fun aggregateCompoundComponentMasses(
        batches: List<InventoryBatch>,
        detailsByFormulationId: Map<String, ClinicalFormulationDetailDto>,
        preferEnglish: Boolean = false
    ): List<CompoundComponentMass> {
        val totalsByMoiety = LinkedHashMap<String, Double>()
        val namesByMoiety = LinkedHashMap<String, String>()

        for (batch in batches) {
            if (batch.isArchived) continue
            val qty = batch.currentQty.coerceAtLeast(0.0)
            val formulationId = batch.formulationId ?: continue
            val detail = detailsByFormulationId[formulationId] ?: continue
            val moietyLookup = detail.moieties.associateBy { it.moietyId.trim().lowercase(Locale.ROOT) }

            val sortedComponents = detail.components.sortedBy { it.sortOrder }
            for (component in sortedComponents) {
                val eqMg = component.strengthMgEquivalent
                if (eqMg == null || !eqMg.isFinite() || eqMg <= 0.0) continue
                val key = component.moietyId.trim().lowercase(Locale.ROOT)
                if (key.isEmpty()) continue
                totalsByMoiety[key] = (totalsByMoiety[key] ?: 0.0) + qty * eqMg
                if (!namesByMoiety.containsKey(key)) {
                    val moiety = moietyLookup[key]
                    val resolvedName = if (moiety != null) {
                        if (preferEnglish) {
                            moiety.canonicalNameEn?.takeIf { it.isNotBlank() } ?: moiety.canonicalNameZh
                        } else {
                            moiety.canonicalNameZh.takeIf { it.isNotBlank() } ?: moiety.canonicalNameEn
                        }
                    } else {
                        null
                    }
                    namesByMoiety[key] = resolvedName?.takeIf { it.isNotBlank() } ?: component.moietyId
                }
            }
        }

        return totalsByMoiety.entries.map { (moietyId, totalMg) ->
            CompoundComponentMass(
                moietyId = moietyId,
                displayName = namesByMoiety[moietyId] ?: moietyId,
                totalMg = totalMg
            )
        }
    }

    fun formatBaseAmount(baseAmount: Double, dimension: PhysicalDimension): String {
        val safe = if (baseAmount.isFinite() && baseAmount > 0.0) baseAmount else 0.0
        return when (dimension) {
            PhysicalDimension.MASS_MG -> formatTotalMassMg(safe)
            PhysicalDimension.VOLUME_ML -> formatTotalVolumeMl(safe)
            PhysicalDimension.IU -> "${formatQuantity(safe)} IU"
        }
    }

    fun formatTotalMassMg(totalMg: Double): String {
        val safe = if (totalMg.isFinite() && totalMg > 0.0) totalMg else 0.0
        return when {
            safe == 0.0 -> "0 mg"
            safe < 1.0 -> "${formatQuantity(safe * 1000.0)} mcg"
            safe < 1000.0 -> "${formatQuantity(safe)} mg"
            else -> "${formatQuantity(safe / 1000.0)} g"
        }
    }

    fun formatTotalVolumeMl(totalMl: Double): String {
        val safe = if (totalMl.isFinite() && totalMl > 0.0) totalMl else 0.0
        return when {
            safe == 0.0 -> "0 mL"
            safe < 1000.0 -> "${formatQuantity(safe)} mL"
            else -> "${formatQuantity(safe / 1000.0)} L"
        }
    }

    fun formatQuantity(value: Double, maxDecimals: Int = 2): String {
        if (!value.isFinite()) return "0"
        val bd = BigDecimal.valueOf(value)
            .setScale(maxDecimals, RoundingMode.HALF_UP)
            .stripTrailingZeros()
        val normalized = if (bd.compareTo(BigDecimal.ZERO) == 0) BigDecimal.ZERO else bd
        return normalized.toPlainString()
    }
}
