package com.isaakhanimann.journal.data.substances

import androidx.compose.ui.graphics.Color
import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalCatalogAliasDto
import com.isaakhanimann.journal.data.catalog.ClinicalCatalogSnapshot
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.FoodEffect
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.InteractionMechanismType
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.catalog.InteractionTargetType
import com.isaakhanimann.journal.data.catalog.MetaboliteRole
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.substances.classes.Category
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.SubstanceFile
import com.isaakhanimann.journal.data.substances.classes.roa.Roa
import com.isaakhanimann.journal.data.substances.classes.roa.RoaDose
import com.isaakhanimann.journal.data.substances.parse.SubstanceParser
import com.isaakhanimann.journal.data.substances.repositories.ClinicalCatalogSubstanceAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class ClinicalCatalogSubstanceAdapterTest {

    private val cjkRegex = Regex("[\\u4E00-\\u9FFF]")

    private fun sampleBaseFile(): SubstanceFile {
        val categories = listOf(
            Category(name = "psychedelic", description = "Psychedelics", url = null, color = Color.Magenta),
            Category(name = "benzodiazepine", description = "Benzodiazepines", url = null, color = Color.Blue),
        )
        val lsd = Substance(
            name = "LSD",
            commonNames = listOf("麦角酸二乙酰胺", "Acid"),
            url = "https://psychonautwiki.org/wiki/LSD",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = listOf("psychedelic"),
            summary = "Classic serotonergic psychedelic.",
            roas = listOf(
                Roa(
                    route = AdministrationRoute.SUBLINGUAL,
                    roaDose = RoaDose("µg", 25.0, 75.0, 150.0, 300.0),
                    roaDuration = null,
                    bioavailability = null
                )
            )
        )
        val diazepam = Substance(
            name = "Diazepam",
            commonNames = listOf("地西泮", "Valium"),
            url = "https://psychonautwiki.org/wiki/Diazepam",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = listOf("benzodiazepine"),
            summary = "Classic long-acting benzodiazepine.",
            roas = listOf(
                Roa(
                    route = AdministrationRoute.ORAL,
                    roaDose = RoaDose("mg", 2.5, 5.0, 15.0, 30.0),
                    roaDuration = null,
                    bioavailability = null
                )
            )
        )
        return SubstanceFile(categories = categories, substances = listOf(lsd, diazepam))
    }

    private fun sampleClinicalSnapshot(): ClinicalCatalogSnapshot {
        val moieties = listOf(
            // 与基线重复的成分（必须跳过，不可产生重复 key 或覆盖原条目）
            ActiveMoietyDto(
                moietyId = "moi:diazepam",
                canonicalNameZh = "地西泮",
                canonicalNameEn = "Diazepam",
                innName = "Diazepam",
                atcCode = "N05BA01",
                pharmaClassCodesJson = """["BENZODIAZEPINE","CNS_DEPRESSANT"]""",
                referenceHalfLifeHours = 43.0
            ),
            // 新增临床药：阿司匹林
            ActiveMoietyDto(
                moietyId = "moi:aspirin",
                canonicalNameZh = "阿司匹林",
                canonicalNameEn = "Aspirin",
                innName = "Acetylsalicylic acid",
                atcCode = "B01AC06",
                pharmaClassCodesJson = """["ANTIPLATELET","NSAID"]""",
                receptorProfileJson = """["COX1_INHIBITOR","COX2_INHIBITOR"]""",
                cyp450ProfileJson = """{"substrates":[]}""",
                referenceHalfLifeHours = 0.35,
                defaultWashoutHours = 168.0,
                pregnancyLactationWarningZh = "妊娠晚期禁用。",
                hepaticRenalWarningZh = "重度肝肾损禁用。",
                contraindicationSummaryZh = "活动性消化道出血及阿司匹林哮喘禁用。",
                pregnancyLactationWarningEn = "Contraindicated in the third trimester of pregnancy.",
                hepaticRenalWarningEn = "Avoid in severe hepatic or renal impairment.",
                contraindicationSummaryEn = "Contraindicated in active GI bleeding and aspirin-exacerbated respiratory disease."
            ),
            // 新增临床药：华法林
            ActiveMoietyDto(
                moietyId = "moi:warfarin",
                canonicalNameZh = "华法林",
                canonicalNameEn = "Warfarin",
                innName = "Warfarin",
                atcCode = "B01AA03",
                pharmaClassCodesJson = """["ANTICOAGULANT","VITAMIN_K_ANTAGONIST"]""",
                cyp450ProfileJson = """{"substrates":["CYP2C9"]}""",
                referenceHalfLifeHours = 40.0,
                defaultWashoutHours = 200.0,
                contraindicationSummaryZh = "活动性大出血与妊娠期禁用。",
                contraindicationSummaryEn = "Contraindicated in active major bleeding and pregnancy."
            ),
            // 扩展包中成药组分
            ActiveMoietyDto(
                moietyId = "moi:acetaminophen",
                canonicalNameZh = "对乙酰氨基酚",
                canonicalNameEn = "Acetaminophen",
                innName = "Paracetamol",
                atcCode = "N02BE01",
                pharmaClassCodesJson = """["ANALGESIC"]""",
                referenceHalfLifeHours = 2.5
            )
        )
        val formulations = listOf(
            ClinicalFormulationDto(
                formulationId = "frm:aspirin:tablet:ec:100mg",
                genericNameZh = "阿司匹林肠溶片",
                genericNameEn = "Aspirin Enteric-Coated Tablets",
                dosageForm = "肠溶片",
                releaseMechanism = ReleaseMechanism.EC,
                route = "ORAL",
                isCompound = false,
                halfLifeHours = 0.35,
                tmaxHours = 3.5,
                bioavailabilityFraction = 0.5,
                foodEffect = FoodEffect.EMPTY_STOMACH,
                pkRole = ClinicalPkRole.IRREVERSIBLE_INHIBITOR,
                maxSingleDoseMg = 300.0,
                maxDailyDoseMg = 300.0,
                minIntervalHours = 24.0,
                riskBannerZh = "肠溶片须餐前整片吞服，警惕消化道出血。",
                riskBannerEn = "Swallow enteric-coated tablets whole before meals; monitor for GI bleeding."
            ),
            ClinicalFormulationDto(
                formulationId = "frm:warfarin:tablet:ir:2_5mg",
                genericNameZh = "华法林钠片",
                genericNameEn = "Warfarin Sodium Tablets",
                dosageForm = "片剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                isCompound = false,
                halfLifeHours = 40.0,
                tmaxHours = 4.0,
                maxSingleDoseMg = 10.0,
                maxDailyDoseMg = 10.0,
                minIntervalHours = 24.0,
                riskBannerZh = "窄治疗窗抗凝药，须定期监测 INR。",
                riskBannerEn = "Narrow-therapeutic-index anticoagulant; monitor INR regularly."
            ),
            ClinicalFormulationDto(
                formulationId = "frm:tcm_ganmaoling_999:granule:ir:10g",
                genericNameZh = "999感冒灵颗粒",
                genericNameEn = "Ganmaoling Granules",
                dosageForm = "颗粒剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                isCompound = true,
                halfLifeHours = 2.5,
                maxDailyDoseMg = 600.0,
                riskBannerZh = "含对乙酰氨基酚，严禁与其他退热感冒药叠用。",
                riskBannerEn = "Contains acetaminophen; do not combine with other acetaminophen remedies."
            )
        )
        val components = listOf(
            FormulationComponentDto("frm:aspirin:tablet:ec:100mg", "moi:aspirin", 100.0, "mg", 100.0, 0),
            FormulationComponentDto("frm:warfarin:tablet:ir:2_5mg", "moi:warfarin", 2.5, "mg", 2.5, 0),
            FormulationComponentDto("frm:tcm_ganmaoling_999:granule:ir:10g", "moi:acetaminophen", 200.0, "mg", 200.0, 0)
        )
        val metabolites = listOf(
            ActiveMetaboliteDto(
                metaboliteId = "met:salicylic_acid",
                parentMoietyId = "moi:aspirin",
                nameZh = "水杨酸",
                nameEn = "Salicylic acid",
                pathwayEnzyme = "Esterases",
                halfLifeHours = 3.0,
                pharmacologicalRole = MetaboliteRole.ACTIVE_METABOLITE
            )
        )
        val rules = listOf(
            DrugInteractionRuleDto(
                ruleId = "ddi:nsaid_warfarin_bleed",
                subjectType = InteractionTargetType.PHARMA_CLASS,
                subjectId = "NSAID",
                objectType = InteractionTargetType.MOIETY,
                objectId = "moi:warfarin",
                mechanismType = InteractionMechanismType.PD_BLEEDING,
                severityLevel = InteractionSeverityLevel.DANGEROUS,
                summaryZh = "显著升高消化道大出血风险。",
                summaryEn = "Markedly elevates major GI bleeding risk."
            )
        )
        val aliases = listOf(
            ClinicalCatalogAliasDto("MOIETY", "moi:aspirin", "拜阿司匹灵", "zh"),
            ClinicalCatalogAliasDto("MOIETY", "moi:aspirin", "Bayer Aspirin", "en"),
        )
        return ClinicalCatalogSnapshot(
            moieties = moieties,
            metabolites = metabolites,
            formulations = formulations,
            components = components,
            interactionRules = rules,
            aliases = aliases,
            brandNamesByFormulationId = mapOf(
                "frm:aspirin:tablet:ec:100mg" to listOf("拜阿司匹灵", "Bayer Aspirin")
            )
        )
    }

    @Test
    fun merge_preservesRecreationalEntriesAndAddsClinicalAndTcmDrugsWithoutDuplicates() {
        val base = sampleBaseFile()
        val snapshot = sampleClinicalSnapshot()

        val mergedZh = ClinicalCatalogSubstanceAdapter.merge(base, snapshot, isZh = true)

        // 1. 原有娱乐与存量物质完整保留，未删改
        val lsd = mergedZh.substancesMap["LSD"]
        assertNotNull(lsd)
        assertEquals("Classic serotonergic psychedelic.", lsd!!.summary)

        val diazepam = mergedZh.substancesMap["Diazepam"]
        assertNotNull(diazepam)
        assertEquals("Classic long-acting benzodiazepine.", diazepam!!.summary)
        // 不得生成重复的 Diazepam / 地西泮条目
        assertEquals(1, mergedZh.substances.count { it.name.equals("Diazepam", ignoreCase = true) })

        // 2. 新临床药阿司匹林与华法林可检索且包含完整剂量/PK/相互作用/别名
        val aspirin = mergedZh.substancesMap["Aspirin"]
        assertNotNull(aspirin)
        aspirin!!
        assertTrue(aspirin.commonNames.contains("阿司匹林"))
        assertTrue(aspirin.commonNames.contains("拜阿司匹灵"))
        assertEquals("mg", aspirin.getRoa(AdministrationRoute.ORAL)?.roaDose?.units)
        assertTrue(aspirin.dosageRemark!!.contains("300 mg"))
        assertTrue(aspirin.generalRisks!!.contains("消化道出血"))
        assertEquals(1, aspirin.pharmacokinetics!!.activeMetabolites.size)
        assertEquals("水杨酸", aspirin.pharmacokinetics!!.activeMetabolites.first().name)
        assertTrue(aspirin.interactions!!.dangerous.any { it.contains("华法林") })

        val warfarin = mergedZh.substancesMap["Warfarin"]
        assertNotNull(warfarin)
        assertTrue(warfarin!!.interactions!!.dangerous.any { it.contains("NSAID") })

        // 3. 中成药扩展复方（999感冒灵颗粒）同步物化并归入 tcm-compound 分类
        val ganmaoling = mergedZh.substancesMap["Ganmaoling Granules"]
        assertNotNull(ganmaoling)
        assertTrue(ganmaoling!!.categories.contains("tcm-compound"))
        assertTrue(ganmaoling.commonNames.contains("999感冒灵颗粒"))

        // 4. 全局 Substance.name 严格大小写唯一（防 LazyColumn 重复 key 崩溃）
        val lowerNames = mergedZh.substances.map { it.name.lowercase(Locale.ROOT) }
        assertEquals(lowerNames.size, lowerNames.toSet().size)
    }

    @Test
    fun merge_englishLocaleHasZeroCjkLeakInClinicalFields() {
        val mergedEn = ClinicalCatalogSubstanceAdapter.merge(sampleBaseFile(), sampleClinicalSnapshot(), isZh = false)
        val aspirin = mergedEn.substancesMap["Aspirin"]!!

        assertFalse("English summary must not contain CJK", cjkRegex.containsMatchIn(aspirin.summary.orEmpty()))
        assertFalse("English dosageRemark must not contain CJK", cjkRegex.containsMatchIn(aspirin.dosageRemark.orEmpty()))
        assertFalse("English generalRisks must not contain CJK", cjkRegex.containsMatchIn(aspirin.generalRisks.orEmpty()))
        assertEquals("Salicylic acid", aspirin.pharmacokinetics!!.activeMetabolites.first().name)
        assertTrue(aspirin.interactions!!.dangerous.all { !cjkRegex.containsMatchIn(it) })
        val clinicalCat = mergedEn.categoriesByKey["clinical"]
        assertNotNull(clinicalCat)
        assertFalse(cjkRegex.containsMatchIn(clinicalCat!!.description))
    }

    @Test
    fun merge_againstRealSubstancesJsonPreservesAllBaseEntriesAndUniqueNames() {
        val assetCandidates = listOf(
            File("src/main/assets/Substances.json"),
            File("app/src/main/assets/Substances.json")
        )
        val assetFile = assetCandidates.firstOrNull { it.isFile } ?: return
        val baseFile = SubstanceParser().parseSubstanceFile(assetFile.readText(Charsets.UTF_8))
        val merged = ClinicalCatalogSubstanceAdapter.merge(baseFile, sampleClinicalSnapshot(), isZh = true)

        assertTrue(merged.substances.size >= baseFile.substances.size + 2)
        // 验证全局唯一键
        val lowerNames = merged.substances.map { it.name.lowercase(Locale.ROOT) }
        assertEquals(lowerNames.size, lowerNames.toSet().size)
        // 验证核心临床药被成功引入
        assertNotNull(merged.substancesMap["Aspirin"])
        assertNotNull(merged.substancesMap["Warfarin"])
    }

    @Test
    fun merge_prefersIrFormulationOverAlphabeticalErAndSkipsTopicalOphthalmicAndInfoRules() {
        val snapshot = ClinicalCatalogSnapshot(
            moieties = listOf(
                ActiveMoietyDto(
                    moietyId = "moi:metoprolol",
                    canonicalNameZh = "美托洛尔",
                    canonicalNameEn = "Metoprolol",
                    innName = "Metoprolol",
                    atcCode = "C07AB02",
                    pharmaClassCodesJson = """["BETA_BLOCKER"]""",
                    referenceHalfLifeHours = 3.5
                ),
                ActiveMoietyDto(
                    moietyId = "moi:timolol_eye",
                    canonicalNameZh = "噻吗洛尔滴眼液",
                    canonicalNameEn = "Timolol Ophthalmic",
                    innName = "Timolol",
                    atcCode = "S01ED01",
                    pharmaClassCodesJson = """["BETA_BLOCKER"]""",
                    referenceHalfLifeHours = 4.0
                )
            ),
            formulations = listOf(
                // 字母序靠前的 ER 胶囊不应压过 IR 片剂
                ClinicalFormulationDto(
                    formulationId = "frm:metoprolol:capsule:er:47_5mg",
                    genericNameZh = "美托洛尔缓释胶囊",
                    genericNameEn = "Metoprolol ER Capsule",
                    dosageForm = "缓释胶囊",
                    releaseMechanism = ReleaseMechanism.ER,
                    route = "ORAL",
                    isCompound = false,
                    halfLifeHours = 12.0,
                    tmaxHours = 7.0,
                    pkRole = ClinicalPkRole.EXTENDED_RELEASE
                ),
                ClinicalFormulationDto(
                    formulationId = "frm:metoprolol:tablet:ir:25mg",
                    genericNameZh = "美托洛尔片",
                    genericNameEn = "Metoprolol IR Tablet",
                    dosageForm = "片剂",
                    releaseMechanism = ReleaseMechanism.IR,
                    route = "ORAL",
                    isCompound = false,
                    halfLifeHours = 3.5,
                    tmaxHours = 1.5,
                    pkRole = ClinicalPkRole.STANDARD
                ),
                ClinicalFormulationDto(
                    formulationId = "frm:timolol_eye:drops:ir:0_5pct",
                    genericNameZh = "噻吗洛尔滴眼液",
                    genericNameEn = "Timolol Eye Drops",
                    dosageForm = "滴眼液",
                    releaseMechanism = ReleaseMechanism.IR,
                    route = "OPHTHALMIC",
                    isCompound = false,
                    halfLifeHours = 4.0
                )
            ),
            components = listOf(
                FormulationComponentDto("frm:metoprolol:capsule:er:47_5mg", "moi:metoprolol", 47.5, "mg", 47.5, 0),
                FormulationComponentDto("frm:metoprolol:tablet:ir:25mg", "moi:metoprolol", 25.0, "mg", 25.0, 0),
                FormulationComponentDto("frm:timolol_eye:drops:ir:0_5pct", "moi:timolol_eye", 5.0, "mg", 5.0, 0)
            ),
            interactionRules = listOf(
                DrugInteractionRuleDto(
                    ruleId = "ddi:metoprolol_iv_only",
                    subjectType = InteractionTargetType.MOIETY,
                    subjectId = "moi:metoprolol",
                    objectType = InteractionTargetType.MOIETY,
                    objectId = "moi:timolol_eye",
                    mechanismType = InteractionMechanismType.OTHER,
                    severityLevel = InteractionSeverityLevel.DANGEROUS,
                    summaryZh = "仅静脉途径",
                    summaryEn = "IV route only",
                    subjectRoute = "INTRAVENOUS"
                ),
                DrugInteractionRuleDto(
                    ruleId = "ddi:metoprolol_info_only",
                    subjectType = InteractionTargetType.MOIETY,
                    subjectId = "moi:metoprolol",
                    objectType = InteractionTargetType.PHARMA_CLASS,
                    objectId = "NSAID",
                    mechanismType = InteractionMechanismType.OTHER,
                    severityLevel = InteractionSeverityLevel.INFO,
                    summaryZh = "一般提示",
                    summaryEn = "Informational note"
                ),
                DrugInteractionRuleDto(
                    ruleId = "ddi:metoprolol_caution",
                    subjectType = InteractionTargetType.MOIETY,
                    subjectId = "moi:metoprolol",
                    objectType = InteractionTargetType.MOIETY,
                    objectId = "moi:timolol_eye",
                    mechanismType = InteractionMechanismType.OTHER,
                    severityLevel = InteractionSeverityLevel.CAUTION,
                    summaryZh = "心动过缓风险",
                    summaryEn = "Bradycardia risk",
                    subjectRoute = "ORAL"
                )
            )
        )

        val mergedEn = ClinicalCatalogSubstanceAdapter.merge(sampleBaseFile(), snapshot, isZh = false)
        val metoprolol = mergedEn.substancesMap["Metoprolol"]!!
        assertEquals(3.5, metoprolol.pharmacokinetics!!.halfLifeHours!!, 1e-6)
        assertEquals(1.5, metoprolol.pharmacokinetics!!.tMaxHours!!, 1e-6)
        assertEquals(ClinicalPkRole.STANDARD.name, metoprolol.pharmacokinetics!!.pkRole)

        // IV-only 规则被 subjectRoute 过滤，INFO 规则不进 uncertain，CAUTION 仅输出纯名称不拼 "(summary)"
        val inter = metoprolol.interactions!!
        assertTrue(inter.dangerous.isEmpty())
        assertEquals(listOf("Timolol Ophthalmic"), inter.uncertain)

        // OPHTHALMIC 不得被失真映射为 TRANSDERMAL 或 ORAL
        val timolol = mergedEn.substancesMap["Timolol Ophthalmic"]!!
        assertTrue(timolol.roas.isEmpty())

        // 缓释档位同时作为独立物质被拆出，且保留 ER PK 角色与参数
        val metoprololEr = mergedEn.substancesMap["Metoprolol ER Capsule"]
        assertNotNull("Expected derived ER substance for Metoprolol", metoprololEr)
        assertEquals(12.0, metoprololEr!!.pharmacokinetics!!.halfLifeHours!!, 1e-6)
        assertEquals(7.0, metoprololEr.pharmacokinetics!!.tMaxHours!!, 1e-6)
        assertEquals(ClinicalPkRole.EXTENDED_RELEASE.name, metoprololEr.pharmacokinetics!!.pkRole)
        assertEquals("moi:metoprolol", metoprololEr.clinicalMoietyId)
        assertEquals("frm:metoprolol:capsule:er:47_5mg", metoprololEr.clinicalFormulationId)
    }

    @Test
    fun merge_splitsExistingBaseSubstanceMultiReleaseIntoSeparateIrAndErWithZeroCjkInEn() {
        val baseMetoprolol = Substance(
            name = "Metoprolol",
            commonNames = listOf("美托洛尔", "倍他乐克", "酒石酸美托洛尔"),
            url = "https://go.drugbank.com/drugs/DB00264",
            isApproved = true,
            tolerance = null,
            crossTolerances = listOf("beta-blocker"),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = listOf("antihypertensive"),
            summary = "Cardioselective beta-1 blocker.",
            roas = listOf(
                Roa(
                    route = AdministrationRoute.ORAL,
                    roaDose = RoaDose("mg", 25.0, 50.0, 100.0, 200.0),
                    roaDuration = null,
                    bioavailability = null
                )
            ),
            pharmacokinetics = com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics(
                halfLifeHours = 3.5,
                tMaxHours = 1.8,
                pkRole = "PARENT_DOMINANT",
                cypEnzymes = listOf("CYP2D6 (Substrate)")
            )
        )
        val base = SubstanceFile(
            categories = sampleBaseFile().categories,
            substances = sampleBaseFile().substances + baseMetoprolol
        )
        val snapshot = ClinicalCatalogSnapshot(
            moieties = listOf(
                ActiveMoietyDto(
                    moietyId = "moi:metoprolol",
                    canonicalNameZh = "美托洛尔",
                    canonicalNameEn = "Metoprolol",
                    innName = "Metoprolol",
                    atcCode = "C07AB02",
                    pharmaClassCodesJson = """["BETA_BLOCKER"]""",
                    referenceHalfLifeHours = 4.0,
                    defaultWashoutHours = 24.0
                )
            ),
            formulations = listOf(
                ClinicalFormulationDto(
                    formulationId = "frm:metoprolol:tablet:er:25mg",
                    genericNameZh = "琥珀酸美托洛尔缓释片 (25mg)",
                    genericNameEn = "Metoprolol Succinate Extended-Release Tablet 25 mg",
                    dosageForm = "微囊缓释片",
                    releaseMechanism = ReleaseMechanism.ER,
                    route = "ORAL",
                    isCompound = false,
                    halfLifeHours = 5.0,
                    tmaxHours = 7.0,
                    releaseDurationHours = 20.0,
                    bioavailabilityFraction = 0.38,
                    pkRole = ClinicalPkRole.EXTENDED_RELEASE
                ),
                ClinicalFormulationDto(
                    formulationId = "frm:metoprolol:tablet:er:47_5mg",
                    genericNameZh = "琥珀酸美托洛尔缓释片 (47.5mg)",
                    genericNameEn = "Metoprolol Succinate Extended-Release Tablet 47.5mg",
                    dosageForm = "缓释片",
                    releaseMechanism = ReleaseMechanism.ER,
                    route = "ORAL",
                    isCompound = false,
                    halfLifeHours = 4.0,
                    tmaxHours = 7.0,
                    releaseDurationHours = 20.0,
                    bioavailabilityFraction = 0.40,
                    pkRole = ClinicalPkRole.EXTENDED_RELEASE
                ),
                ClinicalFormulationDto(
                    formulationId = "frm:metoprolol:tablet:ir:25mg",
                    genericNameZh = "酒石酸美托洛尔片(25mg)",
                    genericNameEn = "Metoprolol Tartrate Tablets (25mg)",
                    dosageForm = "片剂",
                    releaseMechanism = ReleaseMechanism.IR,
                    route = "ORAL",
                    isCompound = false,
                    halfLifeHours = 4.0,
                    tmaxHours = 1.5,
                    releaseDurationHours = 0.0,
                    bioavailabilityFraction = 0.50,
                    pkRole = ClinicalPkRole.STANDARD
                )
            ),
            components = listOf(
                FormulationComponentDto("frm:metoprolol:tablet:er:25mg", "moi:metoprolol", 25.0, "mg", 25.0, 0),
                FormulationComponentDto("frm:metoprolol:tablet:er:47_5mg", "moi:metoprolol", 47.5, "mg", 47.5, 0),
                FormulationComponentDto("frm:metoprolol:tablet:ir:25mg", "moi:metoprolol", 25.0, "mg", 25.0, 0)
            )
        )

        val mergedZh = ClinicalCatalogSubstanceAdapter.merge(base, snapshot, isZh = true)
        val mergedEn = ClinicalCatalogSubstanceAdapter.merge(base, snapshot, isZh = false)

        // 原 IR 基础条目保留原键并挂载 moietyId / formulationId，且两种 ER 规格去规格合并为 1 条
        val irSub = mergedZh.substancesMap["Metoprolol"]!!
        assertEquals("moi:metoprolol", irSub.clinicalMoietyId)
        assertEquals("frm:metoprolol:tablet:ir:25mg", irSub.clinicalFormulationId)
        assertEquals("IR", irSub.clinicalReleaseMechanism)

        val erSubs = mergedZh.substances.filter {
            it.clinicalMoietyId == "moi:metoprolol" && it.clinicalReleaseMechanism == "ER"
        }
        assertEquals("Two ER strengths must collapse into one derived ER substance", 1, erSubs.size)
        val erSub = erSubs.single()
        assertEquals("Metoprolol Succinate Extended-Release Tablet", erSub.name)
        assertEquals(20.0, erSub.pharmacokinetics!!.releaseDurationHours!!, 1e-6)
        assertEquals(ClinicalPkRole.EXTENDED_RELEASE.name, erSub.pharmacokinetics!!.pkRole)
        assertTrue(erSub.pharmacokinetics!!.cypEnzymes.any { it.contains("CYP2D6") })
        assertTrue(erSub.commonNames.contains("琥珀酸美托洛尔缓释片"))
        assertNotNull(
            "ER derived substance should provide sustained ROA duration for timeline",
            erSub.getRoa(AdministrationRoute.ORAL)?.roaDuration?.total
        )
        assertTrue(
            erSub.getRoa(AdministrationRoute.ORAL)!!.roaDuration!!.total!!.max!! >= 18f
        )

        // 英文模式下衍生条目无 CJK 泄漏
        val erEn = mergedEn.substancesMap["Metoprolol Succinate Extended-Release Tablet"]!!
        assertFalse(cjkRegex.containsMatchIn(erEn.name))
        assertFalse(cjkRegex.containsMatchIn(erEn.summary.orEmpty()))
        assertFalse(cjkRegex.containsMatchIn(erEn.dosageRemark.orEmpty()))
        assertTrue(erEn.commonNames.none { cjkRegex.containsMatchIn(it) })
    }
}
