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

    // 使用 ASCII 边界替代 \b，兼容 Android ICU 正则引擎下的中英粘连（如 "iv滴注"、"im给药"、"sc注射"）
    private val ROUTE_IM_REGEX = Regex("""(?<![A-Za-z0-9])(?:im|intramuscular)(?![A-Za-z0-9])""")
    private val ROUTE_IV_REGEX = Regex("""(?<![A-Za-z0-9])(?:iv|intravenous)(?![A-Za-z0-9])""")
    private val ROUTE_SC_REGEX = Regex("""(?<![A-Za-z0-9])(?:sc|subcutaneous)(?![A-Za-z0-9])""")

    private const val LIQUID_MASS_UNIT_PATTERN = "(?:mg|g|mcg|ug|μg|\u00B5g|毫克|微克|克)"
    private const val LIQUID_VOL_UNIT_PATTERN = "(?:ml|l|毫升|升)"
    private val LIQUID_CONC_UNIT_REGEX =
        Regex("""^($LIQUID_MASS_UNIT_PATTERN)/(\d+(?:\.\d+)?)?($LIQUID_VOL_UNIT_PATTERN)$""")
    private val LIQUID_VOL_COLON_MASS_REGEX =
        Regex("""(\d+(?:\.\d+)?)\s*($LIQUID_VOL_UNIT_PATTERN)\s*[:：]\s*(\d+(?:\.\d+)?)\s*($LIQUID_MASS_UNIT_PATTERN)""")
    private val LIQUID_MASS_SLASH_VOL_REGEX =
        Regex("""(\d+(?:\.\d+)?)\s*($LIQUID_MASS_UNIT_PATTERN)\s*[/／:：]\s*(\d+(?:\.\d+)?)?\s*($LIQUID_VOL_UNIT_PATTERN)""")
    private val LIQUID_PERCENT_WV_REGEX =
        Regex("""(?<![A-Za-z0-9.])(\d+(?:\.\d+)?)\s*%(?:\s*\(?w/v\)?)?""")

    fun convertMassUnitToMg(value: Double, rawUnit: String): Double? {
        if (!value.isFinite() || value <= 0.0) return null
        return when (rawUnit.trim().lowercase(Locale.ROOT)) {
            "mg", "毫克" -> value
            "g", "克" -> value * 1000.0
            "mcg", "ug", "μg", "\u00B5g", "微克" -> value / 1000.0
            else -> when (normalizeUnitCode(rawUnit).lowercase(Locale.ROOT)) {
                "mg" -> value
                "g" -> value * 1000.0
                "mcg" -> value / 1000.0
                else -> null
            }
        }
    }

    fun convertVolumeUnitToMl(value: Double, rawUnit: String): Double? {
        if (!value.isFinite() || value <= 0.0) return null
        return when (rawUnit.trim().lowercase(Locale.ROOT)) {
            "ml", "毫升" -> value
            "l", "升" -> value * 1000.0
            else -> when (normalizeUnitCode(rawUnit).lowercase(Locale.ROOT)) {
                "ml" -> value
                "l" -> value * 1000.0
                else -> null
            }
        }
    }

    fun parseLiquidConcentrationUnitMgPerMl(strengthValue: Double, rawUnit: String): Double? {
        if (!strengthValue.isFinite() || strengthValue <= 0.0) return null
        val compact = rawUnit.trim().lowercase(Locale.ROOT).replace(" ", "")
        if (compact == "%" || compact == "%w/v" || compact == "w/v%" || compact == "%(w/v)") {
            return (strengthValue * 10.0).takeIf { it.isFinite() && it > 0.0 }
        }
        val m = LIQUID_CONC_UNIT_REGEX.matchEntire(compact) ?: return null
        val massUnit = m.groupValues[1]
        val denomVal = m.groupValues[2].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val volUnit = m.groupValues[3]
        val massMg = convertMassUnitToMg(strengthValue, massUnit) ?: return null
        val volMl = convertVolumeUnitToMl(denomVal, volUnit) ?: return null
        return (massMg / volMl).takeIf { it.isFinite() && it > 0.0 }
    }

    fun parseLiquidSpecLabelConcentrationMgPerMl(specLabel: String): Double? {
        val text = specLabel.trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return null
        LIQUID_VOL_COLON_MASS_REGEX.find(text)?.let { m ->
            val vol = m.groupValues[1].toDoubleOrNull() ?: return@let
            val volUnit = m.groupValues[2]
            val mass = m.groupValues[3].toDoubleOrNull() ?: return@let
            val massUnit = m.groupValues[4]
            val volMl = convertVolumeUnitToMl(vol, volUnit) ?: return@let
            val massMg = convertMassUnitToMg(mass, massUnit) ?: return@let
            if (volMl > 0.0 && massMg > 0.0) return massMg / volMl
        }
        LIQUID_MASS_SLASH_VOL_REGEX.find(text)?.let { m ->
            val mass = m.groupValues[1].toDoubleOrNull() ?: return@let
            val massUnit = m.groupValues[2]
            val vol = m.groupValues[3].toDoubleOrNull() ?: 1.0
            val volUnit = m.groupValues[4]
            val volMl = convertVolumeUnitToMl(vol, volUnit) ?: return@let
            val massMg = convertMassUnitToMg(mass, massUnit) ?: return@let
            if (volMl > 0.0 && massMg > 0.0) return massMg / volMl
        }
        LIQUID_PERCENT_WV_REGEX.find(text)?.let { m ->
            val pct = m.groupValues[1].toDoubleOrNull() ?: return@let
            if (pct.isFinite() && pct > 0.0) return pct * 10.0
        }
        return null
    }

    fun routeBioavailabilityKeywords(route: AdministrationRoute): List<String> =
        ROUTE_BIOAVAILABILITY_KEYWORDS[route].orEmpty()

    fun resolveAdministrationRoute(routeRaw: String?): AdministrationRoute {
        val norm = routeRaw?.trim()?.lowercase(Locale.ROOT) ?: return AdministrationRoute.ORAL
        return when {
            norm.contains("sublingual") || norm.contains("舌下") -> AdministrationRoute.SUBLINGUAL
            norm.contains("buccal") || norm.contains("颊") -> AdministrationRoute.BUCCAL
            norm.contains("transdermal") || norm.contains("patch") || norm.contains("透皮") || norm.contains("贴") -> AdministrationRoute.TRANSDERMAL
            ROUTE_IM_REGEX.containsMatchIn(norm) || norm.contains("肌注") || norm.contains("肌内") -> AdministrationRoute.INTRAMUSCULAR
            ROUTE_IV_REGEX.containsMatchIn(norm) || norm.contains("静脉") -> AdministrationRoute.INTRAVENOUS
            ROUTE_SC_REGEX.containsMatchIn(norm) || norm.contains("皮下") -> AdministrationRoute.SUBCUTANEOUS
            norm.contains("nasal") || norm.contains("insufflat") || norm.contains("滴鼻") || norm.contains("鼻喷") -> AdministrationRoute.INSUFFLATED
            norm.contains("inhal") || norm.contains("吸入") -> AdministrationRoute.INHALED
            norm.contains("smok") || norm.contains("抽吸") -> AdministrationRoute.SMOKED
            norm.contains("rectal") || norm.contains("直肠") || norm.contains("肛") -> AdministrationRoute.RECTAL
            else -> AdministrationRoute.ORAL
        }
    }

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
        "oncology" to (
            "用于恶性肿瘤化疗、靶向治疗及内分泌治疗的抗肿瘤临床药物。" to
                "Antineoplastic medications including chemotherapy, targeted kinase inhibitors, monoclonal antibodies, and endocrine oncology agents."
            ),
        "hematologic" to (
            "作用于血液与造血系统的药物，包括抗贫血药、止血药、溶栓药及造血生长因子。" to
                "Hematologic medications acting on blood and blood-forming organs, including antianemics, hemostatics, and thrombolytics."
            ),
        "dermatologic" to (
            "用于皮肤病与局部炎症治疗的皮肤科用药（含维A酸类、外用激素与局部抗感染剂）。" to
                "Dermatological preparations for skin conditions, including retinoids, topical corticosteroids, and antimicrobials."
            ),
        "antiparasitic" to (
            "用于原虫、疟原虫及蠕虫感染的抗寄生虫临床药物。" to
                "Antiparasitic medications for protozoal, malarial, and helminthic infections."
            ),
        "ophthalmic-otic" to (
            "用于眼科与耳鼻喉局部治疗的感觉器官临床用药（如抗青光眼滴眼液与眼耳抗炎剂）。" to
                "Ophthalmic and otic medications for sensory organ care, including antiglaucoma and topical anti-inflammatory drops."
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

    private val ATC_CODE_REGEX = Regex("^[A-Z]\\d{2}[A-Z]{0,2}$")

    private val DOSAGE_FORM_BILINGUAL: List<Pair<String, String>> = listOf(
        "片剂" to "Tablet",
        "缓释片" to "Extended-Release Tablet",
        "微囊缓释片" to "Extended-Release Microcapsule Tablet",
        "双相缓释片" to "Biphasic Extended-Release Tablet",
        "控释片" to "Controlled-Release Tablet",
        "渗透泵控释片" to "Osmotic Controlled-Release Tablet",
        "迟释片" to "Delayed-Release Tablet",
        "肠溶片" to "Enteric-Coated Tablet",
        "肠溶口崩片" to "Enteric-Coated ODT",
        "口崩片" to "Orally Disintegrating Tablet",
        "分散片" to "Dispersible Tablet",
        "咀嚼片" to "Chewable Tablet",
        "泡腾片" to "Effervescent Tablet",
        "舌下片" to "Sublingual Tablet",
        "舌下膜剂" to "Sublingual Film",
        "含片" to "Lozenge",
        "薄膜衣片" to "Film-Coated Tablet",
        "口服常释制剂" to "Immediate-Release Oral Formulation",
        "常规口服制剂" to "Standard Oral Formulation",
        "口服促进吸收片" to "Absorption-Enhanced Oral Tablet",
        "胶囊" to "Capsule",
        "缓释胶囊" to "Extended-Release Capsule",
        "控释胶囊" to "Controlled-Release Capsule",
        "肠溶胶囊" to "Enteric-Coated Capsule",
        "肠溶缓释胶囊" to "Enteric Extended-Release Capsule",
        "软胶囊" to "Soft Capsule",
        "口服软胶囊剂" to "Oral Soft Capsule",
        "注射液" to "Injection",
        "注射用粉针" to "Powder for Injection",
        "注射用冻干粉" to "Lyophilized Powder for Injection",
        "注射用浓溶液/冻干粉" to "Concentrate/Powder for Injection",
        "预充注射笔" to "Pre-filled Injection Pen",
        "长效注射液" to "Long-Acting Injection",
        "油性长效注射液" to "Depot Oil Injection",
        "长效储库注射液" to "Depot Injection",
        "皮下长效储库注射液" to "Subcutaneous Depot Injection",
        "长效肌内注射混悬液" to "Long-Acting IM Injectable Suspension",
        "长效混悬注射剂" to "Long-Acting Injectable Suspension",
        "长效微球注射剂" to "Long-Acting Microsphere Injection",
        "缓释微球肌内注射剂" to "Extended-Release Microsphere IM Injection",
        "微球注射剂" to "Microsphere Injection",
        "混悬注射液" to "Injectable Suspension",
        "口服液" to "Oral Solution",
        "口服溶液" to "Oral Solution",
        "口服液/片剂" to "Oral Solution / Tablet",
        "溶液剂" to "Solution",
        "混悬液" to "Suspension",
        "糖浆剂" to "Syrup",
        "颗粒剂" to "Granules",
        "肠溶颗粒剂" to "Enteric-Coated Granules",
        "散剂" to "Powder",
        "干混悬剂" to "Dry Suspension",
        "气雾剂" to "Aerosol",
        "定量吸入气雾剂" to "Metered-Dose Inhaler",
        "吸入粉雾剂" to "Inhalation Powder",
        "吸入粉雾胶囊" to "Inhalation Powder Capsule",
        "吸入喷雾剂" to "Inhalation Spray",
        "吸入麻醉气雾/气体" to "Inhaled Anesthetic Gas",
        "喷雾剂" to "Spray",
        "鼻喷雾剂" to "Nasal Spray",
        "滴眼液" to "Ophthalmic Drops",
        "滴耳液" to "Otic Drops",
        "滴剂" to "Drops",
        "贴剂" to "Patch",
        "透皮贴剂" to "Transdermal Patch",
        "外用缓释贴剂" to "Topical Extended-Release Patch",
        "透皮凝胶" to "Transdermal Gel",
        "外用凝胶" to "Topical Gel",
        "外用/含漱制剂" to "Topical / Gargle Formulation",
        "口腔咀嚼胶/含片" to "Chewing Gum / Lozenge",
        "乳膏" to "Cream",
        "乳膏剂" to "Cream",
        "软膏" to "Ointment",
        "软膏剂" to "Ointment",
        "凝胶剂" to "Gel",
        "洗剂" to "Lotion",
        "栓剂" to "Suppository",
        "丸剂" to "Pill",
        "膜剂" to "Film",
        "乳剂" to "Emulsion",
        "灌肠剂" to "Enema",
        "植入剂" to "Implant",
        "皮下植入剂" to "Subcutaneous Implant",
        "糊剂" to "Paste",
        "泡沫剂" to "Foam",
        "植物/提取制剂" to "Herbal Extract Formulation",
        "其他制剂" to "Other Formulation",
        "非标准制剂" to "Specialized Formulation",
    )

    private val DOSAGE_FORM_ALIASES: Map<String, Pair<String, String>> = buildMap {
        for (pair in DOSAGE_FORM_BILINGUAL) {
            putIfAbsent(pair.first.lowercase(Locale.ROOT), pair)
            putIfAbsent(pair.second.lowercase(Locale.ROOT), pair)
        }
        val extra = mapOf(
            "tablet" to ("片剂" to "Tablet"),
            "tablets" to ("片剂" to "Tablet"),
            "capsule" to ("胶囊" to "Capsule"),
            "capsules" to ("胶囊" to "Capsule"),
            "injection" to ("注射液" to "Injection"),
            "injectable" to ("注射液" to "Injection"),
            "solution" to ("溶液剂" to "Solution"),
            "oral solution" to ("口服溶液" to "Oral Solution"),
            "suspension" to ("混悬液" to "Suspension"),
            "oral suspension" to ("口服混悬液" to "Oral Suspension"),
            "powder" to ("散剂" to "Powder"),
            "granule" to ("颗粒剂" to "Granules"),
            "granules" to ("颗粒剂" to "Granules"),
            "syrup" to ("糖浆剂" to "Syrup"),
            "cream" to ("乳膏剂" to "Cream"),
            "ointment" to ("软膏剂" to "Ointment"),
            "gel" to ("凝胶剂" to "Gel"),
            "lotion" to ("洗剂" to "Lotion"),
            "patch" to ("贴剂" to "Patch"),
            "suppository" to ("栓剂" to "Suppository"),
            "spray" to ("喷雾剂" to "Spray"),
            "aerosol" to ("气雾剂" to "Aerosol"),
            "inhaler" to ("吸入剂" to "Inhaler"),
            "drops" to ("滴剂" to "Drops"),
            "lozenge" to ("含片" to "Lozenge"),
            "film" to ("膜剂" to "Film"),
            "emulsion" to ("乳剂" to "Emulsion"),
            "liquid" to ("液体制剂" to "Liquid"),
            "pill" to ("丸剂" to "Pill"),
            "implant" to ("植入剂" to "Implant"),
            "enema" to ("灌肠剂" to "Enema"),
            "paste" to ("糊剂" to "Paste"),
            "foam" to ("泡沫剂" to "Foam"),
            "片" to ("片剂" to "Tablet"),
            "粒" to ("胶囊" to "Capsule"),
            "胶囊剂" to ("胶囊" to "Capsule"),
            "注射剂" to ("注射液" to "Injection"),
            "颗粒" to ("颗粒剂" to "Granules"),
            "软膏" to ("软膏剂" to "Ointment"),
            "乳膏" to ("乳膏剂" to "Cream"),
            "凝胶" to ("凝胶剂" to "Gel"),
            "糖浆" to ("糖浆剂" to "Syrup"),
            "栓" to ("栓剂" to "Suppository"),
            "丸" to ("丸剂" to "Pill"),
        )
        extra.forEach { (k, v) -> put(k, v) }
    }

    fun localizeDosageForm(raw: String, isZh: Boolean): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val matched = DOSAGE_FORM_ALIASES[trimmed.lowercase(Locale.ROOT)]
        if (matched != null) return if (isZh) matched.first else matched.second
        if (!isZh && trimmed.any { it in '\u4E00'..'\u9FFF' }) return "Formulation"
        return trimmed
    }

    private val ATC_LEVEL1_LABELS: Map<Char, Pair<String, String>> = mapOf(
        'A' to ("消化道及代谢用药" to "Alimentary Tract & Metabolism"),
        'B' to ("血液及造血器官用药" to "Blood & Blood-Forming Organs"),
        'C' to ("心血管系统用药" to "Cardiovascular System"),
        'D' to ("皮肤病用药" to "Dermatologicals"),
        'G' to ("泌尿生殖系统及性激素" to "Genito-Urinary & Sex Hormones"),
        'H' to ("全身用激素制剂" to "Systemic Hormonal Preparations"),
        'J' to ("全身用抗感染药" to "Anti-Infectives for Systemic Use"),
        'L' to ("抗肿瘤及免疫调节剂" to "Antineoplastic & Immunomodulating"),
        'M' to ("肌肉骨骼系统用药" to "Musculo-Skeletal System"),
        'N' to ("神经系统用药" to "Nervous System"),
        'P' to ("抗寄生虫药" to "Antiparasitic Products"),
        'R' to ("呼吸系统用药" to "Respiratory System"),
        'S' to ("感觉器官用药" to "Sensory Organs"),
        'V' to ("其他临床用药" to "Various Clinical Agents"),
    )

    private val ATC_PREFIX_LABELS: Map<String, Pair<String, String>> = mapOf(
        "A02" to ("抗酸及抑酸用药" to "Acid-Related Disorder Agents"),
        "A03" to ("胃肠解痉及促动力药" to "Functional GI Agents"),
        "A04" to ("止吐药" to "Antiemetics"),
        "A05" to ("肝胆治疗用药" to "Bile & Liver Therapy"),
        "A06" to ("泻药" to "Laxatives"),
        "A07" to ("止泻及肠道抗炎药" to "Antidiarrheals & Intestinal Anti-Inflammatories"),
        "A10" to ("降糖及糖尿病用药" to "Antidiabetic Agents"),
        "A11" to ("维生素制剂" to "Vitamins"),
        "A12" to ("矿物质补充剂" to "Mineral Supplements"),
        "B01" to ("抗血栓形成药" to "Antithrombotic Agents"),
        "B01A" to ("抗凝/抗血小板药" to "Antithrombotic Agents"),
        "B02" to ("抗出血药" to "Antihemorrhagics"),
        "B03" to ("抗贫血药" to "Antianemic Preparations"),
        "C01" to ("心脏病治疗药" to "Cardiac Therapy"),
        "C02" to ("抗高血压药" to "Antihypertensives"),
        "C03" to ("利尿剂" to "Diuretics"),
        "C04" to ("外周血管扩张药" to "Peripheral Vasodilators"),
        "C07" to ("β 受体阻滞剂" to "Beta-Blocking Agents"),
        "C08" to ("钙通道阻滞剂" to "Calcium Channel Blockers"),
        "C09" to ("肾素-血管紧张素系统药物" to "RAAS Agents"),
        "C10" to ("调脂药" to "Lipid-Modifying Agents"),
        "D01" to ("皮肤抗真菌药" to "Topical Antifungals"),
        "D07" to ("皮肤用皮质激素" to "Topical Corticosteroids"),
        "G03" to ("性激素及生殖系统调节剂" to "Sex Hormones"),
        "G04" to ("泌尿系统用药" to "Urologicals"),
        "H02" to ("全身用糖皮质激素" to "Systemic Corticosteroids"),
        "H03" to ("甲状腺治疗药" to "Thyroid Therapy"),
        "J01" to ("全身用抗菌药" to "Systemic Antibacterials"),
        "J02" to ("全身用抗真菌药" to "Systemic Antimycotics"),
        "J04" to ("抗分枝杆菌药" to "Antimycobacterials"),
        "J05" to ("全身用抗病毒药" to "Systemic Antivirals"),
        "J05AF" to ("核苷类逆转录酶抑制剂" to "Nucleoside Reverse Transcriptase Inhibitors"),
        "L01" to ("抗肿瘤药" to "Antineoplastic Agents"),
        "L02" to ("内分泌抗肿瘤药" to "Endocrine Therapy"),
        "L03" to ("免疫刺激剂" to "Immunostimulants"),
        "L04" to ("免疫抑制剂" to "Immunosuppressants"),
        "M01" to ("抗炎抗风湿药" to "Anti-Inflammatory & Antirheumatic"),
        "M03" to ("肌肉松弛药" to "Muscle Relaxants"),
        "M04" to ("抗痛风药" to "Antigout Preparations"),
        "M05" to ("骨病治疗药" to "Bone Structure & Mineralization Agents"),
        "N01" to ("麻醉药" to "Anesthetics"),
        "N02" to ("镇痛药" to "Analgesics"),
        "N03" to ("抗癫痫药" to "Antiepileptics"),
        "N04" to ("抗帕金森病药" to "Anti-Parkinson Drugs"),
        "N05" to ("精神安定及镇静催眠药" to "Psycholeptics"),
        "N06" to ("精神兴奋及抗抑郁药" to "Psychoanaleptics"),
        "N07" to ("其他神经系统用药" to "Other Nervous System Drugs"),
        "P01" to ("抗原虫药" to "Antiprotozoals"),
        "P02" to ("驱肠虫药" to "Anthelmintics"),
        "R01" to ("鼻用制剂" to "Nasal Preparations"),
        "R03" to ("阻塞性气道疾病用药" to "Obstructive Airway Disease Agents"),
        "R05" to ("止咳祛痰药" to "Cough & Cold Preparations"),
        "R06" to ("全身用抗组胺药" to "Systemic Antihistamines"),
        "S01" to ("眼科用药" to "Ophthalmologicals"),
        "V03" to ("临床解毒及辅助药" to "Clinical Antidotes & Adjuncts"),
    )

    private val PHARMA_CLASS_ZH_MAP: Map<String, String> = mapOf(
        "NSAID" to "非甾体抗炎药 (NSAID)",
        "SSRI" to "SSRI 抗抑郁药",
        "SNRI" to "SNRI 抗抑郁药",
        "TCA" to "三环类抗抑郁药 (TCA)",
        "MAOI" to "单胺氧化酶抑制剂 (MAOI)",
        "MAOI_B" to "单胺氧化酶 B 抑制剂 (MAO-B)",
        "RIMA" to "可逆性单胺氧化酶 A 抑制剂",
        "OPIOID" to "阿片类镇痛药",
        "OPIOID_ANALGESIC" to "阿片类镇痛药",
        "BENZODIAZEPINE" to "苯二氮䓬类",
        "Z_DRUG" to "Z 类催眠药",
        "BARBITURATE" to "巴比妥类",
        "CNS_DEPRESSANT" to "中枢抑制剂",
        "DOAC" to "直接口服抗凝药 (DOAC)",
        "FACTOR_XA_INHIBITOR" to "Xa 因子抑制剂 (DOAC)",
        "DIRECT_THROMBIN_INHIBITOR" to "直接凝血酶抑制剂",
        "VITAMIN_K_ANTAGONIST" to "维生素 K 拮抗剂",
        "HEPARIN" to "肝素类抗凝药",
        "LMWH" to "低分子肝素",
        "ANTICOAGULANT" to "抗凝血药",
        "ANTIPLATELET" to "抗血小板药",
        "P2Y12_INHIBITOR" to "P2Y12 受体拮抗剂",
        "THROMBOLYTIC" to "溶栓药",
        "ANTIFIBRINOLYTIC" to "抗纤溶药",
        "ANTIHYPERTENSIVE" to "降压药",
        "ACEI" to "ACEI 降压药",
        "ARB" to "ARB 降压药",
        "BETA_BLOCKER" to "β 受体阻滞剂",
        "CCB" to "钙通道阻滞剂",
        "CCB_DIHYDROPYRIDINE" to "二氢吡啶类钙通道阻滞剂",
        "CCB_NON_DIHYDROPYRIDINE" to "非二氢吡啶类钙通道阻滞剂",
        "DIURETIC" to "利尿剂",
        "LOOP_DIURETIC" to "袢利尿剂",
        "THIAZIDE_DIURETIC" to "噻嗪类利尿剂",
        "POTASSIUM_SPARING_DIURETIC" to "保钾利尿剂",
        "ALPHA_BLOCKER" to "α 受体阻滞剂",
        "ALPHA2_AGONIST" to "α2 受体激动剂",
        "CENTRAL_ALPHA_AGONIST" to "中枢 α2 受体激动剂",
        "ANTIARRHYTHMIC" to "抗心律失常药",
        "CARDIAC_GLYCOSIDE" to "强心苷类",
        "VASODILATOR" to "血管扩张剂",
        "PULMONARY_ANTIHYPERTENSIVE" to "肺动脉高压用药",
        "STATIN" to "他汀类降脂药",
        "HMG_COA_REDUCTASE_INHIBITOR" to "他汀类降脂药",
        "HMG_COA_INHIBITOR" to "他汀类降脂药",
        "FIBRATE" to "贝特类降脂药",
        "LIPID_LOWERING" to "调脂药",
        "CHOLESTEROL_ABSORPTION_INHIBITOR" to "胆固醇吸收抑制剂",
        "BILE_ACID_SEQUESTRANT" to "胆汁酸螯合剂",
        "PCSK9_INHIBITOR" to "PCSK9 抑制剂",
        "ORGANIC_NITRATE" to "有机硝酸酯",
        "PDE5_INHIBITOR" to "PDE5 抑制剂",
        "PPI" to "质子泵抑制剂 (PPI)",
        "PCAB" to "钾离子竞争性酸阻滞剂 (P-CAB)",
        "H2_ANTAGONIST" to "H2 受体拮抗剂",
        "ACID_SUPPRESSANT" to "抑酸药",
        "ANTACID" to "抗酸药",
        "ANTIEMETIC" to "止吐药",
        "PROKINETIC" to "促胃肠动力药",
        "ANTIDIARRHEAL" to "止泻药",
        "LAXATIVE" to "泻药",
        "ANTISPASMODIC" to "解痉药",
        "HEPATOPROTECTIVE" to "护肝药",
        "BILE_ACID" to "胆汁酸制剂",
        "ANTIDIABETIC" to "降糖药",
        "BIGUANIDE" to "双胍类降糖药",
        "SGLT2_INHIBITOR" to "SGLT2 抑制剂",
        "GLP1_RA" to "GLP-1 受体激动剂",
        "DPP4_INHIBITOR" to "DPP-4 抑制剂",
        "SULFONYLUREA" to "磺脲类降糖药",
        "MEGLITINIDE" to "格列奈类降糖药",
        "ALPHA_GLUCOSIDASE_INHIBITOR" to "α-糖苷酶抑制剂",
        "THIAZOLIDINEDIONE" to "噻唑烷二酮类降糖药",
        "INSULIN" to "胰岛素制剂",
        "ANTIBIOTIC" to "抗菌药",
        "ANTIBACTERIAL" to "抗菌药",
        "FLUOROQUINOLONE" to "氟喹诺酮类抗菌药",
        "MACROLIDE" to "大环内酯类抗菌药",
        "BETA_LACTAM_ANTIBIOTIC" to "β-内酰胺类抗菌药",
        "PENICILLIN" to "青霉素类抗菌药",
        "CEPHALOSPORIN" to "头孢菌素类抗菌药",
        "CARBAPENEM" to "碳青霉烯类抗菌药",
        "TETRACYCLINE_ANTIBIOTIC" to "四环素类抗菌药",
        "TETRACYCLINE" to "四环素类抗菌药",
        "AMINOGLYCOSIDE" to "氨基糖苷类抗菌药",
        "GLYCOPEPTIDE" to "糖肽类抗菌药",
        "LINCOSAMIDE" to "林可酰胺类抗菌药",
        "NITROIMIDAZOLE" to "硝基咪唑类抗菌药",
        "SULFONAMIDE" to "磺胺类抗菌药",
        "OXAZOLIDINONE" to "恶唑烷酮类抗菌药",
        "ANTITUBERCULAR" to "抗结核药",
        "ANTIMYCOBACTERIAL" to "抗分枝杆菌药",
        "ANTIVIRAL" to "抗病毒药",
        "ANTIRETROVIRAL" to "抗逆转录病毒药",
        "NUCLEOSIDE_ANALOGUE" to "核苷类似物",
        "NRTI" to "核苷类逆转录酶抑制剂",
        "NNRTI" to "非核苷类逆转录酶抑制剂",
        "PROTEASE_INHIBITOR" to "蛋白酶抑制剂",
        "INTEGRASE_INHIBITOR" to "整合酶抑制剂",
        "NEURAMINIDASE_INHIBITOR" to "神经氨酸酶抑制剂",
        "ANTIFUNGAL" to "抗真菌药",
        "AZOLE_ANTIFUNGAL" to "三唑类抗真菌药",
        "ECHINOCANDIN" to "棘白菌素类抗真菌药",
        "ANTIPARASITIC" to "抗寄生虫药",
        "ANTIMALARIAL" to "抗疟药",
        "ANTHELMINTIC" to "驱虫药",
        "GLUCOCORTICOID" to "糖皮质激素",
        "CORTICOSTEROID" to "糖皮质激素",
        "IMMUNOSUPPRESSANT" to "免疫抑制剂",
        "CALCINEURIN_INHIBITOR" to "钙调磷酸酶抑制剂",
        "MTOR_INHIBITOR" to "mTOR 抑制剂",
        "IMMUNOMODULATOR" to "免疫调节剂",
        "ANTINEOPLASTIC" to "抗肿瘤药",
        "KINASE_INHIBITOR" to "激酶抑制剂",
        "MONOCLONAL_ANTIBODY" to "单克隆抗体",
        "ANTIMETABOLITE" to "抗代谢抗肿瘤药",
        "ALKYLATING_AGENT" to "烷化剂",
        "QT_PROLONGING" to "致 QT 延长药物",
        "SEROTONERGIC" to "血清素能药物",
        "HABIT_FORMING" to "潜在依赖性药物",
        "CYP3A4_STRONG_INHIBITOR" to "强效 CYP3A4 抑制剂",
        "CYP3A4_MODERATE_INHIBITOR" to "中度 CYP3A4 抑制剂",
        "CYP3A4_STRONG_INDUCER" to "强效 CYP3A4 诱导剂",
        "CYP_INDUCER" to "强效 CYP 酶诱导剂",
        "CYP2D6_STRONG_INHIBITOR" to "强效 CYP2D6 抑制剂",
        "CYP1A2_STRONG_INHIBITOR" to "强效 CYP1A2 抑制剂",
        "CYP2C19_STRONG_INHIBITOR" to "强效 CYP2C19 抑制剂",
        "ANTIDEPRESSANT" to "抗抑郁药",
        "NDRI" to "NDRI 抗抑郁药",
        "SARI" to "SARI 抗抑郁药",
        "NASSA" to "NaSSA 抗抑郁药",
        "SPARI" to "SPARI 抗抑郁药",
        "ANTIPSYCHOTIC" to "抗精神病药",
        "ATYPICAL_ANTIPSYCHOTIC" to "非典型抗精神病药",
        "TYPICAL_ANTIPSYCHOTIC" to "典型抗精神病药",
        "MOOD_STABILIZER" to "心境稳定剂",
        "ANXIOLYTIC" to "抗焦虑药",
        "HYPNOTIC" to "催眠药",
        "SEDATIVE" to "镇静药",
        "STIMULANT" to "中枢兴奋剂",
        "NOOTROPIC" to "促智药",
        "ANTICONVULSANT" to "抗癫痫药",
        "ANTIEPILEPTIC" to "抗癫痫药",
        "GABAPENTINOID" to "加巴喷丁类",
        "TRIPTAN" to "曲普坦类抗偏头痛药",
        "ANTIMIGRAINE" to "抗偏头痛药",
        "CGRP_ANTAGONIST" to "CGRP 受体拮抗剂",
        "ANTIPARKINSONIAN" to "抗帕金森病药",
        "DOPAMINE_AGONIST" to "多巴胺受体激动剂",
        "COMT_INHIBITOR" to "COMT 抑制剂",
        "CHOLINESTERASE_INHIBITOR" to "胆碱酯酶抑制剂",
        "NMDA_ANTAGONIST" to "NMDA 受体拮抗剂",
        "MUSCLE_RELAXANT" to "肌肉松弛药",
        "ANALGESIC" to "镇痛药",
        "ANTIPYRETIC" to "解热药",
        "ANESTHETIC" to "麻醉药",
        "LOCAL_ANESTHETIC" to "局部麻醉药",
        "GENERAL_ANESTHETIC" to "全身麻醉药",
        "BRONCHODILATOR" to "支气管扩张剂",
        "SABA" to "短效 β2 受体激动剂",
        "LABA" to "长效 β2 受体激动剂",
        "SAMA" to "短效抗胆碱支气管扩张剂",
        "LAMA" to "长效抗胆碱支气管扩张剂",
        "INHALED_CORTICOSTEROID" to "吸入糖皮质激素",
        "LEUKOTRIENE_RECEPTOR_ANTAGONIST" to "白三烯受体拮抗剂",
        "MUCOLYTIC" to "黏液溶解剂",
        "EXPECTORANT" to "祛痰药",
        "ANTITUSSIVE" to "镇咳药",
        "DECONGESTANT" to "减充血剂",
        "ANTIHISTAMINE" to "抗组胺药",
        "ANTIHISTAMINE_1ST" to "第一代抗组胺药",
        "ANTIHISTAMINE_2ND" to "第二代抗组胺药",
        "ANTICHOLINERGIC" to "抗胆碱药",
        "ANTIMUSCARINIC" to "抗毒蕈碱药",
        "SYMPATHOMIMETIC" to "拟交感神经药",
        "THYROID_HORMONE" to "甲状腺激素制剂",
        "ANTITHYROID" to "抗甲状腺药",
        "ESTROGEN" to "雌激素制剂",
        "PROGESTIN" to "孕激素制剂",
        "ANDROGEN" to "雄激素制剂",
        "ANTIANDROGEN" to "抗雄激素药",
        "SERM" to "选择性雌激素受体调节剂",
        "AROMATASE_INHIBITOR" to "芳香化酶抑制剂",
        "BISPHOSPHONATE" to "双膦酸盐类",
        "ANTIGOUT" to "抗痛风药",
        "XANTHINE_OXIDASE_INHIBITOR" to "黄嘌呤氧化酶抑制剂",
        "5_ALPHA_REDUCTASE_INHIBITOR" to "5α-还原酶抑制剂",
        "BETA3_AGONIST" to "β3 受体激动剂",
        "VITAMIN" to "维生素制剂",
        "MINERAL" to "矿物质制剂",
        "ELECTROLYTE" to "电解质制剂",
        "ANTIDOTE" to "解毒药",
        "CHELATING_AGENT" to "螯合剂",
        "CONTRACEPTIVE" to "避孕药",
        "HORMONE" to "激素类制剂",
        "MELATONIN_RECEPTOR_AGONIST" to "褪黑素受体激动剂",
        "OREXIN_RECEPTOR_ANTAGONIST" to "食欲素受体拮抗剂",
    )

    private fun localizeAtcClass(norm: String, isZh: Boolean): String? {
        if (!ATC_CODE_REGEX.matches(norm)) return null
        val matched = ATC_PREFIX_LABELS[norm]
            ?: (if (norm.length >= 4) ATC_PREFIX_LABELS[norm.substring(0, 4)] else null)
            ?: (if (norm.length >= 3) ATC_PREFIX_LABELS[norm.substring(0, 3)] else null)
            ?: ATC_LEVEL1_LABELS[norm[0]]
            ?: return null
        val label = if (isZh) matched.first else matched.second
        return "$label ($norm)"
    }

    fun localizePharmaClass(code: String, isZh: Boolean): String {
        val norm = code.trim().uppercase(Locale.ROOT)
        if (norm.isEmpty()) return ""
        localizeAtcClass(norm, isZh)?.let { return it }
        if (!isZh) {
            return norm.replace('_', ' ').lowercase(Locale.ROOT)
                .split(' ')
                .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase(Locale.ROOT) } }
        }
        PHARMA_CLASS_ZH_MAP[norm]?.let { return it }
        return norm.replace('_', ' ')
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

    fun formatSafetyInvalidTimeZh(drugNameZh: String): String =
        "${drugNameZh}的服药时间无效，已跳过安全时间窗计算（非处方参考）"

    fun formatSafetyInvalidDoseZh(drugNameZh: String): String =
        "${drugNameZh}的剂量输入无效，请核对后再记录（非处方参考）"

    fun formatSafetyUnconvertibleUnitZh(drugNameZh: String, unitText: String): String =
        "${drugNameZh}的组分单位“$unitText”无法自动换算为 mg，已排除出毫克累计上限统计（非处方参考）"

    fun formatSafetyMinIntervalZh(drugNameZh: String, actualStr: String, limitStr: String): String =
        "${drugNameZh}距同活性成分相邻给药仅 $actualStr 小时，低于 $limitStr 小时参考最短间隔（非处方参考）"

    fun formatSafetySingleDoseExceededZh(drugNameZh: String, actualStr: String, limitStr: String): String =
        "${drugNameZh}单次剂量（$actualStr mg）超过 $limitStr mg 参考上限（非处方参考）"

    fun formatSafetyDuplicateMoietyZh(moietyNameZh: String): String =
        "24 小时内多个制剂含相同活性成分“$moietyNameZh”，请注意重复用药风险（非处方参考）"

    fun formatSafetyDailyCumulativeExceededZh(moietyNameZh: String, actualStr: String, limitStr: String): String =
        "24 小时内“$moietyNameZh”累计剂量（$actualStr mg）超过每日 $limitStr mg 参考上限（非处方参考）"

    fun localizeReleaseBucketTag(bucketKey: String, isZh: Boolean): String = when (bucketKey.uppercase(Locale.ROOT)) {
        "ER_CR", "ER", "CR" -> if (isZh) "缓释" else "ER"
        "DEPOT" -> if (isZh) "长效针剂" else "Depot"
        else -> if (isZh) "常释" else "IR"
    }

    fun localizeReleaseMechanismBadge(releaseMechanism: String?, isZh: Boolean): String = when (releaseMechanism?.trim()?.uppercase(Locale.ROOT)) {
        "ER" -> if (isZh) "缓释 ER" else "ER"
        "CR" -> if (isZh) "控释 CR" else "CR"
        "DEPOT" -> if (isZh) "长效储库 Depot" else "Depot"
        "EC" -> if (isZh) "肠溶 EC" else "EC"
        "ODT" -> if (isZh) "口崩 ODT" else "ODT"
        "IR" -> if (isZh) "常释 IR" else "IR"
        else -> if (isZh) "常规制剂" else "Standard"
    }

    fun formatMixedReleaseChartLabel(baseDisplayName: String, hasEr: Boolean, hasDepot: Boolean, hasIr: Boolean, isZh: Boolean): String {
        val tags = ArrayList<String>(3)
        if (hasIr) tags.add(if (isZh) "常释" else "IR")
        if (hasEr) tags.add(if (isZh) "缓释" else "ER")
        if (hasDepot) tags.add(if (isZh) "长效" else "Depot")
        if (tags.size <= 1) return baseDisplayName
        val sep = if (isZh) "+" else "+"
        return if (isZh) "$baseDisplayName（${tags.joinToString(sep)}合算）" else "$baseDisplayName (${tags.joinToString(sep)})"
    }

    fun formatReleaseDurationHint(relText: String, isZh: Boolean): String =
        if (isZh) "持续释药 ${relText}h" else "Release ${relText}h"

    fun isPlaceholderGenericName(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase(Locale.ROOT)
        return trimmed.contains("其他制剂") ||
            lower.endsWith(" other") ||
            lower.contains(" ir other") ||
            lower.contains(" er other")
    }
}
