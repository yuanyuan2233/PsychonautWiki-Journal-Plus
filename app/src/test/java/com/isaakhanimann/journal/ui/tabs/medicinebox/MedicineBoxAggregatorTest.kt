package com.isaakhanimann.journal.ui.tabs.medicinebox

import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.memory.FakeInventoryDao
import com.isaakhanimann.journal.data.memory.FakeRoutineDao
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertDto
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.data.memory.ReplenishmentEvaluationInput
import com.isaakhanimann.journal.data.memory.ReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryReplenishmentPolicy
import com.isaakhanimann.journal.data.room.v2.PolicyMetaCodec
import com.isaakhanimann.journal.data.room.v2.ReplenishScope
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.BatchExpiryStatus
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxAggregator
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxFilter
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxGroupKeyResolver
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxMassFormatter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class MedicineBoxAggregatorTest {

    private val fakeReplenishmentEngine = object : ReplenishmentMemoryEngine {
        override fun evaluateSingle(
            input: ReplenishmentEvaluationInput,
            now: Instant
        ): ReplenishmentAlertDto {
            val baseline = when (input.baselineMode) {
                StockBaselineMode.USER_TARGET_STOCK -> input.userTargetStockQty ?: input.activeBatchesInitialQty
                StockBaselineMode.ACTIVE_BATCHES_INITIAL -> input.activeBatchesInitialQty
            }
            val ratio = if (baseline > 0.0) (input.currentRemainingQty / baseline).coerceAtLeast(0.0) else 1.0
            val snoozed = input.snoozedUntilEpochMillis != null && input.snoozedUntilEpochMillis > now.toEpochMilli()
            val level = when {
                input.currentRemainingQty <= 0.0 -> ReplenishmentAlertLevel.EMPTY
                ratio <= input.lowThresholdRatio * 0.5 -> ReplenishmentAlertLevel.LOW_URGENT
                ratio <= input.lowThresholdRatio -> ReplenishmentAlertLevel.LOW_SOON
                else -> ReplenishmentAlertLevel.OK
            }
            return ReplenishmentAlertDto(
                profileId = input.profileId,
                targetKey = input.targetKey,
                displayName = input.displayName,
                formulationId = input.formulationId,
                unit = input.unit,
                remainingQty = input.currentRemainingQty,
                baselineQty = baseline,
                remainingRatio = ratio,
                alertLevel = level,
                isSnoozed = snoozed
            )
        }

        override fun observeActiveAlerts(profileId: String): Flow<List<ReplenishmentAlertDto>> =
            flowOf(emptyList())
    }

    private val oxyMoiety = ActiveMoietyDto(
        moietyId = "oxycodone",
        canonicalNameZh = "羟考酮",
        canonicalNameEn = "Oxycodone"
    )
    private val naloxoneMoiety = ActiveMoietyDto(
        moietyId = "naloxone",
        canonicalNameZh = "纳洛酮",
        canonicalNameEn = "Naloxone"
    )

    private val oxyIrDetail = ClinicalFormulationDetailDto(
        formulation = ClinicalFormulationDto(
            formulationId = "form_oxy_ir_5",
            genericNameZh = "盐酸羟考酮片",
            genericNameEn = "Oxycodone IR",
            dosageForm = "tablet",
            releaseMechanism = ReleaseMechanism.IR,
            route = "oral",
            isCompound = false
        ),
        components = listOf(
            FormulationComponentDto(
                formulationId = "form_oxy_ir_5",
                moietyId = "oxycodone",
                strengthValue = 5.0,
                strengthUnit = "mg",
                strengthMgEquivalent = 5.0,
                sortOrder = 0
            )
        ),
        moieties = listOf(oxyMoiety)
    )

    private val oxyErDetail = ClinicalFormulationDetailDto(
        formulation = ClinicalFormulationDto(
            formulationId = "form_oxy_er_10",
            genericNameZh = "盐酸羟考酮缓释片",
            genericNameEn = "Oxycodone ER",
            dosageForm = "tablet",
            releaseMechanism = ReleaseMechanism.ER,
            route = "oral",
            isCompound = false
        ),
        components = listOf(
            FormulationComponentDto(
                formulationId = "form_oxy_er_10",
                moietyId = "oxycodone",
                strengthValue = 10.0,
                strengthUnit = "mg",
                strengthMgEquivalent = 10.0,
                sortOrder = 0
            )
        ),
        moieties = listOf(oxyMoiety)
    )

    private val oxyNaloxoneCompoundDetail = ClinicalFormulationDetailDto(
        formulation = ClinicalFormulationDto(
            formulationId = "form_oxy_naloxone_er",
            genericNameZh = "氨酚/纳洛酮羟考酮缓释片",
            genericNameEn = "Oxycodone / Naloxone ER",
            dosageForm = "tablet",
            releaseMechanism = ReleaseMechanism.ER,
            route = "oral",
            isCompound = true
        ),
        components = listOf(
            FormulationComponentDto(
                formulationId = "form_oxy_naloxone_er",
                moietyId = "oxycodone",
                strengthValue = 10.0,
                strengthUnit = "mg",
                strengthMgEquivalent = 10.0,
                sortOrder = 0
            ),
            FormulationComponentDto(
                formulationId = "form_oxy_naloxone_er",
                moietyId = "naloxone",
                strengthValue = 5.0,
                strengthUnit = "mg",
                strengthMgEquivalent = 5.0,
                sortOrder = 1
            )
        ),
        moieties = listOf(oxyMoiety, naloxoneMoiety)
    )

    @Test
    fun singleMoietyIrAndErMergeIntoOneGroupWhileCompoundIsStrictlyIsolated() {
        val singleIrKey = MedicineBoxGroupKeyResolver.resolveGroupKey(oxyIrDetail)
        val singleErKey = MedicineBoxGroupKeyResolver.resolveGroupKey(oxyErDetail)
        val compoundKey = MedicineBoxGroupKeyResolver.resolveGroupKey(oxyNaloxoneCompoundDetail)

        assertEquals("moiety:oxycodone", singleIrKey)
        assertEquals("moiety:oxycodone", singleErKey)
        assertEquals("compound:naloxone+oxycodone", compoundKey)

        val today = LocalDate.of(2026, 6, 1)
        val now = today.atStartOfDay(ZoneOffset.UTC).toInstant()

        val batches = listOf(
            InventoryBatch(
                id = 1L,
                groupKey = singleIrKey,
                formulationId = oxyIrDetail.formulation.formulationId,
                legacyName = "盐酸羟考酮片",
                initialQty = 20.0,
                currentQty = 10.0,
                qtyUnit = "片",
                strengthPerUnit = 5.0,
                strengthUnit = "mg",
                expiryEpochDay = today.plusDays(90).toEpochDay()
            ),
            InventoryBatch(
                id = 2L,
                groupKey = singleErKey,
                formulationId = oxyErDetail.formulation.formulationId,
                legacyName = "盐酸羟考酮缓释片",
                initialQty = 20.0,
                currentQty = 18.0,
                qtyUnit = "片",
                strengthPerUnit = 10.0,
                strengthUnit = "mg",
                expiryEpochDay = today.plusDays(120).toEpochDay()
            ),
            InventoryBatch(
                id = 3L,
                groupKey = compoundKey,
                formulationId = oxyNaloxoneCompoundDetail.formulation.formulationId,
                legacyName = "羟考酮纳洛酮缓释片",
                initialQty = 28.0,
                currentQty = 14.0,
                qtyUnit = "片",
                strengthPerUnit = 15.0,
                strengthUnit = "mg",
                expiryEpochDay = today.plusDays(60).toEpochDay()
            )
        )

        val details = mapOf(
            oxyIrDetail.formulation.formulationId to oxyIrDetail,
            oxyErDetail.formulation.formulationId to oxyErDetail,
            oxyNaloxoneCompoundDetail.formulation.formulationId to oxyNaloxoneCompoundDetail
        )

        val overview = MedicineBoxAggregator.aggregate(
            batches = batches,
            policies = emptyList(),
            detailsByFormulationId = details,
            replenishmentEngine = fakeReplenishmentEngine,
            now = now,
            zoneId = ZoneOffset.UTC
        )

        // 单方与复方必须严格隔离为 2 个独立主条目
        assertEquals(2, overview.allGroups.size)

        val singleGroup = overview.allGroups.first { it.groupKey == "moiety:oxycodone" }
        assertFalse(singleGroup.isCompound)
        assertEquals("羟考酮", singleGroup.displayName)
        assertEquals(28.0, singleGroup.totalCurrentQty, 1e-6)
        // 总质量 = 10*5mg + 18*10mg = 230 mg
        assertNotNull(singleGroup.massSummary)
        assertEquals("230 mg", singleGroup.massSummary!!.formatValue())
        assertFalse(singleGroup.massSummary!!.hasPartialMissing)
        // 二级子菜单清晰拆分为 IR 与 ER 两个分区
        assertEquals(listOf(ReleaseMechanism.IR, ReleaseMechanism.ER), singleGroup.releaseSections.map { it.releaseMechanism })
        assertEquals("50 mg", singleGroup.releaseSections[0].massSummary!!.formatValue())
        assertEquals("180 mg", singleGroup.releaseSections[1].massSummary!!.formatValue())

        val compoundGroup = overview.allGroups.first { it.groupKey == "compound:naloxone+oxycodone" }
        assertTrue(compoundGroup.isCompound)
        assertEquals(14.0, compoundGroup.totalCurrentQty, 1e-6)
        // 复方主条目严禁把多种成分质量相加
        assertNull(compoundGroup.massSummary)
        // 复方二级页顶部按各活性成分分别汇总：羟考酮 140 mg · 纳洛酮 70 mg
        assertEquals(2, compoundGroup.compoundComponentMasses.size)
        assertEquals("羟考酮", compoundGroup.compoundComponentMasses[0].displayName)
        assertEquals("140 mg", compoundGroup.compoundComponentMasses[0].formatMass())
        assertEquals("纳洛酮", compoundGroup.compoundComponentMasses[1].displayName)
        assertEquals("70 mg", compoundGroup.compoundComponentMasses[1].formatMass())
    }

    @Test
    fun compoundWithoutComponentsUsesFormPrefixAndCustomBoxUsesLegacyPrefix() {
        val noCompCompound = ClinicalFormulationDto(
            formulationId = "form_tcm_pack_01",
            genericNameZh = "连花清瘟胶囊",
            dosageForm = "capsule",
            releaseMechanism = ReleaseMechanism.IR,
            route = "oral",
            isCompound = true
        )
        assertEquals(
            "form:form_tcm_pack_01",
            MedicineBoxGroupKeyResolver.resolveGroupKey(noCompCompound, emptyList())
        )
        assertEquals(
            "legacy:melatonin 3mg",
            MedicineBoxGroupKeyResolver.resolveGroupKey(detail = null, fallbackFormulation = null, fallbackName = "  Melatonin   3mg ")
        )
    }

    @Test
    fun massFormatterHandlesMcgMgGVolumeAndPartialMissingFlag() {
        // < 1 mg -> mcg
        val microBatch = InventoryBatch(
            id = 10L,
            groupKey = "legacy:levothyroxine",
            legacyName = "左甲状腺素",
            initialQty = 10.0,
            currentQty = 5.0,
            qtyUnit = "片",
            strengthPerUnit = 50.0,
            strengthUnit = "mcg"
        )
        val microSummary = MedicineBoxMassFormatter.aggregateSingleMoietyMass(listOf(microBatch))
        assertNotNull(microSummary)
        assertEquals("250 mcg", microSummary!!.formatValue())
        assertFalse(microSummary.hasPartialMissing)

        // >= 1000 mg -> g
        val gramBatch = InventoryBatch(
            id = 11L,
            groupKey = "legacy:metformin",
            legacyName = "二甲双胍",
            initialQty = 30.0,
            currentQty = 28.0,
            qtyUnit = "片",
            strengthPerUnit = 500.0,
            strengthUnit = "mg"
        )
        val gramSummary = MedicineBoxMassFormatter.aggregateSingleMoietyMass(listOf(gramBatch))
        assertNotNull(gramSummary)
        assertEquals("14 g", gramSummary!!.formatValue())

        // 部分批次缺失 strengthPerUnit -> 明确标记 hasPartialMissing = true
        val partialBatches = listOf(
            InventoryBatch(
                id = 12L,
                groupKey = "moiety:oxycodone",
                initialQty = 20.0,
                currentQty = 18.0,
                qtyUnit = "片",
                strengthPerUnit = 10.0,
                strengthUnit = "mg"
            ),
            InventoryBatch(
                id = 13L,
                groupKey = "moiety:oxycodone",
                initialQty = 10.0,
                currentQty = 10.0,
                qtyUnit = "片",
                strengthPerUnit = null,
                strengthUnit = null
            )
        )
        val partialSummary = MedicineBoxMassFormatter.aggregateSingleMoietyMass(partialBatches)
        assertNotNull(partialSummary)
        assertTrue(partialSummary!!.hasPartialMissing)
        assertEquals("180 mg", partialSummary.formatValue())
        assertEquals(1, partialSummary.batchesWithStrength)
        assertEquals(2, partialSummary.totalBatches)

        // 液体 mL -> L
        val liquidBatch = InventoryBatch(
            id = 14L,
            groupKey = "legacy:syrup",
            initialQty = 12.0,
            currentQty = 12.0,
            qtyUnit = "瓶",
            strengthPerUnit = 100.0,
            strengthUnit = "mL"
        )
        val liquidSummary = MedicineBoxMassFormatter.aggregateSingleMoietyMass(listOf(liquidBatch))
        assertNotNull(liquidSummary)
        assertEquals("1.2 L", liquidSummary!!.formatValue())
    }

    @Test
    fun fefoOrderingAndFilterChipCountsWorkAccurately() {
        val today = LocalDate.of(2026, 6, 1)
        val now = today.atStartOfDay(ZoneOffset.UTC).toInstant()

        val batches = listOf(
            // 同组 3 盒，故意乱序：无效期、晚到期、早到期（且临期）
            InventoryBatch(
                id = 101L,
                groupKey = "legacy:drug_a",
                legacyName = "Drug A",
                initialQty = 30.0,
                currentQty = 25.0,
                qtyUnit = "片",
                expiryEpochDay = null
            ),
            InventoryBatch(
                id = 102L,
                groupKey = "legacy:drug_a",
                legacyName = "Drug A",
                initialQty = 30.0,
                currentQty = 25.0,
                qtyUnit = "片",
                expiryEpochDay = today.plusDays(180).toEpochDay()
            ),
            InventoryBatch(
                id = 103L,
                groupKey = "legacy:drug_a",
                legacyName = "Drug A",
                initialQty = 30.0,
                currentQty = 20.0,
                qtyUnit = "片",
                expiryEpochDay = today.plusDays(10).toEpochDay()
            ),
            // 需补药组：余量 2 / 30 (6.6% < 20%)
            InventoryBatch(
                id = 201L,
                groupKey = "legacy:drug_b",
                legacyName = "Drug B",
                initialQty = 30.0,
                currentQty = 2.0,
                qtyUnit = "粒",
                expiryEpochDay = today.plusDays(200).toEpochDay()
            ),
            // 已过期且已归档（不应出现在活跃列表中）
            InventoryBatch(
                id = 301L,
                groupKey = "legacy:archived_drug",
                legacyName = "Archived",
                initialQty = 10.0,
                currentQty = 0.0,
                qtyUnit = "片",
                isArchived = true,
                expiryEpochDay = today.minusDays(5).toEpochDay()
            )
        )

        val policies = listOf(
            InventoryReplenishmentPolicy(
                id = 1L,
                targetScope = ReplenishScope.GROUP,
                targetKey = "legacy:drug_a",
                expiryWarnDays = 30
            )
        )

        val allOverview = MedicineBoxAggregator.aggregate(
            batches = batches,
            policies = policies,
            detailsByFormulationId = emptyMap(),
            replenishmentEngine = fakeReplenishmentEngine,
            filter = MedicineBoxFilter.ALL,
            now = now,
            zoneId = ZoneOffset.UTC
        )

        assertEquals(2, allOverview.totalCount)
        assertEquals(1, allOverview.needsRefillCount)
        assertEquals(1, allOverview.expiringOrExpiredCount)

        val drugA = allOverview.allGroups.first { it.groupKey == "legacy:drug_a" }
        // FEFO 顺序必须为：103（+10天） -> 102（+180天） -> 101（无日期）
        assertEquals(listOf(103L, 102L, 101L), drugA.sortedBatches.map { it.batch.id })
        assertEquals(BatchExpiryStatus.EXPIRING_SOON, drugA.worstExpiryStatus)

        val refillFiltered = MedicineBoxAggregator.aggregate(
            batches = batches,
            policies = policies,
            detailsByFormulationId = emptyMap(),
            replenishmentEngine = fakeReplenishmentEngine,
            filter = MedicineBoxFilter.NEEDS_REFILL,
            now = now,
            zoneId = ZoneOffset.UTC
        )
        assertEquals(listOf("legacy:drug_b"), refillFiltered.filteredGroups.map { it.groupKey })

        val expiringFiltered = MedicineBoxAggregator.aggregate(
            batches = batches,
            policies = policies,
            detailsByFormulationId = emptyMap(),
            replenishmentEngine = fakeReplenishmentEngine,
            filter = MedicineBoxFilter.EXPIRING_OR_EXPIRED,
            now = now,
            zoneId = ZoneOffset.UTC
        )
        assertEquals(listOf("legacy:drug_a"), expiringFiltered.filteredGroups.map { it.groupKey })
    }

    @Test
    fun prescribedDailyQtyInPolicyMetaFlowsIntoGroupSummary() {
        val now = Instant.parse("2026-06-01T12:00:00Z")
        val realEngine = com.isaakhanimann.journal.data.memory.impl.DefaultReplenishmentMemoryEngine(
            inventoryDao = FakeInventoryDao(),
            routineDao = FakeRoutineDao(),
            clock = java.time.Clock.fixed(now, ZoneOffset.UTC),
            forTest = true
        )

        val batches = listOf(
            InventoryBatch(
                id = 501L,
                groupKey = "moiety:methylphenidate",
                formulationId = "form_mph",
                legacyName = "盐酸哌甲酯缓释片",
                initialQty = 30.0,
                currentQty = 6.0,
                qtyUnit = "片",
                strengthPerUnit = 18.0,
                strengthUnit = "mg"
            )
        )
        val policies = listOf(
            InventoryReplenishmentPolicy(
                id = 501L,
                targetScope = ReplenishScope.GROUP,
                targetKey = "moiety:methylphenidate",
                lowPercent = 10.0,
                lowDays = 7,
                metaJson = PolicyMetaCodec.mergePrescribedDailyQty(
                    existingMetaJson = null,
                    dailyQty = 1.0,
                    unit = "片",
                    sigText = "每日1次，每次1片",
                    prescriptionUid = "rx-501"
                )
            )
        )

        val overview = MedicineBoxAggregator.aggregate(
            batches = batches,
            policies = policies,
            detailsByFormulationId = emptyMap(),
            replenishmentEngine = realEngine,
            now = now,
            zoneId = ZoneOffset.UTC
        )
        val group = overview.allGroups.single()
        assertTrue(group.needsRefill)
        assertEquals(6.0, group.replenishmentAlert.estimatedDaysRemaining!!, 1e-6)
        assertEquals(ReplenishmentAlertLevel.LOW_URGENT, group.replenishmentAlert.alertLevel)
        assertEquals("108 mg", group.massSummary?.formatValue())
    }
}
