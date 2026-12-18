package com.isaakhanimann.journal.data.i18n

import com.isaakhanimann.journal.data.substances.AdministrationRoute
import java.util.Locale

/**
 * 常用药品计数/剂量单位与默认个人档案名的纯 JVM 双语辅助工具。
 *
 * 兼容历史已落盘中文值（如 `'片'`、`'粒'`、`profile_id = "self"` + `'本人'`），
 * 不破坏旧数据库与旧备份数据。
 */
object UnitAndProfileLocalization {

    const val DEFAULT_PROFILE_STORAGE_NAME = "本人"

    private data class UnitPair(
        val code: String,
        val zh: String,
        val en: String,
        val aliases: Set<String>,
    )

    private val unitTable: List<UnitPair> = listOf(
        UnitPair("tablet", "片", "tablet", setOf("片", "tablet", "tablets", "tab", "tabs", "片 (tablet)")),
        UnitPair("capsule", "粒", "capsule", setOf("粒", "胶囊", "capsule", "capsules", "cap", "caps")),
        UnitPair("sachet", "袋", "sachet", setOf("袋", "包", "sachet", "sachets", "packet", "packets")),
        UnitPair("ampoule", "支", "ampoule", setOf("支", "ampoule", "ampoules", "amp", "vial", "vials")),
        UnitPair("bottle", "瓶", "bottle", setOf("瓶", "bottle", "bottles")),
        UnitPair("box", "盒", "box", setOf("盒", "box", "boxes")),
        UnitPair("patch", "贴", "patch", setOf("贴", "片贴", "patch", "patches")),
        UnitPair("drop", "滴", "drop", setOf("滴", "drop", "drops")),
        UnitPair("pill", "丸", "pill", setOf("丸", "pill", "pills")),
        UnitPair("spray", "喷", "spray", setOf("喷", "按", "spray", "sprays", "puff", "puffs")),
        UnitPair("mL", "毫升", "mL", setOf("毫升", "ml", "mL")),
        UnitPair("L", "升", "L", setOf("升", "l", "L", "liter", "liters")),
        UnitPair("IU", "国际单位", "IU", setOf("国际单位", "iu", "IU")),
        UnitPair("blister", "板", "blister", setOf("板", "blister", "blisters")),
        UnitPair("pack", "盒", "pack", setOf("pack", "packs")),
        UnitPair("mg", "毫克", "mg", setOf("毫克", "mg")),
        UnitPair("mcg", "微克", "mcg", setOf("微克", "mcg", "µg", "μg", "ug")),
        UnitPair("g", "克", "g", setOf("克", "g", "gram", "grams")),
        UnitPair("seeds", "粒", "seeds", setOf("seeds", "seed", "粒 (seeds)")),
    )

    private val aliasToUnitPair: Map<String, UnitPair> = buildMap {
        for (pair in unitTable) {
            putIfAbsent(pair.code.lowercase(Locale.ROOT), pair)
            putIfAbsent(pair.zh.lowercase(Locale.ROOT), pair)
            putIfAbsent(pair.en.lowercase(Locale.ROOT), pair)
            for (alias in pair.aliases) {
                putIfAbsent(alias.lowercase(Locale.ROOT), pair)
            }
        }
    }

    private val CJK_REGEX = Regex("[\u4E00-\u9FFF]")
    private val PERCENT_ENCODED_UTF8_CJK_REGEX = Regex("%[Ee][4-9]%[89ABab][0-9A-Fa-f]%[89ABab][0-9A-Fa-f]")

    /**
     * 将常见中英文单位别名归一化为标准英文代码（如 `"片"` -> `"tablet"`、`"mg"` -> `"mg"`）。
     * 未命中的自定义单位去首尾空白后原样返回。
     */
    fun normalizeUnitCode(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val matched = aliasToUnitPair[trimmed.lowercase(Locale.ROOT)]
        return matched?.code ?: trimmed
    }

