package com.isaakhanimann.journal.data.coordinator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InventoryDeductionCalculatorTest {

    @Test
    fun sameCountUnit_bilingualAlias_deductsOneToOne() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 2.0,
            primaryUnit = "tablets",
            batchQtyUnit = "片"
        )
        assertTrue(plan.isDeductible)
        assertEquals(2.0, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.EXACT_UNIT_MATCH, plan.reason)
    }

    @Test
    fun massDoseWithTabletStrength_dividesAccurately() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 50.0,
            primaryUnit = "mg",
            batchQtyUnit = "片",
            batchStrengthPerUnit = 50.0,
            batchStrengthUnit = "mg"
        )
        assertTrue(plan.isDeductible)
        assertEquals(1.0, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.STRENGTH_DIVIDED, plan.reason)
    }

    @Test
    fun fractionalTabletDoseWithMassStrength_calculatesHalfTablet() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 25.0,
            primaryUnit = "mg",
            batchQtyUnit = "片",
            batchStrengthPerUnit = 50.0,
            batchStrengthUnit = "mg"
        )
        assertTrue(plan.isDeductible)
        assertEquals(0.5, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.STRENGTH_DIVIDED, plan.reason)
    }

    @Test
    fun crossScaleMassDose_gramVsMgStrength_convertsBeforeDividing() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 0.1,
            primaryUnit = "g",
            batchQtyUnit = "片",
            batchStrengthPerUnit = 50.0,
            batchStrengthUnit = "mg"
        )
        assertTrue(plan.isDeductible)
        assertEquals(2.0, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.STRENGTH_DIVIDED, plan.reason)
    }

    @Test
    fun crossScaleMassDose_mcgVsMgStrength_convertsBeforeDividing() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 250.0,
            primaryUnit = "µg",
            batchQtyUnit = "片",
            batchStrengthPerUnit = 0.25,
            batchStrengthUnit = "mg"
        )
        assertTrue(plan.isDeductible)
        assertEquals(1.0, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.STRENGTH_DIVIDED, plan.reason)
    }

    @Test
    fun volumeDoseWithAmpouleStrength_dividesAccurately() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 10.0,
            primaryUnit = "mL",
            batchQtyUnit = "支",
            batchStrengthPerUnit = 5.0,
            batchStrengthUnit = "mL"
        )
        assertTrue(plan.isDeductible)
        assertEquals(2.0, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.STRENGTH_DIVIDED, plan.reason)
    }

    @Test
    fun massDoseAgainstMassTrackedBatch_convertsAcrossUnits() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 500.0,
            primaryUnit = "mg",
            batchQtyUnit = "g"
        )
        assertTrue(plan.isDeductible)
        assertEquals(0.5, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.MASS_UNIT_CONVERTED, plan.reason)
    }

    @Test
    fun volumeDoseAgainstVolumeTrackedBatch_convertsAcrossUnits() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 0.01,
            primaryUnit = "L",
            batchQtyUnit = "mL"
        )
        assertTrue(plan.isDeductible)
        assertEquals(10.0, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.VOLUME_UNIT_CONVERTED, plan.reason)
    }

    @Test
    fun massDoseAgainstTabletBatchWithoutStrength_refusesUnsafeDeduction() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 50.0,
            primaryUnit = "mg",
            batchQtyUnit = "片",
            batchStrengthPerUnit = null,
            batchStrengthUnit = null
        )
        assertFalse(plan.isDeductible)
        assertEquals(0.0, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.INCOMPATIBLE_UNIT, plan.reason)
    }

    @Test
    fun tabletDoseAgainstBoxUnit_refusesBulkContainerMismatch() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 1.0,
            primaryUnit = "片",
            batchQtyUnit = "盒"
        )
        assertFalse(plan.isDeductible)
        assertEquals(DeductionConversionReason.INCOMPATIBLE_UNIT, plan.reason)
    }

    @Test
    fun solidCountUnits_tabletAndCapsule_allowCompatibleDeduction() {
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 1.0,
            primaryUnit = "片",
            batchQtyUnit = "粒"
        )
        assertTrue(plan.isDeductible)
        assertEquals(1.0, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.DISCRETE_COUNT_COMPATIBLE, plan.reason)
    }

    @Test
    fun customUnitSecondaryPureDose_fallsBackWhenPrimaryUnitCannotConvert() {
        // E.g. CustomUnit: 1 "scoop" = 50 mg, while inventory is tracked in "片" (50 mg/片)
        val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
            primaryDose = 1.0,
            primaryUnit = "scoop",
            batchQtyUnit = "片",
            batchStrengthPerUnit = 50.0,
            batchStrengthUnit = "mg",
            secondaryDose = 50.0,
            secondaryUnit = "mg"
        )
        assertTrue(plan.isDeductible)
        assertEquals(1.0, plan.deductQtyInBatchUnit, 1e-9)
        assertEquals(DeductionConversionReason.STRENGTH_DIVIDED, plan.reason)
    }

    @Test
    fun nullZeroNegativeOrNanDose_returnsNotDeductible() {
        for (invalid in listOf(null, 0.0, -5.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val plan = InventoryDeductionCalculator.calculateDeductionForBatch(
                primaryDose = invalid,
                primaryUnit = "片",
                batchQtyUnit = "片"
            )
            assertFalse("Expected non-deductible for $invalid", plan.isDeductible)
            assertEquals(DeductionConversionReason.MISSING_OR_ZERO_DOSE, plan.reason)
        }
    }
}
