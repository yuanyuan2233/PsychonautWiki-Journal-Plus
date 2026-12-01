package com.isaakhanimann.journal.data.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicationMemoryTransitionMatrixTest {

    @Test
    fun matrixCoversAllEightStatesWithExactAllowedTargets() {
        assertEquals(MedicationMemoryState.entries.toSet(), MEDICATION_MEMORY_TRANSITION_MATRIX.keys)

        assertEquals(
            setOf(
                MedicationMemoryState.DUE_NOTIFIED,
                MedicationMemoryState.TAKEN_ON_TIME,
                MedicationMemoryState.SKIPPED_INTENTIONAL,
                MedicationMemoryState.MISSED_EXPIRED
            ),
            MEDICATION_MEMORY_TRANSITION_MATRIX[MedicationMemoryState.SCHEDULED]
        )
        assertEquals(
            setOf(
                MedicationMemoryState.TAKEN_ON_TIME,
                MedicationMemoryState.LATE_TAKEN,
                MedicationMemoryState.UNCERTAIN_MEMORY,
                MedicationMemoryState.SKIPPED_INTENTIONAL,
                MedicationMemoryState.MISSED_EXPIRED
            ),
            MEDICATION_MEMORY_TRANSITION_MATRIX[MedicationMemoryState.DUE_NOTIFIED]
        )
        assertEquals(
            setOf(
                MedicationMemoryState.TAKEN_ON_TIME,
                MedicationMemoryState.LATE_TAKEN,
                MedicationMemoryState.SKIPPED_INTENTIONAL,
                MedicationMemoryState.MISSED_EXPIRED
            ),
            MEDICATION_MEMORY_TRANSITION_MATRIX[MedicationMemoryState.UNCERTAIN_MEMORY]
        )
        assertEquals(
            setOf(MedicationMemoryState.REVERTED),
            MEDICATION_MEMORY_TRANSITION_MATRIX[MedicationMemoryState.TAKEN_ON_TIME]
        )
        assertEquals(
            setOf(MedicationMemoryState.REVERTED),
            MEDICATION_MEMORY_TRANSITION_MATRIX[MedicationMemoryState.LATE_TAKEN]
        )
        assertEquals(
            setOf(
                MedicationMemoryState.TAKEN_ON_TIME,
                MedicationMemoryState.LATE_TAKEN
            ),
            MEDICATION_MEMORY_TRANSITION_MATRIX[MedicationMemoryState.SKIPPED_INTENTIONAL]
        )
        assertEquals(
            setOf(MedicationMemoryState.LATE_TAKEN),
            MEDICATION_MEMORY_TRANSITION_MATRIX[MedicationMemoryState.MISSED_EXPIRED]
        )
        assertEquals(
            setOf(
                MedicationMemoryState.DUE_NOTIFIED,
                MedicationMemoryState.UNCERTAIN_MEMORY,
                MedicationMemoryState.TAKEN_ON_TIME,
                MedicationMemoryState.LATE_TAKEN,
                MedicationMemoryState.SKIPPED_INTENTIONAL
            ),
            MEDICATION_MEMORY_TRANSITION_MATRIX[MedicationMemoryState.REVERTED]
        )
    }

    @Test
    fun selfTransitionsAndForbiddenTransitionsAreRejected() {
        for (state in MedicationMemoryState.entries) {
            assertFalse("状态 $state 不应允许自环转移", isValidMedicationMemoryTransition(state, state))
        }
        assertFalse(
            isValidMedicationMemoryTransition(
                MedicationMemoryState.TAKEN_ON_TIME,
                MedicationMemoryState.SKIPPED_INTENTIONAL
            )
        )
        assertFalse(
            isValidMedicationMemoryTransition(
                MedicationMemoryState.MISSED_EXPIRED,
                MedicationMemoryState.TAKEN_ON_TIME
            )
        )
        assertTrue(
            isValidMedicationMemoryTransition(
                MedicationMemoryState.MISSED_EXPIRED,
                MedicationMemoryState.LATE_TAKEN
            )
        )
        assertTrue(
            isValidMedicationMemoryTransition(
                MedicationMemoryState.REVERTED,
                MedicationMemoryState.UNCERTAIN_MEMORY
            )
        )
    }
}