    /**
     * 按目标语言将常见单位字符串本地化展示；未知自定义单位原样透传。
     */
    fun localizeUnit(raw: String, isZh: Boolean): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val matched = aliasToUnitPair[trimmed.lowercase(Locale.ROOT)] ?: return trimmed
        return if (isZh) matched.zh else matched.en
    }

    /**
     * 解析个人档案显示名称：
     * - 当 `profileId == "self"` 且存储名称为空、`"本人"` 或 `"Self"`（忽略大小写）时，
     *   按当前语言返回 `"本人"` 或 `"Self"`；
     * - 若用户已自定义改名（或非 `self` 档案），严格原样展示。
     */
    fun resolveProfileDisplayName(
        profileId: String,
        storedName: String,
        isZh: Boolean,
    ): String {
        val trimmed = storedName.trim()
        val isDefaultSelfName = profileId == "self" && (
            trimmed.isEmpty() ||
                trimmed == "本人" ||
                trimmed.equals("self", ignoreCase = true)
            )
        return if (isDefaultSelfName) {
            if (isZh) "本人" else "Self"
        } else {
            trimmed
        }
    }

    private val ROUTE_BIOAVAILABILITY_KEYWORDS: Map<AdministrationRoute, List<String>> = mapOf(
        AdministrationRoute.ORAL to listOf("口服", "oral"),
        AdministrationRoute.SUBLINGUAL to listOf("舌下", "sublingual"),
        AdministrationRoute.BUCCAL to listOf("颊", "口腔黏膜", "口腔粘膜", "buccal"),
        AdministrationRoute.INSUFFLATED to listOf("鼻吸", "鼻腔", "鼻用", "snort", "insufflat"),
        AdministrationRoute.RECTAL to listOf("直肠", "塞肛", "肛门", "rectal"),
        AdministrationRoute.TRANSDERMAL to listOf("透皮", "经皮", "贴剂", "transdermal"),
        AdministrationRoute.SUBCUTANEOUS to listOf("皮下", "subcutaneous"),
        AdministrationRoute.INTRAMUSCULAR to listOf("肌注", "肌内", "intramuscular"),
        AdministrationRoute.INTRAVENOUS to listOf("静脉", "intravenous"),
        AdministrationRoute.SMOKED to listOf("抽吸", "烟吸", "吸食", "雾化", "smok", "vapor"),
        AdministrationRoute.INHALED to listOf("吸入", "inhal"),
    )

    fun routeBioavailabilityKeywords(route: AdministrationRoute): List<String> =
        ROUTE_BIOAVAILABILITY_KEYWORDS[route].orEmpty()

    /**
     * 判断外部参考链接是否指向中文源（含汉字、UTF-8 百分号编码中文路径或 FreeODwiki 域名）。
     */
    fun isChineseReferenceUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.contains("freeodwiki", ignoreCase = true)) return true
        if (CJK_REGEX.containsMatchIn(trimmed)) return true
        if (PERCENT_ENCODED_UTF8_CJK_REGEX.containsMatchIn(trimmed)) return true
        return false
    }

    /**
     * 构造包含明确临床作用方向（强/中度抑制或诱导）的 CYP 交互中文摘要。
     */
    fun formatCypInteractionSummaryZh(
        perpetratorZh: String,
        enzymeCode: String,
        victimZh: String,
        isInduction: Boolean,
        isStrong: Boolean,
    ): String {
        val directionZh = when {
            isInduction && isStrong -> "强诱导"
            isInduction -> "中度诱导"
            isStrong -> "强抑制"
            else -> "中度抑制"
        }
        return "$perpetratorZh $directionZh $enzymeCode，可能影响 $victimZh 代谢清除（非处方参考）"
    }

    private val CLINICAL_CATEGORY_DESCRIPTIONS: Map<String, Pair<String, String>> = mapOf(
        "clinical" to (
            "来自离线临床药理只读库的规范临床药物，包含剂型、安全边界与临床药代动力学参考。" to
                "Standardized clinical medications from the offline pharmacological catalog with dosage forms, safety bounds, and PK profiles."
            ),
        "cardiovascular" to (
            "作用于心脏与血管系统的临床药物，包括抗心律失常、扩冠、降压与调脂药物。" to
                "Medications acting on the heart and vascular system, including antiarrhythmics, vasodilators, and cardiovascular agents."
            ),
        "antihypertensive" to (
            "用于控制高血压与心血管负荷的降压药（如 ACEI、ARB、CCB、β 阻滞剂及利尿剂）。" to
                "Antihypertensive agents including ACE inhibitors, ARBs, calcium channel blockers, beta-blockers, and diuretics."
            ),
        "anticoagulant" to (
            "抑制凝血因子或凝血级联的抗凝血药物（如华法林、DOAC 等），需严密监测出血风险。" to
                "Anticoagulants inhibiting clotting factors or coagulation cascades (e.g., warfarin, DOACs) requiring bleeding precautions."
            ),
        "antiplatelet" to (
            "抑制血小板聚集的抗血小板药物（如阿司匹林、氯吡格雷、替格瑞洛等）。" to
                "Antiplatelet drugs that inhibit platelet aggregation (e.g., aspirin, clopidogrel, ticagrelor)."
            ),
        "lipid-lowering" to (
            "调节血脂与降低胆固醇/甘油三酯的药物（如他汀类、贝特类、依折麦布等）。" to
                "Lipid-modifying agents such as statins, fibrates, and cholesterol absorption inhibitors."
            ),
        "antidiabetic" to (
            "用于糖尿病血糖管理的口服降糖药、GLP-1 受体激动剂与胰岛素制剂。" to
                "Glucose-lowering medications including oral antidiabetics, GLP-1 receptor agonists, and insulins."
            ),
        "antibiotic" to (
            "用于治疗细菌感染的抗菌药物（如青霉素类、头孢菌素、大环内酯、氟喹诺酮与四环素类）。" to
                "Antibacterial agents including penicillins, cephalosporins, macrolides, fluoroquinolones, and tetracyclines."
            ),
        "antiviral" to (
            "抑制病毒复制的抗病毒药物（如核苷类似物、神经氨酸酶抑制剂与蛋白酶抑制剂）。" to
                "Antiviral agents inhibiting viral replication across herpesvirus, influenza, hepatitis, and HIV indications."
            ),
        "antifungal" to (
            "用于深部或浅部真菌感染的抗真菌药物（如唑类与烯丙胺类）。" to
                "Antifungal medications including triazoles and allylamines; many carry notable CYP450 interactions."
            ),
        "analgesic" to (
            "用于缓解疼痛或退热的镇痛解热药物（含非阿片类解热镇痛药与 NSAIDs）。" to
                "Analgesic and antipyretic medications for pain and fever management."
            ),
        "anti-inflammatory" to (
            "非甾体抗炎药（NSAIDs）及糖皮质激素等抗炎免疫调节药物。" to
                "Anti-inflammatory agents including NSAIDs and systemic corticosteroids."
            ),
        "gastrointestinal" to (
            "作用于消化系统的药物，包括抑酸药（PPI/P-CAB/H2RA）、止吐促动力药与护肝利胆药。" to
                "Gastrointestinal agents including acid suppressants (PPIs, P-CABs, H2RAs), antiemetics, and hepatobiliary therapies."
            ),
        "respiratory" to (
            "用于哮喘、COPD、咳嗽及祛痰的呼吸系统药物（支气管扩张剂、吸入激素与黏液溶解剂）。" to
                "Respiratory therapies including bronchodilators, inhaled corticosteroids, and mucolytic expectorants."
            ),
        "antihistamine" to (
            "用于过敏性鼻炎、荨麻疹及过敏反应的 H1 抗组胺药物。" to
                "H1 antihistamines used for allergic rhinitis, urticaria, and allergic reactions."
            ),
        "endocrine" to (
            "内分泌与代谢调节药物，包括甲状腺用药、糖皮质激素、骨代谢与性激素制剂。" to
                "Endocrine and metabolic medications including thyroid therapies, corticosteroids, bone agents, and hormones."
            ),
        "immunosuppressant" to (
            "用于器官移植抗排斥及自身免疫病的窄治疗窗免疫抑制剂，须严密监测血药浓度与交互。" to
                "Narrow-therapeutic-index immunosuppressants for transplant rejection and autoimmune conditions."
            ),
        "anticonvulsant" to (
            "用于癫痫控制及神经病理性疼痛的抗癫痫/抗惊厥药物。" to
                "Antiepileptic and anticonvulsant medications."
            ),
        "antimigraine" to (
            "用于偏头痛急性发作止痛或预防治疗的曲普坦类与 CGRP 受体拮抗剂。" to
                "Acute and preventive migraine therapies including triptans and CGRP antagonists."
            ),
        "antiparkinsonian" to (
            "用于帕金森病的多巴胺能激动剂、COMT 抑制剂与 MAO-B 抑制剂。" to
                "Antiparkinsonian therapies including dopamine agonists, COMT inhibitors, and MAO-B inhibitors."
            ),
        "muscle-relaxant" to (
            "缓解骨骼肌痉挛与肌紧张的肌肉松弛药物。" to
                "Centrally or peripherally acting skeletal muscle relaxants."
            ),
        "urologic" to (
            "作用于泌尿生殖系统的临床药物（如前列腺增生、膀胱过度活动与 PDE5 抑制剂）。" to
                "Urologic medications including BPH, overactive bladder, and PDE5 inhibitor therapies."
            ),
        "anesthetic" to (
            "用于全身麻醉、程序镇静及区域神经阻滞的麻醉药物。" to
                "General, procedural, and local anesthetic medications."
            ),
        "vitamin-supplement" to (
            "临床维生素、矿物质及营养辅助制剂。" to
                "Clinical vitamins, mineral preparations, and nutritional adjuncts."
            ),
        "tcm-compound" to (
            "来自中成药扩展分片包的常用中成药与中西药复方制剂，标注含西药组分及重复用药提醒。" to
                "Traditional Chinese patent medicines and herb-chemical compound remedies from installed extension packs."
            ),
    )

    fun clinicalCategoryDescription(categoryKey: String, isZh: Boolean): String {
        val pair = CLINICAL_CATEGORY_DESCRIPTIONS[categoryKey]
        return when {
            pair != null -> if (isZh) pair.first else pair.second
            isZh -> "临床药理分类：$categoryKey"
            else -> "Clinical pharmacology category: $categoryKey"
        }
    }

    fun localizePharmaClass(code: String, isZh: Boolean): String {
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

    fun localizeClinicalFoodEffect(code: String, isZh: Boolean): String? = when (code) {
        "TAKE_WITH_FOOD" -> if (isZh) "宜随餐服" else "Take with food"
        "EMPTY_STOMACH" -> if (isZh) "宜空腹服" else "Take on empty stomach"
        "HIGH_FAT_INCREASES" -> if (isZh) "高脂餐显著增加吸收" else "High-fat meal increases absorption"
        else -> null
    }

    fun localizeClinicalCypRole(key: String, isZh: Boolean): String = when (key) {
        "substrates" -> if (isZh) "底物" else "substrate"
        "strongInhibitors" -> if (isZh) "强抑制" else "strong inhibitor"
        "moderateInhibitors" -> if (isZh) "中度抑制" else "moderate inhibitor"
        "weakInhibitors" -> if (isZh) "弱抑制" else "weak inhibitor"
        "strongInducers" -> if (isZh) "强诱导" else "strong inducer"
        "moderateInducers" -> if (isZh) "中度诱导" else "moderate inducer"
        else -> key
    }

    fun formatClinicalCypSubstrateLabel(enzyme: String, isZh: Boolean): String =
        if (isZh) "$enzyme 底物" else "$enzyme substrates"

    fun clinicalReceptorActionLabel(isZh: Boolean): String =
        if (isZh) "药理靶点" else "Target"

    fun formatClinicalHours(formattedNumber: String, isZh: Boolean): String =
        if (isZh) "$formattedNumber 小时" else "$formattedNumber h"

    fun clinicalListSeparator(isZh: Boolean): String =
        if (isZh) "、" else ", "

    fun formatClinicalMoietySummary(
        classText: String,
        atcCode: String?,
        formLabels: List<String>,
        isZh: Boolean
    ): String {
        val parts = ArrayList<String>()
        if (isZh) {
            if (classText.isNotEmpty()) parts.add("药理分类：$classText")
            atcCode?.takeIf { it.isNotBlank() }?.let { parts.add("WHO ATC：$it") }
            if (formLabels.isNotEmpty()) parts.add("收录剂型：${formLabels.joinToString("、")}")
            return parts.joinToString("。")
        }
        if (classText.isNotEmpty()) parts.add("Pharmacologic Class: $classText")
        atcCode?.takeIf { it.isNotBlank() }?.let { parts.add("WHO ATC: $it") }
        if (formLabels.isNotEmpty()) parts.add("Catalog Formulations: ${formLabels.joinToString("; ")}")
        return parts.joinToString(". ")
    }

    fun formatClinicalCompoundSummary(
        componentNames: String,
        dosageForm: String,
        releaseMechanism: String,
        isTcm: Boolean,
        isZh: Boolean
    ): String {
        return if (isZh) {
            val prefix = if (isTcm) "中成药/中西复方制剂" else "临床复方制剂"
            if (componentNames.isNotEmpty()) "$prefix，包含活性组分：$componentNames。" else "$prefix（$dosageForm）。"
        } else {
            val prefix = if (isTcm) "Traditional patent / herb-chemical compound formulation" else "Clinical combination formulation"
            if (componentNames.isNotEmpty()) "$prefix containing: $componentNames." else "$prefix ($releaseMechanism)."
        }
    }

    fun formatClinicalDoseBoundLine(
        title: String,
        strengthDesc: String,
        maxSingleFormatted: String?,
        maxDailyFormatted: String?,
        minIntervalFormatted: String?,
        foodLabel: String?,
        isZh: Boolean
    ): String {
        val bounds = ArrayList<String>()
        maxSingleFormatted?.let {
            bounds.add(if (isZh) "单次参考上限 $it mg" else "Max single $it mg")
        }
        maxDailyFormatted?.let {
            bounds.add(if (isZh) "每日参考上限 $it mg" else "Max daily $it mg")
        }
        minIntervalFormatted?.let {
            bounds.add(if (isZh) "最短间隔 ${it}h" else "Min interval ${it}h")
        }
        foodLabel?.let { bounds.add(it) }

        return buildString {
            append("• ")
            append(title)
            if (strengthDesc.isNotEmpty()) append(" [$strengthDesc]")
            if (bounds.isNotEmpty()) {
                append(if (isZh) "：" else ": ")
                append(bounds.joinToString(if (isZh) "，" else ", "))
            }
        }
    }

    fun formatClinicalRiskSection(kind: String, body: String, isZh: Boolean): String = when (kind) {
        "CONTRA" -> if (isZh) "禁忌与警示：$body" else "Contraindications & Warnings: $body"
        "HEP_RENAL" -> if (isZh) "肝肾功能提示：$body" else "Hepatic/Renal: $body"
        "PREG_LACT" -> if (isZh) "妊娠与哺乳：$body" else "Pregnancy & Lactation: $body"
        else -> body
    }
}
