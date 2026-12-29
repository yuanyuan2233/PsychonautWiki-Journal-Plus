package com.isaakhanimann.journal.data.coordinator

import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.BatchOcrSnapshot
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxSnapshotCodec
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InventoryBatchMatcherTest {

    private val todayEpochDay = 20_500L

    private fun batch(
        id: Long,
        profileId: String = "self",
        groupKey: String = "legacy:sertraline",
        formulationId: String? = null,
        legacyName: String? = null,
        currentQty: Double = 10.0,
        expiryEpochDay: Long? = todayEpochDay + 180,
        isArchived: Boolean = false,
        snapshotJson: String? = null
    ) = InventoryBatch(
        id = id,
        uid = "b-$id",
        profileId = profileId,
        groupKey = groupKey,
        formulationId = formulationId,
        legacyName = legacyName,
        initialQty = 28.0,
        currentQty = currentQty,
        qtyUnit = "片",
        strengthPerUnit = 50.0,
        strengthUnit = "mg",
        expiryEpochDay = expiryEpochDay,
        isArchived = isArchived,
        snapshotJson = snapshotJson
    )

    @Test
    fun exactFormulationId_takesPriorityOverGroupKeyAndLegacyName() {
        val exactForm = batch(id = 2, groupKey = "moiety:sertraline", formulationId = "form_sert_ir", legacyName = "盐酸舍曲林片", expiryEpochDay = todayEpochDay + 300)
        val sameGroup = batch(id = 1, groupKey = "moiety:sertraline", formulationId = "form_sert_er", legacyName = "舍曲林缓释片", expiryEpochDay = todayEpochDay + 30)

        val matched = InventoryBatchMatcher.selectFefoCandidates(
            allBatches = listOf(sameGroup, exactForm),
            query = BatchMatchQuery(
                profileId = "self",
                formulationId = "form_sert_ir",
                groupKeys = setOf("moiety:sertraline"),
                normalizedNames = setOf("Sertraline", "舍曲林")
            ),
            todayEpochDay = todayEpochDay
        )

        assertEquals(listOf(2L, 1L), matched.map { it.id })
    }

    @Test
    fun englishSubstanceLog_matchesChineseDosageFormBatchNameViaEquivalentNames() {
        val cnBatch = batch(
            id = 10,
            groupKey = "legacy:盐酸舍曲林片",
            legacyName = "盐酸舍曲林片"
        )
        val equivalents = SubstanceLocalizationHelper.getEquivalentNames("Sertraline")
        assertTrue("Expected Chinese equivalent for Sertraline, got $equivalents", equivalents.any { it.contains("舍曲林") })

        val matched = InventoryBatchMatcher.selectFefoCandidates(
            allBatches = listOf(cnBatch),
            query = BatchMatchQuery(
                profileId = "self",
                normalizedNames = equivalents
            ),
            todayEpochDay = todayEpochDay
        )

        assertEquals(listOf(10L), matched.map { it.id })
    }

    @Test
    fun singleIngredientLog_neverCrossDeductsCompoundBatch() {
        val compoundBatch = batch(
            id = 20,
            groupKey = "compound:acetaminophen+oxycodone",
            legacyName = "氨酚羟考酮片"
        )
        val singleBatch = batch(
            id = 21,
            groupKey = "moiety:oxycodone",
            legacyName = "盐酸羟考酮缓释片"
        )

        val matched = InventoryBatchMatcher.selectFefoCandidates(
            allBatches = listOf(compoundBatch, singleBatch),
            query = BatchMatchQuery(
                profileId = "self",
                groupKeys = setOf("moiety:oxycodone"),
                normalizedNames = setOf("Oxycodone", "羟考酮"),
                isCompoundQuery = false
            ),
            todayEpochDay = todayEpochDay
        )

        assertEquals(listOf(21L), matched.map { it.id })
    }

    @Test
    fun compoundQuery_neverCrossDeductsSingleIngredientBatch() {
        val singleApap = batch(
            id = 22,
            groupKey = "moiety:acetaminophen",
            legacyName = "对乙酰氨基酚片"
        )
        val singleOxy = batch(
            id = 23,
            groupKey = "moiety:oxycodone",
            legacyName = "盐酸羟考酮缓释片"
        )
        val compoundBox = batch(
            id = 24,
            groupKey = "compound:acetaminophen+oxycodone",
            legacyName = "氨酚羟考酮片"
        )

        // 即使查询中带入成分名，复方查询也严禁跨扣单方批次
        val matchedWithoutCompoundBox = InventoryBatchMatcher.selectFefoCandidates(
            allBatches = listOf(singleApap, singleOxy),
            query = BatchMatchQuery(
                profileId = "self",
                groupKeys = setOf("compound:acetaminophen+oxycodone"),
                normalizedNames = setOf("氨酚羟考酮片", "对乙酰氨基酚", "羟考酮"),
                isCompoundQuery = true
            ),
            todayEpochDay = todayEpochDay
        )
        assertTrue(matchedWithoutCompoundBox.isEmpty())

        val matchedWithCompoundBox = InventoryBatchMatcher.selectFefoCandidates(
            allBatches = listOf(singleApap, singleOxy, compoundBox),
            query = BatchMatchQuery(
                profileId = "self",
                groupKeys = setOf("compound:acetaminophen+oxycodone"),
                normalizedNames = setOf("氨酚羟考酮片", "对乙酰氨基酚", "羟考酮"),
                isCompoundQuery = true
            ),
            todayEpochDay = todayEpochDay
        )
        assertEquals(listOf(24L), matchedWithCompoundBox.map { it.id })
    }

    @Test
    fun filtersOutExpiredArchivedEmptyAndOtherProfilesAndOrdersByFefo() {
        val expired = batch(id = 1, legacyName = "Sertraline", expiryEpochDay = todayEpochDay - 1)
        val archived = batch(id = 2, legacyName = "Sertraline", isArchived = true)
        val empty = batch(id = 3, legacyName = "Sertraline", currentQty = 0.0)
        val otherProfile = batch(id = 4, profileId = "family_1", legacyName = "Sertraline")
        val noExpiry = batch(id = 5, legacyName = "Sertraline", expiryEpochDay = null)
        val farExpiry = batch(id = 6, legacyName = "Sertraline", expiryEpochDay = todayEpochDay + 200)
        val nearExpiry = batch(id = 7, legacyName = "Sertraline", expiryEpochDay = todayEpochDay + 15)
        val todayExpiry = batch(id = 8, legacyName = "Sertraline", expiryEpochDay = todayEpochDay)

        val matched = InventoryBatchMatcher.selectFefoCandidates(
            allBatches = listOf(expired, archived, empty, otherProfile, noExpiry, farExpiry, nearExpiry, todayExpiry),
            query = BatchMatchQuery(
                profileId = "self",
                normalizedNames = setOf("Sertraline")
            ),
            todayEpochDay = todayEpochDay
        )

        assertEquals(listOf(8L, 7L, 6L, 5L), matched.map { it.id })
    }

    @Test
    fun ocrSnapshotBrandOrGenericName_matchesWhenLegacyNameDiffers() {
        val snap = MedicineBoxSnapshotCodec.encode(
            BatchOcrSnapshot(
                brandName = "Zoloft",
                genericName = "舍曲林"
            )
        )
        val box = batch(
            id = 30,
            groupKey = "legacy:zoloft",
            legacyName = "左洛复",
            snapshotJson = snap
        )

        val matched = InventoryBatchMatcher.selectFefoCandidates(
            allBatches = listOf(box),
            query = BatchMatchQuery(
                profileId = "self",
                normalizedNames = setOf("Sertraline", "舍曲林")
            ),
            todayEpochDay = todayEpochDay
        )

        assertEquals(listOf(30L), matched.map { it.id })
    }
}
