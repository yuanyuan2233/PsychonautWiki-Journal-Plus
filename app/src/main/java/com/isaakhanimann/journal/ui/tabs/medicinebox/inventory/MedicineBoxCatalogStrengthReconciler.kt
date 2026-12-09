package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.ocr.DrugBoxTextParser
import kotlin.math.abs

/**
 * 本地临床药典（L2）单一活性成分制剂的规格候选项。
 */
data class CatalogStrengthOption(
    val formulation: ClinicalFormulationDto,
    val detail: ClinicalFormulationDetailDto,
    val strengthValue: Double,
    val strengthUnit: String,
    val mgEquivalent: Double?
)

enum class StrengthReconciliationKind {
    NONE,
    MATCHED,
    AUTO_FILLED_SINGLE,
    CALIBRATED_FROM_OCR,
    MISMATCH_WITH_CATALOG,
    NEEDS_SELECTION
}

data class StrengthCheckStatus(
    val kind: StrengthReconciliationKind = StrengthReconciliationKind.NONE,
    val ocrValue: Double? = null,
    val ocrUnit: String? = null,
    val suggestedValue: Double? = null,
    val suggestedUnit: String? = null
)

data class CatalogReconciliationResult(
    val selectedOption: CatalogStrengthOption? = null,
    val fallbackFormulation: ClinicalFormulationDto? = null,
    val fallbackDetail: ClinicalFormulationDetailDto? = null,
    val cleanDrugName: String? = null,
    val resolvedStrengthValue: Double? = null,
    val resolvedStrengthUnit: String? = null,
    val knownStrengthOptions: List<CatalogStrengthOption> = emptyList(),
    val status: StrengthCheckStatus = StrengthCheckStatus()
)

/**
 * 纯 Kotlin 药盒 OCR 剂量与本地临床药典（L2）双向联动及校验器：
 * - 按活性成分家族（moietyIds）提取当前药物在药典中的合法单方规格（如 0.5mg / 2mg）；
 * - 精准匹配 OCR 候选剂量并直接绑定对应的 L2 临床制剂，避免盲选第一个规格；
 * - 对唯一 10× / 100× 小数点漏识（如 0.5mg -> 5mg）提供可感知的自动校准与快捷纠正；
 * - 对明显偏离药典或存在歧义的剂量给出提示并保持干净药名，绝不强行绑定错误规格。
 */
object MedicineBoxCatalogStrengthReconciler {

    private val TRAILING_STRENGTH_PAREN_REGEX = Regex(
        """\s*[（(]\s*\d+(?:\.\d+)?\s*(?:mg|g|mcg|μg|ug|ml|mL|IU|毫克|微克|克|毫升)\s*(?:[×xX*/]\s*[^\s()（）]+)?\s*[)）]\s*$""",
        RegexOption.IGNORE_CASE
    )

    fun stripStrengthSuffixFromName(name: String): String {
        return name.replace(TRAILING_STRENGTH_PAREN_REGEX, "").trim()
    }

    fun localizedFormulationName(
        formulation: ClinicalFormulationDto,
        preferEn: Boolean
    ): String {
        return if (preferEn) {
            formulation.genericNameEn?.takeIf { it.isNotBlank() } ?: formulation.genericNameZh
        } else {
            formulation.genericNameZh
        }
    }

    fun extractSingleComponentStrength(
        detail: ClinicalFormulationDetailDto?
    ): Triple<Double, String, Double?>? {
        if (detail == null || detail.formulation.isCompound || detail.components.size != 1) {
            return null
        }
        val comp = detail.components.first()
        val value = comp.strengthValue?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val rawUnit = comp.strengthUnit?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val unit = DrugBoxTextParser.normalizeStrengthUnit(rawUnit)
        val mgEq = comp.strengthMgEquivalent?.takeIf { it.isFinite() && it > 0.0 }
            ?: DrugBoxTextParser.toMgEquivalent(value, unit)
        return Triple(value, unit, mgEq)
    }

