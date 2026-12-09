package com.isaakhanimann.journal.ui.tabs.medicinebox

import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxCatalogStrengthReconciler
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.StrengthReconciliationKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicineBoxCatalogStrengthReconcilerTest {

    private val clonazepam05Detail = singleFormulationDetail(
        formulationId = "frm:clonazepam:tablet:ir:0_5mg",
        genericNameZh = "氯硝西泮片 (0.5mg)",
        genericNameEn = "Clonazepam Tablet (0.5 mg)",
        moietyId = "moi:clonazepam",
        strengthValue = 0.5,
        strengthUnit = "mg",
        strengthMgEquivalent = 0.5
    )

    private val clonazepam2Detail = singleFormulationDetail(
        formulationId = "frm:clonazepam:tablet:ir:2mg",
        genericNameZh = "氯硝西泮片 (2mg)",
        genericNameEn = "Clonazepam Tablet (2 mg)",
        moietyId = "moi:clonazepam",
        strengthValue = 2.0,
        strengthUnit = "mg",
        strengthMgEquivalent = 2.0
    )

    private val sertraline50Detail = singleFormulationDetail(
        formulationId = "frm:sertraline:tablet:ir:50mg",
        genericNameZh = "盐酸舍曲林片 (50mg)",
        genericNameEn = "Sertraline Tablet (50 mg)",
        moietyId = "moi:sertraline",
        strengthValue = 50.0,
        strengthUnit = "mg",
        strengthMgEquivalent = 50.0
    )

    private val compoundDetail = ClinicalFormulationDetailDto(
        formulation = ClinicalFormulationDto(
            formulationId = "frm:oxycodone_naloxone:er:10_5mg",
            genericNameZh = "羟考酮纳洛酮缓释片",
            genericNameEn = "Oxycodone/Naloxone ER",
            dosageForm = "tablet",
            releaseMechanism = ReleaseMechanism.ER,
            route = "oral",
            isCompound = true
        ),
        components = listOf(
            FormulationComponentDto("frm:oxycodone_naloxone:er:10_5mg", "moi:oxycodone", 10.0, "mg", 10.0, 0),
            FormulationComponentDto("frm:oxycodone_naloxone:er:10_5mg", "moi:naloxone", 5.0, "mg", 5.0, 1)
        )
    )

    @Test
    fun clonazepamMultiSpecMatches2MgDirectlyInsteadOfBlindlyPickingFirst() {
        val result = MedicineBoxCatalogStrengthReconciler.reconcile(
            candidateDetails = listOf(clonazepam05Detail, clonazepam2Detail),
            preferredRelease = ReleaseMechanism.IR,
            ocrStrengthCandidates = listOf(2.0 to "mg"),
            preferEn = false
        )
        assertEquals(StrengthReconciliationKind.MATCHED, result.status.kind)
        assertNotNull(result.selectedOption)
        assertEquals("frm:clonazepam:tablet:ir:2mg", result.selectedOption!!.formulation.formulationId)
        assertEquals(2.0, result.resolvedStrengthValue!!, 1e-6)
        assertEquals("mg", result.resolvedStrengthUnit)
        assertEquals(2, result.knownStrengthOptions.size)
    }

    @Test
    fun matchesAcrossEquivalentUnitsSuchAsGramsToMilligrams() {
        val result = MedicineBoxCatalogStrengthReconciler.reconcile(
            candidateDetails = listOf(clonazepam05Detail, clonazepam2Detail),
            preferredRelease = ReleaseMechanism.IR,
            ocrStrengthCandidates = listOf(0.002 to "g"),
            preferEn = false
        )
        assertEquals(StrengthReconciliationKind.MATCHED, result.status.kind)
        assertEquals("frm:clonazepam:tablet:ir:2mg", result.selectedOption!!.formulation.formulationId)
        assertEquals(2.0, result.resolvedStrengthValue!!, 1e-6)
        assertEquals("mg", result.resolvedStrengthUnit)
    }

    @Test
    fun calibratesUniqueDecimalDropOcrErrorAndExposesAllKnownOptions() {
        val result = MedicineBoxCatalogStrengthReconciler.reconcile(
            candidateDetails = listOf(clonazepam05Detail, clonazepam2Detail),
            preferredRelease = ReleaseMechanism.IR,
            ocrStrengthCandidates = listOf(5.0 to "mg"),
            preferEn = false
        )
        assertEquals(StrengthReconciliationKind.CALIBRATED_FROM_OCR, result.status.kind)
        assertEquals(5.0, result.status.ocrValue!!, 1e-6)
        assertEquals("mg", result.status.ocrUnit)
        assertEquals(0.5, result.status.suggestedValue!!, 1e-6)
        assertEquals("mg", result.status.suggestedUnit)
        assertEquals("frm:clonazepam:tablet:ir:0_5mg", result.selectedOption!!.formulation.formulationId)
        assertEquals(0.5, result.resolvedStrengthValue!!, 1e-6)
        assertEquals(listOf(0.5, 2.0), result.knownStrengthOptions.map { it.strengthValue })
    }

    @Test
    fun offCatalogStrengthFlagsMismatchWithoutPollutingCleanDrugName() {
        val result = MedicineBoxCatalogStrengthReconciler.reconcile(
            candidateDetails = listOf(clonazepam05Detail, clonazepam2Detail),
            preferredRelease = ReleaseMechanism.IR,
            ocrStrengthCandidates = listOf(10.0 to "mg"),
            preferEn = false
        )
        assertEquals(StrengthReconciliationKind.MISMATCH_WITH_CATALOG, result.status.kind)
        assertNull(result.selectedOption)
        assertNull(result.fallbackFormulation)
        assertEquals("氯硝西泮片", result.cleanDrugName)
        assertEquals(10.0, result.resolvedStrengthValue!!, 1e-6)
        assertEquals("mg", result.resolvedStrengthUnit)
        assertEquals(2, result.knownStrengthOptions.size)
    }

    @Test
    fun missingOcrStrengthAutoFillsSingleSpecAndPromptsSelectionForMultiSpec() {
        val singleResult = MedicineBoxCatalogStrengthReconciler.reconcile(
            candidateDetails = listOf(sertraline50Detail),
            preferredRelease = ReleaseMechanism.IR,
            ocrStrengthCandidates = emptyList(),
            preferEn = false
        )
        assertEquals(StrengthReconciliationKind.AUTO_FILLED_SINGLE, singleResult.status.kind)
        assertEquals("frm:sertraline:tablet:ir:50mg", singleResult.selectedOption!!.formulation.formulationId)
        assertEquals(50.0, singleResult.resolvedStrengthValue!!, 1e-6)

        val multiResult = MedicineBoxCatalogStrengthReconciler.reconcile(
            candidateDetails = listOf(clonazepam05Detail, clonazepam2Detail),
            preferredRelease = ReleaseMechanism.IR,
            ocrStrengthCandidates = emptyList(),
            preferEn = false
        )
        assertEquals(StrengthReconciliationKind.NEEDS_SELECTION, multiResult.status.kind)
        assertNull(multiResult.selectedOption)
        assertNull(multiResult.fallbackFormulation)
        assertEquals("氯硝西泮片", multiResult.cleanDrugName)
        assertNull(multiResult.resolvedStrengthValue)
    }

    @Test
    fun compoundFormulationDoesNotAutoOverwriteSingleStrength() {
        assertNull(MedicineBoxCatalogStrengthReconciler.extractSingleComponentStrength(compoundDetail))
        val result = MedicineBoxCatalogStrengthReconciler.reconcile(
            candidateDetails = listOf(compoundDetail),
            preferredRelease = ReleaseMechanism.ER,
            ocrStrengthCandidates = emptyList(),
            preferEn = false
        )
        assertTrue(result.knownStrengthOptions.isEmpty())
        assertNull(result.selectedOption)
        assertEquals(compoundDetail.formulation, result.fallbackFormulation)
        assertNull(result.resolvedStrengthValue)
        assertEquals(StrengthReconciliationKind.NONE, result.status.kind)
    }

    @Test
    fun manualStrengthEditClearsMismatchAndResolvesMatchingFormulation() {
        val initial = MedicineBoxCatalogStrengthReconciler.reconcile(
            candidateDetails = listOf(clonazepam05Detail, clonazepam2Detail),
            preferredRelease = ReleaseMechanism.IR,
            ocrStrengthCandidates = listOf(10.0 to "mg"),
            preferEn = false
        )
        val (matchedOpt, nextStatus) = MedicineBoxCatalogStrengthReconciler.evaluateManualStrength(
            strengthText = "2",
            strengthUnit = "mg",
            knownStrengthOptions = initial.knownStrengthOptions
        )
        assertEquals(StrengthReconciliationKind.MATCHED, nextStatus.kind)
        assertNotNull(matchedOpt)
        assertEquals("frm:clonazepam:tablet:ir:2mg", matchedOpt!!.formulation.formulationId)
    }

    private fun singleFormulationDetail(
        formulationId: String,
        genericNameZh: String,
        genericNameEn: String,
        moietyId: String,
        strengthValue: Double,
        strengthUnit: String,
        strengthMgEquivalent: Double
    ): ClinicalFormulationDetailDto {
        return ClinicalFormulationDetailDto(
            formulation = ClinicalFormulationDto(
                formulationId = formulationId,
                genericNameZh = genericNameZh,
                genericNameEn = genericNameEn,
                dosageForm = "tablet",
                releaseMechanism = ReleaseMechanism.IR,
                route = "oral",
                isCompound = false
            ),
            components = listOf(
                FormulationComponentDto(
                    formulationId = formulationId,
                    moietyId = moietyId,
                    strengthValue = strengthValue,
                    strengthUnit = strengthUnit,
                    strengthMgEquivalent = strengthMgEquivalent,
                    sortOrder = 0
                )
            )
        )
    }
}
