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
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * 本地全量备份导出模型（Export v2）。
 *
 * 隐私与安全说明：
 * - 完整个人备份默认包含个人用药记录、收藏药房精确坐标与医保标识（[savedPharmacies]）、
 *   药品 20 位追溯码（[InventoryBatchSerializable.traceCode]）以及临床告警快照
 *   （[MemoryStateTransitionSerializable.warningSnapshotJson]）等高敏信息，仅应用于用户自主本地备份；
 * - 若用于问题排查或外部分享，必须先调用 [sanitizedForSharing] 剥离高敏字段；
 * - 正式加密导出（密码保护容器）在 Stage 1 `S1-E` 统一接入。
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class JournalExport(
    @EncodeDefault val exportVersion: Int = CURRENT_EXPORT_VERSION,
    @EncodeDefault val minReaderVersion: Int = CURRENT_EXPORT_VERSION,
    val experiences: List<ExperienceSerializable> = emptyList(),
    val substanceCompanions: List<SubstanceCompanion> = emptyList(),
    val customSubstances: List<CustomSubstance> = emptyList(),
    val customUnits: List<CustomUnitSerializable> = emptyList(),
    val toleranceCustomizations: List<ToleranceCustomizationExport> = emptyList(),
    val medicationSchedules: List<MedicationScheduleSerializable> = emptyList(),
    val routineOccurrences: List<RoutineOccurrenceSerializable> = emptyList(),
    val pkCustomizations: List<PkCustomizationExport> = emptyList(),
    val userProfiles: List<UserProfileSerializable> = emptyList(),
    val inventoryBatches: List<InventoryBatchSerializable> = emptyList(),
    val inventoryTransactions: List<InventoryTransactionSerializable> = emptyList(),
    val replenishmentPolicies: List<ReplenishmentPolicySerializable> = emptyList(),
    val memoryStateTransitions: List<MemoryStateTransitionSerializable> = emptyList(),
    val savedPharmacies: List<SavedPharmacySerializable> = emptyList(),
    val prescriptions: List<PrescriptionRecordSerializable> = emptyList()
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
            savedPharmacies.isEmpty() &&
            prescriptions.isEmpty()
    }

    /**
     * 校验当前客户端是否能够安全读取该备份（拒绝非法 <= 0 版本或高于本客户端支持的未来不兼容版本）。
     */
    fun isReadableByCurrentVersion(): Boolean =
        exportVersion >= 1 &&
            minReaderVersion in 1..MAX_SUPPORTED_READER_VERSION &&
            minReaderVersion <= exportVersion

    /**
     * 显式断言备份版本兼容；不兼容时抛出 [IllegalArgumentException]。
     */
    fun assertCompatibleImport() {
        require(exportVersion >= 1) { "Invalid backup exportVersion: $exportVersion" }
        require(minReaderVersion in 1..MAX_SUPPORTED_READER_VERSION) {
            "Unsupported backup minReaderVersion: $minReaderVersion (maxSupported=$MAX_SUPPORTED_READER_VERSION)"
        }
        require(minReaderVersion <= exportVersion) {
            "Inconsistent backup versions: minReaderVersion=$minReaderVersion > exportVersion=$exportVersion"
        }
    }

    /**
     * 返回剥离高敏隐私字段的脱敏副本（移除精确位置与地点名、日记/备注/服用者姓名、成员档案展示名、
     * 批号/追溯码/药房信息、临床告警快照及扩展元数据 JSON）。
     */
    fun sanitizedForSharing(): JournalExport = copy(
        experiences = experiences.map { exp ->
            exp.copy(
                title = "",
                text = "",
                location = null,
                timedNotes = emptyList(),
                ingestions = exp.ingestions.map { ing ->
                    ing.copy(
                        notes = null,
                        consumerName = null,
                        snapshotJson = null
                    )
                }
            )
        },
        customUnits = customUnits.map { unit ->
            unit.copy(note = "")
        },
        medicationSchedules = medicationSchedules.map { schedule ->
            schedule.copy(
                consumerName = null,
                note = null,
                timeSlots = schedule.timeSlots.map { slot -> slot.copy(notes = null) }
            )
        },
        userProfiles = userProfiles.mapIndexed { idx, profile ->
            profile.copy(
                displayName = if (profile.isDefault) "default_profile" else "profile_${idx + 1}",
                metaJson = null
            )
        },
        inventoryBatches = inventoryBatches.map { batch ->
            batch.copy(
                traceCode = null,
                lotNumber = null,
                pharmacyId = null,
                pharmacyName = null,
                snapshotJson = null,
                metaJson = null
            )
        },
        inventoryTransactions = inventoryTransactions.map { tx ->
            tx.copy(
                note = null,
                metaJson = null
            )
        },
        replenishmentPolicies = replenishmentPolicies.map { policy ->
            policy.copy(metaJson = null)
        },
        memoryStateTransitions = memoryStateTransitions.map { transition ->
            transition.copy(
                warningSnapshotJson = null,
                metaJson = null
            )
        },
        savedPharmacies = emptyList(),
        prescriptions = emptyList()
    )

    companion object {
        const val CURRENT_EXPORT_VERSION: Int = 2
        const val MAX_SUPPORTED_READER_VERSION: Int = 2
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
    val exportId: Int? = null,
    val profileId: String = "self",
    val formulationId: String? = null,
    val variantId: String? = null,
    val snapshotJson: String? = null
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
    val formulationId: String? = null,
    val variantId: String? = null,
    val timeAnchorMode: String = "LOCAL_WALL_CLOCK"
)