    fun isStrengthEquivalent(
        valA: Double,
        unitA: String,
        valB: Double,
        unitB: String,
        mgEqB: Double? = null
    ): Boolean {
        if (!valA.isFinite() || !valB.isFinite() || valA <= 0.0 || valB <= 0.0) return false
        val mgA = DrugBoxTextParser.toMgEquivalent(valA, unitA)
        val resolvedMgB = mgEqB?.takeIf { it.isFinite() && it > 0.0 }
            ?: DrugBoxTextParser.toMgEquivalent(valB, unitB)
        if (mgA != null && resolvedMgB != null) {
            return abs(mgA - resolvedMgB) <= maxOf(1e-6, maxOf(mgA, resolvedMgB) * 1e-3)
        }
        val normA = DrugBoxTextParser.normalizeStrengthUnit(unitA)
        val normB = DrugBoxTextParser.normalizeStrengthUnit(unitB)
        return normA.equals(normB, ignoreCase = true) &&
            abs(valA - valB) <= maxOf(1e-6, maxOf(valA, valB) * 1e-3)
    }

    /**
     * 提取与 [anchor] 同源药物家族的单方规格选项列表（按剂量升序去重）。
     */
    fun buildKnownStrengthOptions(
        candidateDetails: List<ClinicalFormulationDetailDto>,
        anchor: ClinicalFormulationDetailDto,
        preferredRelease: ReleaseMechanism?
    ): List<CatalogStrengthOption> {
        val family = filterSameDrugFamily(candidateDetails, anchor, preferredRelease)
        val rawOptions = family.mapNotNull { detail ->
            val strength = extractSingleComponentStrength(detail) ?: return@mapNotNull null
            CatalogStrengthOption(
                formulation = detail.formulation,
                detail = detail,
                strengthValue = strength.first,
                strengthUnit = strength.second,
                mgEquivalent = strength.third
            )
        }
        val deduplicated = ArrayList<CatalogStrengthOption>(rawOptions.size)
        for (opt in rawOptions) {
            val duplicate = deduplicated.any { existing ->
                isStrengthEquivalent(
                    valA = existing.strengthValue,
                    unitA = existing.strengthUnit,
                    valB = opt.strengthValue,
                    unitB = opt.strengthUnit,
                    mgEqB = opt.mgEquivalent
                )
            }
            if (!duplicate) {
                deduplicated += opt
            }
        }
        return deduplicated.sortedBy { it.mgEquivalent ?: it.strengthValue }
    }

