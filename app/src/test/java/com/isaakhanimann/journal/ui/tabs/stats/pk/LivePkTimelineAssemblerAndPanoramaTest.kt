/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.stats.pk

import android.content.SharedPreferences
import com.isaakhanimann.journal.data.room.experiences.entities.Experience
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.relations.IngestionWithExperienceAndCustomUnit
import com.isaakhanimann.journal.data.routine.SmartExperienceSelector
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.PkCustomizationStore
import com.isaakhanimann.journal.data.substances.UnifiedSubstanceResolver
import com.isaakhanimann.journal.data.substances.classes.ActiveMetabolite
import com.isaakhanimann.journal.data.substances.classes.Category
import com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.SubstanceWithCategories
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepositoryInterface
import com.isaakhanimann.journal.ui.tabs.search.substance.LivePkSubstanceInput
import com.isaakhanimann.journal.ui.tabs.search.substance.LivePkTimelineAssembler
import com.isaakhanimann.journal.ui.tabs.search.substance.PkCurveCalculator
import com.isaakhanimann.journal.ui.tabs.search.substance.RealDoseEvent
import com.isaakhanimann.journal.data.room.experiences.entities.AppColor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class LivePkTimelineAssemblerAndPanoramaTest {

    @Test
    fun sampleProfileAtHours_interpolatesParentTotalAndMetabolitesAccurately() {
        val t0 = 1_700_000_000L
        val tEnd = t0 + 24 * 3600L
        val pk = Pharmacokinetics(
            halfLifeHours = 4.0,
            tMaxHours = 1.5,
            activeMetabolites = listOf(
                ActiveMetabolite(
                    name = "ActiveMet-X",
                    halfLifeHours = 12.0,
                    tMaxHours = 4.0,
                    exposureRatio = 0.6,
                )
            ),
        )
        val sim = PkCurveCalculator.simulateExperienceLivePk(
            substances = listOf(
                LivePkSubstanceInput(
                    canonicalName = "TestDrug",
                    displayName = "TestDrug",
                    color = AppColor.BLUE,
                    pk = pk,
                    doseEvents = listOf(
                        RealDoseEvent(
                            substanceName = "TestDrug",
                            timeEpochSecond = t0 + 3600L,
                            dose = 20.0,
                            units = "mg",
                            isFromCurrentExperience = true,
                        )
                    ),
                )
            ),
            windowStartEpochSecond = t0,
            windowEndEpochSecond = tEnd,
            currentTimeEpochSecond = t0 + 4 * 3600L,
        )
        val profile = sim.profiles.single()

        val beforeDose = PkCurveCalculator.sampleProfileAtHours(profile, 0.5f)
        assertEquals(0f, beforeDose.normalizedTotal, 1e-4f)
        assertEquals(0f, beforeDose.normalizedParent, 1e-4f)

        val aroundPeak = PkCurveCalculator.sampleProfileAtHours(profile, 3.0f)
        assertTrue(aroundPeak.normalizedTotal > 0.4f)
        assertTrue(aroundPeak.normalizedParent > 0.1f)
        assertTrue((aroundPeak.metaboliteNormalized["ActiveMet-X"] ?: 0f) > 0.05f)
        assertNotNull(aroundPeak.activeEquivalentMg)
        assertTrue(aroundPeak.activeEquivalentMg!! > 0.0)

        val clampedBeyondEnd = PkCurveCalculator.sampleProfileAtHours(profile, 999f)
        val atEnd = PkCurveCalculator.sampleProfileAtHours(profile, profile.totalHorizonHours)
        assertEquals(atEnd.normalizedTotal, clampedBeyondEnd.normalizedTotal, 1e-6f)

        val washoutEst = PkCurveCalculator.estimateRemainingWashoutHours(profile, fromHours = 3.0f)
        assertNotNull(washoutEst)
        assertTrue(washoutEst!! > 0.0)
    }

    @Test
    fun washoutCap_distinguishesDdi42dAndPkCarryover180d() {
        // 40 天半衰期 * 5 = 200 天 (4800h)：DDI 维持 42 天 (1008h) 上限，PK 放宽至 180 天 (4320h)
        val ddiCap = SmartExperienceSelector.resolveInteractionWashoutHours(
            customHalfLifeHours = 960.0,
            substanceWashoutHours = null,
            substanceEffectiveHalfLifeHours = null,
            roaTotalMaxHours = null,
        )
        assertEquals(1008.0, ddiCap, 1e-6)

        val pkCap = SmartExperienceSelector.resolvePkCarryoverWashoutHours(
            customHalfLifeHours = 960.0,
            substanceWashoutHours = null,
            substanceEffectiveHalfLifeHours = null,
            roaTotalMaxHours = null,
        )
        assertEquals(4320.0, pkCap, 1e-6)

        // 90 天 (2160h) 储库制剂洗脱期应被完整保留而非截断到 42 天
        val depotPk = SmartExperienceSelector.resolvePkCarryoverWashoutHours(
            customHalfLifeHours = null,
            substanceWashoutHours = 2160.0,
            substanceEffectiveHalfLifeHours = 432.0,
            roaTotalMaxHours = null,
        )
        assertEquals(2160.0, depotPk, 1e-6)
    }

    @Test
    fun assembler_handlesConsumersUnconfirmedUnmodeledAndLongCarryover() = runBlocking {
        val nowEpoch = 1_750_000_000L
        val winStart = nowEpoch - 24 * 3600L
        val winEnd = nowEpoch + 24 * 3600L

        val depotDrug = Substance(
            name = "DepotMed",
            commonNames = listOf("长效储库药"),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = Pharmacokinetics(
                halfLifeHours = 600.0, // 25 天半衰期
                tMaxHours = 72.0,
                washoutHours = 3000.0, // 125 天洗脱期（> 42 天）
                pkRole = "DEPOT_FLIP_FLOP",
            ),
        )
        val dailyMed = Substance(
            name = "DailyMed",
            commonNames = listOf("日服药"),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = Pharmacokinetics(
                halfLifeHours = 6.0,
                tMaxHours = 1.5,
            ),
        )
        val noPkSupplement = Substance(
            name = "NoPkHerb",
            commonNames = listOf("无PK草药"),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = null,
        )

        val resolver = UnifiedSubstanceResolver(
            substanceRepo = FakeSubstanceRepository(listOf(depotDrug, dailyMed, noPkSupplement)),
            pkCustomizationStore = PkCustomizationStore(FakeSharedPreferences()),
        )
        val assembler = LivePkTimelineAssembler(unifiedSubstanceResolver = resolver)

        val ingestions = listOf(
            // 1. 70 天前主用户注射长效储库制剂（超过旧 42 天硬上限，仍在 125 天洗脱期内）
            makeIngestionItem(
                id = 1,
                substanceName = "DepotMed",
                timeEpoch = nowEpoch - 70L * 24L * 3600L,
                dose = 100.0,
                consumerName = null,
                isConfirmed = true,
            ),
            // 2. 窗口内已确认主用户服药
            makeIngestionItem(
                id = 2,
                substanceName = "DailyMed",
                timeEpoch = nowEpoch - 4L * 3600L,
                dose = 10.0,
                consumerName = null,
                isConfirmed = true,
            ),
            // 3. 窗口内未确认的日程计划服药（未来 2 小时）
            makeIngestionItem(
                id = 3,
                substanceName = "DailyMed",
                timeEpoch = nowEpoch + 2L * 3600L,
                dose = 10.0,
                consumerName = null,
                isConfirmed = false,
            ),
            // 4. 窗口内缺少 PK 参数的物质
            makeIngestionItem(
                id = 4,
                substanceName = "NoPkHerb",
                timeEpoch = nowEpoch - 2L * 3600L,
                dose = 500.0,
                consumerName = null,
                isConfirmed = true,
            ),
            // 5. 其他服用人记录，应与主用户隔离
            makeIngestionItem(
                id = 5,
                substanceName = "DailyMed",
                timeEpoch = nowEpoch - 3L * 3600L,
                dose = 20.0,
                consumerName = "Alice",
                isConfirmed = true,
            ),
        )

        // 排除待确认日程模式
        val resultExcluded = assembler.assemble(
            windowIngestions = ingestions,
            companions = emptyList(),
            customSubstances = emptyList(),
            pkCustomizations = emptyMap(),
            enabledExtraInteractions = emptyList(),
            windowStartEpochSecond = winStart,
            windowEndEpochSecond = winEnd,
            currentTimeEpochSecond = nowEpoch,
            consumerName = null,
            currentExperienceId = null,
            includeCarryover = true,
            includeUnconfirmedRoutineDoses = false,
        )

        val profilesExcluded = resultExcluded.simulation?.profiles.orEmpty()
        assertEquals(2, profilesExcluded.size)
        val depotProfile = profilesExcluded.firstOrNull { it.canonicalName == "DepotMed" }
        assertNotNull(depotProfile)
        assertTrue(depotProfile!!.lookbackDaysMax >= 69)
        assertEquals(1, depotProfile.carryoverIngestionCount)

        val dailyExcluded = profilesExcluded.first { it.canonicalName == "DailyMed" }
        assertEquals(1, dailyExcluded.doseEventsInWindow.size)

        // 无 PK 物质被准确分离出来
        assertEquals(1, resultExcluded.unmodeledSubstances.size)
        assertEquals("NoPkHerb", resultExcluded.unmodeledSubstances.single().rawName)

        // 开启待确认日程预演后，未来 2h 剂次纳入 DailyMed 曲线
        val resultIncluded = assembler.assemble(
            windowIngestions = ingestions,
            companions = emptyList(),
            customSubstances = emptyList(),
            pkCustomizations = emptyMap(),
            enabledExtraInteractions = emptyList(),
            windowStartEpochSecond = winStart,
            windowEndEpochSecond = winEnd,
            currentTimeEpochSecond = nowEpoch,
            consumerName = null,
            currentExperienceId = null,
            includeCarryover = true,
            includeUnconfirmedRoutineDoses = true,
        )
        val dailyIncluded = resultIncluded.simulation!!.profiles.first { it.canonicalName == "DailyMed" }
        assertEquals(2, dailyIncluded.doseEventsInWindow.size)

        // 切换到 Alice，只看到 Alice 自己的记录且没有 unmodeled
        val aliceResult = assembler.assemble(
            windowIngestions = ingestions,
            companions = emptyList(),
            customSubstances = emptyList(),
            pkCustomizations = emptyMap(),
            enabledExtraInteractions = emptyList(),
            windowStartEpochSecond = winStart,
            windowEndEpochSecond = winEnd,
            currentTimeEpochSecond = nowEpoch,
            consumerName = "Alice",
            currentExperienceId = null,
            includeCarryover = true,
            includeUnconfirmedRoutineDoses = false,
        )
        val aliceProfiles = aliceResult.simulation?.profiles.orEmpty()
        assertEquals(1, aliceProfiles.size)
        assertEquals("DailyMed", aliceProfiles.single().canonicalName)
        assertTrue(aliceResult.unmodeledSubstances.isEmpty())
    }

    @Test
    fun assembler_mergesSameMoietyIrAndErIntoSingleConvolvedExposureAndRespectsStoredFormulationId() = runBlocking {
        val anchorEpoch = 1_760_000_000L
        val winStart = anchorEpoch
        val winEnd = anchorEpoch + 30L * 3600L

        val metoMoiety = com.isaakhanimann.journal.data.catalog.ActiveMoietyDto(
            moietyId = "moi:metoprolol",
            canonicalNameZh = "美托洛尔",
            canonicalNameEn = "Metoprolol",
            referenceHalfLifeHours = 4.0,
            defaultWashoutHours = 24.0
        )
        val erForm = com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto(
            formulationId = "frm:metoprolol:tablet:er:47_5mg",
            genericNameZh = "琥珀酸美托洛尔缓释片 (47.5mg)",
            genericNameEn = "Metoprolol Succinate Extended-Release Tablet 47.5mg",
            dosageForm = "缓释片",
            releaseMechanism = com.isaakhanimann.journal.data.catalog.ReleaseMechanism.ER,
            route = "ORAL",
            halfLifeHours = 4.0,
            tmaxHours = 7.0,
            releaseDurationHours = 20.0,
            bioavailabilityFraction = 0.40,
            pkRole = com.isaakhanimann.journal.data.catalog.ClinicalPkRole.EXTENDED_RELEASE
        )
        val irForm = com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto(
            formulationId = "frm:metoprolol:tablet:ir:25mg",
            genericNameZh = "酒石酸美托洛尔片(25mg)",
            genericNameEn = "Metoprolol Tartrate Tablets (25mg)",
            dosageForm = "片剂",
            releaseMechanism = com.isaakhanimann.journal.data.catalog.ReleaseMechanism.IR,
            route = "ORAL",
            halfLifeHours = 4.0,
            tmaxHours = 1.5,
            releaseDurationHours = 0.0,
            bioavailabilityFraction = 0.50,
            pkRole = com.isaakhanimann.journal.data.catalog.ClinicalPkRole.STANDARD
        )
        val formMap = mapOf(
            erForm.formulationId to com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto(
                formulation = erForm,
                components = listOf(com.isaakhanimann.journal.data.catalog.FormulationComponentDto(erForm.formulationId, metoMoiety.moietyId, 47.5, "mg", 47.5, 0)),
                moieties = listOf(metoMoiety)
            ),
            irForm.formulationId to com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto(
                formulation = irForm,
                components = listOf(com.isaakhanimann.journal.data.catalog.FormulationComponentDto(irForm.formulationId, metoMoiety.moietyId, 25.0, "mg", 25.0, 0)),
                moieties = listOf(metoMoiety)
            )
        )

        val metoIrSub = Substance(
            name = "Metoprolol",
            commonNames = listOf("美托洛尔", "酒石酸美托洛尔片"),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = Pharmacokinetics(halfLifeHours = 4.0, tMaxHours = 1.5, releaseMechanism = "IR"),
            clinicalMoietyId = "moi:metoprolol",
            clinicalFormulationId = irForm.formulationId,
            clinicalReleaseMechanism = "IR",
        )
        val metoErSub = Substance(
            name = "Metoprolol Succinate Extended-Release Tablet",
            commonNames = listOf("琥珀酸美托洛尔缓释片", "美托洛尔"),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = Pharmacokinetics(
                halfLifeHours = 4.0,
                tMaxHours = 7.0,
                pkRole = "EXTENDED_RELEASE",
                releaseMechanism = "ER",
                releaseDurationHours = 20.0
            ),
            clinicalMoietyId = "moi:metoprolol",
            clinicalFormulationId = erForm.formulationId,
            clinicalReleaseMechanism = "ER",
        )

        val resolver = UnifiedSubstanceResolver(
            substanceRepo = FakeSubstanceRepository(listOf(metoIrSub, metoErSub)),
            pkCustomizationStore = PkCustomizationStore(FakeSharedPreferences()),
        )
        val assembler = LivePkTimelineAssembler(
            unifiedSubstanceResolver = resolver,
            formulationDetailMap = formMap,
        )

        // 1. 纯缓释 vs 纯常释：16h 处缓释血药平台显著高于常释残余
        val erOnly = assembler.assemble(
            windowIngestions = listOf(
                makeIngestionItem(
                    id = 10,
                    substanceName = "Metoprolol", // 模拟药箱/处方存量记录：旧名但存了 ER formulationId
                    timeEpoch = anchorEpoch,
                    dose = 47.5,
                    consumerName = null,
                    isConfirmed = true,
                ).let { it.copy(ingestion = it.ingestion.copy(formulationId = erForm.formulationId)) }
            ),
            companions = emptyList(),
            customSubstances = emptyList(),
            pkCustomizations = emptyMap(),
            enabledExtraInteractions = emptyList(),
            windowStartEpochSecond = winStart,
            windowEndEpochSecond = winEnd,
            currentTimeEpochSecond = anchorEpoch + 16L * 3600L,
        )
        val irOnly = assembler.assemble(
            windowIngestions = listOf(
                makeIngestionItem(
                    id = 11,
                    substanceName = "Metoprolol",
                    timeEpoch = anchorEpoch,
                    dose = 47.5,
                    consumerName = null,
                    isConfirmed = true,
                ).let { it.copy(ingestion = it.ingestion.copy(formulationId = irForm.formulationId)) }
            ),
            companions = emptyList(),
            customSubstances = emptyList(),
            pkCustomizations = emptyMap(),
            enabledExtraInteractions = emptyList(),
            windowStartEpochSecond = winStart,
            windowEndEpochSecond = winEnd,
            currentTimeEpochSecond = anchorEpoch + 16L * 3600L,
        )

        val erProfile = erOnly.simulation!!.profiles.single()
        val irProfile = irOnly.simulation!!.profiles.single()
        val erAt16h = PkCurveCalculator.sampleProfileAtHours(erProfile, 16f).normalizedTotal
        val irAt16h = PkCurveCalculator.sampleProfileAtHours(irProfile, 16f).normalizedTotal
        assertTrue("ER plateau at 16h ($erAt16h) must be much higher than IR residual at 16h ($irAt16h)", erAt16h > irAt16h * 4f)

        // 2. 早服琥珀酸缓释 + 10h 补服酒石酸平片 -> 合并为同一条活性成分曲线
        val mixed = assembler.assemble(
            windowIngestions = listOf(
                makeIngestionItem(
                    id = 12,
                    substanceName = "Metoprolol Succinate Extended-Release Tablet",
                    timeEpoch = anchorEpoch,
                    dose = 47.5,
                    consumerName = null,
                    isConfirmed = true,
                ).let { it.copy(ingestion = it.ingestion.copy(formulationId = erForm.formulationId)) },
                makeIngestionItem(
                    id = 13,
                    substanceName = "Metoprolol",
                    timeEpoch = anchorEpoch + 10L * 3600L,
                    dose = 25.0,
                    consumerName = null,
                    isConfirmed = true,
                ).let { it.copy(ingestion = it.ingestion.copy(formulationId = irForm.formulationId)) },
            ),
            companions = emptyList(),
            customSubstances = emptyList(),
            pkCustomizations = emptyMap(),
            enabledExtraInteractions = emptyList(),
            windowStartEpochSecond = winStart,
            windowEndEpochSecond = winEnd,
            currentTimeEpochSecond = anchorEpoch + 12L * 3600L,
        )
        val mixedProfiles = mixed.simulation!!.profiles
        assertEquals("IR + ER of the same moiety must merge into 1 convolved profile", 1, mixedProfiles.size)
        val mixedProfile = mixedProfiles.single()
        assertEquals(2, mixedProfile.doseEventsInWindow.size)
        assertTrue(
            "Mixed release display label should indicate combined release forms: ${mixedProfile.displayName}",
            mixedProfile.displayName.contains("+")
        )
        val levelBeforeIrBoost = PkCurveCalculator.sampleProfileAtHours(mixedProfile, 9.5f).normalizedTotal
        val levelAtIrSpike = PkCurveCalculator.sampleProfileAtHours(mixedProfile, 11.5f).normalizedTotal
        assertTrue(
            "Afternoon IR dose should create a clear spike ($levelAtIrSpike) on top of ER plateau ($levelBeforeIrBoost)",
            levelAtIrSpike > levelBeforeIrBoost * 1.5f
        )
    }

    @Test
    fun panoramaRangeBounds_alwaysIncludeFutureDecayHorizon() {
        val now = 1_750_000_000L
        PkPanoramaRange.availableRanges(hasAnchoredExperience = false).forEach { range ->
            val (start, end) = range.computeWindowBounds(now)
            assertTrue(start < now)
            assertTrue("Range $range should project past now", end > now)
            assertEquals(range.pastHours * 3600L, now - start)
            assertEquals(range.futureHours * 3600L, end - now)
            assertEquals("Range $range should center now at midpoint", now - start, end - now)
        }
    }

    @Test
    fun simulationBufferAndRecentering_supportsSeamlessPastAndFuturePanning() {
        val vpStart = 1_750_000_000L
        val vpSpan = 72L * 3600L
        val vpEnd = vpStart + vpSpan

        val (bufStart, bufEnd) = computeSimulationBufferBounds(vpStart, vpEnd)
        assertTrue(bufStart < vpStart)
        assertTrue(bufEnd > vpEnd)
        assertEquals((vpSpan * 1.5).toLong(), vpStart - bufStart)
        assertEquals((vpSpan * 1.5).toLong(), bufEnd - vpEnd)

        // 在缓冲区中央轻微左右平移时不应触发后台重算
        assertFalse(shouldRecenterSimulationBuffer(vpStart, vpEnd, bufStart, bufEnd))
        assertFalse(shouldRecenterSimulationBuffer(vpStart - 24L * 3600L, vpEnd - 24L * 3600L, bufStart, bufEnd))
        assertFalse(shouldRecenterSimulationBuffer(vpStart + 24L * 3600L, vpEnd + 24L * 3600L, bufStart, bufEnd))

        // 逼近过去边界或未来边界时应触发无缝缓冲扩展
        val nearPastEdgeStart = bufStart + 6L * 3600L
        assertTrue(shouldRecenterSimulationBuffer(nearPastEdgeStart, nearPastEdgeStart + vpSpan, bufStart, bufEnd))
        val nearFutureEdgeEnd = bufEnd - 6L * 3600L
        assertTrue(shouldRecenterSimulationBuffer(nearFutureEdgeEnd - vpSpan, nearFutureEdgeEnd, bufStart, bufEnd))
    }

    @Test
    fun computeZoomedViewport_preservesAnchorAndRespectsSpanLimits() {
        val start = 1_750_000_000L
        val span = 48L * 3600L
        val end = start + span
        val anchorFrac = 0.75f
        val expectedAnchor = start + (span * anchorFrac).toLong()

        val (zoomInStart, zoomInEnd) = computeZoomedViewport(start, end, scaleFactor = 2f, anchorFraction = anchorFrac)
        assertEquals(span / 2L, zoomInEnd - zoomInStart)
        val actualAnchor = zoomInStart + ((zoomInEnd - zoomInStart) * anchorFrac).toLong()
        assertTrue(kotlin.math.abs(actualAnchor - expectedAnchor) <= 2L)

        // 极限放大/缩小应受最小 6h 与最大 90d 约束
        val (minStart, minEnd) = computeZoomedViewport(start, end, scaleFactor = 1000f, anchorFraction = 0.5f)
        assertEquals(PK_MIN_VIEWPORT_SPAN_SECONDS, minEnd - minStart)

        val (maxStart, maxEnd) = computeZoomedViewport(start, end, scaleFactor = 0.001f, anchorFraction = 0.5f)
        assertEquals(PK_MAX_VIEWPORT_SPAN_SECONDS, maxEnd - maxStart)
    }

    @Test
    fun computeNiceTimeTicks_generatesOrderedInRangeTicks() {
        val start = Instant.parse("2026-12-09T23:31:00Z").epochSecond
        val end3d = start + 96L * 3600L
        val ticks3d = computeNiceTimeTicks(start, end3d, ZoneOffset.UTC)
        assertTrue("Expected multiple daily ticks", ticks3d.size in 3..5)
        ticks3d.forEach { tick ->
            assertTrue(tick.epochSecond in start..end3d)
            assertTrue(tick.fraction in 0f..1f)
            assertFalse("Tick label should not contain irregular :31 minute", tick.label.contains(":31"))
        }

        val end24h = start + 24L * 3600L
        val ticks24h = computeNiceTimeTicks(start, end24h, ZoneOffset.UTC)
        assertTrue("Expected multiple 6h ticks", ticks24h.size in 3..5)
        ticks24h.forEach { tick ->
            assertTrue(tick.epochSecond in start..end24h)
            assertFalse(tick.label.contains(":31"))
        }
    }

    @Test
    fun computeSmartYAxisMaxFraction_amplifiesLowConcentrationCleanly() {
        assertEquals(1.0f, computeSmartYAxisMaxFraction(0f), 1e-4f)
        assertEquals(1.0f, computeSmartYAxisMaxFraction(0.45f), 1e-4f)
        assertEquals(1.0f, computeSmartYAxisMaxFraction(0.95f), 1e-4f)
        assertEquals(0.50f, computeSmartYAxisMaxFraction(0.26f), 1e-4f)
        assertEquals(0.30f, computeSmartYAxisMaxFraction(0.22f), 1e-4f)
        assertEquals(0.20f, computeSmartYAxisMaxFraction(0.14f), 1e-4f)
        assertEquals(0.10f, computeSmartYAxisMaxFraction(0.06f), 1e-4f)
    }

    @Test
    fun assembler_mixedReleaseWithCypInhibitor_appliesDdiMultiplierEvenWhenErPrecedesIr() = runBlocking {
        val anchorEpoch = 1_760_000_000L
        val winStart = anchorEpoch
        val winEnd = anchorEpoch + 36L * 3600L

        val metoMoiety = com.isaakhanimann.journal.data.catalog.ActiveMoietyDto(
            moietyId = "moi:metoprolol",
            canonicalNameZh = "美托洛尔",
            canonicalNameEn = "Metoprolol",
            referenceHalfLifeHours = 4.0,
        )
        val erForm = com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto(
            formulationId = "frm:metoprolol:tablet:er:47_5mg",
            genericNameZh = "琥珀酸美托洛尔缓释片",
            genericNameEn = "Metoprolol Succinate ER Tablet",
            dosageForm = "缓释片",
            releaseMechanism = com.isaakhanimann.journal.data.catalog.ReleaseMechanism.ER,
            route = "ORAL",
            halfLifeHours = 4.0,
            tmaxHours = 7.0,
            releaseDurationHours = 20.0,
            pkRole = com.isaakhanimann.journal.data.catalog.ClinicalPkRole.EXTENDED_RELEASE,
        )
        val irForm = com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto(
            formulationId = "frm:metoprolol:tablet:ir:25mg",
            genericNameZh = "酒石酸美托洛尔片",
            genericNameEn = "Metoprolol Tartrate Tablet",
            dosageForm = "片剂",
            releaseMechanism = com.isaakhanimann.journal.data.catalog.ReleaseMechanism.IR,
            route = "ORAL",
            halfLifeHours = 4.0,
            tmaxHours = 1.5,
            releaseDurationHours = 0.0,
            pkRole = com.isaakhanimann.journal.data.catalog.ClinicalPkRole.STANDARD,
        )
        val formMap = mapOf(
            erForm.formulationId to com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto(
                formulation = erForm,
                components = listOf(com.isaakhanimann.journal.data.catalog.FormulationComponentDto(erForm.formulationId, metoMoiety.moietyId, 47.5, "mg", 47.5, 0)),
                moieties = listOf(metoMoiety),
            ),
            irForm.formulationId to com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto(
                formulation = irForm,
                components = listOf(com.isaakhanimann.journal.data.catalog.FormulationComponentDto(irForm.formulationId, metoMoiety.moietyId, 25.0, "mg", 25.0, 0)),
                moieties = listOf(metoMoiety),
            ),
        )

        val metoIrSub = Substance(
            name = "Metoprolol",
            commonNames = listOf("美托洛尔"),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = Pharmacokinetics(
                halfLifeHours = 4.0,
                tMaxHours = 1.5,
                cypEnzymes = listOf("CYP2D6 (Substrate)"),
                releaseMechanism = "IR",
            ),
            clinicalMoietyId = "moi:metoprolol",
            clinicalFormulationId = irForm.formulationId,
            clinicalReleaseMechanism = "IR",
        )
        val metoErSub = Substance(
            name = "Metoprolol Succinate Extended-Release Tablet",
            commonNames = listOf("琥珀酸美托洛尔缓释片"),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = Pharmacokinetics(
                halfLifeHours = 4.0,
                tMaxHours = 7.0,
                pkRole = "EXTENDED_RELEASE",
                cypEnzymes = listOf("CYP2D6 (Substrate)"),
                releaseMechanism = "ER",
                releaseDurationHours = 20.0,
            ),
            clinicalMoietyId = "moi:metoprolol",
            clinicalFormulationId = erForm.formulationId,
            clinicalReleaseMechanism = "ER",
        )
        val paroxetineSub = Substance(
            name = "Paroxetine",
            commonNames = listOf("帕罗西汀"),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = Pharmacokinetics(
                halfLifeHours = 21.0,
                tMaxHours = 5.0,
                cypEnzymes = listOf("CYP2D6 (强效抑制剂)"),
            ),
        )

        val resolver = UnifiedSubstanceResolver(
            substanceRepo = FakeSubstanceRepository(listOf(metoIrSub, metoErSub, paroxetineSub)),
            pkCustomizationStore = PkCustomizationStore(FakeSharedPreferences()),
        )
        val assembler = LivePkTimelineAssembler(
            unifiedSubstanceResolver = resolver,
            formulationDetailMap = formMap,
        )

        // ER 在前、IR 在后 + 强效 CYP2D6 抑制剂 Paroxetine 联用
        val assembled = assembler.assemble(
            windowIngestions = listOf(
                makeIngestionItem(1, "Metoprolol Succinate Extended-Release Tablet", anchorEpoch, 47.5, null, true)
                    .let { it.copy(ingestion = it.ingestion.copy(formulationId = erForm.formulationId)) },
                makeIngestionItem(2, "Metoprolol", anchorEpoch + 8L * 3600L, 25.0, null, true)
                    .let { it.copy(ingestion = it.ingestion.copy(formulationId = irForm.formulationId)) },
                makeIngestionItem(3, "Paroxetine", anchorEpoch, 20.0, null, true),
            ),
            companions = emptyList(),
            customSubstances = emptyList(),
            pkCustomizations = emptyMap(),
            enabledExtraInteractions = emptyList(),
            windowStartEpochSecond = winStart,
            windowEndEpochSecond = winEnd,
            currentTimeEpochSecond = anchorEpoch + 28L * 3600L,
        )

        val metoProfile = assembled.simulation!!.profiles.first { it.canonicalName == "Metoprolol" }
        assertTrue("Expected CYP2D6 DDI finding on mixed-release profile", metoProfile.ddiFindings.isNotEmpty())
        assertEquals(
            "Strong CYP2D6 inhibitor must scale Metoprolol half-life by 2.5x (4h -> 10h) even under mixed ER+IR",
            10.0,
            metoProfile.pk.halfLifeHours!!,
            0.05
        )
        assertTrue("Unadjusted baseline curve must be populated", metoProfile.unadjustedTotalActivePoints.size >= 2)
        val adjAt30h = metoProfile.totalActivePoints.minByOrNull { kotlin.math.abs(it.hoursFromStart - 30f) }!!.normalizedValue
        val unadjAt30h = metoProfile.unadjustedTotalActivePoints.minByOrNull { kotlin.math.abs(it.hoursFromStart - 30f) }!!.normalizedValue
        assertTrue(
            "DDI-adjusted tail at 30h ($adjAt30h) must clearly exceed unadjusted baseline ($unadjAt30h)",
            adjAt30h > unadjAt30h * 1.8f
        )
    }

    private fun makeIngestionItem(
        id: Int,
        substanceName: String,
        timeEpoch: Long,
        dose: Double,
        consumerName: String?,
        isConfirmed: Boolean,
    ): IngestionWithExperienceAndCustomUnit {
        val instant = Instant.ofEpochSecond(timeEpoch)
        val exp = Experience(
            id = id,
            title = substanceName,
            text = "",
            creationDate = instant,
            sortDate = instant,
            isFavorite = false,
            location = null,
        )
        val ing = Ingestion(
            id = id,
            substanceName = substanceName,
            time = instant,
            administrationRoute = AdministrationRoute.ORAL,
            dose = dose,
            isDoseAnEstimate = false,
            estimatedDoseStandardDeviation = null,
            units = "mg",
            experienceId = id,
            notes = null,
            stomachFullness = null,
            consumerName = consumerName,
            customUnitId = null,
            isConfirmed = isConfirmed,
        )
        return IngestionWithExperienceAndCustomUnit(
            ingestion = ing,
            experience = exp,
            customUnit = null,
        )
    }

    private class FakeSubstanceRepository(
        private val substances: List<Substance> = emptyList(),
    ) : SubstanceRepositoryInterface {
        override fun getAllSubstances(): List<Substance> = substances
        override fun getAllSubstancesWithCategories(): List<SubstanceWithCategories> = emptyList()
        override fun getAllCategories(): List<Category> = emptyList()
        override fun getSubstance(substanceName: String): Substance? =
            substances.firstOrNull { it.name.equals(substanceName, ignoreCase = true) }

        override fun getCategory(categoryName: String): Category? = null
        override fun getSubstanceWithCategories(substanceName: String): SubstanceWithCategories? = null
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? MutableSet<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class FakeEditor : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) pending[key] = values?.toMutableSet()
            }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply {
                if (key != null) {
                    removals.add(key)
                    pending.remove(key)
                }
            }
            override fun clear() = apply {
                clearAll = true
                pending.clear()
                removals.clear()
            }
            override fun commit(): Boolean {
                if (clearAll) data.clear()
                for (k in removals) data.remove(k)
                for ((k, v) in pending) {
                    if (v == null) data.remove(k) else data[k] = v
                }
                return true
            }
            override fun apply() {
                commit()
            }
        }
    }
}
