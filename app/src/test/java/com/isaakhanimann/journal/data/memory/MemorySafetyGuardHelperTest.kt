package com.isaakhanimann.journal.data.memory

import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.InteractionMechanismType
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.catalog.InteractionTargetType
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
}
