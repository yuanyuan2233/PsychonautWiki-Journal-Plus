package com.isaakhanimann.journal.data.substances.repositories

import androidx.compose.ui.graphics.Color
import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalCatalogSnapshot
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.FoodEffect
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.catalog.InteractionTargetType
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
 * 3. 支持双语（中文/英文）完整投影剂型规格、日极量、PK、活性代谢物、警示横幅、L4 相互作用及中成药/临床复方。
 */
object ClinicalCatalogSubstanceAdapter {

    private val json = Json { ignoreUnknownKeys = true }
    private val STRIP_KEY_REGEX = Regex("[\\s\\-_/（）()\\[\\]【】,，.。'’]+")
    private val PAREN_CONTENT_REGEX = Regex("[\\(（][^\\)）]*[\\)）]")
    private val CJK_REGEX = Regex("[\\u4E00-\\u9FFF]")

    private data class ClinicalCategorySpec(
        val key: String,
        val zhDescription: String,
        val enDescription: String,
        val color: Color,
    )

    private val CLINICAL_CATEGORY_SPECS: Map<String, ClinicalCategorySpec> = listOf(
        ClinicalCategorySpec(
            key = "clinical",
            zhDescription = "来自离线临床药理只读库的规范临床药物，包含剂型、安全边界与临床药代动力学参考。",
            enDescription = "Standardized clinical medications from the offline pharmacological catalog with dosage forms, safety bounds, and PK profiles.",
            color = Color(0xFF26A69A)
        ),
        ClinicalCategorySpec(
            key = "cardiovascular",
            zhDescription = "作用于心脏与血管系统的临床药物，包括抗心律失常、扩冠、降压与调脂药物。",
            enDescription = "Medications acting on the heart and vascular system, including antiarrhythmics, vasodilators, and cardiovascular agents.",
            color = Color(0xFFE53935)
        ),
        ClinicalCategorySpec(
            key = "antihypertensive",
            zhDescription = "用于控制高血压与心血管负荷的降压药（如 ACEI、ARB、CCB、β 阻滞剂及利尿剂）。",
            enDescription = "Antihypertensive agents including ACE inhibitors, ARBs, calcium channel blockers, beta-blockers, and diuretics.",
            color = Color(0xFFEF5350)
        ),
        ClinicalCategorySpec(
            key = "anticoagulant",
            zhDescription = "抑制凝血因子或凝血级联的抗凝血药物（如华法林、DOAC 等），需严密监测出血风险。",
            enDescription = "Anticoagulants inhibiting clotting factors or coagulation cascades (e.g., warfarin, DOACs) requiring bleeding precautions.",
            color = Color(0xFFC62828)
        ),
        ClinicalCategorySpec(
            key = "antiplatelet",
            zhDescription = "抑制血小板聚集的抗血小板药物（如阿司匹林、氯吡格雷、替格瑞洛等）。",
            enDescription = "Antiplatelet drugs that inhibit platelet aggregation (e.g., aspirin, clopidogrel, ticagrelor).",
            color = Color(0xFFD81B60)
        ),
        ClinicalCategorySpec(
            key = "lipid-lowering",
            zhDescription = "调节血脂与降低胆固醇/甘油三酯的药物（如他汀类、贝特类、依折麦布等）。",
            enDescription = "Lipid-modifying agents such as statins, fibrates, and cholesterol absorption inhibitors.",
            color = Color(0xFFFB8C00)
        ),
        ClinicalCategorySpec(
            key = "antidiabetic",
            zhDescription = "用于糖尿病血糖管理的口服降糖药、GLP-1 受体激动剂与胰岛素制剂。",
            enDescription = "Glucose-lowering medications including oral antidiabetics, GLP-1 receptor agonists, and insulins.",
            color = Color(0xFF00897B)
        ),
        ClinicalCategorySpec(
            key = "antibiotic",
            zhDescription = "用于治疗细菌感染的抗菌药物（如青霉素类、头孢菌素、大环内酯、氟喹诺酮与四环素类）。",
            enDescription = "Antibacterial agents including penicillins, cephalosporins, macrolides, fluoroquinolones, and tetracyclines.",
            color = Color(0xFF43A047)
        ),
        ClinicalCategorySpec(
            key = "antiviral",
            zhDescription = "抑制病毒复制的抗病毒药物（如核苷类似物、神经氨酸酶抑制剂与蛋白酶抑制剂）。",
            enDescription = "Antiviral agents inhibiting viral replication across herpesvirus, influenza, hepatitis, and HIV indications.",
            color = Color(0xFF2E7D32)
        ),
        ClinicalCategorySpec(
            key = "antifungal",
            zhDescription = "用于深部或浅部真菌感染的抗真菌药物（如唑类与烯丙胺类）。",
            enDescription = "Antifungal medications including triazoles and allylamines; many carry notable CYP450 interactions.",
            color = Color(0xFF558B2F)
        ),
        ClinicalCategorySpec(
            key = "analgesic",
            zhDescription = "用于缓解疼痛或退热的镇痛解热药物（含非阿片类解热镇痛药与 NSAIDs）。",
            enDescription = "Analgesic and antipyretic medications for pain and fever management.",
            color = Color(0xFFFF7043)
        ),
        ClinicalCategorySpec(
            key = "anti-inflammatory",
            zhDescription = "非甾体抗炎药（NSAIDs）及糖皮质激素等抗炎免疫调节药物。",
            enDescription = "Anti-inflammatory agents including NSAIDs and systemic corticosteroids.",
            color = Color(0xFFF4511E)
        ),
        ClinicalCategorySpec(
            key = "gastrointestinal",
            zhDescription = "作用于消化系统的药物，包括抑酸药（PPI/P-CAB/H2RA）、止吐促动力药与护肝利胆药。",
            enDescription = "Gastrointestinal agents including acid suppressants (PPIs, P-CABs, H2RAs), antiemetics, and hepatobiliary therapies.",
            color = Color(0xFF8D6E63)
        ),
        ClinicalCategorySpec(
            key = "respiratory",
            zhDescription = "用于哮喘、COPD、咳嗽及祛痰的呼吸系统药物（支气管扩张剂、吸入激素与黏液溶解剂）。",
            enDescription = "Respiratory therapies including bronchodilators, inhaled corticosteroids, and mucolytic expectorants.",
            color = Color(0xFF039BE5)
        ),
        ClinicalCategorySpec(
            key = "antihistamine",
            zhDescription = "用于过敏性鼻炎、荨麻疹及过敏反应的 H1 抗组胺药物。",
            enDescription = "H1 antihistamines used for allergic rhinitis, urticaria, and allergic reactions.",
            color = Color(0xFF29B6F6)
        ),
        ClinicalCategorySpec(
            key = "endocrine",
            zhDescription = "内分泌与代谢调节药物，包括甲状腺用药、糖皮质激素、骨代谢与性激素制剂。",
            enDescription = "Endocrine and metabolic medications including thyroid therapies, corticosteroids, bone agents, and hormones.",
            color = Color(0xFFAB47BC)
        ),
        ClinicalCategorySpec(
            key = "immunosuppressant",
            zhDescription = "用于器官移植抗排斥及自身免疫病的窄治疗窗免疫抑制剂，须严密监测血药浓度与交互。",
            enDescription = "Narrow-therapeutic-index immunosuppressants for transplant rejection and autoimmune conditions.",
            color = Color(0xFF5E35B1)
        ),
        ClinicalCategorySpec(
            key = "anticonvulsant",
            zhDescription = "用于癫痫控制及神经病理性疼痛的抗癫痫/抗惊厥药物。",
            enDescription = "Antiepileptic and anticonvulsant medications.",
            color = Color(0xFF3949AB)
        ),
        ClinicalCategorySpec(
            key = "antimigraine",
            zhDescription = "用于偏头痛急性发作止痛或预防治疗的曲普坦类与 CGRP 受体拮抗剂。",
            enDescription = "Acute and preventive migraine therapies including triptans and CGRP antagonists.",
            color = Color(0xFF7E57C2)
        ),
        ClinicalCategorySpec(
            key = "antiparkinsonian",
            zhDescription = "用于帕金森病的多巴胺能激动剂、COMT 抑制剂与 MAO-B 抑制剂。",
            enDescription = "Antiparkinsonian therapies including dopamine agonists, COMT inhibitors, and MAO-B inhibitors.",
            color = Color(0xFF5C6BC0)
        ),
        ClinicalCategorySpec(
            key = "muscle-relaxant",
            zhDescription = "缓解骨骼肌痉挛与肌紧张的肌肉松弛药物。",
            enDescription = "Centrally or peripherally acting skeletal muscle relaxants.",
            color = Color(0xFF78909C)
        ),
        ClinicalCategorySpec(
            key = "urologic",
            zhDescription = "作用于泌尿生殖系统的临床药物（如前列腺增生、膀胱过度活动与 PDE5 抑制剂）。",
            enDescription = "Urologic medications including BPH, overactive bladder, and PDE5 inhibitor therapies.",
            color = Color(0xFF00ACC1)
        ),
        ClinicalCategorySpec(
            key = "anesthetic",
            zhDescription = "用于全身麻醉、程序镇静及区域神经阻滞的麻醉药物。",
            enDescription = "General, procedural, and local anesthetic medications.",
            color = Color(0xFF546E7A)
        ),
        ClinicalCategorySpec(
            key = "vitamin-supplement",
            zhDescription = "临床维生素、矿物质及营养辅助制剂。",
            enDescription = "Clinical vitamins, mineral preparations, and nutritional adjuncts.",
            color = Color(0xFF7CB342)
        ),
        ClinicalCategorySpec(
            key = "tcm-compound",
            zhDescription = "来自中成药扩展分片包的常用中成药与中西药复方制剂，标注含西药组分及重复用药提醒。",
            enDescription = "Traditional Chinese patent medicines and herb-chemical compound remedies from installed extension packs.",
            color = Color(0xFF689F38)
        ),
    ).associateBy { it.key }

