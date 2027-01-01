package com.isaakhanimann.journal.data.ocr

import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PrescriptionTextParserTest {

    @Test
    fun parsesChineseOutpatientMultiDrugPrescriptionWithBoxConversionAndSig() {
        val blocks = listOf(
            DrugBoxTextBlock("上海市精神卫生中心 门诊处方"),
            DrugBoxTextBlock("姓名：张三  性别：男  开方日期：2026-12-01"),
            DrugBoxTextBlock("Rp:"),
            DrugBoxTextBlock("1. 盐酸哌甲酯缓释片(专注达) 18mg×15片/盒 × 2盒"),
            DrugBoxTextBlock("用法：口服 每日1次 每次1片"),
            DrugBoxTextBlock("2. 劳拉西泮片 0.5mg×20片/盒 × 1盒"),
            DrugBoxTextBlock("用法用量：每晚睡前 每次1片"),
            DrugBoxTextBlock("3. 富马酸喹硫平片 25mg × 2盒"),
            DrugBoxTextBlock("用法：每日2次 每次25mg")
        )

        val doc = PrescriptionTextParser.parse(blocks)
        assertEquals("上海市精神卫生中心", doc.hospitalName)
        assertEquals(LocalDate.of(2026, 12, 1).toEpochDay(), doc.prescriptionDateEpochDay)
        assertEquals(3, doc.items.size)

        val item1 = doc.items[0]
        assertEquals("盐酸哌甲酯缓释片", item1.drugName)
        assertEquals("专注达", item1.brandName)
        assertEquals(ReleaseMechanism.ER, item1.releaseMechanism)
        assertEquals(18.0, item1.strengthPerUnit!!, 1e-6)
        assertEquals("mg", item1.strengthUnit)
        assertEquals(15.0, item1.packSizePerBox!!, 1e-6)
        assertEquals(2.0, item1.packCount!!, 1e-6)
        assertEquals(30.0, item1.totalQuantity!!, 1e-6)
        assertEquals("片", item1.quantityUnit)
        assertFalse(item1.needsPackSizeReview)
        assertNotNull(item1.sig)
        assertEquals(1.0, item1.sig!!.dailyQtyInBaseUnits!!, 1e-6)
        assertEquals(1, item1.sig!!.suggestedTimeSlots.size)
        assertEquals(8, item1.sig!!.suggestedTimeSlots.first().hour)

        val item2 = doc.items[1]
        assertEquals("劳拉西泮片", item2.drugName)
        assertEquals(20.0, item2.totalQuantity!!, 1e-6)
        assertEquals("片", item2.quantityUnit)
        assertEquals(1.0, item2.sig!!.dailyQtyInBaseUnits!!, 1e-6)
        assertEquals(22, item2.sig!!.suggestedTimeSlots.first().hour)

        val item3 = doc.items[2]
        assertEquals("富马酸喹硫平片", item3.drugName)
        assertEquals(2.0, item3.packCount!!, 1e-6)
        assertEquals("盒", item3.quantityUnit)
        assertTrue(item3.needsPackSizeReview)
        // 每次25mg，单粒25mg，每日2次 -> 每日 2.0 片
        assertEquals(2.0, item3.sig!!.dailyQtyInBaseUnits!!, 1e-6)
        assertEquals(listOf(8, 20), item3.sig!!.suggestedTimeSlots.map { it.hour })
    }

    @Test
    fun parsesEnglishRxAndClusteredTwoColumnLayout() {
        val page1 = listOf(
            DrugBoxTextBlock("Mount Sinai Medical Center", left = 20f, top = 10f, right = 300f, bottom = 30f),
            DrugBoxTextBlock("Rx Date: 11/15/2026", left = 20f, top = 40f, right = 220f, bottom = 60f),
            DrugBoxTextBlock("Rx", left = 20f, top = 80f, right = 60f, bottom = 100f),
            // 同一水平行左右分栏：药名在左，QTY 在右
            DrugBoxTextBlock("1. Sertraline 50mg tablets", left = 20f, top = 120f, right = 250f, bottom = 140f),
            DrugBoxTextBlock("QTY: 60", left = 320f, top = 122f, right = 420f, bottom = 140f),
            DrugBoxTextBlock("Sig: Take 1 tablet twice daily", left = 40f, top = 155f, right = 340f, bottom = 175f)
        )
        val page2 = listOf(
            DrugBoxTextBlock("2. Methylphenidate ER 18mg tablet Disp: #30 tablets", left = 20f, top = 50f, right = 420f, bottom = 70f),
            DrugBoxTextBlock("Sig: Take 36mg once daily", left = 40f, top = 85f, right = 300f, bottom = 105f)
        )

        val doc = PrescriptionTextParser.parsePages(listOf(page1, page2))
        assertEquals("Mount Sinai Medical Center", doc.hospitalName)
        assertEquals(LocalDate.of(2026, 11, 15).toEpochDay(), doc.prescriptionDateEpochDay)
        assertEquals(2, doc.items.size)

        val sertraline = doc.items[0]
        assertTrue(sertraline.drugName.contains("Sertraline", ignoreCase = true))
        assertEquals(50.0, sertraline.strengthPerUnit!!, 1e-6)
        assertEquals(60.0, sertraline.totalQuantity!!, 1e-6)
        assertEquals("tablets", sertraline.quantityUnit)
        assertFalse(sertraline.needsPackSizeReview)
        assertEquals(2.0, sertraline.sig!!.dailyQtyInBaseUnits!!, 1e-6)

        val mph = doc.items[1]
        assertEquals(ReleaseMechanism.ER, mph.releaseMechanism)
        assertEquals(30.0, mph.totalQuantity!!, 1e-6)
        // 36mg / 18mg * 1次/天 = 2片/天
        assertEquals(2.0, mph.sig!!.dailyQtyInBaseUnits!!, 1e-6)
    }

    @Test
    fun parsesCjkAdjacentUnitsAndRColonAnchorWithoutWordBoundaryBreakage() {
        val blocks = listOf(
            DrugBoxTextBlock("R: 1. 盐酸哌甲酯缓释片 18mgx15片"),
            DrugBoxTextBlock("用法：每次1片qd"),
            DrugBoxTextBlock("2. 富马酸喹硫平片 25mg口服 ×2盒"),
            DrugBoxTextBlock("用法：每日2次 每次1片口服")
        )

        val doc = PrescriptionTextParser.parse(blocks)
        assertEquals(2, doc.items.size)

        val item1 = doc.items[0]
        assertEquals("盐酸哌甲酯缓释片", item1.drugName)
        assertEquals(18.0, item1.strengthPerUnit!!, 1e-6)
        assertEquals("mg", item1.strengthUnit)
        assertEquals(15.0, item1.totalQuantity!!, 1e-6)
        assertEquals("片", item1.quantityUnit)
        assertNotNull("item1.sig should not be null, rawLines=${item1.rawLines}", item1.sig)
        assertNotNull("item1.sig.dailyQty should not be null, sig=${item1.sig}", item1.sig!!.dailyQtyInBaseUnits)
        assertEquals(1.0, item1.sig!!.dailyQtyInBaseUnits!!, 1e-6)

        val item2 = doc.items[1]
        assertEquals("富马酸喹硫平片", item2.drugName)
        assertEquals(25.0, item2.strengthPerUnit!!, 1e-6)
        assertEquals("mg", item2.strengthUnit)
        assertEquals(2.0, item2.packCount!!, 1e-6)
        assertEquals("盒", item2.quantityUnit)
        assertEquals(2.0, item2.sig!!.dailyQtyInBaseUnits!!, 1e-6)
    }

    @Test
    fun parsesCjkAdjacentReleaseAndRouteWithoutAsciiWordBoundaryFailure() {
        val blocks = listOf(
            DrugBoxTextBlock("Rp:"),
            DrugBoxTextBlock("1. 思瑞康XR片 50mg ×30片"),
            DrugBoxTextBlock("用法：每晚1片"),
            DrugBoxTextBlock("2. 赛乐特CR片 12.5mg ×14片"),
            DrugBoxTextBlock("用法：每日1次 每次1片")
        )
        val doc = PrescriptionTextParser.parse(blocks)
        assertEquals(2, doc.items.size)
        assertEquals(ReleaseMechanism.ER, doc.items[0].releaseMechanism)
        assertEquals(ReleaseMechanism.CR, doc.items[1].releaseMechanism)

        assertEquals(
            com.isaakhanimann.journal.data.substances.AdministrationRoute.INTRAVENOUS,
            com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization.resolveAdministrationRoute("iv滴注")
        )
        assertEquals(
            com.isaakhanimann.journal.data.substances.AdministrationRoute.INTRAMUSCULAR,
            com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization.resolveAdministrationRoute("im给药")
        )
        assertEquals(
            com.isaakhanimann.journal.data.substances.AdministrationRoute.SUBCUTANEOUS,
            com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization.resolveAdministrationRoute("sc注射")
        )
    }
}
