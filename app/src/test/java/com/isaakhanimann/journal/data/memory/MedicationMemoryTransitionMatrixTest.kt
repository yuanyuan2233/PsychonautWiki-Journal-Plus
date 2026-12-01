package com.isaakhanimann.journal.data.memory

import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 药物记忆 8×8 = 64 格状态转移真值矩阵穷举门禁单测。
 */
class MedicationMemoryTransitionMatrixTest {

    @Test
    fun matrixCoversAllEightStatesWithoutSelfLoops() {
        val allStates = MedicationMemoryState.entries.toSet()
        assertEquals(8, allStates.size)
        assertEquals(allStates, MEDICATION_MEMORY_TRANSITION_MATRIX.keys)

        for (state in allStates) {
            assertFalse("禁止无意义自转移: $state -> $state", isValidMedicationMemoryTransition(state, state))
        }
    }

    @Test
    fun exhaustive64PairsMatchFrozenContractTruthTable() {
        val expected: Map<MedicationMemoryState, Set<MedicationMemoryState>> = mapOf(
            MedicationMemoryState.SCHEDULED to setOf(
                MedicationMemoryState.DUE,
                MedicationMemoryState.TAKEN_CONFIRMED,
                MedicationMemoryState.SKIPPED,
                MedicationMemoryState.MISSED_WINDOW
            ),
            MedicationMemoryState.DUE to setOf(
                MedicationMemoryState.SNOOZED,
                MedicationMemoryState.UNCERTAIN_MEMORY,
                MedicationMemoryState.TAKEN_CONFIRMED,
                MedicationMemoryState.LATE_TAKEN,
                MedicationMemoryState.SKIPPED,
                MedicationMemoryState.MISSED_WINDOW
            ),
            MedicationMemoryState.SNOOZED to setOf(
                MedicationMemoryState.DUE,
                MedicationMemoryState.UNCERTAIN_MEMORY,
                MedicationMemoryState.TAKEN_CONFIRMED,
                MedicationMemoryState.LATE_TAKEN,
                MedicationMemoryState.SKIPPED,
                MedicationMemoryState.MISSED_WINDOW
            ),
            MedicationMemoryState.UNCERTAIN_MEMORY to setOf(
                MedicationMemoryState.TAKEN_CONFIRMED,
                MedicationMemoryState.LATE_TAKEN,
                MedicationMemoryState.SKIPPED,
                MedicationMemoryState.MISSED_WINDOW
            ),
            MedicationMemoryState.TAKEN_CONFIRMED to setOf(
                MedicationMemoryState.DUE,
                MedicationMemoryState.UNCERTAIN_MEMORY
            ),
            MedicationMemoryState.LATE_TAKEN to setOf(
                MedicationMemoryState.DUE,
                MedicationMemoryState.UNCERTAIN_MEMORY
            ),
            MedicationMemoryState.MISSED_WINDOW to setOf(
                MedicationMemoryState.LATE_TAKEN,
                MedicationMemoryState.SKIPPED
            ),
            MedicationMemoryState.SKIPPED to setOf(
                MedicationMemoryState.DUE,
                MedicationMemoryState.LATE_TAKEN
            )
        )

        var checked = 0
        for (from in MedicationMemoryState.entries) {
            for (to in MedicationMemoryState.entries) {
                checked++
                val shouldBeAllowed = expected.getValue(from).contains(to)
                assertEquals(
                    "转移 $from -> $to 与冻结真值表不一致",
                    shouldBeAllowed,
                    isValidMedicationMemoryTransition(from, to)
                )
            }
        }
        assertEquals(64, checked)
    }

    @Test
    fun confirmedAndLateTakenBothSupportRevertToDueOrUncertain() {
        assertTrue(isValidMedicationMemoryTransition(MedicationMemoryState.TAKEN_CONFIRMED, MedicationMemoryState.DUE))
        assertTrue(isValidMedicationMemoryTransition(MedicationMemoryState.TAKEN_CONFIRMED, MedicationMemoryState.UNCERTAIN_MEMORY))
        assertTrue(isValidMedicationMemoryTransition(MedicationMemoryState.LATE_TAKEN, MedicationMemoryState.DUE))
        assertTrue(isValidMedicationMemoryTransition(MedicationMemoryState.LATE_TAKEN, MedicationMemoryState.UNCERTAIN_MEMORY))
        assertFalse(isValidMedicationMemoryTransition(MedicationMemoryState.TAKEN_CONFIRMED, MedicationMemoryState.SKIPPED))
    }
}