    fun reconcile(
        candidateDetails: List<ClinicalFormulationDetailDto>,
        preferredRelease: ReleaseMechanism?,
        ocrStrengthCandidates: List<Pair<Double, String>>,
        preferEn: Boolean
    ): CatalogReconciliationResult {
        val primaryOcr = ocrStrengthCandidates.firstOrNull()
        if (candidateDetails.isEmpty()) {
            return CatalogReconciliationResult(
                resolvedStrengthValue = primaryOcr?.first,
                resolvedStrengthUnit = primaryOcr?.second,
                status = StrengthCheckStatus()
            )
        }

        val distinctDetails = candidateDetails.distinctBy { it.formulation.formulationId }
        val baseLeader = distinctDetails.first()
        val leaderFamily = filterSameDrugFamily(distinctDetails, baseLeader, preferredRelease = null)
        val anchor = preferredRelease?.let { pref ->
            leaderFamily.firstOrNull { it.formulation.releaseMechanism == pref }
        } ?: baseLeader

        val knownStrengthOptions = buildKnownStrengthOptions(
            candidateDetails = distinctDetails,
            anchor = anchor,
            preferredRelease = preferredRelease
        )
        val cleanName = stripStrengthSuffixFromName(
            localizedFormulationName(anchor.formulation, preferEn)
        ).ifBlank { localizedFormulationName(anchor.formulation, preferEn) }

        // 1. 精确/跨单位等价匹配 OCR 候选剂量
        for ((ocrVal, ocrUnit) in ocrStrengthCandidates) {
            val exact = knownStrengthOptions.firstOrNull { opt ->
                isStrengthEquivalent(
                    valA = ocrVal,
                    unitA = ocrUnit,
                    valB = opt.strengthValue,
                    unitB = opt.strengthUnit,
                    mgEqB = opt.mgEquivalent
                )
            }
            if (exact != null) {
                return CatalogReconciliationResult(
                    selectedOption = exact,
                    fallbackFormulation = exact.formulation,
                    fallbackDetail = exact.detail,
                    cleanDrugName = localizedFormulationName(exact.formulation, preferEn),
                    resolvedStrengthValue = exact.strengthValue,
                    resolvedStrengthUnit = exact.strengthUnit,
                    knownStrengthOptions = knownStrengthOptions,
                    status = StrengthCheckStatus(kind = StrengthReconciliationKind.MATCHED)
                )
            }
        }

        // 2. OCR 未识别出剂量
        if (primaryOcr == null) {
            return when {
                knownStrengthOptions.size == 1 -> {
                    val only = knownStrengthOptions.first()
                    CatalogReconciliationResult(
                        selectedOption = only,
                        fallbackFormulation = only.formulation,
                        fallbackDetail = only.detail,
                        cleanDrugName = localizedFormulationName(only.formulation, preferEn),
                        resolvedStrengthValue = only.strengthValue,
                        resolvedStrengthUnit = only.strengthUnit,
                        knownStrengthOptions = knownStrengthOptions,
                        status = StrengthCheckStatus(
                            kind = StrengthReconciliationKind.AUTO_FILLED_SINGLE,
                            suggestedValue = only.strengthValue,
                            suggestedUnit = only.strengthUnit
                        )
                    )
                }
                knownStrengthOptions.size > 1 -> {
                    CatalogReconciliationResult(
                        selectedOption = null,
                        fallbackFormulation = null,
                        fallbackDetail = null,
                        cleanDrugName = cleanName,
                        resolvedStrengthValue = null,
                        resolvedStrengthUnit = null,
                        knownStrengthOptions = knownStrengthOptions,
                        status = StrengthCheckStatus(kind = StrengthReconciliationKind.NEEDS_SELECTION)
                    )
                }
                else -> {
                    CatalogReconciliationResult(
                        selectedOption = null,
                        fallbackFormulation = anchor.formulation,
                        fallbackDetail = anchor,
                        cleanDrugName = cleanName,
                        resolvedStrengthValue = null,
                        resolvedStrengthUnit = null,
                        knownStrengthOptions = emptyList(),
                        status = StrengthCheckStatus()
                    )
                }
            }
        }

        // 3. OCR 有剂量但未精确命中已知单方规格
        if (knownStrengthOptions.isEmpty()) {
            return CatalogReconciliationResult(
                selectedOption = null,
                fallbackFormulation = anchor.formulation,
                fallbackDetail = anchor,
                cleanDrugName = cleanName,
                resolvedStrengthValue = primaryOcr.first,
                resolvedStrengthUnit = primaryOcr.second,
                knownStrengthOptions = emptyList(),
                status = StrengthCheckStatus()
            )
        }

        val decimalDropMatches = knownStrengthOptions.filter { opt ->
            isStrengthEquivalent(
                valA = primaryOcr.first / 10.0,
                unitA = primaryOcr.second,
                valB = opt.strengthValue,
                unitB = opt.strengthUnit,
                mgEqB = opt.mgEquivalent
            ) || isStrengthEquivalent(
                valA = primaryOcr.first / 100.0,
                unitA = primaryOcr.second,
                valB = opt.strengthValue,
                unitB = opt.strengthUnit,
                mgEqB = opt.mgEquivalent
            )
        }
        if (decimalDropMatches.size == 1) {
            val calibrated = decimalDropMatches.first()
            return CatalogReconciliationResult(
                selectedOption = calibrated,
                fallbackFormulation = calibrated.formulation,
                fallbackDetail = calibrated.detail,
                cleanDrugName = localizedFormulationName(calibrated.formulation, preferEn),
                resolvedStrengthValue = calibrated.strengthValue,
                resolvedStrengthUnit = calibrated.strengthUnit,
                knownStrengthOptions = knownStrengthOptions,
                status = StrengthCheckStatus(
                    kind = StrengthReconciliationKind.CALIBRATED_FROM_OCR,
                    ocrValue = primaryOcr.first,
                    ocrUnit = primaryOcr.second,
                    suggestedValue = calibrated.strengthValue,
                    suggestedUnit = calibrated.strengthUnit
                )
            )
        }

        return CatalogReconciliationResult(
            selectedOption = null,
            fallbackFormulation = null,
            fallbackDetail = null,
            cleanDrugName = cleanName,
            resolvedStrengthValue = primaryOcr.first,
            resolvedStrengthUnit = primaryOcr.second,
            knownStrengthOptions = knownStrengthOptions,
            status = StrengthCheckStatus(
                kind = StrengthReconciliationKind.MISMATCH_WITH_CATALOG,
                ocrValue = primaryOcr.first,
                ocrUnit = primaryOcr.second
            )
        )
    }

