package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ProductOriginType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.coordinator.InboundBatchRequest
import com.isaakhanimann.journal.data.ocr.DrugBoxTextParser
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.ExpirySource
import com.isaakhanimann.journal.data.room.v2.InventoryReplenishmentPolicy
import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import com.isaakhanimann.journal.data.room.v2.UserProfile
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

enum class InboundValidationError {
    EMPTY_DRUG_NAME,
    INVALID_QUANTITY,
    EMPTY_QTY_UNIT,
    INVALID_STRENGTH,
    EMPTY_STRENGTH_UNIT,
    INVALID_EXPIRY_DATE
}

data class InboundValidationResult(
    val request: InboundBatchRequest?,
    val error: InboundValidationError?
)

enum class PolicyValidationError {
    EMPTY_TARGET_KEY,
    INVALID_TARGET_QTY,
    INVALID_LOW_PERCENT,
    INVALID_LOW_DAYS,
    INVALID_LOOKBACK_DAYS,
    INVALID_LOW_ABS_QTY,
    INVALID_EXPIRY_WARN_DAYS
}

data class PolicyValidationResult(
    val policy: InventoryReplenishmentPolicy?,
    val error: PolicyValidationError?
)

/**
 * 药箱入库、批次余量校准与补药策略纯 Kotlin 表单校验器（零 Android 依赖）。
 */
object InventoryFormValidators {

    private const val MAX_QUANTITY = 100_000.0
    private const val MAX_STRENGTH = 1_000_000.0
    private val VALID_EXPIRY_YEAR_RANGE = 2000..2100

    private val STRICT_ISO_DATE: DateTimeFormatter = DateTimeFormatter
        .ofPattern("uuuu-MM-dd")
        .withResolverStyle(ResolverStyle.STRICT)