@Serializable
data class RoutineOccurrenceSerializable(
    val id: Int = 0,
    val scheduleId: Int,
    val slotId: String,
    val scheduledEpochMillis: Long,
    val status: RoutineOccurrenceStatus,
    val ingestionId: Int? = null,
    @Serializable(with = InstantSerializer::class) val handledAt: Instant = Instant.now(),
    val memoryState: String = "DUE",
    val snoozeUntil: Long? = null,
    val alarmDeliveredAt: Long? = null,
    val graceWindowEnd: Long? = null,
    val reminderMuted: Boolean = false,
    val stateVersion: Int = 0
)

@Serializable
data class UserProfileSerializable(
    val id: String,
    val displayName: String,
    val avatarColor: String? = null,
    val isDefault: Boolean = false,
    val isArchived: Boolean = false,
    val createdAt: Long = 0L,
    val metaJson: String? = null
)

@Serializable
data class InventoryBatchSerializable(
    val id: Long = 0L,
    val uid: String,
    val profileId: String = "self",
    val groupKey: String,
    val formulationId: String? = null,
    val variantId: String? = null,
    val legacyName: String? = null,
    val originType: String = "UNKNOWN",
    val snapshotJson: String? = null,
    val codeType: String = "OCR_BOX",
    val traceCode: String? = null,
    val lotNumber: String? = null,
    val expiryEpochDay: Long? = null,
    val expirySource: String = "MANUAL",
    val traceSyncState: String = "NOT_NEEDED",
    val initialQty: Double,
    val currentQty: Double,
    val qtyUnit: String,
    val strengthPerUnit: Double? = null,
    val strengthUnit: String? = null,
    val pharmacyId: String? = null,
    val pharmacyName: String? = null,
    val isArchived: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val metaJson: String? = null
)

@Serializable
data class InventoryTransactionSerializable(
    val id: Long = 0L,
    val uid: String,
    val profileId: String = "self",
    val batchId: Long,
    val ingestionId: Int? = null,
    val txType: String,
    val deltaQty: Double,
    val balanceAfter: Double,
    val reasonCode: String? = null,
    val note: String? = null,
    val createdAt: Long = 0L,
    val metaJson: String? = null
)

@Serializable
data class ReplenishmentPolicySerializable(
    val id: Long = 0L,
    val uid: String,
    val profileId: String = "self",
    val targetScope: String = "GROUP",
    val targetKey: String,
    val baselineMode: String = "ACTIVE_BATCHES_INITIAL",
    val targetQty: Double? = null,
    val lowPercent: Double = 20.0,
    val lowDays: Int = 7,
    val lookbackDays: Int = 30,
    val lowAbsQty: Double? = null,
    val expiryWarnDays: Int = 30,
    val notifyEnabled: Boolean = true,
    val mutedUntil: Long? = null,
    val updatedAt: Long = 0L,
    val metaJson: String? = null
)

@Serializable
data class MemoryStateTransitionSerializable(
    val id: Long = 0L,
    val uid: String,
    val profileId: String = "self",
    val scheduleId: Int,
    val occurrenceId: Int,
    val ingestionId: Int? = null,
    val inventoryTxId: Long? = null,
    val fromState: String? = null,
    val toState: String,
    val eventType: String,
    val triggerSource: String,
    val warningSnapshotJson: String? = null,
    val createdAt: Long = 0L,
    val isArchived: Boolean = false,
    val metaJson: String? = null
)

@Serializable
data class SavedPharmacySerializable(
    val id: Long = 0L,
    val uid: String,
    val pharmacyId: String,
    val cityCode: String,
    val name: String,
    val address: String,
    val lat: Double,
    val lng: Double,
    val coordCrs: String = "WGS84",
    val isMedInsurance: Boolean = false,
    val note: String? = null,
    val lastPurchasedAt: Long? = null,
    val createdAt: Long = 0L,
    val metaJson: String? = null
)

@Serializable
data class PrescriptionRecordSerializable(
    val id: Long = 0L,
    val uid: String,
    val profileId: String = "self",
    val title: String,
    val hospitalName: String? = null,
    val prescriptionDateEpochDay: Long? = null,
    val isFavorite: Boolean = false,
    val itemsSnapshotJson: String = "[]",
    val linkedBatchUidsJson: String = "[]",
    val contentFingerprint: String? = null,
    val note: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val photosBase64: List<String> = emptyList()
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