package com.isaakhanimann.journal.data.substances.repositories

import androidx.compose.ui.graphics.Color
import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalCatalogSnapshot
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.catalog.InteractionTargetType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.classes.ActiveMetabolite
import com.isaakhanimann.journal.data.substances.classes.Category
import com.isaakhanimann.journal.data.substances.classes.Interactions
import com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics
import com.isaakhanimann.journal.data.substances.classes.ReceptorTarget
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.SubstanceFile
import com.isaakhanimann.journal.data.substances.classes.roa.Bioavailability
import com.isaakhanimann.journal.data.substances.classes.roa.Roa
import com.isaakhanimann.journal.data.substances.classes.roa.RoaDose
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 纯 Kotlin 临床药理目录融合适配器：
 * 将只读分片库 [ClinicalCatalogSnapshot]（含 core-pharma 与已导入扩展分片包）物化为标准 [Substance]，
 * 增量融合进现有 [SubstanceFile]：
 * 1. 完整保留原有 Substances.json 全部物质（含所有精神活性与既有条目），绝不删除或覆盖；
 * 2. 严格执行全局唯一 Substance.name 归一化去重，杜绝 LazyColumn 重复键闪退；
 * 3. 双语文案委托 [UnitAndProfileLocalization]，保持本文件代码零硬编码中文。
 */
object ClinicalCatalogSubstanceAdapter {