    fun parseIsoDateToEpochDay(text: String): Long? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val date = runCatching { LocalDate.parse(trimmed, STRICT_ISO_DATE) }.getOrNull() ?: return null
        if (date.year !in 2000..2100) return null
        return date.toEpochDay()
    }

    fun resolveYearMonthExpiryEpochDay(year: Int, month: Int, exactDay: Int? = null): Long? {
        if (year !in 2000..2100 || month !in 1..12) return null
        val ym = runCatching { YearMonth.of(year, month) }.getOrNull() ?: return null
        val day = exactDay ?: ym.lengthOfMonth()
        if (day !in 1..ym.lengthOfMonth()) return null
        return ym.atDay(day).toEpochDay()
    }

    fun validateInboundForm(
        profileId: String = UserProfile.DEFAULT_ID,
        selectedFormulationDetail: ClinicalFormulationDetailDto? = null,
        selectedFormulation: ClinicalFormulationDto? = selectedFormulationDetail?.formulation,
        selectedVariantId: String? = null,
        drugNameInput: String,
        quantityText: String,
        qtyUnit: String,
        strengthPerUnitText: String = "",
        strengthUnit: String = "",
        expiryEpochDay: Long? = null,
        expiryDateText: String = "",
        expirySource: ExpirySource = ExpirySource.MANUAL,
        codeType: BatchCodeType = BatchCodeType.OCR_BOX,
        traceCode: String? = null,
        lotNumber: String? = null,
        approvalOrNdcRaw: String? = null,
        manufacturer: String? = null,
        brandName: String? = null,
        releaseMechanism: ReleaseMechanism? = null,
        originType: ProductOriginType = ProductOriginType.UNKNOWN,
        pharmacyName: String? = null,
        note: String? = null
    ): InboundValidationResult {
        val trimmedName = drugNameInput.trim()
        val effectiveFormulation = selectedFormulationDetail?.formulation ?: selectedFormulation
        if (effectiveFormulation == null && trimmedName.isEmpty()) {
            return InboundValidationResult(null, InboundValidationError.EMPTY_DRUG_NAME)
        }

        val parsedQty = quantityText.trim().toDoubleOrNull()
        if (parsedQty == null || !parsedQty.isFinite() || parsedQty <= 0.0 || parsedQty > MAX_QUANTITY) {
            return InboundValidationResult(null, InboundValidationError.INVALID_QUANTITY)
        }

        val trimmedQtyUnit = qtyUnit.trim()
        if (trimmedQtyUnit.isEmpty()) {
            return InboundValidationResult(null, InboundValidationError.EMPTY_QTY_UNIT)
        }

        val trimmedStrengthText = strengthPerUnitText.trim()
        val parsedStrength: Double?
        val effectiveStrengthUnit: String?
        if (trimmedStrengthText.isNotEmpty()) {
            val strengthVal = trimmedStrengthText.toDoubleOrNull()
            if (strengthVal == null || !strengthVal.isFinite() || strengthVal <= 0.0 || strengthVal > MAX_STRENGTH) {
                return InboundValidationResult(null, InboundValidationError.INVALID_STRENGTH)
            }
            val unitTrimmed = strengthUnit.trim()
            if (unitTrimmed.isEmpty()) {
                return InboundValidationResult(null, InboundValidationError.EMPTY_STRENGTH_UNIT)
            }
            parsedStrength = strengthVal
            effectiveStrengthUnit = unitTrimmed
        } else {
            parsedStrength = null
            effectiveStrengthUnit = null
        }

        val resolvedExpiryDay = when {
            expiryEpochDay != null -> {
                val date = runCatching { LocalDate.ofEpochDay(expiryEpochDay) }.getOrNull()
                if (date == null || date.year !in VALID_EXPIRY_YEAR_RANGE) {
                    return InboundValidationResult(null, InboundValidationError.INVALID_EXPIRY_DATE)
                }
                expiryEpochDay
            }
            expiryDateText.isNotBlank() -> {
                parseIsoDateToEpochDay(expiryDateText)
                    ?: return InboundValidationResult(null, InboundValidationError.INVALID_EXPIRY_DATE)
            }
            else -> null
        }

        val canonicalGroupKey = MedicineBoxGroupKeyResolver.resolveGroupKey(
            detail = selectedFormulationDetail,
            fallbackFormulation = effectiveFormulation,
            fallbackName = trimmedName
        )

        val trimmedApproval = approvalOrNdcRaw?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedApproval = trimmedApproval?.let { DrugBoxTextParser.normalizeApprovalOrNdc(it) }
            ?.takeIf { it.isNotEmpty() }
        val effectiveRelease = effectiveFormulation?.releaseMechanism ?: releaseMechanism

        val snapshot = BatchOcrSnapshot(
            approvalOrNdcRaw = trimmedApproval,
            approvalOrNdcNormalized = normalizedApproval,
            manufacturer = manufacturer?.trim()?.takeIf { it.isNotEmpty() },
            brandName = brandName?.trim()?.takeIf { it.isNotEmpty() },
            genericName = trimmedName.takeIf { it.isNotEmpty() } ?: effectiveFormulation?.genericNameZh,
            releaseMechanism = effectiveRelease?.name,
            originType = originType.name,
            note = note?.trim()?.takeIf { it.isNotEmpty() }
        )

        val request = InboundBatchRequest(
            profileId = profileId,
            groupKey = canonicalGroupKey,
            formulationId = effectiveFormulation?.formulationId,
            variantId = selectedVariantId?.trim()?.takeIf { it.isNotEmpty() },
            legacyName = trimmedName.takeIf { it.isNotEmpty() } ?: effectiveFormulation?.genericNameZh,
            originType = originType.name,
            snapshotJson = MedicineBoxSnapshotCodec.encode(snapshot),
            codeType = codeType,
            traceCode = traceCode?.trim()?.takeIf { it.isNotEmpty() },
            lotNumber = lotNumber?.trim()?.takeIf { it.isNotEmpty() },
            expiryEpochDay = resolvedExpiryDay,
            expirySource = if (resolvedExpiryDay == null) ExpirySource.MANUAL else expirySource,
            initialQty = parsedQty,
            qtyUnit = trimmedQtyUnit,
            strengthPerUnit = parsedStrength,
            strengthUnit = effectiveStrengthUnit,
            pharmacyName = pharmacyName?.trim()?.takeIf { it.isNotEmpty() },
            note = note?.trim()?.takeIf { it.isNotEmpty() }
        )
        return InboundValidationResult(request = request, error = null)
    }

    fun validateBatchAdjustment(newQtyText: String): Double? {
        val parsed = newQtyText.trim().toDoubleOrNull() ?: return null
        if (!parsed.isFinite() || parsed < 0.0 || parsed > MAX_QUANTITY) return null
        return parsed
    }

    fun validatePolicyForm(
        existingId: Long = 0L,
        existingUid: String? = null,
        profileId: String = UserProfile.DEFAULT_ID,
        targetScope: ReplenishScope = ReplenishScope.GROUP,
        targetKey: String,
        baselineMode: StockBaselineMode,
        targetQtyText: String,
        lowPercentText: String,
        lowDaysText: String,
        lookbackDaysText: String,
        lowAbsQtyText: String,
        expiryWarnDaysText: String,
        notifyEnabled: Boolean,
        mutedUntil: Long?,
        existingMetaJson: String? = null,
        now: Instant = Instant.now()
    ): PolicyValidationResult {
        val trimmedKey = targetKey.trim()
        if (trimmedKey.isEmpty()) {
            return PolicyValidationResult(null, PolicyValidationError.EMPTY_TARGET_KEY)
        }

        val parsedTargetQty = if (baselineMode == StockBaselineMode.USER_TARGET_STOCK) {
            val v = targetQtyText.trim().toDoubleOrNull()
            if (v == null || !v.isFinite() || v <= 0.0 || v > MAX_QUANTITY) {
                return PolicyValidationResult(null, PolicyValidationError.INVALID_TARGET_QTY)
            }
            v
        } else {
            val raw = targetQtyText.trim()
            if (raw.isEmpty()) {
                null
            } else {
                val v = raw.toDoubleOrNull()
                if (v == null || !v.isFinite() || v <= 0.0 || v > MAX_QUANTITY) {
                    return PolicyValidationResult(null, PolicyValidationError.INVALID_TARGET_QTY)
                }
                v
            }
        }

        val parsedLowPercent = lowPercentText.trim().toDoubleOrNull()
        if (parsedLowPercent == null || !parsedLowPercent.isFinite() || parsedLowPercent < 0.0 || parsedLowPercent > 100.0) {
            return PolicyValidationResult(null, PolicyValidationError.INVALID_LOW_PERCENT)
        }

        val parsedLowDays = lowDaysText.trim().toIntOrNull()
        if (parsedLowDays == null || parsedLowDays !in 0..365) {
            return PolicyValidationResult(null, PolicyValidationError.INVALID_LOW_DAYS)
        }

        val parsedLookbackDays = lookbackDaysText.trim().toIntOrNull()
        if (parsedLookbackDays == null || parsedLookbackDays !in 1..365) {
            return PolicyValidationResult(null, PolicyValidationError.INVALID_LOOKBACK_DAYS)
        }

        val trimmedLowAbs = lowAbsQtyText.trim()
        val parsedLowAbsQty = if (trimmedLowAbs.isEmpty()) {
            null
        } else {
            val v = trimmedLowAbs.toDoubleOrNull()
            if (v == null || !v.isFinite() || v < 0.0 || v > MAX_QUANTITY) {
                return PolicyValidationResult(null, PolicyValidationError.INVALID_LOW_ABS_QTY)
            }
            v
        }

        val parsedExpiryWarnDays = expiryWarnDaysText.trim().toIntOrNull()
        if (parsedExpiryWarnDays == null || parsedExpiryWarnDays !in 0..365) {
            return PolicyValidationResult(null, PolicyValidationError.INVALID_EXPIRY_WARN_DAYS)
        }

        val policy = InventoryReplenishmentPolicy(
            id = existingId,
            uid = existingUid?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
            profileId = profileId,
            targetScope = targetScope,
            targetKey = trimmedKey,
            baselineMode = baselineMode,
            targetQty = parsedTargetQty,
            lowPercent = parsedLowPercent,
            lowDays = parsedLowDays,
            lookbackDays = parsedLookbackDays,
            lowAbsQty = parsedLowAbsQty,
            expiryWarnDays = parsedExpiryWarnDays,
            notifyEnabled = notifyEnabled,
            mutedUntil = mutedUntil,
            updatedAt = now.toEpochMilli(),
            metaJson = existingMetaJson
        )
        return PolicyValidationResult(policy = policy, error = null)
    }
}
