package com.isaakhanimann.journal.data.memory

import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.InteractionMechanismType
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.catalog.InteractionTargetType
import com.isaakhanimann.journal.data.catalog.ManufacturedProductVariantDto
import com.isaakhanimann.journal.data.memory.impl.MemorySafetyGuardHelper
import com.isaakhanimann.journal.data.pharma.engine.SafetyGuardFlagType
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

class MemorySafetyGuardHelperTest {

    private fun buildApapCatalog(): FakeClinicalDrugCatalogReader {
        val apapMoiety = ActiveMoietyDto(
            moietyId = "moiety_apap",
            canonicalNameZh = "对乙酰氨基酚",
            canonicalNameEn = "Acetaminophen"
        )
        val cpmMoiety = ActiveMoietyDto(
            moietyId = "moiety_cpm",
            canonicalNameZh = "马来酸氯苯那敏",
            canonicalNameEn = "Chlorpheniramine"
        )

        val singleApap = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "form_apap_500",
                genericNameZh = "对乙酰氨基酚片",
                genericNameEn = "Acetaminophen Tablet",
                dosageForm = "片剂",
                route = "ORAL",
                isCompound = false,
                maxSingleDoseMg = 1000.0,
                maxDailyDoseMg = 2000.0,
                minIntervalHours = 4.0
            ),
            components = listOf(
                FormulationComponentDto(
                    formulationId = "form_apap_500",
                    moietyId = "moiety_apap",
                    strengthValue = 500.0,
                    strengthUnit = "mg",
                    strengthMgEquivalent = 500.0,
                    sortOrder = 0
                )
            ),
            moieties = listOf(apapMoiety)
        )

        val compoundCold = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "form_cold_compound",
                genericNameZh = "复方氨酚烷胺片",
                genericNameEn = "Compound Paracetamol & Amantadine",
                dosageForm = "片剂",
                route = "ORAL",
                isCompound = true,
                maxSingleDoseMg = 1000.0,
                maxDailyDoseMg = 2000.0,
                minIntervalHours = 4.0
            ),
            components = listOf(
                FormulationComponentDto(
                    formulationId = "form_cold_compound",
                    moietyId = "moiety_apap",
                    strengthValue = 325.0,
                    strengthUnit = "mg",
                    strengthMgEquivalent = 325.0,
                    sortOrder = 0
                ),
                FormulationComponentDto(
                    formulationId = "form_cold_compound",
                    moietyId = "moiety_cpm",
                    strengthValue = 2.0,
                    strengthUnit = "mg",
                    strengthMgEquivalent = 2.0,
                    sortOrder = 1
                )
            ),
            moieties = listOf(apapMoiety, cpmMoiety)
        )

        val sampleRule = DrugInteractionRuleDto(
            ruleId = "rule_demo_sedation",
            subjectType = InteractionTargetType.MOIETY,
            subjectId = "moiety_apap",
            objectType = InteractionTargetType.MOIETY,
            objectId = "moiety_cpm",
            mechanismType = InteractionMechanismType.OTHER,
            severityLevel = InteractionSeverityLevel.INFO,
            summaryZh = "复方感冒药并发评估记录（非指令性参考）"
        )

        return FakeClinicalDrugCatalogReader(
            detailsByFormulationId = mapOf(
                singleApap.formulation.formulationId to singleApap,
                compoundCold.formulation.formulationId to compoundCold
            ),
            legacyAliasMap = mapOf(
                "Acetaminophen" to "form_apap_500",
                "对乙酰氨基酚片" to "form_apap_500",
                "复方氨酚烷胺片" to "form_cold_compound"
            ),
            interactionRules = listOf(sampleRule)
        )
    }

    @Test
    fun singlePlusCompoundAccumulates24hMgAndTriggersMinIntervalAndDuplicateAlerts() = runBlocking {
        val routineDao = FakeRoutineDao()
        val now = Instant.parse("2026-06-01T14:00:00Z")
        val helper = MemorySafetyGuardHelper(
            routineDao = routineDao,
            catalogReader = buildApapCatalog(),
            experienceDao = null,
            clock = Clock.fixed(now, ZoneOffset.UTC)
        )

        // 2 小时前服用了 2 片复方感冒药（含对乙酰氨基酚 325 * 2 = 650 mg），
        // 8 小时前服用了 1000 mg 对乙酰氨基酚单方（2 片）
        routineDao.seedIngestions(
            Ingestion(
                id = 1,
                substanceName = "复方氨酚烷胺片",
                time = now.minus(2, ChronoUnit.HOURS),
                administrationRoute = AdministrationRoute.ORAL,
                dose = 2.0,
                isDoseAnEstimate = false,
                estimatedDoseStandardDeviation = null,
                units = "片",
                experienceId = 1,
                notes = null,
                stomachFullness = null,
                consumerName = null,
                customUnitId = null,
                isConfirmed = true,
                routineScheduleId = 11,
                profileId = UserProfile.DEFAULT_ID,
                formulationId = "form_cold_compound"
            ),
            Ingestion(
                id = 2,
                substanceName = "对乙酰氨基酚片",
                time = now.minus(8, ChronoUnit.HOURS),
                administrationRoute = AdministrationRoute.ORAL,
                dose = 1000.0,
                isDoseAnEstimate = false,
                estimatedDoseStandardDeviation = null,
                units = "mg",
                experienceId = 1,
                notes = null,
                stomachFullness = null,
                consumerName = null,
                customUnitId = null,
                isConfirmed = true,
                routineScheduleId = 10,
                profileId = UserProfile.DEFAULT_ID,
                formulationId = "form_apap_500"
            )
        )

        // 本次拟补服 1 片（500 mg）对乙酰氨基酚单方：
        // 24h 累计 = 650 + 1000 + 500 = 2150 mg > 2000 mg 上限；且距复方仅 2.0h < 4.0h 最短间隔
        val summary = helper.evaluateForPendingDose(
            profileId = UserProfile.DEFAULT_ID,
            formulationId = "form_apap_500",
            substanceName = "对乙酰氨基酚片",
            candidateDoseValue = 500.0,
            candidateUnits = "mg",
            actionTime = now
        )

        assertNotNull(summary)
        assertTrue(summary!!.hasAnyWarning)
        assertEquals(4.0, summary.minIntervalHoursRef!!, 1e-6)

        val apapSummary = summary.moietySummaries.first { it.moietyId == "moiety_apap" }
        assertEquals(2150.0, apapSummary.cumulative24hMg, 1e-6)
        assertTrue(apapSummary.exceedsDailyLimit)

        val flagTypes = summary.safetyReport.alerts.map { it.flagType }.toSet()
        assertTrue(SafetyGuardFlagType.MIN_INTERVAL_VIOLATION in flagTypes)
        assertTrue(SafetyGuardFlagType.DUPLICATE_ACTIVE_MOIETY in flagTypes)
        assertTrue(SafetyGuardFlagType.DAILY_CUMULATIVE_EXCEEDED in flagTypes)
        assertEquals(2.0, summary.safetyReport.minElapsedHoursSinceSameMoiety!!, 1e-6)
        assertTrue(summary.interactionReport.findings.isNotEmpty())
    }

    @Test
    fun uncatalogedSubstanceReturnsNullGracefully() = runBlocking {
        val helper = MemorySafetyGuardHelper(
            routineDao = FakeRoutineDao(),
            catalogReader = buildApapCatalog(),
            experienceDao = null,
            clock = Clock.fixed(Instant.parse("2026-06-01T14:00:00Z"), ZoneOffset.UTC)
        )

        val summary = helper.evaluateForPendingDose(
            profileId = UserProfile.DEFAULT_ID,
            formulationId = null,
            substanceName = "Unknown Herbal Tea"
        )
        assertNull(summary)
    }

    @Test
    fun liquidVolumeUnit_convertsUsingSpecConcentrationAndSafelyZerosWhenUnknown() = runBlocking {
        val now = Instant.parse("2026-06-01T14:00:00Z")
        val ibuMoiety = ActiveMoietyDto(moietyId = "moiety_ibu", canonicalNameZh = "布洛芬", canonicalNameEn = "Ibuprofen")

        val syrupWithSpec = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "form_ibu_syrup_spec",
                genericNameZh = "布洛芬混悬液",
                dosageForm = "口服混悬液",
                route = "ORAL",
                maxDailyDoseMg = 1200.0
            ),
            components = listOf(
                FormulationComponentDto(
                    formulationId = "form_ibu_syrup_spec",
                    moietyId = "moiety_ibu",
                    strengthValue = 2000.0,
                    strengthUnit = "mg",
                    strengthMgEquivalent = 2000.0,
                    sortOrder = 0
                )
            ),
            moieties = listOf(ibuMoiety),
            variants = listOf(
                ManufacturedProductVariantDto(
                    variantId = "v1",
                    formulationId = "form_ibu_syrup_spec",
                    specLabelZh = "100ml:2g",
                    quantityUnitZh = "ml"
                )
            )
        )

        val syrupNoSpec = syrupWithSpec.copy(
            formulation = syrupWithSpec.formulation.copy(formulationId = "form_ibu_syrup_nospec"),
            components = listOf(
                syrupWithSpec.components.first().copy(formulationId = "form_ibu_syrup_nospec")
            ),
            variants = emptyList()
        )

        val catalog = FakeClinicalDrugCatalogReader(
            detailsByFormulationId = mapOf(
                "form_ibu_syrup_spec" to syrupWithSpec,
                "form_ibu_syrup_nospec" to syrupNoSpec
            )
        )
        val helper = MemorySafetyGuardHelper(
            routineDao = FakeRoutineDao(),
            catalogReader = catalog,
            experienceDao = null,
            clock = Clock.fixed(now, ZoneOffset.UTC)
        )

        // 100ml:2g => 20 mg/mL，服 5 mL 应换算为 100 mg（绝不是 5 * 2000 = 10000 mg！）
        val withSpecSummary = helper.evaluateForPendingDose(
            profileId = UserProfile.DEFAULT_ID,
            formulationId = "form_ibu_syrup_spec",
            substanceName = "布洛芬混悬液",
            candidateDoseValue = 5.0,
            candidateUnits = "mL",
            actionTime = now
        )!!
        val ibuWithSpec = withSpecSummary.moietySummaries.first { it.moietyId == "moiety_ibu" }
        assertEquals(100.0, ibuWithSpec.cumulative24hMg, 1e-6)

        // 无浓度元数据时，5 mL 应安全置 0.0 mg，避免误放大暴露
        val noSpecSummary = helper.evaluateForPendingDose(
            profileId = UserProfile.DEFAULT_ID,
            formulationId = "form_ibu_syrup_nospec",
            substanceName = "布洛芬混悬液",
            candidateDoseValue = 5.0,
            candidateUnits = "mL",
            actionTime = now
        )!!
        val ibuNoSpec = noSpecSummary.moietySummaries.firstOrNull { it.moietyId == "moiety_ibu" }
        assertEquals(0.0, ibuNoSpec?.cumulative24hMg ?: 0.0, 1e-6)
    }

    @Test
    fun compoundWithinSafeLimitStillDisplaysExternalMaxDailyDoseRef() = runBlocking {
        val now = Instant.parse("2026-06-01T14:00:00Z")
        val helper = MemorySafetyGuardHelper(
            routineDao = FakeRoutineDao(),
            catalogReader = buildApapCatalog(),
            experienceDao = null,
            clock = Clock.fixed(now, ZoneOffset.UTC)
        )

        // 仅服 1 片复方感冒药（325mg < 2000mg 未超限），卡片仍应展示对乙酰氨基酚参考日上限 2000mg
        val summary = helper.evaluateForPendingDose(
            profileId = UserProfile.DEFAULT_ID,
            formulationId = "form_cold_compound",
            substanceName = "复方氨酚烷胺片",
            candidateDoseValue = 1.0,
            candidateUnits = "片",
            actionTime = now
        )!!
        val apap = summary.moietySummaries.first { it.moietyId == "moiety_apap" }
        assertEquals(325.0, apap.cumulative24hMg, 1e-6)
        assertEquals(2000.0, apap.maxDailyDoseMgRef!!, 1e-6)
    }

    @Test
    fun concentrationUnitComponentWithoutStrengthMgEquivalent_stillTriggersOverdoseGuardAndSupportsMicroSignPercentAndCnUnits() = runBlocking {
        val now = Instant.parse("2026-06-01T14:00:00Z")
        val ibuMoiety = ActiveMoietyDto(moietyId = "moiety_ibu", canonicalNameZh = "布洛芬", canonicalNameEn = "Ibuprofen")
        val fentaMoiety = ActiveMoietyDto(moietyId = "moiety_micro", canonicalNameZh = "微克测试液", canonicalNameEn = "MicroLiquid")

        val concComponentSyrup = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "form_ibu_conc_comp",
                genericNameZh = "布洛芬混悬液",
                dosageForm = "口服混悬液",
                route = "ORAL",
                maxSingleDoseMg = 200.0,
                maxDailyDoseMg = 600.0
            ),
            components = listOf(
                FormulationComponentDto(
                    formulationId = "form_ibu_conc_comp",
                    moietyId = "moiety_ibu",
                    strengthValue = 100.0,
                    strengthUnit = "mg/5ml",
                    strengthMgEquivalent = null,
                    sortOrder = 0
                )
            ),
            moieties = listOf(ibuMoiety)
        )

        val microSignAndPercentLiquid = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "form_micro_sign",
                genericNameZh = "微克滴剂",
                dosageForm = "滴剂",
                route = "ORAL",
                maxDailyDoseMg = 50.0
            ),
            components = listOf(
                FormulationComponentDto(
                    formulationId = "form_micro_sign",
                    moietyId = "moiety_micro",
                    strengthValue = 500.0,
                    strengthUnit = "\u00B5g/ml", // U+00B5 MICRO SIGN
                    strengthMgEquivalent = null,
                    sortOrder = 0
                )
            ),
            moieties = listOf(fentaMoiety)
        )

        val percentSolution = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "form_pct_2",
                genericNameZh = "2% 口服溶液",
                dosageForm = "溶液剂",
                route = "ORAL",
                maxDailyDoseMg = 500.0
            ),
            components = listOf(
                FormulationComponentDto(
                    formulationId = "form_pct_2",
                    moietyId = "moiety_ibu",
                    strengthValue = 2.0,
                    strengthUnit = "%",
                    strengthMgEquivalent = null,
                    sortOrder = 0
                )
            ),
            moieties = listOf(ibuMoiety)
        )

        val cnSpecSolution = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "form_cn_spec",
                genericNameZh = "中文规格溶液",
                dosageForm = "口服液",
                route = "ORAL",
                maxDailyDoseMg = 500.0
            ),
            components = listOf(
                FormulationComponentDto(
                    formulationId = "form_cn_spec",
                    moietyId = "moiety_ibu",
                    strengthValue = null,
                    strengthUnit = null,
                    strengthMgEquivalent = null,
                    sortOrder = 0
                )
            ),
            moieties = listOf(ibuMoiety),
            variants = listOf(
                ManufacturedProductVariantDto(
                    variantId = "v_cn",
                    formulationId = "form_cn_spec",
                    specLabelZh = "10毫升:100毫克",
                    quantityUnitZh = "毫升"
                )
            )
        )

        val catalog = FakeClinicalDrugCatalogReader(
            detailsByFormulationId = mapOf(
                "form_ibu_conc_comp" to concComponentSyrup,
                "form_micro_sign" to microSignAndPercentLiquid,
                "form_pct_2" to percentSolution,
                "form_cn_spec" to cnSpecSolution
            )
        )
        val helper = MemorySafetyGuardHelper(
            routineDao = FakeRoutineDao(),
            catalogReader = catalog,
            experienceDao = null,
            clock = Clock.fixed(now, ZoneOffset.UTC)
        )

        // 100mg/5ml => 20mg/ml，服 15 mL = 300 mg > maxSingleDoseMg (200 mg)
        val concSummary = helper.evaluateForPendingDose(
            profileId = UserProfile.DEFAULT_ID,
            formulationId = "form_ibu_conc_comp",
            substanceName = "布洛芬混悬液",
            candidateDoseValue = 15.0,
            candidateUnits = "mL",
            actionTime = now
        )!!
        val ibuConc = concSummary.moietySummaries.first { it.moietyId == "moiety_ibu" }
        assertEquals(300.0, ibuConc.cumulative24hMg, 1e-6)
        assertTrue(SafetyGuardFlagType.SINGLE_DOSE_EXCEEDED in concSummary.safetyReport.alerts.map { it.flagType })

        // 500 µg/ml (U+00B5) * 4 mL = 2.0 mg
        val microSummary = helper.evaluateForPendingDose(
            profileId = UserProfile.DEFAULT_ID,
            formulationId = "form_micro_sign",
            substanceName = "微克滴剂",
            candidateDoseValue = 4.0,
            candidateUnits = "mL",
            actionTime = now
        )!!
        assertEquals(2.0, microSummary.moietySummaries.first { it.moietyId == "moiety_micro" }.cumulative24hMg, 1e-6)

        // 2% w/v = 20 mg/mL，服 5 mL = 100 mg
        val pctSummary = helper.evaluateForPendingDose(
            profileId = UserProfile.DEFAULT_ID,
            formulationId = "form_pct_2",
            substanceName = "2% 口服溶液",
            candidateDoseValue = 5.0,
            candidateUnits = "mL",
            actionTime = now
        )!!
        assertEquals(100.0, pctSummary.moietySummaries.first { it.moietyId == "moiety_ibu" }.cumulative24hMg, 1e-6)

        // 10毫升:100毫克 = 10 mg/mL，服 6 mL = 60 mg
        val cnSummary = helper.evaluateForPendingDose(
            profileId = UserProfile.DEFAULT_ID,
            formulationId = "form_cn_spec",
            substanceName = "中文规格溶液",
            candidateDoseValue = 6.0,
            candidateUnits = "mL",
            actionTime = now
        )!!
        assertEquals(60.0, cnSummary.moietySummaries.first { it.moietyId == "moiety_ibu" }.cumulative24hMg, 1e-6)
    }
}
