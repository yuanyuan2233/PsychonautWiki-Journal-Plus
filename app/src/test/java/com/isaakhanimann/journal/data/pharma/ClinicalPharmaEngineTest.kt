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
import com.isaakhanimann.journal.data.pharma.engine.LegacySubstancePkAdapter
import com.isaakhanimann.journal.data.pharma.engine.PkParameterProvenance
import com.isaakhanimann.journal.data.pharma.engine.SafetyGuardFlagType
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.roa.DurationRange
import com.isaakhanimann.journal.data.substances.classes.roa.DurationUnits
import com.isaakhanimann.journal.data.substances.classes.roa.Roa
import com.isaakhanimann.journal.data.substances.classes.roa.RoaDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class ClinicalPharmaEngineTest {

    @Test
    fun solveKaFromTmaxHandlesNormalCriticalAndFlipFlopRegimes() {
        val ke = ln(2.0) / 6.0 // ~0.1155 / h

        // 1. 常规快吸收：tMax = 1.5h (ke * tMax < 1)
        val kaFast = ClinicalPkSimulator.solveKaFromTmaxAndKe(1.5, ke)
        assertTrue(kaFast > ke)
        val recoveredFast = ln(kaFast / ke) / (kaFast - ke)
        assertEquals(1.5, recoveredFast, 1e-9)

        // 2. 临界点：tMax = 1 / ke
        val tCritical = 1.0 / ke
        val kaCritical = ClinicalPkSimulator.solveKaFromTmaxAndKe(tCritical, ke)
        assertEquals(ke, kaCritical, 1e-6)

        // 3. 翻转型 Depot：tMax = 24h (ke * tMax > 1 => ka < ke)
        val kaFlipFlop = ClinicalPkSimulator.solveKaFromTmaxAndKe(24.0, ke)
        assertTrue(kaFlipFlop < ke && kaFlipFlop > 0.0)
        val recoveredFlipFlop = ln(kaFlipFlop / ke) / (kaFlipFlop - ke)
        assertEquals(24.0, recoveredFlipFlop, 1e-9)
    }

    @Test
    fun formulationReleaseMechanismsProduceDistinctPkProfiles() {
        val sampleTimes = (0..24).map { it * 0.5 }
        val dose = listOf(ClinicalDoseEvent(timeHours = 0.0, doseMg = 300.0))

        val irForm = ClinicalFormulationDto(
            formulationId = "frm:ibuprofen:ir",
            genericNameZh = "布洛芬片",
            dosageForm = "片剂",
            releaseMechanism = ReleaseMechanism.IR,
            route = "ORAL",
            halfLifeHours = 2.0,
            tmaxHours = 1.5,
            bioavailabilityFraction = 0.8
        )
        val erForm = irForm.copy(
            formulationId = "frm:ibuprofen:er",
            genericNameZh = "布洛芬缓释胶囊",
            releaseMechanism = ReleaseMechanism.ER,
            releaseDurationHours = 8.0,
            pkRole = ClinicalPkRole.EXTENDED_RELEASE
        )
        val ecForm = irForm.copy(
            formulationId = "frm:ibuprofen:ec",
            genericNameZh = "布洛芬肠溶片",
            releaseMechanism = ReleaseMechanism.EC,
            lagTimeHours = 2.0
        )

        val irRes = ClinicalPkSimulator.simulate(irForm, dose, sampleTimes)
        val erRes = ClinicalPkSimulator.simulate(erForm, dose, sampleTimes)
        val ecRes = ClinicalPkSimulator.simulate(ecForm, dose, sampleTimes)

        val irPeak = irRes.points.maxBy { it.parentConcentration }
        val erPeak = erRes.points.maxBy { it.parentConcentration }
        val ecAt1h = ecRes.points.first { it.timeHours == 1.0 }.parentConcentration
        val ecPeak = ecRes.points.maxBy { it.parentConcentration }

        assertTrue("ER 缓释峰值应低于同剂量 IR", erPeak.parentConcentration < irPeak.parentConcentration)
        assertTrue("ER 缓释达峰时间应晚于 IR", erPeak.timeHours > irPeak.timeHours)
        assertEquals("EC 肠溶在滞后期 (t=1h < lag=2h) 应尚未释放", 0.0, ecAt1h, 1e-12)
        assertTrue("EC 肠溶达峰时间应滞后于 IR", ecPeak.timeHours > irPeak.timeHours)
    }

    @Test
    fun cypInhibitionAndProdrugBlockModifyActiveMetaboliteExposure() {
        val fluoxetine = ActiveMoietyDto(
            moietyId = "moi:fluoxetine",
            canonicalNameZh = "氟西汀",
            pharmaClassCodesJson = """["SSRI"]""",
            cyp450ProfileJson = """{"strongInhibitors":["CYP2D6"]}""",
            referenceHalfLifeHours = 72.0
        )
        val codeine = ActiveMoietyDto(
            moietyId = "moi:codeine",
            canonicalNameZh = "可待因",
            pharmaClassCodesJson = """["OPIOID_PRODRUG"]""",
            cyp450ProfileJson = """{"substrates":["CYP2D6"]}""",
            referenceHalfLifeHours = 3.0
        )
        val classRule = DrugInteractionRuleDto(
            ruleId = "rule:ssri_cyp2d6_prodrug",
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
            summaryZh = "SSRI 强抑制 CYP2D6，会阻断可待因转化为活性吗啡"
        )

        val report = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(fluoxetine, codeine),
            rules = listOf(classRule)
        )
        val modifier = report.kineticModifiersByMoiety["moi:codeine"]!!
        assertTrue("应识别前药激活被阻断", modifier.isProdrugBlocked)
        assertTrue("活性代谢物生成乘子应显著降低", modifier.activeMetaboliteMultiplier < 0.3)

        val codeineForm = ClinicalFormulationDto(
            formulationId = "frm:codeine:ir",
            genericNameZh = "磷酸可待因片",
            dosageForm = "片剂",
            releaseMechanism = ReleaseMechanism.IR,
            route = "ORAL",
            halfLifeHours = 3.0,
            tmaxHours = 1.0,
            bioavailabilityFraction = 0.6,
            pkRole = ClinicalPkRole.PRODRUG
        )
        val morphineMet = ActiveMetaboliteDto(
            metaboliteId = "met:morphine",
            parentMoietyId = "moi:codeine",
            nameZh = "吗啡",
            pathwayEnzyme = "CYP2D6",
            formationFraction = 0.1,
            halfLifeHours = 2.5,
            exposureRatio = 10.0,
            pharmacologicalRole = MetaboliteRole.PRODRUG_ACTIVE
        )

        val times = listOf(0.5, 1.0, 2.0, 4.0, 8.0)
        val dose = listOf(ClinicalDoseEvent(0.0, 30.0))
        val baseline = ClinicalPkSimulator.simulate(
            formulation = codeineForm,
            doses = dose,
            sampleTimesHours = times,
            primaryMoiety = codeine,
            activeMetabolites = listOf(morphineMet)
        )
        val blocked = ClinicalPkSimulator.simulate(
            formulation = codeineForm,
            doses = dose,
            sampleTimesHours = times,
            primaryMoiety = codeine,
            activeMetabolites = listOf(morphineMet),
            kineticModifier = modifier
        )

        val baseMorphinePeak = baseline.points.maxOf { it.metaboliteConcentrations["met:morphine"] ?: 0.0 }
        val blockedMorphinePeak = blocked.points.maxOf { it.metaboliteConcentrations["met:morphine"] ?: 0.0 }
        assertTrue(
            "前药激活被阻断后活性代谢物峰值必须大幅下降 (base=$baseMorphinePeak, blocked=$blockedMorphinePeak)",
            blockedMorphinePeak < baseMorphinePeak * 0.25
        )
    }

    @Test
    fun compoundDrugSafetyGuardDetectsDuplicateMoietyIntervalAndDailyMax() {
        val acetaminophen = ActiveMoietyDto(
            moietyId = "moi:acetaminophen",
            canonicalNameZh = "对乙酰氨基酚",
            referenceHalfLifeHours = 2.5
        )
        val plainForm = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "frm:acetaminophen:500mg",
                genericNameZh = "对乙酰氨基酚片",
                dosageForm = "片剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                maxSingleDoseMg = 1000.0,
                maxDailyDoseMg = 2000.0,
                minIntervalHours = 4.0
            ),
            components = listOf(
                FormulationComponentDto("frm:acetaminophen:500mg", "moi:acetaminophen", 500.0, "mg", 500.0)
            ),
            moieties = listOf(acetaminophen)
        )
        val coldCompoundForm = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "frm:compound_cold_granule",
                genericNameZh = "氨酚黄那敏颗粒",
                dosageForm = "颗粒剂",
                releaseMechanism = ReleaseMechanism.IR,
                route = "ORAL",
                isCompound = true,
                maxSingleDoseMg = 1000.0,
                maxDailyDoseMg = 2000.0,
                minIntervalHours = 4.0
            ),
            components = listOf(
                FormulationComponentDto("frm:compound_cold_granule", "moi:acetaminophen", 250.0, "mg", 250.0)
            ),
            moieties = listOf(acetaminophen)
        )

        val history = listOf(
            HistoricalExposureRecord(plainForm, timeHours = 0.0, doseMultiplier = 2.0),  // 1000 mg
            HistoricalExposureRecord(plainForm, timeHours = 6.0, doseMultiplier = 2.0)   // 1000 mg
        )
        // t=8.0h 再吃一袋含对乙酰氨基酚的复方感冒药 -> 间隔 2h < 4h，且 24h 累计 2250mg > 2000mg，且跨复方重复成分
        val candidate = HistoricalExposureRecord(coldCompoundForm, timeHours = 8.0, doseMultiplier = 1.0)

        val guard = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(candidate, history)
        val flags = guard.alerts.map { it.flagType }.toSet()

        assertEquals(2250.0, guard.cumulative24hMgByMoiety["moi:acetaminophen"] ?: 0.0, 1e-6)
        assertTrue(SafetyGuardFlagType.MIN_INTERVAL_VIOLATION in flags)
        assertTrue(SafetyGuardFlagType.DUPLICATE_ACTIVE_MOIETY in flags)
        assertTrue(SafetyGuardFlagType.DAILY_CUMULATIVE_EXCEEDED in flags)
    }

    @Test
    fun legacyPsyWikiDurationOnlySubstanceConvertsCleanlyIntoPkEngine() {
        val legacySubstance = Substance(
            name = "LegacyTestSubstance",
            commonNames = listOf("旧测试物质"),
            url = "https://example.org",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = listOf("stimulant"),
            roas = listOf(
                Roa(
                    route = AdministrationRoute.ORAL,
                    roaDose = null,
                    roaDuration = RoaDuration(
                        onset = DurationRange(0.25f, 0.5f, DurationUnits.HOURS),
                        comeup = DurationRange(0.5f, 1.0f, DurationUnits.HOURS),
                        peak = DurationRange(2.0f, 3.0f, DurationUnits.HOURS),
                        offset = DurationRange(2.0f, 3.0f, DurationUnits.HOURS),
                        total = DurationRange(6.0f, 8.0f, DurationUnits.HOURS),
                        afterglow = null
                    ),
                    bioavailability = null
                )
            ),
            pharmacokinetics = null
        )

        val adapted = LegacySubstancePkAdapter.adapt(legacySubstance, AdministrationRoute.ORAL)
        assertEquals(PkParameterProvenance.DERIVED_FROM_LEGACY_DURATION, adapted.provenance)

        val sim = ClinicalPkSimulator.simulate(
            formulation = adapted.formulation,
            doses = listOf(ClinicalDoseEvent(0.0, 50.0)),
            sampleTimesHours = listOf(0.0, 0.5, 1.0, 2.0, 4.0, 8.0, 16.0),
            primaryMoiety = adapted.moiety
        )
        val peak = sim.points.maxBy { it.parentConcentration }
        assertTrue("旧五段式经适配器转入 pharmsol PK 模型后应产出合理正峰值", peak.parentConcentration > 0.0)
        assertTrue("t=16h 残余浓度应显著低于峰值", sim.points.last().parentConcentration < peak.parentConcentration * 0.25)
    }

    @Test
    fun bilingualInteractionFindingsAndSafetyAlertsReturnEnglishWithoutCjk() {
        val fluoxetine = ActiveMoietyDto(
            moietyId = "moi:fluoxetine",
            canonicalNameZh = "氟西汀",
            canonicalNameEn = "Fluoxetine",
            cyp450ProfileJson = """{"strongInhibitors":["CYP2D6"]}""",
            pregnancyLactationWarningZh = "孕期谨慎",
            pregnancyLactationWarningEn = "Use with caution in pregnancy"
        )
        val dextromethorphan = ActiveMoietyDto(
            moietyId = "moi:dxm",
            canonicalNameZh = "右美沙芬",
            canonicalNameEn = "Dextromethorphan",
            cyp450ProfileJson = """{"substrates":["CYP2D6"]}"""
        )
        val staticRule = DrugInteractionRuleDto(
            ruleId = "rule:test_bilingual",
            subjectType = InteractionTargetType.MOIETY,
            subjectId = "moi:fluoxetine",
            objectType = InteractionTargetType.MOIETY,
            objectId = "moi:dxm",
            mechanismType = InteractionMechanismType.PD_SEROTONERGIC,
            severityLevel = InteractionSeverityLevel.DANGEROUS,
            summaryZh = "存在血清素综合征风险",
            summaryEn = "Risk of serotonin syndrome",
            detailZh = "请避免联用",
            detailEn = "Avoid concomitant use"
        )

        val report = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(fluoxetine, dextromethorphan),
            rules = listOf(staticRule)
        )
        val cjk = Regex("[\u4E00-\u9FFF]")
        assertTrue(report.findings.size >= 2)
        for (f in report.findings) {
            val enSummary = f.localizedSummary(isZh = false)
            assertTrue("English finding summary must not be blank", enSummary.isNotBlank())
            assertTrue("English finding summary leaked CJK: $enSummary", !cjk.containsMatchIn(enSummary))
            assertTrue("Chinese finding summary should remain Chinese", cjk.containsMatchIn(f.localizedSummary(isZh = true)))
        }
        assertEquals("Use with caution in pregnancy", fluoxetine.localizedPregnancyLactationWarning(isZh = false))
        assertEquals("孕期谨慎", fluoxetine.localizedPregnancyLactationWarning(isZh = true))

        val form = ClinicalFormulationDto(
            formulationId = "frm:apap:500",
            genericNameZh = "对乙酰氨基酚片",
            genericNameEn = "Acetaminophen Tablet",
            dosageForm = "TABLET",
            route = "ORAL",
            maxSingleDoseMg = 1000.0,
            maxDailyDoseMg = 2000.0,
            minIntervalHours = 4.0,
            riskBannerZh = "避免含对乙酰氨基酚复方叠加",
            riskBannerEn = "Avoid duplicate acetaminophen combinations"
        )
        assertEquals("Avoid duplicate acetaminophen combinations", form.localizedRiskBanner(isZh = false))
        val detail = ClinicalFormulationDetailDto(
            formulation = form,
            components = listOf(FormulationComponentDto("frm:apap:500", "moi:apap", 500.0, "mg", 500.0)),
            moieties = listOf(ActiveMoietyDto("moi:apap", "对乙酰氨基酚", "Acetaminophen"))
        )
        val safety = ClinicalInteractionAndSafetyEngine.evaluateSafetyGuard(
            candidate = HistoricalExposureRecord(detail, timeHours = 2.0, doseMultiplier = 3.0),
            recentHistory = listOf(HistoricalExposureRecord(detail, timeHours = 0.0, doseMultiplier = 2.0))
        )
        assertTrue(safety.alerts.isNotEmpty())
        for (alert in safety.alerts) {
            val enMsg = alert.localizedMessage(isZh = false)
            assertTrue("English alert leaked CJK: $enMsg", !cjk.containsMatchIn(enMsg))
        }
    }
}
