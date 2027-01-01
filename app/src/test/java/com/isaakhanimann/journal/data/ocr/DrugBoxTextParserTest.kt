package com.isaakhanimann.journal.data.ocr

import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.inventory.DrugCodePreParser
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class DrugBoxTextParserTest {

    @Test
    fun parsesChineseBoxPrimaryAndExpiryFacesAndMergesCleanly() {
        val primaryFace = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("盐酸舍曲林片"),
                DrugBoxTextBlock("规格：50mg × 14片"),
                DrugBoxTextBlock("国药准字H10980141"),
                DrugBoxTextBlock("辉瑞制药有限公司")
            )
        )
        assertEquals("盐酸舍曲林片", primaryFace.genericOrDrugName)
        assertEquals("国药准字H10980141", primaryFace.approvalOrNdcNumber)
        assertEquals("国药准字H10980141", primaryFace.approvalOrNdcNormalized)
        assertEquals(ReleaseMechanism.IR, primaryFace.releaseMechanism)
        assertEquals(50.0, primaryFace.strengthPerUnit!!, 1e-6)
        assertEquals("mg", primaryFace.strengthUnit)
        assertEquals(14.0, primaryFace.packQuantity!!, 1e-6)
        assertEquals("片", primaryFace.quantityUnit)
        assertEquals("辉瑞制药有限公司", primaryFace.manufacturer)
        assertNull(primaryFace.expiryEpochDay)

        val expiryFace = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("产品批号：AB202609"),
                DrugBoxTextBlock("有效期至：2028.08")
            )
        )
        assertEquals("AB202609", expiryFace.lotNumber)
        assertEquals(LocalDate.of(2028, 8, 31).toEpochDay(), expiryFace.expiryEpochDay)

        val merged = DrugBoxCaptureSession(primaryFace, expiryFace).merged()
        assertEquals("盐酸舍曲林片", merged.genericOrDrugName)
        assertEquals("AB202609", merged.lotNumber)
        assertEquals(LocalDate.of(2028, 8, 31).toEpochDay(), merged.expiryEpochDay)
        assertEquals("辉瑞制药有限公司", merged.manufacturer)
    }

    @Test
    fun parsesNorthAmericanRxBottleLabelWithMcgXrQtyAndNdc() {
        val rxDraft = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("RX # 4829102"),
                DrugBoxTextBlock("LEVOTHYROXINE 50 mcg TABLET XR"),
                DrugBoxTextBlock("QTY: 90"),
                DrugBoxTextBlock("NDC 0074-4552-90"),
                DrugBoxTextBlock("LOT: US9921A"),
                DrugBoxTextBlock("Discard After: 09/15/2028")
            )
        )
        assertEquals(ReleaseMechanism.ER, rxDraft.releaseMechanism)
        assertEquals(50.0, rxDraft.strengthPerUnit!!, 1e-6)
        assertEquals("mcg", rxDraft.strengthUnit)
        assertEquals(90.0, rxDraft.packQuantity!!, 1e-6)
        assertEquals("0074-4552-90", rxDraft.approvalOrNdcNumber)
        assertEquals("0074455290", rxDraft.approvalOrNdcNormalized)
        assertEquals("US9921A", rxDraft.lotNumber)
        assertEquals(LocalDate.of(2028, 9, 15).toEpochDay(), rxDraft.expiryEpochDay)
        assertNotNull(rxDraft.genericOrDrugName)
    }

    @Test
    fun preParsesCn20TraceCodeEan13AndGs1DataMatrixWithFnc1() {
        val cn20 = DrugCodePreParser.parse("81234560000012345678")
        assertEquals(BatchCodeType.CN_TRACE_20, cn20.codeType)
        assertEquals("8123456", cn20.lookupKey)

        val ean13 = DrugCodePreParser.parse("6901234567892")
        assertEquals(BatchCodeType.EAN_13, ean13.codeType)
        assertEquals("6901234567892", ean13.lookupKey)

        val gs1Raw = "]d201040123456789011727080010LOT889\u001D21SN0042"
        val gs1 = DrugCodePreParser.parse(gs1Raw)
        assertEquals(BatchCodeType.GS1_DM, gs1.codeType)
        assertEquals("04012345678901", gs1.gtin)
        assertEquals(LocalDate.of(2027, 8, 31).toEpochDay(), gs1.expiryEpochDay)
        assertEquals("LOT889", gs1.lotNumber)
        assertEquals("SN0042", gs1.serialNumber)
    }

    @Test
    fun extractsChineseUnitsAndPrioritizesPerUnitSpecOverTotalPackWeight() {
        val draft = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("氯硝西泮片"),
                DrugBoxTextBlock("每盒40mg"),
                DrugBoxTextBlock("规格：2毫克×20片")
            )
        )
        assertEquals(2.0, draft.strengthPerUnit!!, 1e-6)
        assertEquals("mg", draft.strengthUnit)
        assertEquals(20.0, draft.packQuantity!!, 1e-6)
        assertEquals("片", draft.quantityUnit)

        val decimalChineseDraft = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("氯硝西泮片"),
                DrugBoxTextBlock("每片含氯硝西泮 0.5毫克")
            )
        )
        assertEquals(0.5, decimalChineseDraft.strengthPerUnit!!, 1e-6)
        assertEquals("mg", decimalChineseDraft.strengthUnit)

        val candidates = DrugBoxTextParser.extractStrengthCandidates(
            listOf("每盒40mg", "0.002 g", "规格：2mg×20片", "500微克")
        )
        assertEquals(2, candidates.size)
        assertEquals(2.0, candidates[0].first, 1e-6)
        assertEquals("mg", candidates[0].second)
        assertEquals(500.0, candidates[1].first, 1e-6)
        assertEquals("mcg", candidates[1].second)

        assertEquals(2.0, DrugBoxTextParser.toMgEquivalent(0.002, "g")!!, 1e-6)
        assertEquals(0.5, DrugBoxTextParser.toMgEquivalent(500.0, "mcg")!!, 1e-6)
    }

    @Test
    fun expiryYmdDoesNotConsumeNextLineNumberAsDay() {
        val draft = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("盐酸舍曲林片"),
                DrugBoxTextBlock("有效期至 2027.06"),
                DrugBoxTextBlock("12片/盒")
            )
        )
        // 必须解析为 2027-06 月末（2027-06-30），严禁跨行把下一行“12片/盒”的 12 误吞为 2027-06-12
        assertEquals(LocalDate.of(2027, 6, 30).toEpochDay(), draft.expiryEpochDay)
    }

    @Test
    fun expiryYmdDoesNotConsumeSameLinePackCountAfterSpaceAndParsesCjkAdjacentReleaseCodes() {
        val febDraft = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("思瑞康XR片"),
                DrugBoxTextBlock("有效期至 2027.02 30片")
            )
        )
        assertEquals(LocalDate.of(2027, 2, 28).toEpochDay(), febDraft.expiryEpochDay)
        assertEquals(ReleaseMechanism.ER, febDraft.releaseMechanism)

        val aprDraft = DrugBoxTextParser.parse(
            listOf(
                DrugBoxTextBlock("赛乐特CR片"),
                DrugBoxTextBlock("EXP 2027/04 15 tablets")
            )
        )
        assertEquals(LocalDate.of(2027, 4, 30).toEpochDay(), aprDraft.expiryEpochDay)
        assertEquals(ReleaseMechanism.CR, aprDraft.releaseMechanism)
    }
}
