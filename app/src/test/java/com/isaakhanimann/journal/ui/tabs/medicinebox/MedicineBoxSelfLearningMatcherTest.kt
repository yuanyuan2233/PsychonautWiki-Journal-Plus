package com.isaakhanimann.journal.ui.tabs.medicinebox

import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.ManufacturedProductVariantDto
import com.isaakhanimann.journal.data.catalog.PackageCodeMappingDto
import com.isaakhanimann.journal.data.catalog.PackageCodeType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.ocr.DrugBoxCaptureSession
import com.isaakhanimann.journal.data.ocr.DrugBoxFaceRole
import com.isaakhanimann.journal.data.ocr.DrugBoxTextBlock
import com.isaakhanimann.journal.data.ocr.DrugBoxTextParser
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.BatchOcrSnapshot
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxSelfLearningMatcher
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxSnapshotCodec
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.SelfLearningMatchSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MedicineBoxSelfLearningMatcherTest {

    @Test
    fun archivedHistoricalBoxMatchesByNormalizedApprovalNdcAndCnTraceCodePrefix() {
        val archivedCnBox = InventoryBatch(
            id = 10L,
            groupKey = "moiety:oxycodone",
            formulationId = "form_oxy_er_10",
            variantId = "var_cn_oxy_10",
            legacyName = "盐酸羟考酮缓释片",
            snapshotJson = MedicineBoxSnapshotCodec.encode(
                BatchOcrSnapshot(
                    approvalOrNdcRaw = "国药准字J20140126",
                    approvalOrNdcNormalized = "国药准字J20140126",
                    manufacturer = "萌蒂制药",
                    releaseMechanism = "ER"
                )
            ),
            codeType = BatchCodeType.CN_TRACE_20,
            traceCode = "81234560000000000001",
            initialQty = 10.0,
            currentQty = 0.0,
            qtyUnit = "片",
            strengthPerUnit = 10.0,
            strengthUnit = "mg",
            pharmacyName = "仁济医院药房",
            isArchived = true,
            updatedAt = 2_000L
        )

        val archivedUsBox = InventoryBatch(
            id = 11L,
            groupKey = "moiety:sertraline",
            formulationId = "form_sertraline_50",
            legacyName = "Sertraline HCl",
            snapshotJson = MedicineBoxSnapshotCodec.encode(
                BatchOcrSnapshot(
                    approvalOrNdcRaw = "0071-0155-23",
                    approvalOrNdcNormalized = "0071015523",
                    manufacturer = "Pfizer"
                )
            ),
            codeType = BatchCodeType.NDC,
            traceCode = "0071-0155-23",
            initialQty = 30.0,
            currentQty = 0.0,
            qtyUnit = "tablets",
            strengthPerUnit = 50.0,
            strengthUnit = "mg",
            isArchived = true,
            updatedAt = 1_500L
        )

        val history = listOf(archivedCnBox, archivedUsBox)

        // 1) 按带空格的国药准字命中已归档旧盒
        val hitByApproval = MedicineBoxSelfLearningMatcher.matchLocalHistory(
            allHistoricalBatches = history,
            approvalOrNdcRaw = "国药准字 J20140126"
        )
        assertNotNull(hitByApproval)
        assertEquals(SelfLearningMatchSource.APPROVAL_OR_NDC, hitByApproval!!.matchedBy)
        assertEquals("form_oxy_er_10", hitByApproval.sourceBatch.formulationId)
        assertEquals("仁济医院药房", hitByApproval.sourceBatch.pharmacyName)
        assertEquals(10.0, hitByApproval.sourceBatch.strengthPerUnit!!, 1e-6)

        // 2) 按北美 NDC（去掉短横线）命中已归档旧盒
        val hitByNdc = MedicineBoxSelfLearningMatcher.matchLocalHistory(
            allHistoricalBatches = history,
            approvalOrNdcRaw = "NDC: 0071-0155-23"
        )
        assertNotNull(hitByNdc)
        assertEquals("form_sertraline_50", hitByNdc!!.sourceBatch.formulationId)

        // 3) 按中国 20 位流转码（同前 7 位药品标识码、不同单盒序列号）命中已归档旧盒
        val hitByTracePrefix = MedicineBoxSelfLearningMatcher.matchLocalHistory(
            allHistoricalBatches = history,
            traceCode = "81234569999999999999"
        )
        assertNotNull(hitByTracePrefix)
        assertEquals(SelfLearningMatchSource.TRACE_CODE, hitByTracePrefix!!.matchedBy)
        assertEquals("form_oxy_er_10", hitByTracePrefix.sourceBatch.formulationId)
    }

    @Test
    fun l2CandidatesPrioritizeMatchingReleaseMechanismAndCapAtTopThree() = runBlocking {
        val irDto = ClinicalFormulationDto(
            formulationId = "f_oxy_ir",
            genericNameZh = "盐酸羟考酮片",
            genericNameEn = "Oxycodone IR",
            dosageForm = "tablet",
            releaseMechanism = ReleaseMechanism.IR,
            route = "oral"
        )
        val erDto = ClinicalFormulationDto(
            formulationId = "f_oxy_er",
            genericNameZh = "盐酸羟考酮缓释片",
            genericNameEn = "Oxycodone ER",
            dosageForm = "tablet",
            releaseMechanism = ReleaseMechanism.ER,
            route = "oral"
        )
        val crDto = ClinicalFormulationDto(
            formulationId = "f_oxy_cr",
            genericNameZh = "盐酸羟考酮控释片",
            genericNameEn = "Oxycodone CR",
            dosageForm = "tablet",
            releaseMechanism = ReleaseMechanism.CR,
            route = "oral"
        )
        val solDto = ClinicalFormulationDto(
            formulationId = "f_oxy_sol",
            genericNameZh = "羟考酮口服溶液",
            genericNameEn = "Oxycodone Solution",
            dosageForm = "solution",
            releaseMechanism = ReleaseMechanism.OTHER,
            route = "oral"
        )

        val fakeCatalog = object : ClinicalDrugCatalogReader {
            override suspend fun isReady(): Boolean = true
            override suspend fun searchFormulations(query: String, limit: Int): List<ClinicalFormulationDto> =
                listOf(irDto, solDto, crDto, erDto)
            override suspend fun getFormulationDetail(formulationId: String): ClinicalFormulationDetailDto? = null
            override suspend fun getVariantById(variantId: String): ManufacturedProductVariantDto? = null
            override suspend fun findVariantsByFormulationId(formulationId: String): List<ManufacturedProductVariantDto> = emptyList()
            override suspend fun findVariantsByApprovalNumber(approvalNumber: String): List<ManufacturedProductVariantDto> = emptyList()
            override suspend fun findVariantsByBoxText(
                genericNameQuery: String,
                specQuery: String?,
                manufacturerQuery: String?,
                limit: Int
            ): List<ManufacturedProductVariantDto> = emptyList()
            override suspend fun resolvePackageCode(codeType: PackageCodeType, codePrefixOrGtin: String): PackageCodeMappingDto? = null
            override suspend fun resolveLegacySubstanceName(substanceName: String): ClinicalFormulationDto? = null
            override suspend fun findInteractionRules(
                moietyIds: Set<String>,
                pharmaClassCodes: Set<String>,
                cypSubstrateEnzymes: Set<String>
            ): List<DrugInteractionRuleDto> = emptyList()
        }

        val candidates = MedicineBoxSelfLearningMatcher.searchL2Candidates(
            catalogReader = fakeCatalog,
            query = "盐酸羟考酮缓释片",
            preferredReleaseMechanism = ReleaseMechanism.ER,
            maxCandidates = 3
        )

        assertEquals(3, candidates.size)
        assertEquals("f_oxy_er", candidates[0].formulation.formulationId)
        assertTrue(candidates[0].matchesReleaseMechanism)
        // CR 与 ER 相近，排在 IR 之前
        assertEquals("f_oxy_cr", candidates[1].formulation.formulationId)
    }

    @Test
    fun expiryFaceCaptureUpdatesLotAndExpiryWithoutOverwritingPrimaryDrugNameOrStrength() {
        val primaryDraft = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("盐酸羟考酮缓释片"),
                DrugBoxTextBlock("规格：10mg × 10片"),
                DrugBoxTextBlock("国药准字J20140126"),
                DrugBoxTextBlock("生产企业：萌蒂（中国）制药有限公司")
            )
        )
        val expiryFaceDraft = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("产品批号：LOT2605A"),
                DrugBoxTextBlock("有效期至：2028.08"),
                DrugBoxTextBlock("请置于阴凉干燥处") // 效期面杂项文本不应覆盖主面药名
            )
        )

        var session = DrugBoxCaptureSession()
        session = MedicineBoxSelfLearningMatcher.applyFaceCapture(
            currentSession = session,
            faceRole = DrugBoxFaceRole.PRIMARY_INFO_FACE,
            newDraft = primaryDraft
        )
        session = MedicineBoxSelfLearningMatcher.applyFaceCapture(
            currentSession = session,
            faceRole = DrugBoxFaceRole.EXPIRY_LOT_FACE,
            newDraft = expiryFaceDraft
        )

        val merged = session.merged()
        // 主面核心字段完整保留，不被效期面杂项覆盖
        assertEquals("盐酸羟考酮缓释片", merged.genericOrDrugName)
        assertEquals(ReleaseMechanism.ER, merged.releaseMechanism)
        assertEquals(10.0, merged.strengthPerUnit!!, 1e-6)
        assertEquals("mg", merged.strengthUnit)
        assertEquals("国药准字J20140126", merged.approvalOrNdcNormalized)
        assertEquals("萌蒂(中国)制药有限公司", merged.manufacturer)
        // 效期面字段成功并入
        assertEquals("LOT2605A", merged.lotNumber)
        assertEquals(LocalDate.of(2028, 8, 31).toEpochDay(), merged.expiryEpochDay)
    }
}
