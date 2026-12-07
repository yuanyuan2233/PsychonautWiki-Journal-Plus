package com.isaakhanimann.journal.data.pharma

import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.InteractionMechanismType
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.catalog.InteractionTargetType
import com.isaakhanimann.journal.data.catalog.MetaboliteRole
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.pharma.engine.ClinicalDoseEvent
import com.isaakhanimann.journal.data.pharma.engine.ClinicalInteractionAndSafetyEngine
import com.isaakhanimann.journal.data.pharma.engine.ClinicalPkSimulator
import com.isaakhanimann.journal.data.pharma.engine.HistoricalExposureRecord
import com.isaakhanimann.journal.data.pharma.engine.PkKineticModifier
import com.isaakhanimann.journal.data.pharma.engine.PkModelMethodology
import com.isaakhanimann.journal.data.pharma.engine.SafetyGuardFlagType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S0 审计回归单元测试：覆盖 NaN 极量绕过、非 mg 单位误算、历史补录与长间隔盲区、
 * 复方单次/日极量口径与归因、L4+L1 双重叠乘、非前药误标阻断、JSON 解析告警、
 * 药代非有限输入、3 室 ODE 同构以及 4h 默认半衰期回退标记。
 */
class AuditRegressionPharmaEngineTest {

    @Test
    fun nanOrInfiniteDoseNeverSilentlyBypassesSafetyGuard() {
        val apap = ActiveMoietyDto(moietyId = "moi:apap", canonicalNameZh = "对乙酰氨基酚")
        val detail = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "frm:apap:500mg",
                genericNameZh = "对乙酰氨基酚片",
                dosageForm = "片剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                maxSingleDoseMg = 1000.0,
                maxDailyDoseMg = 4000.0
            ),
            components = listOf(FormulationComponentDto("frm:apap:500mg", "moi:apap", 500.0, "mg", 500.0)),
            moieties = listOf(apap)
        )

        val nanReport = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(
            candidate = HistoricalExposureRecord(detail, timeHours = 10.0, doseMultiplier = Double.NaN),
            recentHistory = emptyList()
        )
        assertTrue("NaN 剂量必须触发告警，禁止静默放行", nanReport.hasAnyAlert)
        assertTrue(nanReport.alerts.any { it.flagType == SafetyGuardFlagType.INVALID_DOSE_INPUT })

        val infReport = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(
            candidate = HistoricalExposureRecord(detail, timeHours = 10.0, doseMultiplier = Double.POSITIVE_INFINITY),
            recentHistory = emptyList()
        )
        assertTrue("Infinity 剂量必须触发告警", infReport.hasAnyAlert)
        assertTrue(infReport.alerts.any { it.flagType == SafetyGuardFlagType.INVALID_DOSE_INPUT })
    }

    @Test
    fun missingMgEquivalentConvertsMassUnitsAndNeverTreatsIuAsMg() {
        val vitD = ActiveMoietyDto(moietyId = "moi:vitd", canonicalNameZh = "维生素D3")
        val levo = ActiveMoietyDto(moietyId = "moi:levo", canonicalNameZh = "左甲状腺素")

        val iuForm = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "frm:vitd:5000iu",
                genericNameZh = "维生素D3软胶囊",
                dosageForm = "胶囊",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                maxSingleDoseMg = 10.0
            ),
            components = listOf(
                FormulationComponentDto("frm:vitd:5000iu", "moi:vitd", 5000.0, "IU", null)
            ),
            moieties = listOf(vitD)
        )
        val iuReport = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(
            candidate = HistoricalExposureRecord(iuForm, timeHours = 0.0, doseMultiplier = 1.0),
            recentHistory = emptyList()
        )
        assertFalse(
            "5000 IU 绝不能被误算作 5000 mg 触发 SINGLE_DOSE_EXCEEDED",
            iuReport.alerts.any { it.flagType == SafetyGuardFlagType.SINGLE_DOSE_EXCEEDED }
        )
        assertTrue(
            "不可换算单位应显式产出 UNCONVERTIBLE_UNIT_WARNING",
            iuReport.alerts.any { it.flagType == SafetyGuardFlagType.UNCONVERTIBLE_UNIT_WARNING }
        )

        // 500 mcg = 0.5 mg
        val mcgForm = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "frm:levo:500mcg",
                genericNameZh = "左甲状腺素钠片",
                dosageForm = "片剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                maxSingleDoseMg = 1.0
            ),
            components = listOf(
                FormulationComponentDto("frm:levo:500mcg", "moi:levo", 500.0, "mcg", null)
            ),
            moieties = listOf(levo)
        )
        val mcgReport = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(
            candidate = HistoricalExposureRecord(mcgForm, timeHours = 0.0, doseMultiplier = 1.0),
            recentHistory = emptyList()
        )
        assertEquals(0.5, mcgReport.cumulative24hMgByMoiety["moi:levo"] ?: -1.0, 1e-9)
        assertFalse(mcgReport.alerts.any { it.flagType == SafetyGuardFlagType.SINGLE_DOSE_EXCEEDED })
    }

    @Test
    fun backfillWindowAndLongMinIntervalOver24HoursAreDetected() {
        val apap = ActiveMoietyDto(moietyId = "moi:apap", canonicalNameZh = "对乙酰氨基酚")
        val detail = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "frm:apap:500mg",
                genericNameZh = "对乙酰氨基酚片",
                dosageForm = "片剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                maxSingleDoseMg = 1000.0,
                maxDailyDoseMg = 2000.0,
                minIntervalHours = 48.0 // 测试 > 24h 长间隔
            ),
            components = listOf(FormulationComponentDto("frm:apap:500mg", "moi:apap", 500.0, "mg", 500.0)),
            moieties = listOf(apap)
        )

        // 历史已有 t=10h (1000mg) 与 t=18h (1000mg)，现在补录 t=4h (500mg) -> [4, 28] 24h 内累计 2500mg > 2000mg
        val backfillReport = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(
            candidate = HistoricalExposureRecord(detail, timeHours = 4.0, doseMultiplier = 1.0),
            recentHistory = listOf(
                HistoricalExposureRecord(detail, timeHours = 10.0, doseMultiplier = 2.0),
                HistoricalExposureRecord(detail, timeHours = 18.0, doseMultiplier = 2.0)
            )
        )
        assertEquals(2500.0, backfillReport.cumulative24hMgByMoiety["moi:apap"] ?: 0.0, 1e-6)
        assertTrue(backfillReport.alerts.any { it.flagType == SafetyGuardFlagType.DAILY_CUMULATIVE_EXCEEDED })

        // t=0h 吃过一次，t=36h 再吃一次：虽超出 24h 窗口，但 36h < minIntervalHours(48h) 必须检出
        val longIntervalReport = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(
            candidate = HistoricalExposureRecord(detail, timeHours = 36.0, doseMultiplier = 1.0),
            recentHistory = listOf(HistoricalExposureRecord(detail, timeHours = 0.0, doseMultiplier = 1.0))
        )
        assertEquals(36.0, longIntervalReport.minElapsedHoursSinceSameMoiety ?: -1.0, 1e-6)
        assertTrue(longIntervalReport.alerts.any { it.flagType == SafetyGuardFlagType.MIN_INTERVAL_VIOLATION })
    }

    @Test
    fun compoundSingleDoseAndIntervalAttributionAreConsistent() {
        val apap = ActiveMoietyDto(moietyId = "moi:apap", canonicalNameZh = "对乙酰氨基酚")
        val codeine = ActiveMoietyDto(moietyId = "moi:codeine", canonicalNameZh = "可待因")
        val compound = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "frm:apap_codeine",
                genericNameZh = "氨酚待因片",
                dosageForm = "片剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                isCompound = true,
                maxSingleDoseMg = 1000.0,
                maxDailyDoseMg = 4000.0,
                minIntervalHours = 4.0
            ),
            components = listOf(
                FormulationComponentDto("frm:apap_codeine", "moi:apap", 500.0, "mg", 500.0, sortOrder = 0),
                FormulationComponentDto("frm:apap_codeine", "moi:codeine", 30.0, "mg", 30.0, sortOrder = 1)
            ),
            moieties = listOf(apap, codeine)
        )
        val pureCodeine = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "frm:codeine:30mg",
                genericNameZh = "磷酸可待因片",
                dosageForm = "片剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL"
            ),
            components = listOf(FormulationComponentDto("frm:codeine:30mg", "moi:codeine", 30.0, "mg", 30.0, sortOrder = 0)),
            moieties = listOf(codeine)
        )

        // 2 片氨酚待因（主成分 APAP = 1000mg == maxSingleDoseMg），不应误报单次超量；
        // 距 2h 前单方可待因 < 4h，间隔违规应精准归因到 moi:codeine 而非首位 moi:apap
        val report = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(
            candidate = HistoricalExposureRecord(compound, timeHours = 2.0, doseMultiplier = 2.0),
            recentHistory = listOf(HistoricalExposureRecord(pureCodeine, timeHours = 0.0, doseMultiplier = 1.0))
        )
        assertFalse(
            "2片氨酚待因（主成分1000mg）不应因累加30mg可待因误报 SINGLE_DOSE_EXCEEDED",
            report.alerts.any { it.flagType == SafetyGuardFlagType.SINGLE_DOSE_EXCEEDED }
        )
        val intervalAlert = report.alerts.first { it.flagType == SafetyGuardFlagType.MIN_INTERVAL_VIOLATION }
        assertEquals("moi:codeine", intervalAlert.moietyId)
    }

    @Test
    fun explicitL4RuleDoesNotDoubleMultiplyWithAutoCypAndNonProdrugIsNotBlocked() {
        val fluoxetine = ActiveMoietyDto(
            moietyId = "moi:fluoxetine",
            canonicalNameZh = "氟西汀",
            pharmaClassCodesJson = """["SSRI"]""",
            cyp450ProfileJson = """{"strongInhibitors":["CYP2D6"]}"""
        )
        val codeine = ActiveMoietyDto(
            moietyId = "moi:codeine",
            canonicalNameZh = "可待因",
            pharmaClassCodesJson = """["OPIOID_PRODRUG"]""",
            cyp450ProfileJson = """{"substrates":["CYP2D6"]}"""
        )
        val explicitRule = DrugInteractionRuleDto(
            ruleId = "rule:ssri_codeine",
            subjectType = InteractionTargetType.PHARMA_CLASS,
            subjectId = "SSRI",
            objectType = InteractionTargetType.MOIETY,
            objectId = "moi:codeine",
            mechanismType = InteractionMechanismType.PK_PRODRUG_BLOCK,
            enzymeCode = "CYP2D6",
            halfLifeMultiplier = 1.0,
            activeMetaboliteMultiplier = 0.2,
            isProdrugBlocked = true,
            severityLevel = InteractionSeverityLevel.UNSAFE,
            summaryZh = "SSRI 阻断可待因活化"
        )
        val report = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(fluoxetine, codeine),
            rules = listOf(explicitRule)
        )
        val mod = report.kineticModifiersByMoiety.getValue("moi:codeine")
        assertEquals("L4 显式规则已覆盖该酶时不应与 L1 自动推理双重叠乘", 0.2, mod.activeMetaboliteMultiplier, 1e-9)
        assertEquals(1.0, mod.halfLifeMultiplier, 1e-9)

        // 非前药底物（咪达唑仑）遇到 CYP3A4 强抑制剂（酮康唑），不应标记 isProdrugBlocked=true
        val ketoconazole = ActiveMoietyDto(
            moietyId = "moi:ketoconazole",
            canonicalNameZh = "酮康唑",
            cyp450ProfileJson = """{"strongInhibitors":["CYP3A4"]}"""
        )
        val midazolam = ActiveMoietyDto(
            moietyId = "moi:midazolam",
            canonicalNameZh = "咪达唑仑",
            pharmaClassCodesJson = """["BENZODIAZEPINE"]""",
            cyp450ProfileJson = """{"substrates":["CYP3A4"]}"""
        )
        val nonProdrugReport = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(ketoconazole, midazolam),
            rules = emptyList()
        )
        val midMod = nonProdrugReport.kineticModifiersByMoiety.getValue("moi:midazolam")
        assertFalse("非前药底物不应无差别标记前药阻断", midMod.isProdrugBlocked)
        assertEquals(2.5, midMod.halfLifeMultiplier, 1e-9)

        // 非法 JSON 产生显式 parseWarnings 而非静默吞掉
        val brokenMoiety = ActiveMoietyDto(
            moietyId = "moi:broken",
            canonicalNameZh = "脏数据药",
            pharmaClassCodesJson = "{not-valid-json",
            cyp450ProfileJson = "[broken"
        )
        val warnReport = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(brokenMoiety, midazolam),
            rules = emptyList()
        )
        assertEquals(2, warnReport.parseWarnings.size)
    }

    @Test
    fun pkSimulatorGuardsNonFiniteInputsSupportsThreeCompartmentOdeAndExposesFallbackFlag() {
        // 1. 全缺失消除参数显式标记 usedDefaultHalfLifeFallback = true
        val bareForm = ClinicalFormulationDto(
            formulationId = "frm:bare",
            genericNameZh = "缺参药",
            dosageForm = "片剂",
            releaseMechanism = ReleaseMechanism.ER,
            route = "ORAL",
            lagTimeHours = Double.NaN,
            releaseDurationHours = Double.POSITIVE_INFINITY,
            bioavailabilityFraction = Double.NaN
        )
        val fallbackSim = ClinicalPkSimulator.simulate(
            formulation = bareForm,
            doses = listOf(
                ClinicalDoseEvent(0.0, 100.0),
                ClinicalDoseEvent(Double.NaN, 50.0),
                ClinicalDoseEvent(1.0, Double.POSITIVE_INFINITY),
                ClinicalDoseEvent(2.0, 50.0, infusionDurationHours = Double.NaN)
            ),
            sampleTimesHours = listOf(0.0, 1.0, Double.NaN, 4.0),
            activeMetabolites = listOf(
                ActiveMetaboliteDto("met:zero", "moi:x", "零半衰期", halfLifeHours = 0.0),
                ActiveMetaboliteDto("met:neg", "moi:x", "负半衰期", halfLifeHours = -2.0),
                ActiveMetaboliteDto("met:nan", "moi:x", "NaN半衰期", halfLifeHours = Double.NaN)
            )
        )
        assertTrue(fallbackSim.usedDefaultHalfLifeFallback)
        assertTrue(fallbackSim.points.all { it.parentConcentration.isFinite() && it.totalActiveExposure.isFinite() })

        // 2. 3 室模型在持续摄入 ODE 与代谢物 ODE 路径下均完整保留第 3 室状态（不再降级为 2 室）
        val threeCompForm = ClinicalFormulationDto(
            formulationId = "frm:three_comp",
            genericNameZh = "三室测试药",
            dosageForm = "口服液",
            releaseMechanism = ReleaseMechanism.IR,
            route = "ORAL",
            compartmentCount = 3,
            kaHoursInv = 1.2,
            keHoursInv = 0.2,
            kcpHoursInv = 0.3,
            kpcHoursInv = 0.15,
            k13HoursInv = 0.1,
            k31HoursInv = 0.04,
            bioavailabilityFraction = 1.0
        )
        val prolongedOde = ClinicalPkSimulator.simulate(
            formulation = threeCompForm,
            doses = listOf(ClinicalDoseEvent(0.0, 100.0, infusionDurationHours = 1.0)),
            sampleTimesHours = listOf(1.0, 4.0)
        )
        assertFalse(prolongedOde.usedDefaultHalfLifeFallback)
        // gut + central + periph1 + periph2 = 4 states
        assertEquals(4, prolongedOde.points.last().compartmentState.size)
        assertTrue("第 3 室应有正分布药量", prolongedOde.points.last().compartmentState[3] > 0.0)

        val metOde = ClinicalPkSimulator.simulate(
            formulation = threeCompForm,
            doses = listOf(ClinicalDoseEvent(0.0, 100.0)),
            sampleTimesHours = listOf(1.0, 4.0),
            activeMetabolites = listOf(
                ActiveMetaboliteDto(
                    metaboliteId = "met:active",
                    parentMoietyId = "moi:three",
                    nameZh = "活性代谢物",
                    formationFraction = 0.5,
                    halfLifeHours = 6.0,
                    pharmacologicalRole = MetaboliteRole.ACTIVE_METABOLITE
                )
            )
        )
        // gut + central + periph1 + periph2 + 1 metabolite = 5 states
        assertEquals(5, metOde.points.last().compartmentState.size)
        assertTrue("带代谢物 3 室 ODE 中第 3 室应有正分布药量", metOde.points.last().compartmentState[3] > 0.0)

        // 3. 零级模型遇到非法 Infinity 剂量不污染 refDoseMg
        val zeroOrderForm = threeCompForm.copy(
            formulationId = "frm:zero_order",
            compartmentCount = 1,
            pkRole = ClinicalPkRole.ZERO_ORDER
        )
        val zeroSim = ClinicalPkSimulator.simulate(
            formulation = zeroOrderForm,
            doses = listOf(
                ClinicalDoseEvent(0.0, 500.0),
                ClinicalDoseEvent(1.0, Double.POSITIVE_INFINITY)
            ),
            sampleTimesHours = listOf(0.5, 2.0, 6.0)
        )
        assertTrue(zeroSim.points.all { it.parentConcentration.isFinite() && it.parentConcentration >= 0.0 })
    }

    @Test
    fun nonCypUgtRulesRespectSubjectRouteAndWeakInhibitorsAndSimvastatinAmplification() {
        val valproate = ActiveMoietyDto(
            moietyId = "moi:valproate",
            canonicalNameZh = "丙戊酸钠",
            cyp450ProfileJson = """{"moderateInhibitors":["CYP2C9"]}"""
        )
        val lamotrigine = ActiveMoietyDto(
            moietyId = "moi:lamotrigine",
            canonicalNameZh = "拉莫三嗪",
            cyp450ProfileJson = """{"substrates":["UGT1A4"]}"""
        )
        val estradiol = ActiveMoietyDto(
            moietyId = "moi:estradiol",
            canonicalNameZh = "雌二醇",
            cyp450ProfileJson = """{"substrates":["CYP3A4"]}"""
        )

        val valproateRule = DrugInteractionRuleDto(
            ruleId = "ddi:valproate_lamotrigine_ugt",
            subjectType = InteractionTargetType.MOIETY,
            subjectId = "moi:valproate",
            objectType = InteractionTargetType.MOIETY,
            objectId = "moi:lamotrigine",
            mechanismType = InteractionMechanismType.PK_NON_CYP_INHIBITION,
            enzymeCode = "UGT1A4",
            halfLifeMultiplier = 2.2,
            severityLevel = InteractionSeverityLevel.DANGEROUS,
            summaryZh = "丙戊酸钠抑制 UGT1A4"
        )
        val oralEstradiolRule = DrugInteractionRuleDto(
            ruleId = "ddi:estradiol_lamotrigine_ugt",
            subjectType = InteractionTargetType.MOIETY,
            subjectId = "moi:estradiol",
            objectType = InteractionTargetType.MOIETY,
            objectId = "moi:lamotrigine",
            mechanismType = InteractionMechanismType.PK_NON_CYP_INDUCTION,
            enzymeCode = "UGT1A4",
            halfLifeMultiplier = 0.55,
            severityLevel = InteractionSeverityLevel.CAUTION,
            summaryZh = "口服雌二醇诱导 UGT1A4",
            subjectRoute = "ORAL"
        )
        val transdermalEstradiolRule = DrugInteractionRuleDto(
            ruleId = "ddi:estradiol_transdermal_lamotrigine_info",
            subjectType = InteractionTargetType.MOIETY,
            subjectId = "moi:estradiol",
            objectType = InteractionTargetType.MOIETY,
            objectId = "moi:lamotrigine",
            mechanismType = InteractionMechanismType.PK_NON_CYP_INDUCTION,
            enzymeCode = "UGT1A4",
            halfLifeMultiplier = null,
            severityLevel = InteractionSeverityLevel.INFO,
            summaryZh = "透皮雌二醇对 UGT1A4 影响轻微",
            subjectRoute = "TRANSDERMAL"
        )

        // 1. 丙戊酸钠非 CYP UGT 抑制正常聚合为 2.2x 半衰期乘子
        val valpReport = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(valproate, lamotrigine),
            rules = listOf(valproateRule)
        )
        assertEquals(2.2, valpReport.kineticModifiersByMoiety.getValue("moi:lamotrigine").halfLifeMultiplier, 1e-9)

        // 2. 口服雌二醇触发 0.55x 诱导，透皮雌二醇凝胶不触发 0.55x
        val oralReport = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(estradiol, lamotrigine),
            rules = listOf(oralEstradiolRule, transdermalEstradiolRule),
            routesByMoiety = mapOf("moi:estradiol" to setOf("ORAL"))
        )
        assertEquals(0.55, oralReport.kineticModifiersByMoiety.getValue("moi:lamotrigine").halfLifeMultiplier, 1e-9)

        val gelReport = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(estradiol, lamotrigine),
            rules = listOf(oralEstradiolRule, transdermalEstradiolRule),
            routesByMoiety = mapOf("moi:estradiol" to setOf("TRANSDERMAL"))
        )
        assertEquals(1.0, gelReport.kineticModifiersByMoiety.getValue("moi:lamotrigine").halfLifeMultiplier, 1e-9)
        assertEquals(1, gelReport.findings.size)
        assertEquals(InteractionSeverityLevel.INFO, gelReport.findings.first().severityLevel)

        // 3. 舍曲林弱 CYP2D6 抑制不触发自动中/强抑制剂规则且零 parseWarnings
        val sertraline = ActiveMoietyDto(
            moietyId = "moi:sertraline",
            canonicalNameZh = "舍曲林",
            cyp450ProfileJson = """{"substrates":["CYP2C19"],"weakInhibitors":["CYP2D6"]}"""
        )
        val dxm = ActiveMoietyDto(
            moietyId = "moi:dextromethorphan",
            canonicalNameZh = "右美沙芬",
            cyp450ProfileJson = """{"substrates":["CYP2D6"]}"""
        )
        val weakReport = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(sertraline, dxm),
            rules = emptyList()
        )
        assertTrue(weakReport.parseWarnings.isEmpty())
        assertTrue(weakReport.findings.none { it.ruleId.startsWith("auto_cyp:") })

        // 4. 辛伐他汀 10 倍活性酸暴增不被旧版 3.0 上限截断
        val clarithromycin = ActiveMoietyDto(
            moietyId = "moi:clarithromycin",
            canonicalNameZh = "克拉霉素",
            pharmaClassCodesJson = """["CYP3A4_STRONG_INHIBITOR"]""",
            cyp450ProfileJson = """{"strongInhibitors":["CYP3A4"]}"""
        )
        val simvastatin = ActiveMoietyDto(
            moietyId = "moi:simvastatin",
            canonicalNameZh = "辛伐他汀",
            cyp450ProfileJson = """{"substrates":["CYP3A4"]}"""
        )
        val simvRule = DrugInteractionRuleDto(
            ruleId = "rule:cyp3a4_strong_inhibitor_simvastatin",
            subjectType = InteractionTargetType.PHARMA_CLASS,
            subjectId = "CYP3A4_STRONG_INHIBITOR",
            objectType = InteractionTargetType.MOIETY,
            objectId = "moi:simvastatin",
            mechanismType = InteractionMechanismType.PK_CYP_INHIBITION,
            enzymeCode = "CYP3A4",
            halfLifeMultiplier = 3.0,
            activeMetaboliteMultiplier = 10.0,
            severityLevel = InteractionSeverityLevel.DANGEROUS,
            summaryZh = "CYP3A4 强抑制剂使辛伐他汀暴露暴增约 10 倍"
        )
        val simvReport = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(clarithromycin, simvastatin),
            rules = listOf(simvRule)
        )
        assertEquals(10.0, simvReport.kineticModifiersByMoiety.getValue("moi:simvastatin").activeMetaboliteMultiplier, 1e-9)
    }

    @Test
    fun depotFlipFlopWashoutIsNeverTruncatedByOralDefaultWashout() {
        val paliperidone = ActiveMoietyDto(
            moietyId = "moi:paliperidone",
            canonicalNameZh = "帕利哌酮",
            referenceHalfLifeHours = 23.0,
            defaultWashoutHours = 120.0
        )
        val depotForm = ClinicalFormulationDto(
            formulationId = "frm:paliperidone_palmitate:injection:depot:100mg",
            genericNameZh = "棕榈酸帕利哌酮注射液",
            dosageForm = "长效注射液",
            releaseMechanism = ReleaseMechanism.DEPOT,
            route = "INTRAMUSCULAR",
            halfLifeHours = 720.0,
            tmaxHours = 312.0,
            pkRole = ClinicalPkRole.DEPOT_FLIP_FLOP
        )
        val sim = ClinicalPkSimulator.simulate(
            formulation = depotForm,
            doses = listOf(ClinicalDoseEvent(0.0, 100.0)),
            sampleTimesHours = listOf(0.0, 312.0, 720.0),
            primaryMoiety = paliperidone
        )
        assertTrue(
            "Depot 长效制剂洗脱期必须至少按 5×720h=3600h 计算，实得=${sim.washoutHours}",
            sim.washoutHours >= 3600.0 - 1e-6
        )
    }

    @Test
    fun symmetricNonPkRuleDeduplicatesAndSameEnzymeMultipleInhibitorsDoNotExplode() {
        val ssriA = ActiveMoietyDto(
            moietyId = "moi:fluoxetine",
            canonicalNameZh = "氟西汀",
            pharmaClassCodesJson = """["SSRI"]""",
            cyp450ProfileJson = """{"strongInhibitors":["CYP3A4"]}"""
        )
        val ssriB = ActiveMoietyDto(
            moietyId = "moi:citalopram",
            canonicalNameZh = "西酞普兰",
            pharmaClassCodesJson = """["SSRI"]""",
            cyp450ProfileJson = """{"strongInhibitors":["CYP3A4"]}"""
        )
        val victim = ActiveMoietyDto(
            moietyId = "moi:midazolam",
            canonicalNameZh = "咪达唑仑",
            cyp450ProfileJson = """{"substrates":["CYP3A4"]}"""
        )
        val symPdRule = DrugInteractionRuleDto(
            ruleId = "rule:ssri_ssri_serotonin",
            subjectType = InteractionTargetType.PHARMA_CLASS,
            subjectId = "SSRI",
            objectType = InteractionTargetType.PHARMA_CLASS,
            objectId = "SSRI",
            mechanismType = InteractionMechanismType.PD_SEROTONERGIC,
            severityLevel = InteractionSeverityLevel.UNSAFE,
            summaryZh = "两药联用血清素综合征风险升高"
        )
        val report = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(ssriA, ssriB, victim),
            rules = listOf(symPdRule)
        )
        val pdHits = report.findings.filter { it.ruleId == "rule:ssri_ssri_serotonin" }
        assertEquals("对称无方向 PD 规则不应产出重复双向条", 1, pdHits.size)

        val victimHlMult = report.kineticModifiersByMoiety.getValue("moi:midazolam").halfLifeMultiplier
        assertEquals("同酶两个 CYP3A4 强抑制剂应取最强单通路 2.5，而非连乘 6.25", 2.5, victimHlMult, 1e-9)
    }

    @Test
    fun compoundSecondaryIngredient24hLimitAndFutureWindowAreDetected() {
        val apap = ActiveMoietyDto(moietyId = "moi:acetaminophen", canonicalNameZh = "对乙酰氨基酚")
        val codeine = ActiveMoietyDto(moietyId = "moi:codeine", canonicalNameZh = "可待因")
        val tramadol = ActiveMoietyDto(moietyId = "moi:tramadol", canonicalNameZh = "曲马多")

        val combo1 = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "frm:combo_codeine_apap",
                genericNameZh = "氨酚待因片",
                dosageForm = "片剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                isCompound = true,
                maxDailyDoseMg = 120.0
            ),
            components = listOf(
                FormulationComponentDto("frm:combo_codeine_apap", "moi:codeine", 30.0, "mg", 30.0, 0),
                FormulationComponentDto("frm:combo_codeine_apap", "moi:acetaminophen", 500.0, "mg", 500.0, 1)
            ),
            moieties = listOf(codeine, apap)
        )
        val combo2 = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "frm:combo_tramadol_apap",
                genericNameZh = "氨酚曲马多片",
                dosageForm = "片剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                isCompound = true,
                maxDailyDoseMg = 300.0
            ),
            components = listOf(
                FormulationComponentDto("frm:combo_tramadol_apap", "moi:tramadol", 37.5, "mg", 37.5, 0),
                FormulationComponentDto("frm:combo_tramadol_apap", "moi:acetaminophen", 500.0, "mg", 500.0, 1)
            ),
            moieties = listOf(tramadol, apap)
        )

        val candidate = HistoricalExposureRecord(combo2, timeHours = 0.0, doseMultiplier = 5.0) // 2500mg APAP
        val futureScheduled = HistoricalExposureRecord(combo1, timeHours = 10.0, doseMultiplier = 4.0) // +2000mg APAP inside [0, 24]
        val guard = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(
            candidate = candidate,
            recentHistory = listOf(futureScheduled),
            knownDailyLimitsByMoiety = mapOf("moi:acetaminophen" to 4000.0)
        )
        assertEquals(4500.0, guard.cumulative24hMgByMoiety["moi:acetaminophen"] ?: 0.0, 1e-6)
        assertTrue(
            "联用两种复方且未来 24h 内累计 4500mg > 4000mg 必须触发 DAILY_CUMULATIVE_EXCEEDED",
            guard.alerts.any {
                it.flagType == SafetyGuardFlagType.DAILY_CUMULATIVE_EXCEEDED &&
                    it.moietyId == "moi:acetaminophen"
            }
        )
    }

    @Test
    fun metaboliteHalfLifeRespectsDdiModifierDuplicateMetDeduplicatedAndFourCompClamped() {
        val prodrug = ClinicalFormulationDto(
            formulationId = "frm:prodrug_ode",
            genericNameZh = "测试前药",
            dosageForm = "片剂",
            releaseMechanism = ReleaseMechanism.IR,
            route = "ORAL",
            compartmentCount = 4, // 超过 3 室应钳位至 3 室，不得降级为 2 室
            halfLifeHours = 3.0,
            tmaxHours = 1.0,
            kcpHoursInv = 0.2,
            kpcHoursInv = 0.15,
            k13HoursInv = 0.1,
            k31HoursInv = 0.08,
            pkRole = ClinicalPkRole.PRODRUG
        )
        val dupMet = ActiveMetaboliteDto(
            metaboliteId = "met:active",
            parentMoietyId = "moi:prodrug",
            nameZh = "活性产物",
            formationFraction = 0.6,
            halfLifeHours = 10.0,
            tmaxHours = 2.0,
            exposureRatio = 1.0,
            potencyWeight = 1.0,
            pharmacologicalRole = MetaboliteRole.PRODRUG_ACTIVE
        )

        val sim = ClinicalPkSimulator.simulate(
            formulation = prodrug,
            doses = listOf(ClinicalDoseEvent(0.0, 100.0)),
            sampleTimesHours = listOf(0.0, 2.0, 10.0, 24.0),
            activeMetabolites = listOf(dupMet, dupMet),
            kineticModifier = PkKineticModifier(halfLifeMultiplier = 2.0, activeMetaboliteMultiplier = 1.0),
            methodology = PkModelMethodology.CLINICAL_COMPARTMENT_V2
        )
        assertTrue("代谢物半衰期应应用 DDI 2x 修正（有效半衰期 >= 20h）", sim.effectiveHalfLifeHours >= 20.0 - 1e-6)
        // t=24h 应存在 1 吸收 + 3 母体室 + 1 去重代谢物室 = 5 个状态，而非 6 个或 4 个
        assertEquals(5, sim.points.last().compartmentState.size)
        val ptLast = sim.points.last()
        assertEquals(
            "PRODRUG 存在非毒代谢物时，totalActiveExposure 不应掺入 0.15 母体残余权重",
            ptLast.metaboliteConcentrations.getValue("met:active"),
            ptLast.totalActiveExposure,
            1e-9
        )
    }
}
