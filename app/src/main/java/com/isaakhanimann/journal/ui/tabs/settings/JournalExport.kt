/*
 * Copyright (c) 2022-2023. Isaak Hanimann.
 * This file is part of PsychonautWiki Journal.
 *
 * PsychonautWiki Journal is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * PsychonautWiki Journal is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with PsychonautWiki Journal.  If not, see https://www.gnu.org/licenses/gpl-3.0.en.html.
 */

package com.isaakhanimann.journal.ui.tabs.settings

import com.isaakhanimann.journal.data.memory.MedicationMemoryState
import com.isaakhanimann.journal.data.room.experiences.entities.AdaptiveColor
import com.isaakhanimann.journal.data.room.experiences.entities.AppColor
import com.isaakhanimann.journal.data.room.experiences.entities.CustomSubstance
import com.isaakhanimann.journal.data.room.experiences.entities.RecurrenceType
import com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrenceStatus
import com.isaakhanimann.journal.data.room.experiences.entities.ScheduleTimeSlot
import com.isaakhanimann.journal.data.room.experiences.entities.ShulginRatingOption
import com.isaakhanimann.journal.data.room.experiences.entities.StomachFullness
import com.isaakhanimann.journal.data.room.experiences.entities.SubstanceCompanion
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import kotlinx.serialization.Serializable
import java.time.Instant

@Serializable
data class JournalExport(
    val experiences: List<ExperienceSerializable> = emptyList(),
    val substanceCompanions: List<SubstanceCompanion> = emptyList(),
    val customSubstances: List<CustomSubstance> = emptyList(),
    val customUnits: List<CustomUnitSerializable> = emptyList(),
    val toleranceCustomizations: List<ToleranceCustomizationExport> = emptyList(),
    val medicationSchedules: List<MedicationScheduleSerializable> = emptyList(),
    val routineOccurrences: List<RoutineOccurrenceSerializable> = emptyList(),
    val pkCustomizations: List<PkCustomizationExport> = emptyList(),
    val exportVersion: Int = 1,
    val minReaderVersion: Int = 1,
    val exportId: String = "",
    val userProfiles: List<UserProfileSerializable> = emptyList(),
    val inventoryBatches: List<InventoryBatchSerializable> = emptyList(),
    val inventoryTransactions: List<InventoryTransactionSerializable> = emptyList(),
    val replenishmentPolicies: List<InventoryReplenishmentPolicySerializable> = emptyList(),
    val memoryStateTransitions: List<MemoryStateTransitionSerializable> = emptyList(),
    val savedPharmacies: List<SavedPharmacySerializable> = emptyList()
) {
    fun isEmpty(): Boolean {
        return experiences.isEmpty() &&
            substanceCompanions.isEmpty() &&
            customSubstances.isEmpty() &&
            customUnits.isEmpty() &&
            toleranceCustomizations.isEmpty() &&
            medicationSchedules.isEmpty() &&
            routineOccurrences.isEmpty() &&
            pkCustomizations.isEmpty() &&
            userProfiles.isEmpty() &&
            inventoryBatches.isEmpty() &&
            inventoryTransactions.isEmpty() &&
            replenishmentPolicies.isEmpty() &&
            memoryStateTransitions.isEmpty() &&
            savedPharmacies.isEmpty()
    }
}

@Serializable
data class ToleranceCustomizationExport(
    val substanceName: String,
    val customFullDays: Double? = null,
    val customZeroDays: Double? = null,
    @Serializable(with = InstantSerializer::class) val manualResetInstant: Instant? = null
)

@Serializable
data class PkCustomizationExport(
    val substanceName: String,
    val customHalfLifeHours: Double? = null,
    val customTMaxHours: Double? = null,
    val customWashoutHours: Double? = null,
    val customPkRole: String? = null,
    val customBioavailabilityFraction: Double? = null
)

