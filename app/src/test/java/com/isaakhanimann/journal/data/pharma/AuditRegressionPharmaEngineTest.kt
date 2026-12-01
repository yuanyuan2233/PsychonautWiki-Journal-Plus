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
}
