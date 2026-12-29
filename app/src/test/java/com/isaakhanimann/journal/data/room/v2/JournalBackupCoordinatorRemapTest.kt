package com.isaakhanimann.journal.data.room.v2

import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JournalBackupCoordinatorRemapTest {

    @Test
    fun unmappedIngestionId_returnsNullEvenWhenNewDbHasCoincidingAutoIncrementId() {
        // 新库重新自增后恰好存在 id=1,2 的无关记录，但旧 ingestionId=1 未命中映射表时必须置 null
        val mapped = JournalBackupCoordinator.resolveRemappedIngestionId(
            oldIngestionId = 1,
            ingestionIdMap = mapOf(10 to 1, 20 to 2),
            validIngestionIds = setOf(1, 2)
        )
        assertNull(mapped)

        val hit = JournalBackupCoordinator.resolveRemappedIngestionId(
            oldIngestionId = 10,
            ingestionIdMap = mapOf(10 to 1, 20 to 2),
            validIngestionIds = setOf(1, 2)
        )
        assertEquals(1, hit)
    }

    @Test
    fun unmappedTransitionOccurrenceAndSchedule_skipsOrphanInsteadOfCollidingWithNewIds() {
        val newOcc1 = RoutineOccurrence(
            id = 1,
            scheduleId = 1,
            slotId = "morning",
            scheduledEpochMillis = 1_700_000_000_000L,
            status = RoutineOccurrenceStatus.CONFIRMED
        )
        // 旧记录 occurrenceId=1, scheduleId=1 未命中任何重映射，即使新库恰好也有 id=1，也必须返回 null 跳过
        val orphanResult = JournalBackupCoordinator.resolveTransitionTarget(
            oldOccurrenceId = 1,
            oldScheduleId = 1,
            occurrenceIdMap = mapOf(99 to 1),
            scheduleIdMap = mapOf(88 to 1),
            oldOccKeyById = mapOf(1 to Triple(1, 1_700_000_000_000L, "morning")),
            currentOccurrencesById = mapOf(1 to newOcc1),
            currentOccByComposite = mapOf(Triple(1, 1_700_000_000_000L, "morning") to newOcc1),
            validScheduleIds = setOf(1),
            validOccurrenceIds = setOf(1)
        )
        assertNull(orphanResult)

        // 当 scheduleId 合法重映射后，通过 (mappedScheduleId, scheduledEpochMillis, slotId) 业务键可精准命中
        val compositeHit = JournalBackupCoordinator.resolveTransitionTarget(
            oldOccurrenceId = 77,
            oldScheduleId = 88,
            occurrenceIdMap = emptyMap(),
            scheduleIdMap = mapOf(88 to 1),
            oldOccKeyById = mapOf(77 to Triple(88, 1_700_000_000_000L, "morning")),
            currentOccurrencesById = mapOf(1 to newOcc1),
            currentOccByComposite = mapOf(Triple(1, 1_700_000_000_000L, "morning") to newOcc1),
            validScheduleIds = setOf(1),
            validOccurrenceIds = setOf(1)
        )
        assertEquals(1 to 1, compositeHit)
    }
}