@Serializable
data class ExperienceSerializable(
    val title: String,
    val text: String,
    @Serializable(with= InstantSerializer::class) val creationDate: Instant = Instant.now(),
    @Serializable(with= InstantSerializer::class) val sortDate: Instant,
    val isFavorite: Boolean = false,
    val ingestions: List<IngestionSerializable> = emptyList(),
    val location: LocationSerializable? = null,
    val ratings: List<RatingSerializable> = emptyList(),
    val timedNotes: List<TimedNoteSerializable> = emptyList(),
    val isRoutineOnly: Boolean = false
)

@Serializable
data class CustomUnitSerializable (
    val id: Int = 0,
    val substanceName: String,
    val name: String,
    @Serializable(with= InstantSerializer::class) val creationDate: Instant = Instant.now(),
    val administrationRoute: AdministrationRoute,
    var dose: Double? = null,
    var estimatedDoseStandardDeviation: Double? = null,
    var isEstimate: Boolean,
    var isArchived: Boolean,
    var unit: String,
    var unitPlural: String?,
    val originalUnit: String,
    var note: String
)

@Serializable
data class RatingSerializable(
    @Serializable(with= ShulginRatingOptionSerializer::class) val option: ShulginRatingOption,
    @Serializable(with= InstantSerializer::class) var time: Instant? = null,
    @Serializable(with= InstantSerializer::class) var creationDate: Instant? = Instant.now()
)

@Serializable
data class IngestionSerializable(
    val substanceName: String,
    @Serializable(with= InstantSerializer::class) var time: Instant,
    @Serializable(with= InstantSerializer::class) var endTime: Instant?,
    @Serializable(with= InstantSerializer::class) var creationDate: Instant? = Instant.now(),
    val administrationRoute: AdministrationRoute,
    var dose: Double? = null,
    var isDoseAnEstimate: Boolean,
    var estimatedDoseStandardDeviation: Double? = null,
    var units: String? = null,
    var notes: String? = null,
    var stomachFullness: StomachFullness? = null,
    var consumerName: String? = null,
    var customUnitId: Int? = null,
    var isConfirmed: Boolean = true,
    var routineScheduleId: Int? = null,
    var scheduledEpochMillis: Long? = null,
    val id: Int = 0,
    val profileId: String = "self",
    val conceptId: String? = null,
    val variantId: String? = null,
    val inventoryDeductedUnits: Double? = null
)

@Serializable
data class MedicationScheduleSerializable(
    val id: Int = 0,
    val substanceName: String,
    val administrationRoute: AdministrationRoute,
    val customUnitId: Int? = null,
    val consumerName: String? = null,
    val isEnabled: Boolean = true,
    val notifyOnTrigger: Boolean = true,
    val recurrenceType: RecurrenceType = RecurrenceType.DAILY,
    val daysOfWeekMask: Int = 0b1111111,
    val intervalDays: Int = 1,
    val intervalMinutes: Int = 480,
    val cycleOnDays: Int = 5,
    val cycleOffDays: Int = 2,
    val timeSlots: List<ScheduleTimeSlot> = emptyList(),
    val anchorEpochMillis: Long = 0L,
    val startEpochDay: Long? = null,
    val endEpochDay: Long? = null,
    val maxOccurrences: Int? = null,
    val customHalfLifeHours: Double? = null,
    val note: String? = null,
    @Serializable(with = InstantSerializer::class) val createdAt: Instant = Instant.now(),
    @Serializable(with = InstantSerializer::class) val updatedAt: Instant = Instant.now(),
    val profileId: String = "self",
    val conceptId: String? = null,
    val preferredVariantId: String? = null,
    val reminderMutedUntilEpochMillis: Long? = null
)

@Serializable
data class RoutineOccurrenceSerializable(
    val scheduleId: Int,
    val slotId: String,
    val scheduledEpochMillis: Long,
    val status: RoutineOccurrenceStatus,
    val ingestionId: Int? = null,
    @Serializable(with = InstantSerializer::class) val handledAt: Instant = Instant.now(),
    val id: Int = 0,
    val profileId: String = "self",
    val memoryState: String = MedicationMemoryState.SCHEDULED.name,
    val reminderMuted: Boolean = false
)

