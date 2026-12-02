package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.datapack.RegionProfile
import java.util.Locale

/**
 * 药箱大表单分组键解析器（纯函数，入库、聚合、补药策略共用同一口径）：
 * - 单方临床制剂（!isCompound 且仅 1 个唯一 moietyId）→ `"moiety:<moietyId>"`
 *   例如羟考酮普通片 IR 与缓释片 ER 合并归入同一主条目 `"moiety:oxycodone"`；
 * - 复方临床制剂（isCompound 或含 >=2 个不同 moietyId）：
 *   - 有 >=2 个不重复组分 → `"compound:" + distinctMoietyIds.sorted().joinToString("+")`
 *     例如羟考酮/纳洛酮 = `"compound:naloxone+oxycodone"`，与单方 `"moiety:oxycodone"` 数学级严格隔离；
 *   - 无组分行（如自选中成药/复合包）→ `"form:<formulationId>"`；
 * - 无 formulationId 的自定义手填药盒 → `"legacy:<trimmedLowercaseName>"`。
 */
object MedicineBoxGroupKeyResolver {

    const val PREFIX_MOIETY = "moiety:"
    const val PREFIX_COMPOUND = "compound:"
    const val PREFIX_FORM = "form:"
    const val PREFIX_LEGACY = "legacy:"
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun resolveGroupKey(
        detail: ClinicalFormulationDetailDto?,
        fallbackFormulation: ClinicalFormulationDto? = detail?.formulation,
        fallbackName: String? = null
    ): String {
        val formulation = detail?.formulation ?: fallbackFormulation
        if (formulation != null) {
            return resolveGroupKey(
                formulation = formulation,
                components = detail?.components.orEmpty()
            )
        }
        return buildLegacyGroupKey(fallbackName)
    }

    fun resolveGroupKey(
        formulation: ClinicalFormulationDto,
        components: List<FormulationComponentDto>
    ): String {
        val distinctMoietyIds = components
            .map { it.moietyId.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()

        val isCompoundForm = formulation.isCompound || distinctMoietyIds.size >= 2
        return when {
            !isCompoundForm && distinctMoietyIds.size == 1 -> {
                "$PREFIX_MOIETY${distinctMoietyIds.first()}"
            }
            isCompoundForm && distinctMoietyIds.size >= 2 -> {
                "$PREFIX_COMPOUND${distinctMoietyIds.sorted().joinToString("+")}"
            }
            else -> {
                "$PREFIX_FORM${formulation.formulationId.trim()}"
            }
        }
    }

    fun buildLegacyGroupKey(rawName: String?): String {
        val normalized = rawName
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.replace(WHITESPACE_REGEX, " ")
            .orEmpty()
        return "$PREFIX_LEGACY$normalized"
    }

    fun isCompoundGroup(
        groupKey: String,
        details: List<ClinicalFormulationDetailDto> = emptyList()
    ): Boolean {
        if (groupKey.startsWith(PREFIX_COMPOUND)) return true
        if (groupKey.startsWith(PREFIX_MOIETY)) return false
        return details.any { detail ->
            detail.formulation.isCompound ||
                detail.components.map { it.moietyId.trim().lowercase(Locale.ROOT) }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .size >= 2
        }
    }

    fun resolveGroupDisplayName(
        groupKey: String,
        details: List<ClinicalFormulationDetailDto>,
        fallbackName: String?,
        preferEnglish: Boolean = false
    ): String {
        if (groupKey.startsWith(PREFIX_MOIETY)) {
            val targetMoietyId = groupKey.removePrefix(PREFIX_MOIETY)
            val matchedMoiety = details
                .asSequence()
                .flatMap { it.moieties.asSequence() }
                .firstOrNull { it.moietyId.equals(targetMoietyId, ignoreCase = true) }
            if (matchedMoiety != null) {
                val chosen = if (preferEnglish) {
                    matchedMoiety.canonicalNameEn?.takeIf { it.isNotBlank() } ?: matchedMoiety.canonicalNameZh
                } else {
                    matchedMoiety.canonicalNameZh.takeIf { it.isNotBlank() } ?: matchedMoiety.canonicalNameEn
                }
                if (!chosen.isNullOrBlank()) return chosen.trim()
            }
        }

        val primaryFormulation = details.firstOrNull()?.formulation
        if (primaryFormulation != null) {
            val chosen = if (preferEnglish) {
                primaryFormulation.genericNameEn?.takeIf { it.isNotBlank() } ?: primaryFormulation.genericNameZh
            } else {
                primaryFormulation.genericNameZh.takeIf { it.isNotBlank() } ?: primaryFormulation.genericNameEn
            }
            if (!chosen.isNullOrBlank()) return chosen.trim()
        }

        val fallback = fallbackName?.trim()?.takeIf { it.isNotEmpty() }
        if (fallback != null) return fallback

        return when {
            groupKey.startsWith(PREFIX_LEGACY) -> groupKey.removePrefix(PREFIX_LEGACY)
            groupKey.startsWith(PREFIX_MOIETY) -> groupKey.removePrefix(PREFIX_MOIETY)
            groupKey.startsWith(PREFIX_COMPOUND) -> groupKey.removePrefix(PREFIX_COMPOUND)
            groupKey.startsWith(PREFIX_FORM) -> groupKey.removePrefix(PREFIX_FORM)
            else -> groupKey
        }
    }

    fun isEffectiveCnRegion(
        regionProfile: RegionProfile,
        locale: Locale = Locale.getDefault()
    ): Boolean {
        return when (regionProfile) {
            RegionProfile.CN -> true
            RegionProfile.GLOBAL -> false
            RegionProfile.AUTO -> {
                locale.country.equals("CN", ignoreCase = true) ||
                    locale.language.equals("zh", ignoreCase = true)
            }
        }
    }
}