    fun merge(
        baseFile: SubstanceFile,
        snapshot: ClinicalCatalogSnapshot,
        isZh: Boolean,
    ): SubstanceFile {
        if (snapshot.moieties.isEmpty() && snapshot.formulations.isEmpty()) {
            return baseFile
        }

        // 1. 构建现有 Substances.json 的严格去重索引（保留 100% 既有条目，绝不删改）
        val existingMatchKeys = HashSet<String>(baseFile.substances.size * 6)
        val emittedLowerNames = HashSet<String>(baseFile.substances.size * 2)
        for (sub in baseFile.substances) {
            emittedLowerNames.add(sub.name.trim().lowercase(Locale.ROOT))
            registerMatchKeys(existingMatchKeys, sub.name)
            SubstanceLocalizationHelper.getCanonicalEnglishName(sub.name)?.let {
                registerMatchKeys(existingMatchKeys, it)
            }
            for (alias in sub.commonNames) {
                if (isReadableAlias(alias)) {
                    registerMatchKeys(existingMatchKeys, alias)
                }
            }
        }

        // 2. 建立 Snapshot 内存查找索引（O(N) 一次构建）
        val moietiesById = snapshot.moieties.associateBy { it.moietyId }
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

        val addedSubstances = ArrayList<Substance>()
        val referencedCategoryKeys = LinkedHashSet<String>()

        // 3. 物化所有尚未出现在 Substances.json 中的单方活性成分（L1 active_moiety）
        for (moiety in snapshot.moieties) {
            val moietyAliases = aliasesByMoiety[moiety.moietyId].orEmpty()
            if (isAlreadyPresentInBase(moiety, moietyAliases, existingMatchKeys)) {
                continue
            }

            val linkedFormulations = componentsByMoiety[moiety.moietyId]
                .orEmpty()
                .mapNotNull { formulationsById[it.formulationId] }
                .distinctBy { it.formulationId }
                .sortedWith(compareBy<ClinicalFormulationDto> { it.isCompound }.thenBy { it.formulationId })

            // 优先使用单方制剂推导该成分的剂型/途径；若某成分仅出现在复方中，则使用全部关联制剂
            val primaryFormulations = linkedFormulations.filter { !it.isCompound }.ifEmpty { linkedFormulations }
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

            val commonNames = buildCommonNamesForMoiety(
                canonicalName = canonicalName,
                moiety = moiety,
                moietyAliases = moietyAliases,
                formulations = primaryFormulations,
                brandsByFormulation = snapshot.brandNamesByFormulationId,
                isZh = isZh
            )

            val roas = buildRoasFromFormulations(
                formulations = primaryFormulations,
                componentsByFormulation = componentsByFormulation,
                targetMoietyId = moiety.moietyId
            )

            val interactions = buildInteractionsForMoiety(
                moiety = moiety,
                classCodes = classCodes,
                rules = snapshot.interactionRules,
                moietiesById = moietiesById,
                isZh = isZh
            )

            val pk = buildPharmacokineticsForMoiety(
                moiety = moiety,
                formulations = primaryFormulations,
                metabolites = metabolitesByParent[moiety.moietyId].orEmpty(),
                brands = primaryFormulations.flatMap { snapshot.brandNamesByFormulationId[it.formulationId].orEmpty() },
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
                summary = buildMoietySummary(moiety, classCodes, primaryFormulations, isZh),
                effectsSummary = null,
                dosageRemark = buildDosageRemark(primaryFormulations, componentsByFormulation, moietiesById, isZh),
                generalRisks = buildMoietyRisks(moiety, primaryFormulations, isZh),
                longtermRisks = null,
                saferUse = emptyList(),
                interactions = interactions,
                roas = roas,
                pharmacokinetics = pk,
            )

            emittedLowerNames.add(canonicalName.lowercase(Locale.ROOT))
            registerMatchKeys(existingMatchKeys, canonicalName)
            registerMatchKeys(existingMatchKeys, moiety.canonicalNameZh)
            addedSubstances.add(sub)
        }

        // 4. 物化临床复方制剂与扩展包中成药复方（isCompound == true 且不在已有条目中）
        val compoundGroups = snapshot.formulations
            .filter { it.isCompound || it.formulationId.startsWith("frm:tcm_") }
            .groupBy { compoundGroupKey(it) }

        for ((_, groupFormulations) in compoundGroups) {
            val primary = groupFormulations.first()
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
                rules = snapshot.interactionRules,
                moietiesById = moietiesById,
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
            )

            emittedLowerNames.add(canonicalName.lowercase(Locale.ROOT))
            registerMatchKeys(existingMatchKeys, canonicalName)
            registerMatchKeys(existingMatchKeys, primary.genericNameZh)
            addedSubstances.add(sub)
        }