@Serializable
data class UserProfileSerializable(
    val profileId: String = "self",
    val displayName: String,
    val isDefault: Boolean = false,
    val globalReminderMutedUntilEpochMillis: Long? = null,
    @Serializable(with = InstantSerializer::class) val createdAt: Instant = Instant.now(),
    @Serializable(with = InstantSerializer::class) val updatedAt: Instant = Instant.now()
)

@Serializable
data class InventoryBatchSerializable(
    val id: Long = 0,
    val profileId: String = "self",
    val substanceName: String,
    val conceptId: String? = null,
    val variantId: String? = null,
    val lotNumber: String? = null,
    val expiryEpochDay: Long? = null,
    val expirySyncStatus: String = "NONE",
    val codeType: String = "MANUAL",
    val rawCode: String? = null,
    val traceCode20: String? = null,
    val gs1Serial: String? = null,
    val initialQuantity: Double,
    val remainingQuantity: Double,
    val unit: String,
    val isArchived: Boolean = false,
    val openedAtEpochMillis: Long? = null,
    val notes: String? = null,
    @Serializable(with = InstantSerializer::class) val createdAt: Instant = Instant.now(),
    @Serializable(with = InstantSerializer::class) val updatedAt: Instant = Instant.now()
)

@Serializable
data class InventoryTransactionSerializable(
    val id: Long = 0,
    val batchId: Long,
    val profileId: String = "self",
    val txType: String,
    val deltaQuantity: Double,
    val balanceAfter: Double,
    val relatedIngestionId: Int? = null,
    val relatedOccurrenceId: Int? = null,
    val revertedFromTxId: Long? = null,
    val reasonNote: String? = null,
    @Serializable(with = InstantSerializer::class) val createdAt: Instant = Instant.now()
)

@Serializable
data class InventoryReplenishmentPolicySerializable(
    val id: Long = 0,
    val profileId: String = "self",
    val targetKey: String,
    val conceptId: String? = null,
    val substanceName: String,
    val baselineMode: String = "ACTIVE_BATCHES_INITIAL",
    val targetStockQuantity: Double? = null,
    val thresholdPercent: Double = 0.25,
    val leadTimeDays: Int = 7,
    val rateMode: String = "AUTO_HYBRID",
    val prnWindowDays: Int = 30,
    val isAlertEnabled: Boolean = true,
    val snoozedUntilEpochMillis: Long? = null,
    @Serializable(with = InstantSerializer::class) val updatedAt: Instant = Instant.now()
)

@Serializable
data class MemoryStateTransitionSerializable(
    val id: Long = 0,
    val occurrenceId: Int,
    val profileId: String = "self",
    val fromState: String? = null,
    val toState: String,
    val triggerSource: String,
    val relatedIngestionId: Int? = null,
    val note: String? = null,
    @Serializable(with = InstantSerializer::class) val transitionedAt: Instant = Instant.now()
)

@Serializable
data class SavedPharmacySerializable(
    val id: Long = 0,
    val profileId: String = "self",
    val pharmacyId: String,
    val regionCode: String,
    val nameSnapshotZh: String,
    val addressSnapshotZh: String,
    val latitude: Double,
    val longitude: Double,
    val coordinateCrs: String,
    val isMedicalInsurance: Boolean = false,
    val userNote: String? = null,
    @Serializable(with = InstantSerializer::class) val savedAt: Instant = Instant.now()
)

@Serializable
data class LocationSerializable(
    val name: String,
    val latitude: Double? = null,
    val longitude: Double? = null
)

@Serializable
data class TimedNoteSerializable(
    @Serializable(with= InstantSerializer::class) var creationDate: Instant,
    @Serializable(with= InstantSerializer::class) var time: Instant,
    var note: String,
    var color: AppColor,
    var isPartOfTimeline: Boolean
) {
    constructor(
        creationDate: Instant,
        time: Instant,
        note: String,
        color: AdaptiveColor,
        isPartOfTimeline: Boolean
    ) : this(
        creationDate = creationDate,
        time = time,
        note = note,
        color = AppColor(color),
        isPartOfTimeline = isPartOfTimeline
    )
}