    private val json = Json { ignoreUnknownKeys = true }
    private val STRIP_KEY_REGEX = Regex("[\\s\\-_/\uFF08\uFF09()\\[\\]\u3010\u3011,\uFF0C.\u3002'\u2019]+")
    private val PAREN_CONTENT_REGEX = Regex("[\\(\uFF08][^\\)\uFF09]*[\\)\uFF09]")
    private val CJK_REGEX = Regex("[\\u4E00-\\u9FFF]")
    private val TRAILING_PAREN_STRENGTH_REGEX = Regex(
        """\s*[(\uFF08][^)\uFF09]*\d+(?:\.\d+)?\s*(?:mg|g|ug|mcg|\u00b5g|\u03bcg|ml|iu|u|%|\u6beb\u514b|\u514b|\u5fae\u514b|\u6beb\u5347|\u5355\u4f4d|\u5929|\u6cf5|\u5c0f\u65f6)[^)\uFF09]*[)\uFF09]\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_BARE_STRENGTH_REGEX = Regex(
        """\s+\d+(?:\.\d+)?\s*(?:mg|g|ug|mcg|\u00b5g|\u03bcg|ml|iu|u|%)(?:/\d*(?:\.\d+)?\s*(?:ml|h|hr|g))?(?:\s+(?:xl|xr|er|sr|cr|ir|cd|la))?\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_RELEASE_PAREN_REGEX = Regex(
        """\s*[(\uFF08]\s*(?:IR|ER|CR|XR|SR|XL)\s*[)\uFF09]\s*$""",
        RegexOption.IGNORE_CASE
    )

    private enum class ReleaseBucket {
        IR,
        ER_CR,
        DEPOT,
    }

    private val CLINICAL_CATEGORY_COLORS: Map<String, Color> = mapOf(
        "clinical" to Color(0xFF26A69A),
        "cardiovascular" to Color(0xFFE53935),
        "antihypertensive" to Color(0xFFEF5350),
        "anticoagulant" to Color(0xFFC62828),
        "antiplatelet" to Color(0xFFD81B60),
        "lipid-lowering" to Color(0xFFFB8C00),
        "antidiabetic" to Color(0xFF00897B),
        "antibiotic" to Color(0xFF43A047),
        "antiviral" to Color(0xFF2E7D32),
        "antifungal" to Color(0xFF558B2F),
        "analgesic" to Color(0xFFFF7043),
        "anti-inflammatory" to Color(0xFFF4511E),
        "gastrointestinal" to Color(0xFF8D6E63),
        "respiratory" to Color(0xFF039BE5),
        "antihistamine" to Color(0xFF29B6F6),
        "endocrine" to Color(0xFFAB47BC),
        "immunosuppressant" to Color(0xFF5E35B1),
        "anticonvulsant" to Color(0xFF3949AB),
        "antimigraine" to Color(0xFF7E57C2),
        "antiparkinsonian" to Color(0xFF5C6BC0),
        "muscle-relaxant" to Color(0xFF78909C),
        "urologic" to Color(0xFF00ACC1),
        "anesthetic" to Color(0xFF546E7A),
        "vitamin-supplement" to Color(0xFF7CB342),
        "tcm-compound" to Color(0xFF689F38),
        "oncology" to Color(0xFF8E24AA),
        "hematologic" to Color(0xFFD32F2F),
        "dermatologic" to Color(0xFFEC407A),
        "antiparasitic" to Color(0xFF388E3C),
        "ophthalmic-otic" to Color(0xFF0097A7),
    )

    private val CYP_ROLE_KEYS = listOf(
        "substrates",
        "strongInhibitors",
        "moderateInhibitors",
        "weakInhibitors",
        "strongInducers",
        "moderateInducers",
    )

    fun merge(
        baseFile: SubstanceFile,
        snapshot: ClinicalCatalogSnapshot,
        isZh: Boolean,
    ): SubstanceFile {
        if (snapshot.moieties.isEmpty() && snapshot.formulations.isEmpty()) {
            return baseFile
        }

        val existingMatchKeys = HashSet<String>(baseFile.substances.size * 6)
        val existingMatchKeyToBaseIndex = HashMap<String, Int>(baseFile.substances.size * 6)
        val emittedLowerNames = HashSet<String>(baseFile.substances.size * 2)
        val updatedBaseSubstances = baseFile.substances.toMutableList()
        var baseModified = false
        for ((idx, sub) in baseFile.substances.withIndex()) {
            emittedLowerNames.add(sub.name.trim().lowercase(Locale.ROOT))
            registerMatchKeysWithIndex(existingMatchKeys, existingMatchKeyToBaseIndex, sub.name, idx)
            SubstanceLocalizationHelper.getCanonicalEnglishName(sub.name)?.let {
                registerMatchKeysWithIndex(existingMatchKeys, existingMatchKeyToBaseIndex, it, idx)
            }
            for (alias in sub.commonNames) {
                if (isReadableAlias(alias)) {
                    registerMatchKeysWithIndex(existingMatchKeys, existingMatchKeyToBaseIndex, alias, idx)
                }
            }
        }

        val moietiesById = snapshot.moieties.associateBy { it.moietyId }
        val moietiesByLowerId = snapshot.moieties.associateBy { it.moietyId.trim().lowercase(Locale.ROOT) }
        val formulationsById = snapshot.formulations.associateBy { it.formulationId }
        val metabolitesByParent = snapshot.metabolites.groupBy { it.parentMoietyId }
        val componentsByFormulation = snapshot.components.groupBy { it.formulationId }
        val componentsByMoiety = snapshot.components.groupBy { it.moietyId }

        val aliasesByMoiety = HashMap<String, MutableList<String>>()
        val aliasesByFormulation = HashMap<String, MutableList<String>>()
        for (a in snapshot.aliases) {
            val text = a.displayAlias.trim()
            if (!isReadableAlias(text)) continue
            when (a.targetType) {
                "MOIETY" -> aliasesByMoiety.getOrPut(a.targetId) { ArrayList() }.add(text)
                "FORMULATION" -> aliasesByFormulation.getOrPut(a.targetId) { ArrayList() }.add(text)
            }
        }

        val interactionRuleIndex = buildInteractionRuleIndex(snapshot.interactionRules)
        val addedSubstances = ArrayList<Substance>()
        val clinicalNamePairs = ArrayList<Pair<String, String>>(snapshot.moieties.size + snapshot.formulations.size)
        val formulationDisplayZhPairs = ArrayList<Pair<String, String>>()
        val referencedCategoryKeys = LinkedHashSet<String>()

        for (moiety in snapshot.moieties) {
            val moietyAliases = aliasesByMoiety[moiety.moietyId].orEmpty()
            val linkedFormulations = componentsByMoiety[moiety.moietyId]
                .orEmpty()
                .mapNotNull { formulationsById[it.formulationId] }
                .distinctBy { it.formulationId }
                .sortedWith(compareBy<ClinicalFormulationDto> { it.isCompound }.thenBy { it.formulationId })

            val primaryFormulations = linkedFormulations.filter { !it.isCompound }
            val bucketMap = groupFormulationsByReleaseBucket(primaryFormulations)
            val orderedBuckets = listOf(ReleaseBucket.IR, ReleaseBucket.ER_CR, ReleaseBucket.DEPOT)
                .filter { bucketMap[it].orEmpty().isNotEmpty() }
            val primaryBucket = orderedBuckets.firstOrNull()
            val primaryBucketForms = primaryBucket?.let { bucketMap[it].orEmpty() } ?: primaryFormulations
            val primaryRep = primaryBucket?.let { selectRepresentativeFormulationForBucket(primaryBucketForms, it) }
                ?: selectReferenceFormulation(primaryFormulations)

            val matchedBaseIdx = findMatchingBaseIndex(moiety, moietyAliases, existingMatchKeyToBaseIndex)
            if (matchedBaseIdx != null) {
                val baseSub = updatedBaseSubstances[matchedBaseIdx]
                val enrichedBasePk = baseSub.pharmacokinetics?.let { pk ->
                    pk.copy(
                        releaseMechanism = pk.releaseMechanism ?: primaryRep?.releaseMechanism?.name,
                        releaseDurationHours = pk.releaseDurationHours
                            ?: primaryRep?.releaseDurationHours?.takeIf { it > 0.0 },
                    )
                }
                val baseIrGenericZh = if (orderedBuckets.size >= 2 && primaryBucket == ReleaseBucket.IR) {
                    cleanFormulationDisplayName(primaryRep?.genericNameZh, isZh = true)
                } else {
                    null
                }
                val enrichedCommonNames = if (baseIrGenericZh != null &&
                    baseSub.commonNames.none { it.equals(baseIrGenericZh, ignoreCase = true) }
                ) {
                    listOf(baseIrGenericZh) + baseSub.commonNames
                } else {
                    baseSub.commonNames
                }
                val enrichedBase = baseSub.copy(
                    commonNames = enrichedCommonNames,
                    pharmacokinetics = enrichedBasePk,
                    clinicalMoietyId = baseSub.clinicalMoietyId ?: moiety.moietyId,
                    clinicalFormulationId = baseSub.clinicalFormulationId ?: primaryRep?.formulationId,
                    clinicalReleaseMechanism = baseSub.clinicalReleaseMechanism ?: primaryRep?.releaseMechanism?.name,
                )
                if (enrichedBase != baseSub) {
                    updatedBaseSubstances[matchedBaseIdx] = enrichedBase
                    baseModified = true
                }
                if (isZh && baseIrGenericZh != null) {
                    formulationDisplayZhPairs.add(baseSub.name to baseIrGenericZh)
                }

                // 针对已有基础物质（如美托洛尔、阿普唑仑、文拉法辛、喹硫平、哌甲酯等），将其缓释/长效档位拆分为独立物质条目
                if (orderedBuckets.size >= 2) {
                    val classCodes = parseStringArray(moiety.pharmaClassCodesJson)
                    val clinicalCategories = mapClinicalCategories(
                        atcCode = moiety.atcCode,
                        classCodes = classCodes,
                        isTcm = moiety.moietyId.startsWith("moi:tcm_")
                    )
                    val clinicalInteractions = buildInteractionsForMoiety(
                        moiety = moiety,
                        classCodes = classCodes,
                        formulations = primaryFormulations,
                        ruleIndex = interactionRuleIndex,
                        moietiesByLowerId = moietiesByLowerId,
                        isZh = isZh
                    )
                    for (secondaryBucket in orderedBuckets) {
                        if (secondaryBucket == primaryBucket) continue
                        val secForms = bucketMap[secondaryBucket].orEmpty()
                        val derived = buildDerivedReleaseSubstance(
                            moiety = moiety,
                            baseSubstance = enrichedBase,
                            baseDisplayZh = baseIrGenericZh ?: moiety.canonicalNameZh,
                            bucket = secondaryBucket,
                            bucketFormulations = secForms,
                            aliasesByFormulation = aliasesByFormulation,
                            brandsByFormulation = snapshot.brandNamesByFormulationId,
                            componentsByFormulation = componentsByFormulation,
                            moietiesById = moietiesById,
                            metabolites = metabolitesByParent[moiety.moietyId].orEmpty(),
                            classCodes = classCodes,
                            clinicalCategories = clinicalCategories,
                            clinicalInteractions = clinicalInteractions,
                            emittedLowerNames = emittedLowerNames,
                            isZh = isZh,
                        ) ?: continue
                        referencedCategoryKeys.addAll(derived.substance.categories)
                        emittedLowerNames.add(derived.substance.name.lowercase(Locale.ROOT))
                        registerMatchKeys(existingMatchKeys, derived.substance.name)
                        derived.displayZh?.let { zh ->
                            registerMatchKeys(existingMatchKeys, zh)
                            clinicalNamePairs.add(derived.substance.name to zh)
                            if (isZh) {
                                formulationDisplayZhPairs.add(derived.substance.name to zh)
                            }
                        }
                        addedSubstances.add(derived.substance)
                    }
                }
                continue
            }

            val canonicalName = pickUniqueSubstanceName(
                preferredEn = moiety.canonicalNameEn,
                fallbackInn = moiety.innName,
                fallbackZh = moiety.canonicalNameZh,
                emittedLowerNames = emittedLowerNames
            ) ?: continue

            val classCodes = parseStringArray(moiety.pharmaClassCodesJson)
            val categories = mapClinicalCategories(
                atcCode = moiety.atcCode,
                classCodes = classCodes,
                isTcm = moiety.moietyId.startsWith("moi:tcm_")
            )
            referencedCategoryKeys.addAll(categories)

            val primaryDisplayZh = if (orderedBuckets.size >= 2) {
                cleanFormulationDisplayName(primaryRep?.genericNameZh, isZh = true)
            } else {
                null
            }

            val commonNames = buildCommonNamesForMoiety(
                canonicalName = canonicalName,
                moiety = moiety,
                moietyAliases = moietyAliases,
                formulations = primaryBucketForms,
                brandsByFormulation = snapshot.brandNamesByFormulationId,
                extraAliases = listOfNotNull(primaryDisplayZh),
                isZh = isZh
            )

            val pk = buildPharmacokineticsForMoiety(
                moiety = moiety,
                formulations = primaryBucketForms,
                metabolites = metabolitesByParent[moiety.moietyId].orEmpty(),
                brands = primaryBucketForms.flatMap { snapshot.brandNamesByFormulationId[it.formulationId].orEmpty() },
                isZh = isZh,
                preferredPrimary = primaryRep,
            )

            val roas = buildRoasFromFormulations(
                formulations = primaryBucketForms,
                componentsByFormulation = componentsByFormulation,
                targetMoietyId = moiety.moietyId,
                fallbackDurationPk = if (primaryBucket == ReleaseBucket.ER_CR || primaryBucket == ReleaseBucket.DEPOT) pk else null
            )

            val interactions = buildInteractionsForMoiety(
                moiety = moiety,
                classCodes = classCodes,
                formulations = primaryFormulations,
                ruleIndex = interactionRuleIndex,
                moietiesByLowerId = moietiesByLowerId,
                isZh = isZh
            )

            val sub = Substance(
                name = canonicalName,
                commonNames = commonNames,
                url = "",
                isApproved = true,
                tolerance = null,
                crossTolerances = emptyList(),
                addictionPotential = null,
                toxicities = emptyList(),
                categories = categories,
                summary = buildMoietySummary(moiety, classCodes, primaryBucketForms, isZh),
                effectsSummary = null,
                dosageRemark = buildDosageRemark(primaryBucketForms, componentsByFormulation, moietiesById, isZh),
                generalRisks = buildMoietyRisks(moiety, primaryBucketForms, isZh),
                longtermRisks = null,
                saferUse = emptyList(),
                interactions = interactions,
                roas = roas,
                pharmacokinetics = pk,
                clinicalMoietyId = moiety.moietyId,
                clinicalFormulationId = primaryRep?.formulationId,
                clinicalReleaseMechanism = primaryRep?.releaseMechanism?.name,
            )

            emittedLowerNames.add(canonicalName.lowercase(Locale.ROOT))
            registerMatchKeys(existingMatchKeys, canonicalName)
            registerMatchKeys(existingMatchKeys, moiety.canonicalNameZh)
            clinicalNamePairs.add(canonicalName to moiety.canonicalNameZh)
            moiety.canonicalNameEn?.takeIf { it.isNotBlank() }?.let {
                clinicalNamePairs.add(it to moiety.canonicalNameZh)
            }
            if (isZh && primaryDisplayZh != null) {
                formulationDisplayZhPairs.add(canonicalName to primaryDisplayZh)
            }
            addedSubstances.add(sub)

            if (orderedBuckets.size >= 2) {
                for (secondaryBucket in orderedBuckets) {
                    if (secondaryBucket == primaryBucket) continue
                    val secForms = bucketMap[secondaryBucket].orEmpty()
                    val derived = buildDerivedReleaseSubstance(
                        moiety = moiety,
                        baseSubstance = sub,
                        baseDisplayZh = primaryDisplayZh ?: moiety.canonicalNameZh,
                        bucket = secondaryBucket,
                        bucketFormulations = secForms,
                        aliasesByFormulation = aliasesByFormulation,
                        brandsByFormulation = snapshot.brandNamesByFormulationId,
                        componentsByFormulation = componentsByFormulation,
                        moietiesById = moietiesById,
                        metabolites = metabolitesByParent[moiety.moietyId].orEmpty(),
                        classCodes = classCodes,
                        clinicalCategories = categories,
                        clinicalInteractions = interactions,
                        emittedLowerNames = emittedLowerNames,
                        isZh = isZh,
                    ) ?: continue
                    referencedCategoryKeys.addAll(derived.substance.categories)
                    emittedLowerNames.add(derived.substance.name.lowercase(Locale.ROOT))
                    registerMatchKeys(existingMatchKeys, derived.substance.name)
                    derived.displayZh?.let { zh ->
                        registerMatchKeys(existingMatchKeys, zh)
                        clinicalNamePairs.add(derived.substance.name to zh)
                        if (isZh) {
                            formulationDisplayZhPairs.add(derived.substance.name to zh)
                        }
                    }
                    addedSubstances.add(derived.substance)
                }
            }
        }

        val compoundGroups = snapshot.formulations
            .filter { it.isCompound || it.formulationId.startsWith("frm:tcm_") }
            .groupBy { compoundGroupKey(it) }

        for ((_, rawGroupFormulations) in compoundGroups) {
            val sortedGroup = rawGroupFormulations.sortedBy { it.formulationId }
            val primary = selectReferenceFormulation(sortedGroup) ?: sortedGroup.first()
            val groupFormulations = listOf(primary) + sortedGroup.filterNot { it.formulationId == primary.formulationId }
            val formAliases = groupFormulations.flatMap { aliasesByFormulation[it.formulationId].orEmpty() }
            val candidateKeys = listOfNotNull(
                primary.genericNameEn,
                primary.genericNameZh,
                *formAliases.toTypedArray()
            )
            if (candidateKeys.any { normalizeMatchKey(it) in existingMatchKeys }) {
                continue
            }

            val canonicalName = pickUniqueSubstanceName(
                preferredEn = primary.genericNameEn,
                fallbackInn = null,
                fallbackZh = primary.genericNameZh,
                emittedLowerNames = emittedLowerNames
            ) ?: continue

            val isTcm = primary.formulationId.startsWith("frm:tcm_")
            val compMoieties = groupFormulations
                .flatMap { componentsByFormulation[it.formulationId].orEmpty() }
                .mapNotNull { moietiesById[it.moietyId] }
                .distinctBy { it.moietyId }
            val allClassCodes = compMoieties.flatMap { parseStringArray(it.pharmaClassCodesJson) }.distinct()
            val primaryAtc = compMoieties.firstNotNullOfOrNull { it.atcCode }

            val categories = mapClinicalCategories(
                atcCode = primaryAtc,
                classCodes = allClassCodes,
                isTcm = isTcm
            )
            referencedCategoryKeys.addAll(categories)

            val commonNames = buildCommonNamesForCompound(
                canonicalName = canonicalName,
                formulations = groupFormulations,
                formAliases = formAliases,
                brandsByFormulation = snapshot.brandNamesByFormulationId,
                isZh = isZh
            )

            val roas = buildRoasFromFormulations(
                formulations = groupFormulations,
                componentsByFormulation = componentsByFormulation,
                targetMoietyId = null
            )

            val interactions = buildInteractionsForCompound(
                compMoieties = compMoieties,
                formulations = groupFormulations,
                ruleIndex = interactionRuleIndex,
                moietiesByLowerId = moietiesByLowerId,
                isZh = isZh
            )

            val pk = buildPharmacokineticsForCompound(
                primary = primary,
                compMoieties = compMoieties,
                metabolitesByParent = metabolitesByParent,
                brands = groupFormulations.flatMap { snapshot.brandNamesByFormulationId[it.formulationId].orEmpty() },
                isZh = isZh
            )

            val sub = Substance(
                name = canonicalName,
                commonNames = commonNames,
                url = "",
                isApproved = true,
                tolerance = null,
                crossTolerances = emptyList(),
                addictionPotential = null,
                toxicities = emptyList(),
                categories = categories,
                summary = buildCompoundSummary(primary, compMoieties, isTcm, isZh),
                effectsSummary = null,
                dosageRemark = buildDosageRemark(groupFormulations, componentsByFormulation, moietiesById, isZh),
                generalRisks = buildCompoundRisks(groupFormulations, compMoieties, isZh),
                longtermRisks = null,
                saferUse = emptyList(),
                interactions = interactions,
                roas = roas,
                pharmacokinetics = pk,
                clinicalFormulationId = primary.formulationId,
                clinicalReleaseMechanism = primary.releaseMechanism.name,
            )

            emittedLowerNames.add(canonicalName.lowercase(Locale.ROOT))
            registerMatchKeys(existingMatchKeys, canonicalName)
            registerMatchKeys(existingMatchKeys, primary.genericNameZh)
            clinicalNamePairs.add(canonicalName to primary.genericNameZh)
            primary.genericNameEn?.takeIf { it.isNotBlank() }?.let {
                clinicalNamePairs.add(it to primary.genericNameZh)
            }
            addedSubstances.add(sub)
        }

        if (clinicalNamePairs.isNotEmpty()) {
            SubstanceLocalizationHelper.registerClinicalNames(clinicalNamePairs)
        }
        if (isZh && formulationDisplayZhPairs.isNotEmpty()) {
            SubstanceLocalizationHelper.registerFormulationDisplayNames(zhPairs = formulationDisplayZhPairs)
        }

        if (addedSubstances.isEmpty() && !baseModified) {
            return baseFile
        }

        val mergedCategories = ArrayList<Category>(baseFile.categories.size + CLINICAL_CATEGORY_COLORS.size)
        mergedCategories.addAll(baseFile.categories)
        val existingCatKeys = baseFile.categories
            .mapTo(HashSet()) { SubstanceFile.normalizeCategoryKey(it.name) }

        for (catKey in referencedCategoryKeys) {
            val norm = SubstanceFile.normalizeCategoryKey(catKey)
            if (norm in existingCatKeys) continue
            mergedCategories.add(
                Category(
                    name = catKey,
                    description = UnitAndProfileLocalization.clinicalCategoryDescription(catKey, isZh),
                    url = null,
                    color = CLINICAL_CATEGORY_COLORS[catKey] ?: Color(0xFF26A69A)
                )
            )
            existingCatKeys.add(norm)
        }

        return SubstanceFile(
            categories = mergedCategories,
            substances = updatedBaseSubstances + addedSubstances
        )
    }

    private data class DerivedSubstanceResult(
        val substance: Substance,
        val displayZh: String?,
    )

    private fun resolveReleaseBucket(formulation: ClinicalFormulationDto): ReleaseBucket {
        if (formulation.releaseMechanism == ReleaseMechanism.DEPOT ||
            formulation.pkRole == ClinicalPkRole.DEPOT_FLIP_FLOP
        ) {
            return ReleaseBucket.DEPOT
        }
        if (formulation.releaseMechanism == ReleaseMechanism.ER ||
            formulation.releaseMechanism == ReleaseMechanism.CR ||
            formulation.pkRole == ClinicalPkRole.EXTENDED_RELEASE
        ) {
            return ReleaseBucket.ER_CR
        }
        return ReleaseBucket.IR
    }

    private fun groupFormulationsByReleaseBucket(
        formulations: List<ClinicalFormulationDto>
    ): Map<ReleaseBucket, List<ClinicalFormulationDto>> {
        if (formulations.isEmpty()) return emptyMap()
        val grouped = LinkedHashMap<ReleaseBucket, MutableList<ClinicalFormulationDto>>()
        for (f in formulations) {
            grouped.getOrPut(resolveReleaseBucket(f)) { ArrayList() }.add(f)
        }
        return grouped
    }

    private fun selectRepresentativeFormulationForBucket(
        formulations: List<ClinicalFormulationDto>,
        bucket: ReleaseBucket,
    ): ClinicalFormulationDto? {
        if (formulations.size <= 1) return formulations.firstOrNull()
        return formulations.minWithOrNull(
            compareBy<ClinicalFormulationDto>(
                { if (mapClinicalRoute(it.route) != null) 0 else 1 },
                {
                    val upperRoute = it.route.trim().uppercase(Locale.ROOT)
                    when (bucket) {
                        ReleaseBucket.DEPOT -> if (upperRoute == "INTRAMUSCULAR" || upperRoute == "SUBCUTANEOUS") 0 else 1
                        ReleaseBucket.IR, ReleaseBucket.ER_CR -> if (upperRoute == "ORAL") 0 else 1
                    }
                },
                { if (UnitAndProfileLocalization.isPlaceholderGenericName(it.genericNameZh)) 1 else 0 },
                {
                    val formLower = it.dosageForm.trim().lowercase(Locale.ROOT)
                    val fidLower = it.formulationId.lowercase(Locale.ROOT)
                    when {
                        bucket == ReleaseBucket.DEPOT && (fidLower.contains(":injection:") || fidLower.contains(":implant:")) -> 0
                        bucket != ReleaseBucket.DEPOT && (fidLower.contains(":tablet:") || fidLower.contains(":capsule:")) -> 0
                        formLower.contains("tablet") || formLower.contains("capsule") -> 0
                        else -> 1
                    }
                },
                { if (bucket == ReleaseBucket.ER_CR && it.releaseDurationHours > 0.0) 0 else 1 },
                { if (it.halfLifeHours != null && it.tmaxHours != null) 0 else 1 },
                { if (it.halfLifeHours != null || it.tmaxHours != null) 0 else 1 },
                { -(cleanFormulationDisplayName(it.genericNameZh, isZh = true)?.length ?: 0) },
                { it.formulationId }
            )
        )
    }

    private fun cleanFormulationDisplayName(raw: String?, isZh: Boolean): String? {
        var cleaned = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (UnitAndProfileLocalization.isPlaceholderGenericName(cleaned)) return null
        if (!isZh && CJK_REGEX.containsMatchIn(cleaned)) return null
        repeat(3) {
            val prev = cleaned
            cleaned = TRAILING_PAREN_STRENGTH_REGEX.replace(cleaned, "").trim()
            cleaned = TRAILING_RELEASE_PAREN_REGEX.replace(cleaned, "").trim()
            cleaned = TRAILING_BARE_STRENGTH_REGEX.replace(cleaned, "").trim()
            if (cleaned == prev) return@repeat
        }
        if (cleaned.isEmpty() || UnitAndProfileLocalization.isPlaceholderGenericName(cleaned)) return null
        if (!isZh && cleaned.first().isLowerCase()) {
            cleaned = cleaned.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) }
        }
        return cleaned
    }

    private fun buildDerivedReleaseSubstance(
        moiety: ActiveMoietyDto,
        baseSubstance: Substance,
        baseDisplayZh: String,
        bucket: ReleaseBucket,
        bucketFormulations: List<ClinicalFormulationDto>,
        aliasesByFormulation: Map<String, List<String>>,
        brandsByFormulation: Map<String, List<String>>,
        componentsByFormulation: Map<String, List<FormulationComponentDto>>,
        moietiesById: Map<String, ActiveMoietyDto>,
        metabolites: List<ActiveMetaboliteDto>,
        classCodes: List<String>,
        clinicalCategories: List<String>,
        clinicalInteractions: Interactions?,
        emittedLowerNames: Set<String>,
        isZh: Boolean,
    ): DerivedSubstanceResult? {
        val rep = selectRepresentativeFormulationForBucket(bucketFormulations, bucket) ?: return null
        val bucketTagEn = UnitAndProfileLocalization.localizeReleaseBucketTag(bucket.name, isZh = false)
        val bucketTagZh = UnitAndProfileLocalization.localizeReleaseBucketTag(bucket.name, isZh = true)

        val rawEn = cleanFormulationDisplayName(rep.genericNameEn, isZh = false)
        val rawZh = cleanFormulationDisplayName(rep.genericNameZh, isZh = true)
            ?: "${moiety.canonicalNameZh} ($bucketTagZh)"

        val finalDisplayZh = if (rawZh.equals(baseDisplayZh, ignoreCase = true) ||
            rawZh.equals(moiety.canonicalNameZh, ignoreCase = true)
        ) {
            "$rawZh ($bucketTagZh)"
        } else {
            rawZh
        }

        val preferredEnCandidates = listOfNotNull(
            rawEn?.takeUnless { it.equals(baseSubstance.name, ignoreCase = true) },
            "${baseSubstance.name} ($bucketTagEn)",
            rawEn?.let { "$it ($bucketTagEn)" },
            moiety.canonicalNameEn?.takeIf { it.isNotBlank() && !CJK_REGEX.containsMatchIn(it) }
                ?.let { "$it ($bucketTagEn)" },
        )
        val canonicalName = preferredEnCandidates.firstOrNull {
            it.lowercase(Locale.ROOT) !in emittedLowerNames
        } ?: if (isZh && finalDisplayZh.lowercase(Locale.ROOT) !in emittedLowerNames) {
            finalDisplayZh
        } else {
            return null
        }

        val derivedPk = buildDerivedPharmacokinetics(
            moiety = moiety,
            basePk = baseSubstance.pharmacokinetics,
            bucket = bucket,
            rep = rep,
            bucketFormulations = bucketFormulations,
            metabolites = metabolites,
            brands = bucketFormulations.flatMap { brandsByFormulation[it.formulationId].orEmpty() },
            isZh = isZh,
        )

        val clinicalRoas = buildRoasFromFormulations(
            formulations = bucketFormulations,
            componentsByFormulation = componentsByFormulation,
            targetMoietyId = moiety.moietyId,
            fallbackDurationPk = derivedPk,
        )
        val mergedRoas = if (clinicalRoas.isNotEmpty()) {
            clinicalRoas.map { roa ->
                val baseRoa = baseSubstance.getRoa(roa.route)
                val mergedDose = if (baseRoa?.roaDose != null &&
                    roa.roaDose?.commonMin == null &&
                    (roa.roaDose?.units == null || roa.roaDose.units.equals(baseRoa.roaDose.units, ignoreCase = true))
                ) {
                    baseRoa.roaDose
                } else {
                    roa.roaDose
                }
                roa.copy(
                    roaDose = mergedDose,
                    roaDuration = roa.roaDuration ?: derivedPk?.toFallbackRoaDuration(roa.route)
                )
            }
        } else {
            baseSubstance.roas.map { baseRoa ->
                baseRoa.copy(roaDuration = derivedPk?.toFallbackRoaDuration(baseRoa.route) ?: baseRoa.roaDuration)
            }
        }

        val formAliases = bucketFormulations.flatMap { aliasesByFormulation[it.formulationId].orEmpty() }
        val orderedAliases = LinkedHashSet<String>()
        val canonicalLower = canonicalName.lowercase(Locale.ROOT)
        fun addAlias(raw: String?) {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty() || t.lowercase(Locale.ROOT) == canonicalLower) return
            if (!isZh && CJK_REGEX.containsMatchIn(t)) return
            if (!isReadableAlias(t)) return
            orderedAliases.add(t)
        }
        if (isZh) {
            addAlias(finalDisplayZh)
            addAlias(moiety.canonicalNameZh)
        }
        addAlias(rawEn)
        addAlias(moiety.canonicalNameEn)
        addAlias(moiety.innName)
        for (a in formAliases) addAlias(a)
        for (f in bucketFormulations) {
            for (brand in brandsByFormulation[f.formulationId].orEmpty()) {
                addAlias(brand)
            }
        }

        val mergedCategories = (baseSubstance.categories + clinicalCategories).distinct()
        val derivedSummary = buildMoietySummary(moiety, classCodes, bucketFormulations, isZh)
        val derivedDosageRemark = buildDosageRemark(bucketFormulations, componentsByFormulation, moietiesById, isZh)
            ?: baseSubstance.dosageRemark
        val derivedRisks = buildMoietyRisks(moiety, bucketFormulations, isZh) ?: baseSubstance.generalRisks

        val sub = Substance(
            name = canonicalName,
            commonNames = orderedAliases.take(18),
            url = baseSubstance.url,
            isApproved = true,
            tolerance = baseSubstance.tolerance,
            crossTolerances = baseSubstance.crossTolerances,
            addictionPotential = baseSubstance.addictionPotential,
            toxicities = baseSubstance.toxicities,
            categories = mergedCategories,
            summary = derivedSummary,
            effectsSummary = baseSubstance.effectsSummary,
            dosageRemark = derivedDosageRemark,
            generalRisks = derivedRisks,
            longtermRisks = baseSubstance.longtermRisks,
            saferUse = baseSubstance.saferUse,
            interactions = baseSubstance.interactions ?: clinicalInteractions,
            roas = mergedRoas,
            pharmacokinetics = derivedPk,
            clinicalMoietyId = moiety.moietyId,
            clinicalFormulationId = rep.formulationId,
            clinicalReleaseMechanism = rep.releaseMechanism.name,
        )
        return DerivedSubstanceResult(
            substance = sub,
            displayZh = finalDisplayZh,
        )
    }

    private fun buildDerivedPharmacokinetics(
        moiety: ActiveMoietyDto,
        basePk: Pharmacokinetics?,
        bucket: ReleaseBucket,
        rep: ClinicalFormulationDto,
        bucketFormulations: List<ClinicalFormulationDto>,
        metabolites: List<ActiveMetaboliteDto>,
        brands: List<String>,
        isZh: Boolean,
    ): Pharmacokinetics? {
        val clinicalPk = buildPharmacokineticsForMoiety(
            moiety = moiety,
            formulations = bucketFormulations,
            metabolites = metabolites,
            brands = brands,
            isZh = isZh,
            preferredPrimary = rep,
        )
        val hl = rep.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
            ?: clinicalPk?.halfLifeHours
            ?: basePk?.halfLifeHours
            ?: moiety.referenceHalfLifeHours
        val tMax = rep.tmaxHours?.takeIf { it > 0.0 && it.isFinite() }
            ?: clinicalPk?.tMaxHours
            ?: when (bucket) {
                ReleaseBucket.ER_CR -> rep.releaseDurationHours.takeIf { it > 0.0 }?.let { (it * 0.35).coerceIn(3.5, 12.0) } ?: 6.0
                ReleaseBucket.DEPOT -> hl?.let { (it * 0.25).coerceIn(12.0, 240.0) } ?: 72.0
                ReleaseBucket.IR -> basePk?.tMaxHours
            }
        val relDur = rep.releaseDurationHours.takeIf { it > 0.0 && it.isFinite() }
            ?: bucketFormulations.firstNotNullOfOrNull { it.releaseDurationHours.takeIf { d -> d > 0.0 && d.isFinite() } }
        val resolvedPkRole = when (bucket) {
            ReleaseBucket.DEPOT -> ClinicalPkRole.DEPOT_FLIP_FLOP.name
            ReleaseBucket.ER_CR -> ClinicalPkRole.EXTENDED_RELEASE.name
            ReleaseBucket.IR -> rep.pkRole.name
        }
        val bioText = rep.bioavailabilityFraction?.takeIf { it > 0.0 && it <= 1.0 }
            ?.let { "${(it * 100.0).roundToInt()}%" }
            ?: clinicalPk?.bioavailability
            ?: basePk?.bioavailability
        val baseWashout = moiety.defaultWashoutHours?.takeIf { it > 0.0 } ?: basePk?.washoutHours
        val resolvedWashout = when (bucket) {
            ReleaseBucket.DEPOT -> maxOf(baseWashout ?: 0.0, (hl ?: 0.0) * 5.0).takeIf { it > 0.0 }
            ReleaseBucket.ER_CR -> maxOf(baseWashout ?: 0.0, (relDur ?: 0.0) + (hl ?: 0.0) * 5.0).takeIf { it > 0.0 }
            ReleaseBucket.IR -> baseWashout
        }
        val activeMets = basePk?.activeMetabolites?.takeIf { it.isNotEmpty() }
            ?: clinicalPk?.activeMetabolites.orEmpty()
        val cypEnzymes = basePk?.cypEnzymes?.takeIf { it.isNotEmpty() }
            ?: clinicalPk?.cypEnzymes.orEmpty()
        val receptors = basePk?.receptorTargets?.takeIf { it.isNotEmpty() }
            ?: clinicalPk?.receptorTargets.orEmpty()
        val cleanBrands = brands.distinct()
            .filter { isZh || !CJK_REGEX.containsMatchIn(it) }
            .take(5)
            .joinToString(UnitAndProfileLocalization.clinicalListSeparator(isZh))
            .takeIf { it.isNotBlank() }
            ?: clinicalPk?.brandName
            ?: basePk?.brandName

        if (hl == null && tMax == null && relDur == null && cypEnzymes.isEmpty() && activeMets.isEmpty()) {
            return clinicalPk ?: basePk
        }

        return Pharmacokinetics(
            halfLife = hl?.let { formatHours(it, isZh) } ?: basePk?.halfLife,
            halfLifeHours = hl,
            tMax = tMax?.let { formatHours(it, isZh) },
            tMaxHours = tMax,
            bioavailability = bioText,
            cypEnzymes = cypEnzymes,
            clearance = basePk?.clearance,
            brandName = cleanBrands,
            indications = basePk?.indications.orEmpty(),
            contraindications = basePk?.contraindications?.takeIf { it.isNotEmpty() }
                ?: clinicalPk?.contraindications.orEmpty(),
            pkRole = resolvedPkRole,
            effectiveHalfLifeHours = hl?.let { h ->
                maxOf(h, activeMets.mapNotNull { it.halfLifeHours }.maxOrNull() ?: 0.0)
            },
            washoutHours = resolvedWashout,
            washoutNote = basePk?.washoutNote,
            mechanismSummary = basePk?.mechanismSummary,
            activeMetabolites = activeMets,
            receptorTargets = receptors,
            releaseMechanism = rep.releaseMechanism.name,
            releaseDurationHours = relDur,
        )
    }

    private fun registerMatchKeysWithIndex(
        targetSet: MutableSet<String>,
        targetIndex: MutableMap<String, Int>,
        raw: String?,
        index: Int,
    ) {
        val text = raw?.trim() ?: return
        if (text.isEmpty()) return
        val full = normalizeMatchKey(text)
        if (full.isNotEmpty()) {
            targetSet.add(full)
            targetIndex.putIfAbsent(full, index)
        }
        val stripped = normalizeMatchKey(PAREN_CONTENT_REGEX.replace(text, ""))
        if (stripped.isNotEmpty()) {
            targetSet.add(stripped)
            targetIndex.putIfAbsent(stripped, index)
        }
    }

    private fun findMatchingBaseIndex(
        moiety: ActiveMoietyDto,
        aliases: List<String>,
        existingMatchKeyToBaseIndex: Map<String, Int>,
    ): Int? {
        val candidates = ArrayList<String>(aliases.size + 4)
        moiety.canonicalNameEn?.let { candidates.add(it) }
        moiety.innName?.let { candidates.add(it) }
        candidates.add(moiety.canonicalNameZh)
        val slug = moiety.moietyId.removePrefix("moi:")
        if (slug.isNotBlank()) {
            candidates.add(slug)
            candidates.add(slug.replace('_', ' '))
        }
        candidates.addAll(aliases)
        for (c in candidates) {
            val k = normalizeMatchKey(c)
            if (k.isNotEmpty()) {
                existingMatchKeyToBaseIndex[k]?.let { return it }
            }
            SubstanceLocalizationHelper.getCanonicalEnglishName(c)?.let { canonical ->
                val ck = normalizeMatchKey(canonical)
                if (ck.isNotEmpty()) {
                    existingMatchKeyToBaseIndex[ck]?.let { return it }
                }
            }
        }
        return null
    }

    private fun pickUniqueSubstanceName(
        preferredEn: String?,
        fallbackInn: String?,
        fallbackZh: String,
        emittedLowerNames: Set<String>
    ): String? {
        val raw = preferredEn?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackInn?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackZh.trim().takeIf { it.isNotEmpty() }
            ?: return null
        if (raw.lowercase(Locale.ROOT) !in emittedLowerNames) {
            return raw
        }
        return fallbackInn?.trim()?.takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in emittedLowerNames }
            ?: fallbackZh.trim().takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in emittedLowerNames }
    }

    private fun compoundGroupKey(formulation: ClinicalFormulationDto): String {
        val parts = formulation.formulationId.split(':')
        if (parts.size >= 2) {
            return "${parts[0]}:${parts[1]}"
        }
        return formulation.formulationId
    }

    private fun buildCommonNamesForMoiety(
        canonicalName: String,
        moiety: ActiveMoietyDto,
        moietyAliases: List<String>,
        formulations: List<ClinicalFormulationDto>,
        brandsByFormulation: Map<String, List<String>>,
        extraAliases: List<String> = emptyList(),
        isZh: Boolean,
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val canonicalLower = canonicalName.lowercase(Locale.ROOT)
        fun addClean(raw: String?) {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed.lowercase(Locale.ROOT) == canonicalLower) return
            if (!isZh && CJK_REGEX.containsMatchIn(trimmed)) return
            if (!isReadableAlias(trimmed)) return
            ordered.add(trimmed)
        }
        for (e in extraAliases) addClean(e)
        addClean(moiety.canonicalNameZh)
        addClean(moiety.canonicalNameEn)
        addClean(moiety.innName)
        for (a in moietyAliases) addClean(a)
        for (f in formulations) {
            for (brand in brandsByFormulation[f.formulationId].orEmpty()) {
                if (isZh || !CJK_REGEX.containsMatchIn(brand)) {
                    addClean(brand)
                }
            }
        }
        return ordered.take(18)
    }

    private fun buildCommonNamesForCompound(
        canonicalName: String,
        formulations: List<ClinicalFormulationDto>,
        formAliases: List<String>,
        brandsByFormulation: Map<String, List<String>>,
        isZh: Boolean,
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val canonicalLower = canonicalName.lowercase(Locale.ROOT)
        fun addClean(raw: String?) {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed.lowercase(Locale.ROOT) == canonicalLower) return
            if (!isReadableAlias(trimmed)) return
            ordered.add(trimmed)
        }
        for (f in formulations) {
            addClean(f.genericNameZh)
            addClean(f.genericNameEn)
        }
        for (a in formAliases) addClean(a)
        for (f in formulations) {
            for (brand in brandsByFormulation[f.formulationId].orEmpty()) {
                if (isZh || !CJK_REGEX.containsMatchIn(brand)) {
                    addClean(brand)
                }
            }
        }
        return ordered.take(18)
    }

    private fun buildRoasFromFormulations(
        formulations: List<ClinicalFormulationDto>,
        componentsByFormulation: Map<String, List<FormulationComponentDto>>,
        targetMoietyId: String?,
        fallbackDurationPk: Pharmacokinetics? = null,
    ): List<Roa> {
        if (formulations.isEmpty()) {
            return emptyList()
        }
        val grouped = LinkedHashMap<AdministrationRoute, MutableList<ClinicalFormulationDto>>()
        for (f in formulations) {
            val mappedRoute = mapClinicalRoute(f.route) ?: continue
            grouped.getOrPut(mappedRoute) { ArrayList() }.add(f)
        }
        if (grouped.isEmpty()) {
            return emptyList()
        }
        return grouped.map { (route, routeFormulations) ->
            val preferredUnit = resolvePreferredUnit(routeFormulations, componentsByFormulation, targetMoietyId)
            val bioValues = routeFormulations.mapNotNull { it.bioavailabilityFraction }
                .filter { it.isFinite() && it > 0.0 && it <= 1.0 }
                .map { (it * 100.0).coerceIn(1.0, 100.0) }
            val bio = if (bioValues.isNotEmpty()) {
                Bioavailability(min = bioValues.min(), max = bioValues.max())
            } else {
                null
            }
            Roa(
                route = route,
                roaDose = RoaDose(
                    units = preferredUnit,
                    lightMin = null,
                    commonMin = null,
                    strongMin = null,
                    heavyMin = null
                ),
                roaDuration = fallbackDurationPk?.toFallbackRoaDuration(route),
                bioavailability = bio
            )
        }
    }

    private fun resolvePreferredUnit(
        formulations: List<ClinicalFormulationDto>,
        componentsByFormulation: Map<String, List<FormulationComponentDto>>,
        targetMoietyId: String?
    ): String {
        for (f in formulations) {
            val comps = componentsByFormulation[f.formulationId].orEmpty()
            val targetComp = if (targetMoietyId != null) {
                comps.firstOrNull { it.moietyId == targetMoietyId } ?: comps.firstOrNull()
            } else {
                comps.firstOrNull()
            }
            val rawUnit = targetComp?.strengthUnit?.trim()?.takeIf { it.isNotEmpty() }
            if (rawUnit != null) {
                return when (rawUnit.lowercase(Locale.ROOT)) {
                    "ug", "mcg", "\u03bcg", "\u00b5g" -> "\u00b5g"
                    "mg" -> "mg"
                    "g" -> "g"
                    "ml" -> "mL"
                    "u/ml", "iu/ml", "u", "iu" -> "U"
                    else -> rawUnit
                }
            }
        }
        return "mg"
    }

    private fun mapClinicalRoute(rawRoute: String): AdministrationRoute? {
        return when (rawRoute.trim().uppercase(Locale.ROOT)) {
            "ORAL" -> AdministrationRoute.ORAL
            "SUBLINGUAL" -> AdministrationRoute.SUBLINGUAL
            "BUCCAL" -> AdministrationRoute.BUCCAL
            "NASAL", "INSUFFLATED" -> AdministrationRoute.INSUFFLATED
            "RECTAL" -> AdministrationRoute.RECTAL
            "TRANSDERMAL" -> AdministrationRoute.TRANSDERMAL
            "SUBCUTANEOUS" -> AdministrationRoute.SUBCUTANEOUS
            "INTRAMUSCULAR" -> AdministrationRoute.INTRAMUSCULAR
            "INTRAVENOUS" -> AdministrationRoute.INTRAVENOUS
            "INHALATION", "INHALED" -> AdministrationRoute.INHALED
            "SMOKED" -> AdministrationRoute.SMOKED
            // 局部外用 (TOPICAL)、眼用 (OPHTHALMIC) 及未识别途径不可强行归入透皮或口服系统药代模型
            else -> null
        }
    }

    private fun mapClinicalCategories(
        atcCode: String?,
        classCodes: List<String>,
        isTcm: Boolean
    ): List<String> {
        val cats = LinkedHashSet<String>()
        if (isTcm) {
            cats.add("tcm-compound")
        }
        val upperClasses = classCodes.map { it.trim().uppercase(Locale.ROOT) }.toSet()

        fun hasAny(vararg tokens: String): Boolean =
            upperClasses.any { cls -> tokens.any { tok -> cls.contains(tok) } }

        if (hasAny("ANTIBIOTIC", "PENICILLIN", "CEPHALOSPORIN", "MACROLIDE", "FLUOROQUINOLONE", "TETRACYCLINE", "CARBAPENEM", "LINCOSAMIDE", "NITROIMIDAZOLE", "SULFONAMIDE", "ANTIBACTERIAL")) {
            cats.add("antibiotic")
        }
        if (hasAny("ANTIVIRAL", "HIV_", "NUCLEOSIDE_ANALOGUE")) cats.add("antiviral")
        if (hasAny("ANTIFUNGAL", "AZOLE_ANTIFUNGAL")) cats.add("antifungal")
        if (hasAny("ANTIPARASITIC", "ANTIMALARIAL", "ANTHELMINTIC", "ANTIPROTOZOAL")) cats.add("antiparasitic")
        if (hasAny("ANTICOAGULANT", "DOAC", "FACTOR_XA", "VITAMIN_K_ANTAGONIST", "THROMBIN", "HEPARIN", "LMWH")) cats.add("anticoagulant")
        if (hasAny("ANTIPLATELET", "P2Y12")) cats.add("antiplatelet")
        if (hasAny("THROMBOLYTIC", "ANTIFIBRINOLYTIC", "ANTIANEMIC", "ERYTHROPOIETIN", "HEMOSTATIC", "COLONY_STIMULATING", "IRON_PREPARATION")) cats.add("hematologic")
        if (hasAny("ANTIHYPERTENSIVE", "ACEI", "ARB", "CCB", "BETA_BLOCKER", "DIURETIC")) cats.add("antihypertensive")
        if (hasAny("STATIN", "FIBRATE", "LIPID", "HMG_COA")) cats.add("lipid-lowering")
        if (hasAny("ANTIARRHYTHMIC", "ORGANIC_NITRATE", "CARDIAC", "VASODILATOR", "PULMONARY_ANTIHYPERTENSIVE")) cats.add("cardiovascular")
        if (hasAny("ANTIDIABETIC", "INSULIN", "SGLT2", "GLP1", "DPP4", "BIGUANIDE", "SULFONYLUREA", "MEGLITINIDE", "ALPHA_GLUCOSIDASE", "THIAZOLIDINEDIONE")) cats.add("antidiabetic")
        if (hasAny("NSAID", "GLUCOCORTICOID", "CORTICOSTEROID", "ANTIGOUT")) cats.add("anti-inflammatory")
        if (hasAny("ANALGESIC", "OPIOID")) cats.add("analgesic")
        if (hasAny("OPIOID")) cats.add("opioid")
        if (hasAny("PPI", "PCAB", "H2_ANTAGONIST", "ACID_SUPPRESSANT", "ANTIEMETIC", "PROKINETIC", "ANTIDIARRHEAL", "BILE_ACID", "HEPATOPROTECTIVE", "LAXATIVE", "ANTISPASMODIC")) cats.add("gastrointestinal")
        if (hasAny("BRONCHODILATOR", "SABA", "LABA", "SAMA", "LAMA", "MUCOLYTIC", "EXPECTORANT", "LEUKOTRIENE", "ANTITUSSIVE", "DECONGESTANT")) cats.add("respiratory")
        if (hasAny("ANTIHISTAMINE")) cats.add("antihistamine")
        if (hasAny("ANTIDEPRESSANT", "SSRI", "SNRI", "TCA", "MAOI", "SPARI", "NDRI", "SARI", "NASSA")) cats.add("antidepressant")
        if (hasAny("ANTIPSYCHOTIC")) cats.add("antipsychotic")
        if (hasAny("BENZODIAZEPINE")) cats.add("benzodiazepine")
        if (hasAny("ANXIOLYTIC")) cats.add("anxiolytic")
        if (hasAny("HYPNOTIC", "SEDATIVE", "Z_DRUG", "BARBITURATE")) cats.add("sedative")
        if (hasAny("ANTICONVULSANT", "ANTIEPILEPTIC", "GABAPENTINOID")) cats.add("anticonvulsant")
        if (hasAny("ANTIMIGRAINE", "TRIPTAN", "CGRP")) cats.add("antimigraine")
        if (hasAny("ANTIPARKINSONIAN", "DOPAMINE_AGONIST", "COMT_INHIBITOR")) cats.add("antiparkinsonian")
        if (hasAny("MUSCLE_RELAXANT")) cats.add("muscle-relaxant")
        if (hasAny("ANTINEOPLASTIC", "KINASE_INHIBITOR", "MONOCLONAL_ANTIBODY", "ANTIMETABOLITE", "ALKYLATING_AGENT", "AROMATASE_INHIBITOR", "TAXANE", "PLATINUM", "TOPOISOMERASE", "PROTEASOME", "CHECKPOINT_INHIBITOR")) cats.add("oncology")
        if (hasAny("IMMUNOSUPPRESSANT", "CALCINEURIN", "MTOR", "IMPDH", "IMMUNOMODULATOR")) cats.add("immunosuppressant")
        if (hasAny("ANTIDOTE", "CHELATING_AGENT")) cats.add("antidote")
        if (hasAny("THYROID", "ANTITHYROID", "BISPHOSPHONATE", "HRT", "PROGESTIN", "ESTROGEN", "ANDROGEN", "ANTIANDROGEN", "SERM", "CONTRACEPTIVE")) cats.add("endocrine")
        if (hasAny("PDE5", "BETA3_AGONIST", "ALPHA_BLOCKER", "5_ALPHA_REDUCTASE")) cats.add("urologic")
        if (hasAny("DERMATOLOGIC", "RETINOID", "KERATOLYTIC", "TOPICAL_CORTICOSTEROID")) cats.add("dermatologic")
        if (hasAny("OPHTHALMIC", "OTIC", "ANTIGLAUCOMA", "MYDRIATIC")) cats.add("ophthalmic-otic")
        if (hasAny("LOCAL_ANESTHETIC", "ANESTHETIC")) cats.add("anesthetic")
        if (hasAny("VITAMIN", "MINERAL", "ANTIOXIDANT", "FLAVONOID", "ELECTROLYTE")) cats.add("vitamin-supplement")
        if (hasAny("NOOTROPIC", "CHOLINESTERASE", "ANTI_DEMENTIA")) cats.add("nootropic")

        val atc = atcCode?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (atc.isNotEmpty()) {
            when {
                atc.startsWith("L01") || atc.startsWith("L02") -> cats.add("oncology")
                atc.startsWith("L03") || atc.startsWith("L04") -> cats.add("immunosuppressant")
                atc.startsWith("B02") || atc.startsWith("B03") || atc.startsWith("B05") || atc.startsWith("B06") -> cats.add("hematologic")
                atc.startsWith("B01") && "anticoagulant" !in cats && "antiplatelet" !in cats -> cats.add("hematologic")
                atc.startsWith("D") -> cats.add("dermatologic")
                atc.startsWith("P") -> cats.add("antiparasitic")
                atc.startsWith("S") -> cats.add("ophthalmic-otic")
                atc.startsWith("A10") -> cats.add("antidiabetic")
                atc.startsWith("A11") || atc.startsWith("A12") -> cats.add("vitamin-supplement")
                atc.startsWith("G03") -> cats.add("endocrine")
                atc.startsWith("G01") || atc.startsWith("G02") || atc.startsWith("G04") -> cats.add("urologic")
                atc.startsWith("N01") -> cats.add("anesthetic")
                atc.startsWith("N02") && "analgesic" !in cats && "opioid" !in cats && "antimigraine" !in cats -> cats.add("analgesic")
                atc.startsWith("N03") -> cats.add("anticonvulsant")
                atc.startsWith("N04") -> cats.add("antiparkinsonian")
                atc.startsWith("N05A") -> cats.add("antipsychotic")
                atc.startsWith("N05B") -> cats.add("anxiolytic")
                atc.startsWith("N05C") -> cats.add("sedative")
                atc.startsWith("N06A") -> cats.add("antidepressant")
                atc.startsWith("N06B") -> cats.add("stimulant")
                atc.startsWith("N06D") -> cats.add("nootropic")
            }
            if (cats.isEmpty()) {
                when (atc.first()) {
                    'A' -> cats.add("gastrointestinal")
                    'B' -> cats.add("hematologic")
                    'C' -> cats.add("cardiovascular")
                    'D' -> cats.add("dermatologic")
                    'G' -> cats.add("urologic")
                    'H' -> cats.add("endocrine")
                    'J' -> cats.add("antibiotic")
                    'L' -> cats.add("oncology")
                    'M' -> cats.add("anti-inflammatory")
                    'N' -> cats.add("clinical")
                    'P' -> cats.add("antiparasitic")
                    'R' -> cats.add("respiratory")
                    'S' -> cats.add("ophthalmic-otic")
                    'V' -> cats.add("clinical")
                }
            }
        }
        val finalCats = cats.filterNot { it == "clinical" }.take(3).toMutableList()
        finalCats.add("clinical")
        return finalCats
    }

    private class InteractionRuleIndex(
        val byMoiety: Map<String, List<DrugInteractionRuleDto>>,
        val byPharmaClass: Map<String, List<DrugInteractionRuleDto>>,
        val byCypSubstrate: Map<String, List<DrugInteractionRuleDto>>,
    )

    private fun buildInteractionRuleIndex(rules: List<DrugInteractionRuleDto>): InteractionRuleIndex {
        val byMoiety = HashMap<String, MutableList<DrugInteractionRuleDto>>()
        val byPharmaClass = HashMap<String, MutableList<DrugInteractionRuleDto>>()
        val byCypSubstrate = HashMap<String, MutableList<DrugInteractionRuleDto>>()

        fun indexEndpoint(type: InteractionTargetType, rawId: String, rule: DrugInteractionRuleDto) {
            val trimmed = rawId.trim()
            if (trimmed.isEmpty()) return
            when (type) {
                InteractionTargetType.MOIETY ->
                    byMoiety.getOrPut(trimmed.lowercase(Locale.ROOT)) { ArrayList() }.add(rule)
                InteractionTargetType.PHARMA_CLASS ->
                    byPharmaClass.getOrPut(trimmed.uppercase(Locale.ROOT)) { ArrayList() }.add(rule)
                InteractionTargetType.CYP_SUBSTRATE ->
                    byCypSubstrate.getOrPut(trimmed.uppercase(Locale.ROOT)) { ArrayList() }.add(rule)
            }
        }

        for (rule in rules) {
            if (rule.severityLevel == InteractionSeverityLevel.INFO) continue
            indexEndpoint(rule.subjectType, rule.subjectId, rule)
            indexEndpoint(rule.objectType, rule.objectId, rule)
        }

        return InteractionRuleIndex(
            byMoiety = byMoiety,
            byPharmaClass = byPharmaClass,
            byCypSubstrate = byCypSubstrate,
        )
    }

    private fun buildInteractionsForMoiety(
        moiety: ActiveMoietyDto,
        classCodes: List<String>,
        formulations: List<ClinicalFormulationDto>,
        ruleIndex: InteractionRuleIndex,
        moietiesByLowerId: Map<String, ActiveMoietyDto>,
        isZh: Boolean
    ): Interactions? {
        val midLower = moiety.moietyId.trim().lowercase(Locale.ROOT)
        val upperClasses = classCodes.map { it.trim().uppercase(Locale.ROOT) }.toSet()
        val cypSubstrates = parseCypMap(moiety.cyp450ProfileJson)["substrates"]
            .orEmpty().map { it.trim().uppercase(Locale.ROOT) }.toSet()
        val availableRoutes = formulations
            .map { it.route.trim().uppercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()

        val candidateRules = LinkedHashSet<DrugInteractionRuleDto>()
        ruleIndex.byMoiety[midLower]?.let { candidateRules.addAll(it) }
        for (cls in upperClasses) {
            ruleIndex.byPharmaClass[cls]?.let { candidateRules.addAll(it) }
        }
        for (enz in cypSubstrates) {
            ruleIndex.byCypSubstrate[enz]?.let { candidateRules.addAll(it) }
        }
        if (candidateRules.isEmpty()) return null

        val dangerous = LinkedHashSet<String>()
        val unsafe = LinkedHashSet<String>()
        val uncertain = LinkedHashSet<String>()

        fun matches(type: InteractionTargetType, id: String): Boolean = when (type) {
            InteractionTargetType.MOIETY -> id.trim().lowercase(Locale.ROOT) == midLower
            InteractionTargetType.PHARMA_CLASS -> id.trim().uppercase(Locale.ROOT) in upperClasses
            InteractionTargetType.CYP_SUBSTRATE -> id.trim().uppercase(Locale.ROOT) in cypSubstrates
        }

        for (rule in candidateRules) {
            val requiredSubjectRoute = rule.subjectRoute?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            val subjectRouteCompatible = requiredSubjectRoute == null ||
                (availableRoutes.isNotEmpty() && requiredSubjectRoute in availableRoutes)
            val hitSubject = matches(rule.subjectType, rule.subjectId) && subjectRouteCompatible
            val hitObject = matches(rule.objectType, rule.objectId)
            if (!hitSubject && !hitObject) continue

            val otherLabel = when {
                hitSubject && !hitObject ->
                    formatTargetLabel(rule.objectType, rule.objectId, moietiesByLowerId, isZh)
                hitObject && !hitSubject ->
                    formatTargetLabel(rule.subjectType, rule.subjectId, moietiesByLowerId, isZh)
                else -> {
                    val subjIsSelfMoiety = rule.subjectType == InteractionTargetType.MOIETY &&
                        rule.subjectId.trim().lowercase(Locale.ROOT) == midLower
                    val objIsSelfMoiety = rule.objectType == InteractionTargetType.MOIETY &&
                        rule.objectId.trim().lowercase(Locale.ROOT) == midLower
                    when {
                        subjIsSelfMoiety && objIsSelfMoiety -> continue
                        subjIsSelfMoiety -> formatTargetLabel(rule.objectType, rule.objectId, moietiesByLowerId, isZh)
                        objIsSelfMoiety -> formatTargetLabel(rule.subjectType, rule.subjectId, moietiesByLowerId, isZh)
                        else -> formatTargetLabel(rule.objectType, rule.objectId, moietiesByLowerId, isZh)
                    }
                }
            }

            val entry = otherLabel.trim()
            if (entry.isEmpty()) continue
            when (rule.severityLevel) {
                InteractionSeverityLevel.DANGEROUS -> dangerous.add(entry)
                InteractionSeverityLevel.UNSAFE -> unsafe.add(entry)
                InteractionSeverityLevel.CAUTION -> uncertain.add(entry)
                InteractionSeverityLevel.INFO -> continue
            }
        }

        if (dangerous.isEmpty() && unsafe.isEmpty() && uncertain.isEmpty()) return null
        return Interactions(
            dangerous = dangerous.take(20),
            unsafe = unsafe.take(20),
            uncertain = uncertain.take(20)
        )
    }

    private fun buildInteractionsForCompound(
        compMoieties: List<ActiveMoietyDto>,
        formulations: List<ClinicalFormulationDto>,
        ruleIndex: InteractionRuleIndex,
        moietiesByLowerId: Map<String, ActiveMoietyDto>,
        isZh: Boolean
    ): Interactions? {
        if (compMoieties.isEmpty()) return null
        val dangerous = LinkedHashSet<String>()
        val unsafe = LinkedHashSet<String>()
        val uncertain = LinkedHashSet<String>()
        for (m in compMoieties) {
            val subInter = buildInteractionsForMoiety(
                moiety = m,
                classCodes = parseStringArray(m.pharmaClassCodesJson),
                formulations = formulations,
                ruleIndex = ruleIndex,
                moietiesByLowerId = moietiesByLowerId,
                isZh = isZh
            ) ?: continue
            dangerous.addAll(subInter.dangerous)
            unsafe.addAll(subInter.unsafe)
            uncertain.addAll(subInter.uncertain)
        }
        if (dangerous.isEmpty() && unsafe.isEmpty() && uncertain.isEmpty()) return null
        return Interactions(
            dangerous = dangerous.take(20),
            unsafe = unsafe.take(20),
            uncertain = uncertain.take(20)
        )
    }

    private fun formatTargetLabel(
        type: InteractionTargetType,
        id: String,
        moietiesByLowerId: Map<String, ActiveMoietyDto>,
        isZh: Boolean
    ): String {
        return when (type) {
            InteractionTargetType.MOIETY -> moietiesByLowerId[id.trim().lowercase(Locale.ROOT)]?.localizedName(isZh)
                ?: id.trim().removePrefix("moi:").replace('_', ' ')
            InteractionTargetType.PHARMA_CLASS -> UnitAndProfileLocalization.localizePharmaClass(id, isZh)
            InteractionTargetType.CYP_SUBSTRATE -> UnitAndProfileLocalization.formatClinicalCypSubstrateLabel(id, isZh)
        }
    }

    private fun selectReferenceFormulation(
        formulations: List<ClinicalFormulationDto>
    ): ClinicalFormulationDto? {
        if (formulations.size <= 1) return formulations.firstOrNull()
        return formulations.minWithOrNull(
            compareBy<ClinicalFormulationDto>(
                { if (mapClinicalRoute(it.route) != null) 0 else 1 },
                {
                    when (it.releaseMechanism) {
                        ReleaseMechanism.IR -> 0
                        ReleaseMechanism.ODT -> 1
                        ReleaseMechanism.EC -> 2
                        ReleaseMechanism.OTHER -> 3
                        ReleaseMechanism.ER, ReleaseMechanism.CR -> 4
                        ReleaseMechanism.DEPOT -> 5
                    }
                },
                {
                    when (it.pkRole) {
                        ClinicalPkRole.STANDARD -> 0
                        ClinicalPkRole.PRODRUG,
                        ClinicalPkRole.IRREVERSIBLE_INHIBITOR,
                        ClinicalPkRole.ZERO_ORDER -> 1
                        ClinicalPkRole.EXTENDED_RELEASE -> 2
                        ClinicalPkRole.DEPOT_FLIP_FLOP -> 3
                    }
                },
                { if (it.route.trim().equals("ORAL", ignoreCase = true)) 0 else 1 },
                { if (it.halfLifeHours != null || it.tmaxHours != null) 0 else 1 },
                { it.formulationId }
            )
        )
    }

    private fun buildPharmacokineticsForMoiety(
        moiety: ActiveMoietyDto,
        formulations: List<ClinicalFormulationDto>,
        metabolites: List<ActiveMetaboliteDto>,
        brands: List<String>,
        isZh: Boolean,
        preferredPrimary: ClinicalFormulationDto? = null,
    ): Pharmacokinetics? {
        val primary = preferredPrimary ?: selectReferenceFormulation(formulations)
        val isModifiedReleasePrimary = primary != null && (
            primary.releaseMechanism == ReleaseMechanism.ER ||
                primary.releaseMechanism == ReleaseMechanism.CR ||
                primary.releaseMechanism == ReleaseMechanism.DEPOT ||
                primary.pkRole == ClinicalPkRole.EXTENDED_RELEASE ||
                primary.pkRole == ClinicalPkRole.DEPOT_FLIP_FLOP
            )
        val hl = if (isModifiedReleasePrimary) {
            primary?.halfLifeHours ?: moiety.referenceHalfLifeHours
        } else {
            moiety.referenceHalfLifeHours ?: primary?.halfLifeHours
        }
        val tMax = primary?.tmaxHours
        val relDur = primary?.releaseDurationHours?.takeIf { it > 0.0 && it.isFinite() }
        val bioFraction = primary?.bioavailabilityFraction
            ?: formulations.firstNotNullOfOrNull { it.bioavailabilityFraction }
        val cypMap = parseCypMap(moiety.cyp450ProfileJson)
        val cypTags = buildCypDisplayList(cypMap, isZh)
        val receptors = parseStringArray(moiety.receptorProfileJson).map { target ->
            ReceptorTarget(
                target = target.replace('_', ' '),
                action = UnitAndProfileLocalization.clinicalReceptorActionLabel(isZh)
            )
        }
        val activeMets = metabolites.map { met ->
            ActiveMetabolite(
                name = if (isZh) met.nameZh else (met.nameEn?.takeIf { it.isNotBlank() } ?: met.nameZh),
                pathway = met.pathwayEnzyme,
                halfLife = formatHours(met.halfLifeHours, isZh),
                halfLifeHours = met.halfLifeHours,
                tMaxHours = met.tmaxHours,
                exposureRatio = met.exposureRatio,
                pharmacologicalRole = met.pharmacologicalRole.name
            )
        }
        val contraindications = listOfNotNull(
            moiety.localizedContraindicationSummary(isZh)?.takeIf { it.isNotBlank() }
        )
        val cleanBrands = brands.distinct()
            .filter { isZh || !CJK_REGEX.containsMatchIn(it) }
            .take(5)
            .joinToString(UnitAndProfileLocalization.clinicalListSeparator(isZh))
            .takeIf { it.isNotBlank() }

        if (hl == null && tMax == null && bioFraction == null && cypTags.isEmpty() && activeMets.isEmpty() && contraindications.isEmpty()) {
            return null
        }

        return Pharmacokinetics(
            halfLife = hl?.let { formatHours(it, isZh) },
            halfLifeHours = hl,
            tMax = tMax?.let { formatHours(it, isZh) },
            tMaxHours = tMax,
            bioavailability = bioFraction?.let { "${(it * 100.0).roundToInt()}%" },
            cypEnzymes = cypTags,
            brandName = cleanBrands,
            contraindications = contraindications,
            pkRole = primary?.pkRole?.name,
            washoutHours = moiety.defaultWashoutHours,
            activeMetabolites = activeMets,
            receptorTargets = receptors,
            releaseMechanism = primary?.releaseMechanism?.name,
            releaseDurationHours = relDur,
        )
    }

    private fun buildPharmacokineticsForCompound(
        primary: ClinicalFormulationDto,
        compMoieties: List<ActiveMoietyDto>,
        metabolitesByParent: Map<String, List<ActiveMetaboliteDto>>,
        brands: List<String>,
        isZh: Boolean
    ): Pharmacokinetics? {
        val hl = primary.halfLifeHours ?: compMoieties.mapNotNull { it.referenceHalfLifeHours }.maxOrNull()
        val tMax = primary.tmaxHours
        val cypTags = compMoieties.flatMap { buildCypDisplayList(parseCypMap(it.cyp450ProfileJson), isZh) }.distinct()
        val activeMets = compMoieties.flatMap { m ->
            metabolitesByParent[m.moietyId].orEmpty().map { met ->
                ActiveMetabolite(
                    name = if (isZh) met.nameZh else (met.nameEn?.takeIf { it.isNotBlank() } ?: met.nameZh),
                    pathway = met.pathwayEnzyme,
                    halfLife = formatHours(met.halfLifeHours, isZh),
                    halfLifeHours = met.halfLifeHours,
                    tMaxHours = met.tmaxHours,
                    exposureRatio = met.exposureRatio,
                    pharmacologicalRole = met.pharmacologicalRole.name
                )
            }
        }
        val cleanBrands = brands.distinct()
            .filter { isZh || !CJK_REGEX.containsMatchIn(it) }
            .take(5)
            .joinToString(UnitAndProfileLocalization.clinicalListSeparator(isZh))
            .takeIf { it.isNotBlank() }
        if (hl == null && tMax == null && cypTags.isEmpty() && activeMets.isEmpty()) return null
        return Pharmacokinetics(
            halfLife = hl?.let { formatHours(it, isZh) },
            halfLifeHours = hl,
            tMax = tMax?.let { formatHours(it, isZh) },
            tMaxHours = tMax,
            bioavailability = primary.bioavailabilityFraction?.let { "${(it * 100.0).roundToInt()}%" },
            cypEnzymes = cypTags,
            brandName = cleanBrands,
            pkRole = primary.pkRole.name,
            activeMetabolites = activeMets
        )
    }

    private fun buildMoietySummary(
        moiety: ActiveMoietyDto,
        classCodes: List<String>,
        formulations: List<ClinicalFormulationDto>,
        isZh: Boolean
    ): String {
        val classText = classCodes
            .map { UnitAndProfileLocalization.localizePharmaClass(it, isZh) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(3)
            .joinToString(" / ")
        val formLabels = if (isZh) {
            formulations.map {
                "${UnitAndProfileLocalization.localizeDosageForm(it.dosageForm, true)}(${it.releaseMechanism.name})"
            }.distinct().take(4)
        } else {
            formulations.map {
                "${UnitAndProfileLocalization.localizeDosageForm(it.dosageForm, false)} (${it.releaseMechanism.name})"
            }.distinct().take(3)
        }
        return UnitAndProfileLocalization.formatClinicalMoietySummary(
            classText = classText,
            atcCode = moiety.atcCode,
            formLabels = formLabels,
            isZh = isZh
        )
    }

    private fun buildCompoundSummary(
        primary: ClinicalFormulationDto,
        compMoieties: List<ActiveMoietyDto>,
        isTcm: Boolean,
        isZh: Boolean
    ): String {
        val compNames = compMoieties.joinToString(" + ") { it.localizedName(isZh) }
        return UnitAndProfileLocalization.formatClinicalCompoundSummary(
            componentNames = compNames,
            dosageForm = UnitAndProfileLocalization.localizeDosageForm(primary.dosageForm, isZh),
            releaseMechanism = primary.releaseMechanism.name,
            isTcm = isTcm,
            isZh = isZh
        )
    }

    private fun buildDosageRemark(
        formulations: List<ClinicalFormulationDto>,
        componentsByFormulation: Map<String, List<FormulationComponentDto>>,
        moietiesById: Map<String, ActiveMoietyDto>,
        isZh: Boolean
    ): String? {
        if (formulations.isEmpty()) return null
        val lines = ArrayList<String>()
        for (f in formulations.take(6)) {
            val comps = componentsByFormulation[f.formulationId].orEmpty()
            val strengthDesc = comps.mapNotNull { c ->
                val v = c.strengthValue ?: return@mapNotNull null
                val u = c.strengthUnit?.takeIf { it.isNotBlank() } ?: "mg"
                val num = formatNumber(v)
                if (f.isCompound) {
                    val name = moietiesById[c.moietyId]?.localizedName(isZh) ?: c.moietyId.removePrefix("moi:")
                    "$name $num$u"
                } else {
                    "$num$u"
                }
            }.joinToString(" / ")

            lines.add(
                UnitAndProfileLocalization.formatClinicalDoseBoundLine(
                    title = f.localizedGenericName(isZh),
                    strengthDesc = strengthDesc,
                    maxSingleFormatted = f.maxSingleDoseMg?.let(::formatNumber),
                    maxDailyFormatted = f.maxDailyDoseMg?.let(::formatNumber),
                    minIntervalFormatted = f.minIntervalHours?.let(::formatNumber),
                    foodLabel = UnitAndProfileLocalization.localizeClinicalFoodEffect(f.foodEffect.name, isZh),
                    isZh = isZh
                )
            )
        }
        return lines.joinToString("\n").takeIf { it.isNotBlank() }
    }

    private fun buildMoietyRisks(
        moiety: ActiveMoietyDto,
        formulations: List<ClinicalFormulationDto>,
        isZh: Boolean
    ): String? {
        val sections = LinkedHashSet<String>()
        for (f in formulations.take(3)) {
            f.localizedRiskBanner(isZh)?.trim()?.takeIf { it.isNotEmpty() }?.let { sections.add(it) }
        }
        moiety.localizedContraindicationSummary(isZh)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sections.add(UnitAndProfileLocalization.formatClinicalRiskSection("CONTRA", it, isZh))
        }
        moiety.localizedHepaticRenalWarning(isZh)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sections.add(UnitAndProfileLocalization.formatClinicalRiskSection("HEP_RENAL", it, isZh))
        }
        moiety.localizedPregnancyLactationWarning(isZh)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sections.add(UnitAndProfileLocalization.formatClinicalRiskSection("PREG_LACT", it, isZh))
        }
        return sections.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    private fun buildCompoundRisks(
        formulations: List<ClinicalFormulationDto>,
        compMoieties: List<ActiveMoietyDto>,
        isZh: Boolean
    ): String? {
        val sections = LinkedHashSet<String>()
        for (f in formulations.take(3)) {
            f.localizedRiskBanner(isZh)?.trim()?.takeIf { it.isNotEmpty() }?.let { sections.add(it) }
        }
        for (m in compMoieties.take(3)) {
            m.localizedContraindicationSummary(isZh)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                sections.add("${m.localizedName(isZh)}: $it")
            }
        }
        return sections.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    private fun buildCypDisplayList(cypMap: Map<String, List<String>>, isZh: Boolean): List<String> {
        val out = ArrayList<String>()
        for (key in CYP_ROLE_KEYS) {
            val enzymes = cypMap[key].orEmpty()
            if (enzymes.isNotEmpty()) {
                val tag = UnitAndProfileLocalization.localizeClinicalCypRole(key, isZh)
                out.add("${enzymes.joinToString("/")} ($tag)")
            }
        }
        return out
    }

    private fun parseStringArray(rawJson: String?): List<String> {
        if (rawJson.isNullOrBlank() || rawJson == "[]") return emptyList()
        return runCatching {
            val el = json.parseToJsonElement(rawJson)
            if (el is JsonArray) {
                el.mapNotNull { item -> item.jsonPrimitive.content.trim().takeIf { it.isNotEmpty() } }
            } else {
                emptyList()
            }
        }.getOrDefault(emptyList())
    }

    private fun parseCypMap(rawJson: String?): Map<String, List<String>> {
        if (rawJson.isNullOrBlank() || rawJson == "{}") return emptyMap()
        return runCatching {
            val el = json.parseToJsonElement(rawJson)
            if (el is JsonObject) {
                el.mapValues { (_, v) ->
                    if (v is JsonArray) {
                        v.mapNotNull { it.jsonPrimitive.content.trim().takeIf { s -> s.isNotEmpty() } }
                    } else {
                        emptyList()
                    }
                }
            } else {
                emptyMap()
            }
        }.getOrDefault(emptyMap())
    }

    private fun registerMatchKeys(out: MutableSet<String>, raw: String) {
        val full = normalizeMatchKey(raw)
        if (full.isNotEmpty()) out.add(full)
        val strippedParen = PAREN_CONTENT_REGEX.replace(raw, "").trim()
        val clean = normalizeMatchKey(strippedParen)
        if (clean.isNotEmpty()) out.add(clean)
    }

    private fun normalizeMatchKey(raw: String): String {
        return STRIP_KEY_REGEX.replace(raw.trim(), "").lowercase(Locale.ROOT)
    }

    private fun isReadableAlias(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty() || s.length > 48) return false
        if (s.contains('\'')) return false
        val hasZh = CJK_REGEX.containsMatchIn(s)
        if (!hasZh && s.length < 2) return false
        if (!hasZh && s.length <= 8 && s.all { it in 'a'..'z' } && s.none { it in "aeiouy" }) return false
        return true
    }

    private fun formatHours(hours: Double, isZh: Boolean): String =
        UnitAndProfileLocalization.formatClinicalHours(formatNumber(hours), isZh)

    private fun formatNumber(v: Double): String {
        if (!v.isFinite()) return "0"
        val rounded = kotlin.math.round(v)
        return if (kotlin.math.abs(v - rounded) < 1e-6 && rounded >= Long.MIN_VALUE.toDouble() && rounded <= Long.MAX_VALUE.toDouble()) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')
        }
    }
}