    /**
     * 用户手动编辑含量或单位时，实时对照已知药典单方规格评估匹配状态。
     */
    fun evaluateManualStrength(
        strengthText: String,
        strengthUnit: String,
        knownStrengthOptions: List<CatalogStrengthOption>
    ): Pair<CatalogStrengthOption?, StrengthCheckStatus> {
        if (knownStrengthOptions.isEmpty()) {
            return null to StrengthCheckStatus()
        }
        val trimmed = strengthText.trim()
        if (trimmed.isEmpty()) {
            return if (knownStrengthOptions.size > 1) {
                null to StrengthCheckStatus(kind = StrengthReconciliationKind.NEEDS_SELECTION)
            } else {
                null to StrengthCheckStatus()
            }
        }
        val parsedValue = trimmed.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?: return null to StrengthCheckStatus()
        val unit = strengthUnit.trim()
        if (unit.isEmpty()) {
            return null to StrengthCheckStatus()
        }

        val matched = knownStrengthOptions.firstOrNull { opt ->
            isStrengthEquivalent(
                valA = parsedValue,
                unitA = unit,
                valB = opt.strengthValue,
                unitB = opt.strengthUnit,
                mgEqB = opt.mgEquivalent
            )
        }
        return if (matched != null) {
            matched to StrengthCheckStatus(kind = StrengthReconciliationKind.MATCHED)
        } else {
            null to StrengthCheckStatus(
                kind = StrengthReconciliationKind.MISMATCH_WITH_CATALOG,
                ocrValue = parsedValue,
                ocrUnit = DrugBoxTextParser.normalizeStrengthUnit(unit)
            )
        }
    }

    private fun filterSameDrugFamily(
        candidateDetails: List<ClinicalFormulationDetailDto>,
        anchor: ClinicalFormulationDetailDto,
        preferredRelease: ReleaseMechanism?
    ): List<ClinicalFormulationDetailDto> {
        val distinct = candidateDetails.distinctBy { it.formulation.formulationId }
        val anchorMoietyIds = anchor.components.map { it.moietyId }.toSet()
        val anchorCleanName = stripStrengthSuffixFromName(anchor.formulation.genericNameZh)
        val sameFamily = distinct.filter { detail ->
            if (anchorMoietyIds.isNotEmpty()) {
                detail.components.map { it.moietyId }.toSet() == anchorMoietyIds
            } else {
                stripStrengthSuffixFromName(detail.formulation.genericNameZh)
                    .equals(anchorCleanName, ignoreCase = true)
            }
        }
        if (sameFamily.isEmpty()) return listOf(anchor)
        return if (preferredRelease != null && sameFamily.any { it.formulation.releaseMechanism == preferredRelease }) {
            sameFamily.filter { it.formulation.releaseMechanism == preferredRelease }
        } else {
            sameFamily
        }
    }
}