        if (addedSubstances.isEmpty()) {
            return baseFile
        }

        // 5. 补充新出现的临床药理分类（保留原有分类顺序与样式）
        val mergedCategories = ArrayList<Category>(baseFile.categories.size + CLINICAL_CATEGORY_SPECS.size)
        mergedCategories.addAll(baseFile.categories)
        val existingCatKeys = baseFile.categories
            .mapTo(HashSet()) { SubstanceFile.normalizeCategoryKey(it.name) }

        for (catKey in referencedCategoryKeys) {
            val norm = SubstanceFile.normalizeCategoryKey(catKey)
            if (norm in existingCatKeys) continue
            val spec = CLINICAL_CATEGORY_SPECS[catKey]
            mergedCategories.add(
                Category(
                    name = catKey,
                    description = if (spec != null) {
                        if (isZh) spec.zhDescription else spec.enDescription
                    } else {
                        if (isZh) "临床药理分类：$catKey" else "Clinical pharmacology category: $catKey"
                    },
                    url = null,
                    color = spec?.color ?: Color(0xFF26A69A)
                )
            )
            existingCatKeys.add(norm)
        }

        return SubstanceFile(
            categories = mergedCategories,
            substances = baseFile.substances + addedSubstances
        )
    }

    private fun isAlreadyPresentInBase(
        moiety: ActiveMoietyDto,
        aliases: List<String>,
        existingMatchKeys: Set<String>
    ): Boolean {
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
            if (k.isNotEmpty() && k in existingMatchKeys) {
                return true
            }
            SubstanceLocalizationHelper.getCanonicalEnglishName(c)?.let { canonical ->
                val ck = normalizeMatchKey(canonical)
                if (ck.isNotEmpty() && ck in existingMatchKeys) {
                    return true
                }
            }
        }
        return false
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
        val alt = fallbackInn?.trim()?.takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in emittedLowerNames }
            ?: fallbackZh.trim().takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in emittedLowerNames }
        return alt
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
        isZh: Boolean,
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val canonicalLower = canonicalName.lowercase(Locale.ROOT)
        fun addClean(raw: String?) {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return
            if (trimmed.lowercase(Locale.ROOT) == canonicalLower) return
            if (!isReadableAlias(trimmed)) return
            ordered.add(trimmed)
        }
        // 首位放规范中文通用名，确保 SubstanceLocalizationHelper 中文主标题与搜索全命中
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
        targetMoietyId: String?
    ): List<Roa> {
        if (formulations.isEmpty()) {
            return listOf(
                Roa(
                    route = AdministrationRoute.ORAL,
                    roaDose = RoaDose(units = "mg", lightMin = null, commonMin = null, strongMin = null, heavyMin = null),
                    roaDuration = null,
                    bioavailability = null
                )
            )
        }
        val grouped = LinkedHashMap<AdministrationRoute, MutableList<ClinicalFormulationDto>>()
        for (f in formulations) {
            val mappedRoute = mapClinicalRoute(f.route)
            grouped.getOrPut(mappedRoute) { ArrayList() }.add(f)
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
                roaDuration = null,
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
                    "ug", "mcg", "μg", "µg" -> "µg"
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

    private fun mapClinicalRoute(rawRoute: String): AdministrationRoute {
        return when (rawRoute.trim().uppercase(Locale.ROOT)) {
            "ORAL" -> AdministrationRoute.ORAL
            "SUBLINGUAL" -> AdministrationRoute.SUBLINGUAL
            "BUCCAL" -> AdministrationRoute.BUCCAL
            "NASAL", "INSUFFLATED" -> AdministrationRoute.INSUFFLATED
            "RECTAL" -> AdministrationRoute.RECTAL
            "TRANSDERMAL", "TOPICAL", "OPHTHALMIC" -> AdministrationRoute.TRANSDERMAL
            "SUBCUTANEOUS" -> AdministrationRoute.SUBCUTANEOUS
            "INTRAMUSCULAR" -> AdministrationRoute.INTRAMUSCULAR
            "INTRAVENOUS" -> AdministrationRoute.INTRAVENOUS
            "INHALATION", "INHALED" -> AdministrationRoute.INHALED
            "SMOKED" -> AdministrationRoute.SMOKED
            else -> AdministrationRoute.ORAL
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
        if (hasAny("ANTICOAGULANT", "DOAC", "FACTOR_XA", "VITAMIN_K_ANTAGONIST", "THROMBIN")) cats.add("anticoagulant")
        if (hasAny("ANTIPLATELET", "P2Y12")) cats.add("antiplatelet")
        if (hasAny("ANTIHYPERTENSIVE", "ACEI", "ARB", "CCB", "BETA_BLOCKER", "DIURETIC")) cats.add("antihypertensive")
        if (hasAny("STATIN", "FIBRATE", "LIPID", "HMG_COA")) cats.add("lipid-lowering")
        if (hasAny("ANTIARRHYTHMIC", "ORGANIC_NITRATE", "CARDIAC", "VASODILATOR", "PULMONARY_ANTIHYPERTENSIVE")) cats.add("cardiovascular")
        if (hasAny("ANTIDIABETIC", "INSULIN", "SGLT2", "GLP1", "DPP4", "BIGUANIDE", "SULFONYLUREA", "MEGLITINIDE", "ALPHA_GLUCOSIDASE", "THIAZOLIDINEDIONE")) cats.add("antidiabetic")
        if (hasAny("NSAID", "GLUCOCORTICOID", "CORTICOSTEROID", "ANTIGOUT")) cats.add("anti-inflammatory")
        if (hasAny("ANALGESIC", "OPIOID")) cats.add("analgesic")
        if (hasAny("OPIOID")) cats.add("opioid")
        if (hasAny("PPI", "PCAB", "H2_ANTAGONIST", "ACID_SUPPRESSANT", "ANTIEMETIC", "PROKINETIC", "ANTIDIARRHEAL", "BILE_ACID", "HEPATOPROTECTIVE")) cats.add("gastrointestinal")
        if (hasAny("BRONCHODILATOR", "SABA", "LABA", "SAMA", "LAMA", "MUCOLYTIC", "EXPECTORANT", "LEUKOTRIENE", "ANTITUSSIVE")) cats.add("respiratory")
        if (hasAny("ANTIHISTAMINE")) cats.add("antihistamine")
        if (hasAny("ANTIDEPRESSANT", "SSRI", "SNRI", "TCA", "MAOI", "SPARI", "NDRI", "SARI", "NASSA")) cats.add("antidepressant")
        if (hasAny("ANTIPSYCHOTIC")) cats.add("antipsychotic")
        if (hasAny("BENZODIAZEPINE")) cats.add("benzodiazepine")
        if (hasAny("ANXIOLYTIC")) cats.add("anxiolytic")
        if (hasAny("HYPNOTIC", "SEDATIVE", "Z_DRUG", "BARBITURATE")) cats.add("sedative")
        if (hasAny("ANTICONVULSANT", "ANTIEPILEPTIC")) cats.add("anticonvulsant")
        if (hasAny("ANTIMIGRAINE", "TRIPTAN", "CGRP")) cats.add("antimigraine")
        if (hasAny("ANTIPARKINSONIAN", "DOPAMINE_AGONIST", "COMT_INHIBITOR")) cats.add("antiparkinsonian")
        if (hasAny("MUSCLE_RELAXANT")) cats.add("muscle-relaxant")
        if (hasAny("IMMUNOSUPPRESSANT", "CALCINEURIN", "MTOR", "IMPDH")) cats.add("immunosuppressant")
        if (hasAny("THYROID", "ANTITHYROID", "BISPHOSPHONATE", "HRT", "PROGESTIN", "ESTROGEN", "ANDROGEN", "ANTIANDROGEN", "SERM")) cats.add("endocrine")
        if (hasAny("PDE5", "BETA3_AGONIST", "ALPHA_BLOCKER", "5_ALPHA_REDUCTASE")) cats.add("urologic")
        if (hasAny("LOCAL_ANESTHETIC", "ANESTHETIC")) cats.add("anesthetic")
        if (hasAny("VITAMIN", "MINERAL", "ANTIOXIDANT", "FLAVONOID")) cats.add("vitamin-supplement")
        if (hasAny("NOOTROPIC", "CHOLINESTERASE", "ANTI_DEMENTIA")) cats.add("nootropic")

        // ATC 首字母兜底分类
        val atc = atcCode?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (cats.isEmpty() && atc.isNotEmpty()) {
            when (atc.first()) {
                'A' -> cats.add("gastrointestinal")
                'B' -> cats.add("anticoagulant")
                'C' -> cats.add("cardiovascular")
                'G' -> cats.add("urologic")
                'H' -> cats.add("endocrine")
                'J' -> cats.add("antibiotic")
                'L' -> cats.add("immunosuppressant")
                'M' -> cats.add("anti-inflammatory")
                'N' -> cats.add("clinical")
                'R' -> cats.add("respiratory")
            }
        }
        cats.add("clinical")
        return cats.take(4)
    }

    private fun buildInteractionsForMoiety(
        moiety: ActiveMoietyDto,
        classCodes: List<String>,
        rules: List<DrugInteractionRuleDto>,
        moietiesById: Map<String, ActiveMoietyDto>,
        isZh: Boolean
    ): Interactions? {
        val midLower = moiety.moietyId.lowercase(Locale.ROOT)
        val upperClasses = classCodes.map { it.trim().uppercase(Locale.ROOT) }.toSet()
        val cypSubstrates = parseCypMap(moiety.cyp450ProfileJson)["substrates"]
            .orEmpty().map { it.trim().uppercase(Locale.ROOT) }.toSet()

        val dangerous = LinkedHashSet<String>()
        val unsafe = LinkedHashSet<String>()
        val uncertain = LinkedHashSet<String>()

        fun matches(type: InteractionTargetType, id: String): Boolean = when (type) {
            InteractionTargetType.MOIETY -> id.trim().lowercase(Locale.ROOT) == midLower
            InteractionTargetType.PHARMA_CLASS -> id.trim().uppercase(Locale.ROOT) in upperClasses
            InteractionTargetType.CYP_SUBSTRATE -> id.trim().uppercase(Locale.ROOT) in cypSubstrates
        }

        for (rule in rules) {
            val hitSubject = matches(rule.subjectType, rule.subjectId)
            val hitObject = matches(rule.objectType, rule.objectId)
            if (!hitSubject && !hitObject) continue

            val otherLabel = if (hitSubject && !hitObject) {
                formatTargetLabel(rule.objectType, rule.objectId, moietiesById, isZh)
            } else if (hitObject && !hitSubject) {
                formatTargetLabel(rule.subjectType, rule.subjectId, moietiesById, isZh)
            } else {
                formatTargetLabel(rule.objectType, rule.objectId, moietiesById, isZh)
            }

            val summary = rule.localizedSummary(isZh).trim()
            val entry = if (summary.isNotEmpty()) "$otherLabel ($summary)" else otherLabel
            when (rule.severityLevel) {
                InteractionSeverityLevel.DANGEROUS -> dangerous.add(entry)
                InteractionSeverityLevel.UNSAFE -> unsafe.add(entry)
                InteractionSeverityLevel.CAUTION,
                InteractionSeverityLevel.INFO -> uncertain.add(entry)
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
        rules: List<DrugInteractionRuleDto>,
        moietiesById: Map<String, ActiveMoietyDto>,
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
                rules = rules,
                moietiesById = moietiesById,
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
        moietiesById: Map<String, ActiveMoietyDto>,
        isZh: Boolean
    ): String {
        return when (type) {
            InteractionTargetType.MOIETY -> moietiesById[id]?.localizedName(isZh)
                ?: id.removePrefix("moi:").replace('_', ' ')
            InteractionTargetType.PHARMA_CLASS -> localizePharmaClass(id, isZh)
            InteractionTargetType.CYP_SUBSTRATE -> if (isZh) "$id 底物" else "$id substrates"
        }
    }

    private fun buildPharmacokineticsForMoiety(
        moiety: ActiveMoietyDto,
        formulations: List<ClinicalFormulationDto>,
        metabolites: List<ActiveMetaboliteDto>,
        brands: List<String>,
        isZh: Boolean
    ): Pharmacokinetics? {
        val primary = formulations.firstOrNull()
        val hl = moiety.referenceHalfLifeHours ?: primary?.halfLifeHours
        val tMax = primary?.tmaxHours
        val bioFraction = formulations.firstNotNullOfOrNull { it.bioavailabilityFraction }
        val cypMap = parseCypMap(moiety.cyp450ProfileJson)
        val cypTags = buildCypDisplayList(cypMap, isZh)
        val receptors = parseStringArray(moiety.receptorProfileJson).map { target ->
            ReceptorTarget(
                target = target.replace('_', ' '),
                action = if (isZh) "药理靶点" else "Target"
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
            .joinToString(if (isZh) "、" else ", ")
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
            receptorTargets = receptors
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
            .joinToString(if (isZh) "、" else ", ")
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
        val parts = ArrayList<String>()
        if (isZh) {
            val classText = classCodes.take(3).joinToString(" / ") { localizePharmaClass(it, true) }
            if (classText.isNotEmpty()) parts.add("药理分类：$classText")
            moiety.atcCode?.takeIf { it.isNotBlank() }?.let { parts.add("WHO ATC：$it") }
            val forms = formulations.map { "${it.dosageForm}(${it.releaseMechanism.name})" }.distinct().take(4)
            if (forms.isNotEmpty()) parts.add("收录剂型：${forms.joinToString("、")}")
        } else {
            val classText = classCodes.take(3).joinToString(" / ") { localizePharmaClass(it, false) }
            if (classText.isNotEmpty()) parts.add("Pharmacologic Class: $classText")
            moiety.atcCode?.takeIf { it.isNotBlank() }?.let { parts.add("WHO ATC: $it") }
            val forms = formulations.map { "${it.localizedGenericName(false)} (${it.releaseMechanism.name})" }.distinct().take(3)
            if (forms.isNotEmpty()) parts.add("Catalog Formulations: ${forms.joinToString("; ")}")
        }
        return parts.joinToString(if (isZh) "。" else ". ")
    }

    private fun buildCompoundSummary(
        primary: ClinicalFormulationDto,
        compMoieties: List<ActiveMoietyDto>,
        isTcm: Boolean,
        isZh: Boolean
    ): String {
        val compNames = compMoieties.joinToString(if (isZh) " + " else " + ") { it.localizedName(isZh) }
        return if (isZh) {
            val prefix = if (isTcm) "中成药/中西复方制剂" else "临床复方制剂"
            if (compNames.isNotEmpty()) "$prefix，包含活性组分：$compNames。" else "$prefix（${primary.dosageForm}）。"
        } else {
            val prefix = if (isTcm) "Traditional patent / herb-chemical compound formulation" else "Clinical combination formulation"
            if (compNames.isNotEmpty()) "$prefix containing: $compNames." else "$prefix (${primary.releaseMechanism.name})."
        }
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

            val bounds = ArrayList<String>()
            f.maxSingleDoseMg?.let {
                bounds.add(if (isZh) "单次参考上限 ${formatNumber(it)} mg" else "Max single ${formatNumber(it)} mg")
            }
            f.maxDailyDoseMg?.let {
                bounds.add(if (isZh) "每日参考上限 ${formatNumber(it)} mg" else "Max daily ${formatNumber(it)} mg")
            }
            f.minIntervalHours?.let {
                bounds.add(if (isZh) "最短间隔 ${formatNumber(it)}h" else "Min interval ${formatNumber(it)}h")
            }
            localizeFoodEffect(f.foodEffect, isZh)?.let { bounds.add(it) }

            val title = f.localizedGenericName(isZh)
            val detail = buildString {
                append("• ")
                append(title)
                if (strengthDesc.isNotEmpty()) append(" [$strengthDesc]")
                if (bounds.isNotEmpty()) {
                    append(if (isZh) "：" else ": ")
                    append(bounds.joinToString(if (isZh) "，" else ", "))
                }
            }
            lines.add(detail)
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
            sections.add(if (isZh) "禁忌与警示：$it" else "Contraindications & Warnings: $it")
        }
        moiety.localizedHepaticRenalWarning(isZh)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sections.add(if (isZh) "肝肾功能提示：$it" else "Hepatic/Renal: $it")
        }
        moiety.localizedPregnancyLactationWarning(isZh)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sections.add(if (isZh) "妊娠与哺乳：$it" else "Pregnancy & Lactation: $it")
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

    private fun localizeFoodEffect(effect: FoodEffect, isZh: Boolean): String? = when (effect) {
        FoodEffect.TAKE_WITH_FOOD -> if (isZh) "宜随餐服" else "Take with food"
        FoodEffect.EMPTY_STOMACH -> if (isZh) "宜空腹服" else "Take on empty stomach"
        FoodEffect.HIGH_FAT_INCREASES -> if (isZh) "高脂餐显著增加吸收" else "High-fat meal increases absorption"
        FoodEffect.NONE, FoodEffect.UNKNOWN -> null
    }

    private fun localizePharmaClass(code: String, isZh: Boolean): String {
        val norm = code.trim().uppercase(Locale.ROOT)
        if (!isZh) {
            return norm.replace('_', ' ').lowercase(Locale.ROOT)
                .split(' ')
                .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase(Locale.ROOT) } }
        }
        return when (norm) {
            "NSAID" -> "非甾体抗炎药 (NSAID)"
            "SSRI" -> "SSRI 抗抑郁药"
            "SNRI" -> "SNRI 抗抑郁药"
            "TCA" -> "三环类抗抑郁药 (TCA)"
            "MAOI", "MAOI_B", "RIMA" -> "单胺氧化酶抑制剂 (MAOI)"
            "OPIOID", "OPIOID_ANALGESIC" -> "阿片类镇痛药"
            "BENZODIAZEPINE" -> "苯二氮䓬类"
            "Z_DRUG" -> "Z 类催眠药"
            "BARBITURATE" -> "巴比妥类"
            "CNS_DEPRESSANT" -> "中枢抑制剂"
            "DOAC", "FACTOR_XA_INHIBITOR" -> "直接口服抗凝药 (DOAC)"
            "ANTICOAGULANT" -> "抗凝血药"
            "ANTIPLATELET", "P2Y12_INHIBITOR" -> "抗血小板药"
            "ACEI" -> "ACEI 降压药"
            "ARB" -> "ARB 降压药"
            "BETA_BLOCKER" -> "β 受体阻滞剂"
            "CCB_DIHYDROPYRIDINE" -> "二氢吡啶类钙通道阻滞剂"
            "CCB_NON_DIHYDROPYRIDINE" -> "非二氢吡啶类钙通道阻滞剂"
            "LOOP_DIURETIC" -> "袢利尿剂"
            "THIAZIDE_DIURETIC" -> "噻嗪类利尿剂"
            "POTASSIUM_SPARING_DIURETIC" -> "保钾利尿剂"
            "STATIN", "HMG_COA_REDUCTASE_INHIBITOR", "HMG_COA_INHIBITOR" -> "他汀类降脂药"
            "FIBRATE" -> "贝特类降脂药"
            "ORGANIC_NITRATE" -> "有机硝酸酯"
            "PDE5_INHIBITOR" -> "PDE5 抑制剂"
            "PPI" -> "质子泵抑制剂 (PPI)"
            "PCAB" -> "钾离子竞争性酸阻滞剂 (P-CAB)"
            "H2_ANTAGONIST" -> "H2 受体拮抗剂"
            "SGLT2_INHIBITOR" -> "SGLT2 抑制剂"
            "GLP1_RA" -> "GLP-1 受体激动剂"
            "DPP4_INHIBITOR" -> "DPP-4 抑制剂"
            "SULFONYLUREA" -> "磺脲类降糖药"
            "FLUOROQUINOLONE" -> "氟喹诺酮类抗菌药"
            "MACROLIDE" -> "大环内酯类抗菌药"
            "BETA_LACTAM_ANTIBIOTIC" -> "β-内酰胺类抗菌药"
            "TETRACYCLINE_ANTIBIOTIC" -> "四环素类抗菌药"
            "AZOLE_ANTIFUNGAL" -> "三唑类抗真菌药"
            "GLUCOCORTICOID", "CORTICOSTEROID" -> "糖皮质激素"
            "IMMUNOSUPPRESSANT", "CALCINEURIN_INHIBITOR" -> "免疫抑制剂"
            "QT_PROLONGING" -> "致 QT 延长药物"
            "SEROTONERGIC" -> "血清素能药物"
            "CYP3A4_STRONG_INHIBITOR" -> "强效 CYP3A4 抑制剂"
            "CYP3A4_MODERATE_INHIBITOR" -> "中度 CYP3A4 抑制剂"
            "CYP3A4_STRONG_INDUCER", "CYP_INDUCER" -> "强效 CYP 酶诱导剂"
            "CYP2D6_STRONG_INHIBITOR" -> "强效 CYP2D6 抑制剂"
            "CYP1A2_STRONG_INHIBITOR" -> "强效 CYP1A2 抑制剂"
            "CYP2C19_STRONG_INHIBITOR" -> "强效 CYP2C19 抑制剂"
            "ANTICONVULSANT" -> "抗癫痫药"
            "TRIPTAN" -> "曲普坦类抗偏头痛药"
            "ANTIHISTAMINE_2ND", "ANTIHISTAMINE_1ST" -> "抗组胺药"
            else -> norm.replace('_', ' ')
        }
    }

    private fun buildCypDisplayList(cypMap: Map<String, List<String>>, isZh: Boolean): List<String> {
        val out = ArrayList<String>()
        val labels = if (isZh) {
            listOf(
                "substrates" to "底物",
                "strongInhibitors" to "强抑制",
                "moderateInhibitors" to "中度抑制",
                "weakInhibitors" to "弱抑制",
                "strongInducers" to "强诱导",
                "moderateInducers" to "中度诱导"
            )
        } else {
            listOf(
                "substrates" to "substrate",
                "strongInhibitors" to "strong inhibitor",
                "moderateInhibitors" to "moderate inhibitor",
                "weakInhibitors" to "weak inhibitor",
                "strongInducers" to "strong inducer",
                "moderateInducers" to "moderate inducer"
            )
        }
        for ((key, tag) in labels) {
            val enzymes = cypMap[key].orEmpty()
            if (enzymes.isNotEmpty()) {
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
        if (s.length < 2 || s.length > 48) return false
        if (s.contains('\'')) return false
        val hasZh = CJK_REGEX.containsMatchIn(s)
        if (!hasZh && s.all { it.isLowerCase() } && s.length <= 8 && !s.contains(' ')) return false
        return true
    }

    private fun formatHours(hours: Double, isZh: Boolean): String {
        val s = formatNumber(hours)
        return if (isZh) "${s} 小时" else "$s h"
    }

    private fun formatNumber(v: Double): String {
        val rounded = v.roundToInt().toDouble()
        return if (kotlin.math.abs(v - rounded) < 1e-6) {
            rounded.toInt().toString()
        } else {
            String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')
        }
    }
}
