package com.isaakhanimann.journal.data.coordinator

import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import java.util.Locale

enum class DeductionConversionReason {
    EXACT_UNIT_MATCH,
    MASS_UNIT_CONVERTED,
    VOLUME_UNIT_CONVERTED,
    STRENGTH_DIVIDED,
    DISCRETE_COUNT_COMPATIBLE,
    MISSING_OR_ZERO_DOSE,
    INCOMPATIBLE_UNIT
}

data class DeductionQuantityPlan(
    val deductQtyInBatchUnit: Double,
    val reason: DeductionConversionReason
) {
    val isDeductible: Boolean
        get() = deductQtyInBatchUnit.isFinite() && deductQtyInBatchUnit > EPSILON

    companion object {
        internal const val EPSILON = 1e-6
    }
}

/**
 * Pure Kotlin dose-to-inventory quantity converter (zero Android dependencies).
 *
 * Prevents destructive mis-deductions (such as deducting 50 tablets when the user logs "50 mg"
 * against a batch measured in tablets without strengthPerUnit) while seamlessly converting
 * mass/volume doses using batch strengthPerUnit/strengthUnit or compatible unit scales.
 */
object InventoryDeductionCalculator {

    private val MASS_TO_MG: Map<String, Double> = mapOf(
        "mcg" to 0.001,
        "mg" to 1.0,
        "g" to 1000.0
    )

    private val VOLUME_TO_ML: Map<String, Double> = mapOf(
        "ml" to 1.0,
        "l" to 1000.0
    )

    // Single-dose oral/unit forms that users commonly interchange between schedule/log and box.
    // Bulk container units (box, bottle, blister, pack) are intentionally excluded so "1 tablet"
    // never deducts "1 box".
    private val SINGLE_SOLID_DOSE_UNITS: Set<String> = setOf(
        "tablet",
        "capsule",
        "pill"
    )

    fun calculateDeductionForBatch(
        primaryDose: Double?,
        primaryUnit: String?,
        batchQtyUnit: String,
        batchStrengthPerUnit: Double? = null,
        batchStrengthUnit: String? = null,
        secondaryDose: Double? = null,
        secondaryUnit: String? = null
    ): DeductionQuantityPlan {
        val primaryPlan = calculateSinglePair(
            doseValue = primaryDose,
            doseUnit = primaryUnit,
            batchQtyUnit = batchQtyUnit,
            batchStrengthPerUnit = batchStrengthPerUnit,
            batchStrengthUnit = batchStrengthUnit
        )
        if (primaryPlan.isDeductible) {
            return primaryPlan
        }

        if (secondaryDose != null && secondaryDose.isFinite() && secondaryDose > 0.0) {
            val secondaryPlan = calculateSinglePair(
                doseValue = secondaryDose,
                doseUnit = secondaryUnit,
                batchQtyUnit = batchQtyUnit,
                batchStrengthPerUnit = batchStrengthPerUnit,
                batchStrengthUnit = batchStrengthUnit
            )
            if (secondaryPlan.isDeductible) {
                return secondaryPlan
            }
        }

        return primaryPlan
    }

    private fun calculateSinglePair(
        doseValue: Double?,
        doseUnit: String?,
        batchQtyUnit: String,
        batchStrengthPerUnit: Double?,
        batchStrengthUnit: String?
    ): DeductionQuantityPlan {
        if (doseValue == null || !doseValue.isFinite() || doseValue <= DeductionQuantityPlan.EPSILON) {
            return DeductionQuantityPlan(0.0, DeductionConversionReason.MISSING_OR_ZERO_DOSE)
        }

        val normDoseUnit = normalizeUnitKey(doseUnit)
        val normBatchUnit = normalizeUnitKey(batchQtyUnit)

        // 1. Both units empty or identical normalized unit code (e.g. "片" == "tablet", "mg" == "mg").
        if (normDoseUnit.isEmpty() && normBatchUnit.isEmpty()) {
            return DeductionQuantityPlan(doseValue, DeductionConversionReason.EXACT_UNIT_MATCH)
        }
        if (normDoseUnit.isNotEmpty() && normDoseUnit == normBatchUnit) {
            return DeductionQuantityPlan(doseValue, DeductionConversionReason.EXACT_UNIT_MATCH)
        }

        // 2. Mass <-> Mass conversion (mcg / mg / g) when batch itself is tracked by mass.
        val doseMassFactor = MASS_TO_MG[normDoseUnit]
        val batchMassFactor = MASS_TO_MG[normBatchUnit]
        if (doseMassFactor != null && batchMassFactor != null) {
            val converted = (doseValue * doseMassFactor) / batchMassFactor
            return DeductionQuantityPlan(converted, DeductionConversionReason.MASS_UNIT_CONVERTED)
        }

        // 3. Volume <-> Volume conversion (mL / L) when batch itself is tracked by volume.
        val doseVolFactor = VOLUME_TO_ML[normDoseUnit]
        val batchVolFactor = VOLUME_TO_ML[normBatchUnit]
        if (doseVolFactor != null && batchVolFactor != null) {
            val converted = (doseValue * doseVolFactor) / batchVolFactor
            return DeductionQuantityPlan(converted, DeductionConversionReason.VOLUME_UNIT_CONVERTED)
        }

        // 4. Dose in mass/volume/IU divided by batch strengthPerUnit/strengthUnit -> batch count units.
        val validStrength = batchStrengthPerUnit?.takeIf { it.isFinite() && it > DeductionQuantityPlan.EPSILON }
        val normStrengthUnit = normalizeUnitKey(batchStrengthUnit)
        if (validStrength != null && normStrengthUnit.isNotEmpty() && normDoseUnit.isNotEmpty()) {
            if (normDoseUnit == normStrengthUnit) {
                return DeductionQuantityPlan(
                    doseValue / validStrength,
                    DeductionConversionReason.STRENGTH_DIVIDED
                )
            }
            val strengthMassFactor = MASS_TO_MG[normStrengthUnit]
            if (doseMassFactor != null && strengthMassFactor != null) {
                val doseMg = doseValue * doseMassFactor
                val strengthMg = validStrength * strengthMassFactor
                return DeductionQuantityPlan(
                    doseMg / strengthMg,
                    DeductionConversionReason.STRENGTH_DIVIDED
                )
            }
            val strengthVolFactor = VOLUME_TO_ML[normStrengthUnit]
            if (doseVolFactor != null && strengthVolFactor != null) {
                val doseMl = doseValue * doseVolFactor
                val strengthMl = validStrength * strengthVolFactor
                return DeductionQuantityPlan(
                    doseMl / strengthMl,
                    DeductionConversionReason.STRENGTH_DIVIDED
                )
            }
        }

        // 5. Compatible single-unit solid dosage counts (tablet <-> capsule <-> pill).
        if (normDoseUnit in SINGLE_SOLID_DOSE_UNITS && normBatchUnit in SINGLE_SOLID_DOSE_UNITS) {
            return DeductionQuantityPlan(doseValue, DeductionConversionReason.DISCRETE_COUNT_COMPATIBLE)
        }

        // 6. Incompatible units with no strength mapping: refuse to guess so we never wipe out stock.
        return DeductionQuantityPlan(0.0, DeductionConversionReason.INCOMPATIBLE_UNIT)
    }

    internal fun normalizeUnitKey(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return UnitAndProfileLocalization.normalizeUnitCode(trimmed).lowercase(Locale.ROOT)
    }
}
