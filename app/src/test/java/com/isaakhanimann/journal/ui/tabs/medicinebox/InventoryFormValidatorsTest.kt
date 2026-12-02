package com.isaakhanimann.journal.ui.tabs.medicinebox

import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.ProductOriginType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.ExpirySource
import com.isaakhanimann.journal.data.room.v2.StockBaselineMode
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.InboundValidationError
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.InventoryFormValidators
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxSnapshotCodec
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.PolicyValidationError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class InventoryFormValidatorsTest {

    @Test
    fun inboundValidationRejectsInvalidBoundaries() {
        // 空药名且未选制剂
        val emptyName = InventoryFormValidators.validateInboundForm(
            drugNameInput = "   ",
            quantityText = "28",
            qtyUnit = "片"
        )
        assertEquals(InboundValidationError.EMPTY_DRUG_NAME, emptyName.error)
        assertNull(emptyName.request)

        // 数量 <= 0 / 非法数字
        assertEquals(
            InboundValidationError.INVALID_QUANTITY,
            InventoryFormValidators.validateInboundForm(
                drugNameInput = "布洛芬",
                quantityText = "0",
                qtyUnit = "片"
            ).error
        )
        assertEquals(
            InboundValidationError.INVALID_QUANTITY,
            InventoryFormValidators.validateInboundForm(
                drugNameInput = "布洛芬",
                quantityText = "-5",
                qtyUnit = "片"
            ).error
        )

        // 空单位
        assertEquals(
            InboundValidationError.EMPTY_QTY_UNIT,
            InventoryFormValidators.validateInboundForm(
                drugNameInput = "布洛芬",
                quantityText = "12",
                qtyUnit = " "
            ).error
        )

        // 非法单片含量 & 缺失含量单位
        assertEquals(
            InboundValidationError.INVALID_STRENGTH,
            InventoryFormValidators.validateInboundForm(
                drugNameInput = "布洛芬",
                quantityText = "12",
                qtyUnit = "片",
                strengthPerUnitText = "0",
                strengthUnit = "mg"
            ).error
        )
        assertEquals(
            InboundValidationError.EMPTY_STRENGTH_UNIT,
            InventoryFormValidators.validateInboundForm(
                drugNameInput = "布洛芬",
                quantityText = "12",
                qtyUnit = "片",
                strengthPerUnitText = "200",
                strengthUnit = ""
            ).error
        )

        // 非法日历日期（2 月 30 日）
        assertEquals(
            InboundValidationError.INVALID_EXPIRY_DATE,
            InventoryFormValidators.validateInboundForm(
                drugNameInput = "布洛芬",
                quantityText = "12",
                qtyUnit = "片",
                expiryDateText = "2027-02-30"
            ).error
        )
    }

    @Test
    fun inboundValidationBuildsCanonicalGroupKeyAndOcrSnapshot() {
        val detail = ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = "form_sertraline_ir",
                genericNameZh = "盐酸舍曲林片",
                dosageForm = "tablet",
                releaseMechanism = ReleaseMechanism.IR,
                route = "oral",
                isCompound = false
            ),
            components = listOf(
                FormulationComponentDto(
                    formulationId = "form_sertraline_ir",
                    moietyId = "sertraline",
                    strengthValue = 50.0,
                    strengthUnit = "mg",
                    strengthMgEquivalent = 50.0
                )
            )
        )

        val expiryDay = InventoryFormValidators.resolveYearMonthExpiryEpochDay(2028, 2)
        assertEquals(LocalDate.of(2028, 2, 29).toEpochDay(), expiryDay)

        val res = InventoryFormValidators.validateInboundForm(
            selectedFormulationDetail = detail,
            drugNameInput = "盐酸舍曲林片",
            quantityText = "28",
            qtyUnit = "片",
            strengthPerUnitText = "50",
            strengthUnit = "mg",
            expiryEpochDay = expiryDay,
            expirySource = ExpirySource.OCR,
            codeType = BatchCodeType.OCR_BOX,
            lotNumber = "AB202601",
            approvalOrNdcRaw = "国药准字 H10980141",
            manufacturer = "辉瑞制药有限公司",
            originType = ProductOriginType.DOMESTIC,
            pharmacyName = "第一医药商店"
        )

        assertNull(res.error)
        val req = res.request
        assertNotNull(req)
        assertEquals("moiety:sertraline", req!!.groupKey)
        assertEquals("form_sertraline_ir", req.formulationId)
        assertEquals(28.0, req.initialQty, 1e-6)
        assertEquals(50.0, req.strengthPerUnit!!, 1e-6)
        assertEquals("mg", req.strengthUnit)
        assertEquals(ExpirySource.OCR, req.expirySource)
        assertEquals("DOMESTIC", req.originType)

        val decodedSnapshot = MedicineBoxSnapshotCodec.decode(req.snapshotJson)
        assertNotNull(decodedSnapshot)
        assertEquals("国药准字H10980141", decodedSnapshot!!.approvalOrNdcNormalized)
        assertEquals("辉瑞制药有限公司", decodedSnapshot.manufacturer)
        assertEquals("IR", decodedSnapshot.releaseMechanism)
    }

    @Test
    fun batchAdjustmentValidationChecksNonNegativeFiniteNumbers() {
        assertNull(InventoryFormValidators.validateBatchAdjustment(""))
        assertNull(InventoryFormValidators.validateBatchAdjustment("-1"))
        assertNull(InventoryFormValidators.validateBatchAdjustment("abc"))
        assertEquals(0.0, InventoryFormValidators.validateBatchAdjustment("0")!!, 1e-6)
        assertEquals(13.5, InventoryFormValidators.validateBatchAdjustment(" 13.5 ")!!, 1e-6)
    }

    @Test
    fun policyFormValidationEnforcesV2FieldBounds() {
        val now = Instant.ofEpochMilli(1_780_000_000_000L)

        // 空 targetKey
        assertEquals(
            PolicyValidationError.EMPTY_TARGET_KEY,
            InventoryFormValidators.validatePolicyForm(
                targetKey = " ",
                baselineMode = StockBaselineMode.ACTIVE_BATCHES_INITIAL,
                targetQtyText = "",
                lowPercentText = "20",
                lowDaysText = "7",
                lookbackDaysText = "30",
                lowAbsQtyText = "",
                expiryWarnDaysText = "30",
                notifyEnabled = true,
                mutedUntil = null,
                now = now
            ).error
        )

        // USER_TARGET_STOCK 要求 targetQty > 0
        assertEquals(
            PolicyValidationError.INVALID_TARGET_QTY,
            InventoryFormValidators.validatePolicyForm(
                targetKey = "moiety:oxycodone",
                baselineMode = StockBaselineMode.USER_TARGET_STOCK,
                targetQtyText = "0",
                lowPercentText = "20",
                lowDaysText = "7",
                lookbackDaysText = "30",
                lowAbsQtyText = "",
                expiryWarnDaysText = "30",
                notifyEnabled = true,
                mutedUntil = null,
                now = now
            ).error
        )

        // lowPercent 超出 0..100
        assertEquals(
            PolicyValidationError.INVALID_LOW_PERCENT,
            InventoryFormValidators.validatePolicyForm(
                targetKey = "moiety:oxycodone",
                baselineMode = StockBaselineMode.ACTIVE_BATCHES_INITIAL,
                targetQtyText = "",
                lowPercentText = "100.5",
                lowDaysText = "7",
                lookbackDaysText = "30",
                lowAbsQtyText = "",
                expiryWarnDaysText = "30",
                notifyEnabled = true,
                mutedUntil = null,
                now = now
            ).error
        )

        // lookbackDays 至少为 1
        assertEquals(
            PolicyValidationError.INVALID_LOOKBACK_DAYS,
            InventoryFormValidators.validatePolicyForm(
                targetKey = "moiety:oxycodone",
                baselineMode = StockBaselineMode.ACTIVE_BATCHES_INITIAL,
                targetQtyText = "",
                lowPercentText = "20",
                lowDaysText = "7",
                lookbackDaysText = "0",
                lowAbsQtyText = "",
                expiryWarnDaysText = "30",
                notifyEnabled = true,
                mutedUntil = null,
                now = now
            ).error
        )

        // lowAbsQty 不可为负
        assertEquals(
            PolicyValidationError.INVALID_LOW_ABS_QTY,
            InventoryFormValidators.validatePolicyForm(
                targetKey = "moiety:oxycodone",
                baselineMode = StockBaselineMode.ACTIVE_BATCHES_INITIAL,
                targetQtyText = "",
                lowPercentText = "20",
                lowDaysText = "7",
                lookbackDaysText = "30",
                lowAbsQtyText = "-2",
                expiryWarnDaysText = "30",
                notifyEnabled = true,
                mutedUntil = null,
                now = now
            ).error
        )

        // 合法全字段通过，lowPercent 保留 0..100 百分数口径
        val ok = InventoryFormValidators.validatePolicyForm(
            existingId = 9L,
            existingUid = "policy-uid-9",
            targetKey = "moiety:oxycodone",
            baselineMode = StockBaselineMode.USER_TARGET_STOCK,
            targetQtyText = "60",
            lowPercentText = "25",
            lowDaysText = "10",
            lookbackDaysText = "45",
            lowAbsQtyText = "8",
            expiryWarnDaysText = "45",
            notifyEnabled = true,
            mutedUntil = now.toEpochMilli() + 86_400_000L,
            now = now
        )
        assertNull(ok.error)
        val policy = ok.policy!!
        assertEquals(9L, policy.id)
        assertEquals("policy-uid-9", policy.uid)
        assertEquals(StockBaselineMode.USER_TARGET_STOCK, policy.baselineMode)
        assertEquals(60.0, policy.targetQty!!, 1e-6)
        assertEquals(25.0, policy.lowPercent, 1e-6)
        assertEquals(10, policy.lowDays)
        assertEquals(45, policy.lookbackDays)
        assertEquals(8.0, policy.lowAbsQty!!, 1e-6)
        assertEquals(45, policy.expiryWarnDays)
        assertEquals(now.toEpochMilli(), policy.updatedAt)
    }
}
