package com.isaakhanimann.journal.data.room.v2

import android.util.Log
import androidx.room.withTransaction
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.prescription.PrescriptionPhotoVault
import com.isaakhanimann.journal.data.prescription.PrescriptionSnapshotCodec
import com.isaakhanimann.journal.data.room.AppDatabase
import com.isaakhanimann.journal.data.room.experiences.ExperienceRepository
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import com.isaakhanimann.journal.ui.tabs.settings.CustomUnitSerializable
import com.isaakhanimann.journal.ui.tabs.settings.ExperienceSerializable
import com.isaakhanimann.journal.ui.tabs.settings.IngestionSerializable
import com.isaakhanimann.journal.ui.tabs.settings.InventoryBatchSerializable
import com.isaakhanimann.journal.ui.tabs.settings.InventoryTransactionSerializable
import com.isaakhanimann.journal.ui.tabs.settings.JournalExport
import com.isaakhanimann.journal.ui.tabs.settings.LocationSerializable
import com.isaakhanimann.journal.ui.tabs.settings.MedicationScheduleSerializable
import com.isaakhanimann.journal.ui.tabs.settings.MemoryStateTransitionSerializable
import com.isaakhanimann.journal.ui.tabs.settings.PkCustomizationExport
import com.isaakhanimann.journal.ui.tabs.settings.PrescriptionRecordSerializable
import com.isaakhanimann.journal.ui.tabs.settings.RatingSerializable
import com.isaakhanimann.journal.ui.tabs.settings.ReplenishmentPolicySerializable
import com.isaakhanimann.journal.ui.tabs.settings.RoutineOccurrenceSerializable
import com.isaakhanimann.journal.ui.tabs.settings.SavedPharmacySerializable
import com.isaakhanimann.journal.ui.tabs.settings.TimedNoteSerializable
import com.isaakhanimann.journal.ui.tabs.settings.ToleranceCustomizationExport
import com.isaakhanimann.journal.ui.tabs.settings.UserProfileSerializable
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * S2.5 备份 v2 全表原子导出/导入与外键重映射协调器：
 * - 完整覆盖旧表 + 6 张 v2 个人业务表（UserProfile、InventoryBatch、InventoryTransaction、
 *   InventoryReplenishmentPolicy、MemoryStateTransition、SavedPharmacy）；
 * - 严格物理排除 AnonymousContributionOutbox（隐私隔离红线）；
 * - 兼容旧版 v1 JSON 备份（v2 集合为空时自动确保 "self" 成员档案存在）；
 * - 未知枚举与孤儿外键优雅降级或跳过，确保导入零崩溃。
 */
@Singleton
class JournalBackupCoordinator @Inject constructor(
    private val appDatabase: AppDatabase,
    private val experienceRepository: ExperienceRepository,
    private val routineDao: RoutineDao,
    private val userProfileDao: UserProfileDao,
    private val inventoryDao: InventoryDao,
    private val memoryTransitionDao: MemoryTransitionDao,
    private val savedPharmacyDao: SavedPharmacyDao,
    private val prescriptionDao: PrescriptionDao,
    private val prescriptionPhotoVault: PrescriptionPhotoVault
) {

    data class ExportSnapshot(
        val baseExport: JournalExport,
        val rawPrescriptions: List<PrescriptionRecord>
    )

    suspend fun buildFullExport(
        toleranceCustomizations: List<ToleranceCustomizationExport>,
        pkCustomizations: List<PkCustomizationExport>,
        includePrescriptions: Boolean = false
    ): JournalExport {
        val snapshot = captureExportSnapshot(
            toleranceCustomizations = toleranceCustomizations,
            pkCustomizations = pkCustomizations,
            includePrescriptions = includePrescriptions
        )
        return attachPrescriptionPhotos(snapshot, includePrescriptions)
    }

    /**
     * 仅在数据库事务内快速捕获一致性快照（毫秒级），供外层在释放 syncMutex 后再执行磁盘解密与 Base64 编码。
     */
    suspend fun captureExportSnapshot(
        toleranceCustomizations: List<ToleranceCustomizationExport>,
        pkCustomizations: List<PkCustomizationExport>,
        includePrescriptions: Boolean = false
    ): ExportSnapshot {
        val (baseExport, rawPrescriptions) = appDatabase.withTransaction {
        val experiencesWithDetails =
            experienceRepository.getAllExperiencesWithIngestionsTimedNotesAndRatingsSorted()
        val experiencesSerializable = experiencesWithDetails.map { item ->
            val location = item.experience.location
            ExperienceSerializable(
                title = item.experience.title,
                text = item.experience.text,
                creationDate = item.experience.creationDate,
                sortDate = item.experience.sortDate,
                isFavorite = item.experience.isFavorite,
                ingestions = item.ingestions.map { ing ->
                    IngestionSerializable(
                        substanceName = ing.substanceName,
                        time = ing.time,
                        endTime = ing.endTime,
                        creationDate = ing.creationDate,
                        administrationRoute = ing.administrationRoute,
                        dose = ing.dose,
                        estimatedDoseStandardDeviation = ing.estimatedDoseStandardDeviation,
                        isDoseAnEstimate = ing.isDoseAnEstimate,
                        units = ing.units,
                        notes = ing.notes,
                        stomachFullness = ing.stomachFullness,
                        consumerName = ing.consumerName,
                        customUnitId = ing.customUnitId,
                        isConfirmed = ing.isConfirmed,
                        routineScheduleId = ing.routineScheduleId,
                        scheduledEpochMillis = ing.scheduledEpochMillis,
                        exportId = ing.id,
                        profileId = ing.profileId,
                        formulationId = ing.formulationId,
                        variantId = ing.variantId,
                        snapshotJson = ing.snapshotJson
                    )
                },
                location = location?.let {
                    LocationSerializable(
                        name = it.name,
                        latitude = it.latitude,
                        longitude = it.longitude
                    )
                },
                ratings = item.ratings.map { rating ->
                    RatingSerializable(
                        option = rating.option,
                        time = rating.time,
                        creationDate = rating.creationDate
                    )
                },
                timedNotes = item.timedNotes.map { note ->
                    TimedNoteSerializable(
                        creationDate = note.creationDate,
                        time = note.time,
                        note = note.note,
                        color = note.color,
                        isPartOfTimeline = note.isPartOfTimeline
                    )
                },
                isRoutineOnly = item.experience.isRoutineOnly
            )
        }

        val customUnitsSerializable = experienceRepository.getAllCustomUnitsSorted().map { unit ->
            CustomUnitSerializable(
                id = unit.id,
                substanceName = unit.substanceName,
                name = unit.name,
                creationDate = unit.creationDate,
                administrationRoute = unit.administrationRoute,
                dose = unit.dose,
                estimatedDoseStandardDeviation = unit.estimatedDoseStandardDeviation,
                isEstimate = unit.isEstimate,
                isArchived = unit.isArchived,
                unit = unit.unit,
                unitPlural = unit.unitPlural,
                originalUnit = unit.originalUnit,
                note = unit.note
            )
        }

        val schedulesSerializable = routineDao.getAllSchedulesSorted().map { s ->
            MedicationScheduleSerializable(
                id = s.id,
                substanceName = s.substanceName,
                administrationRoute = s.administrationRoute,
                customUnitId = s.customUnitId,
                consumerName = s.consumerName,
                isEnabled = s.isEnabled,
                notifyOnTrigger = s.notifyOnTrigger,
                recurrenceType = s.recurrenceType,
                daysOfWeekMask = s.daysOfWeekMask,
                intervalDays = s.intervalDays,
                intervalMinutes = s.intervalMinutes,
                cycleOnDays = s.cycleOnDays,
                cycleOffDays = s.cycleOffDays,
                timeSlots = s.decodedSlots(),
                anchorEpochMillis = s.anchorEpochMillis,
                startEpochDay = s.startEpochDay,
                endEpochDay = s.endEpochDay,
                maxOccurrences = s.maxOccurrences,
                customHalfLifeHours = s.customHalfLifeHours,
                note = s.note,
                createdAt = s.createdAt,
                updatedAt = s.updatedAt,
                profileId = s.profileId,
                formulationId = s.formulationId,
                variantId = s.variantId,
                timeAnchorMode = s.timeAnchorMode.name
            )
        }

        val occurrencesSerializable = routineDao.getAllOccurrencesSorted().map { occ ->
            RoutineOccurrenceSerializable(
                id = occ.id,
                scheduleId = occ.scheduleId,
                slotId = occ.slotId,
                scheduledEpochMillis = occ.scheduledEpochMillis,
                status = occ.status,
                ingestionId = occ.ingestionId,
                handledAt = occ.handledAt,
                memoryState = occ.memoryState.name,
                snoozeUntil = occ.snoozeUntil,
                alarmDeliveredAt = occ.alarmDeliveredAt,
                graceWindowEnd = occ.graceWindowEnd,
                reminderMuted = occ.reminderMuted,
                stateVersion = occ.stateVersion
            )
        }

        val userProfiles = userProfileDao.getAllProfiles().map { p ->
            UserProfileSerializable(
                id = p.id,
                displayName = p.displayName,
                avatarColor = p.avatarColor,
                isDefault = p.isDefault,
                isArchived = p.isArchived,
                createdAt = p.createdAt,
                metaJson = p.metaJson
            )
        }

        val batches = inventoryDao.getAllBatches().map { b ->
            InventoryBatchSerializable(
                id = b.id,
                uid = b.uid,
                profileId = b.profileId,
                groupKey = b.groupKey,
                formulationId = b.formulationId,
                variantId = b.variantId,
                legacyName = b.legacyName,
                originType = b.originType,
                snapshotJson = b.snapshotJson,
                codeType = b.codeType.name,
                traceCode = b.traceCode,
                lotNumber = b.lotNumber,
                expiryEpochDay = b.expiryEpochDay,
                expirySource = b.expirySource.name,
                traceSyncState = b.traceSyncState.name,
                initialQty = b.initialQty,
                currentQty = b.currentQty,
                qtyUnit = b.qtyUnit,
                strengthPerUnit = b.strengthPerUnit,
                strengthUnit = b.strengthUnit,
                pharmacyId = b.pharmacyId,
                pharmacyName = b.pharmacyName,
                isArchived = b.isArchived,
                createdAt = b.createdAt,
                updatedAt = b.updatedAt,
                metaJson = b.metaJson
            )
        }

        val txs = inventoryDao.getAllTransactions().map { t ->
            InventoryTransactionSerializable(
                id = t.id,
                uid = t.uid,
                profileId = t.profileId,
                batchId = t.batchId,
                ingestionId = t.ingestionId,
                txType = t.txType.name,
                deltaQty = t.deltaQty,
                balanceAfter = t.balanceAfter,
                reasonCode = t.reasonCode,
                note = t.note,
                createdAt = t.createdAt,
                metaJson = t.metaJson
            )
        }

        val policies = inventoryDao.getAllPolicies().map { p ->
            ReplenishmentPolicySerializable(
                id = p.id,
                uid = p.uid,
                profileId = p.profileId,
                targetScope = p.targetScope.name,
                targetKey = p.targetKey,
                baselineMode = p.baselineMode.name,
                targetQty = p.targetQty,
                lowPercent = p.lowPercent,
                lowDays = p.lowDays,
                lookbackDays = p.lookbackDays,
                lowAbsQty = p.lowAbsQty,
                expiryWarnDays = p.expiryWarnDays,
                notifyEnabled = p.notifyEnabled,
                mutedUntil = p.mutedUntil,
                updatedAt = p.updatedAt,
                metaJson = p.metaJson
            )
        }

        val transitions = memoryTransitionDao.getAllTransitions().map { m ->
            MemoryStateTransitionSerializable(
                id = m.id,
                uid = m.uid,
                profileId = m.profileId,
                scheduleId = m.scheduleId,
                occurrenceId = m.occurrenceId,
                ingestionId = m.ingestionId,
                inventoryTxId = m.inventoryTxId,
                fromState = m.fromState?.name,
                toState = m.toState.name,
                eventType = m.eventType,
                triggerSource = m.triggerSource.name,
                warningSnapshotJson = m.warningSnapshotJson,
                createdAt = m.createdAt,
                isArchived = m.isArchived,
                metaJson = m.metaJson
            )
        }

        val savedPharmacies = savedPharmacyDao.getAll().map { s ->
            SavedPharmacySerializable(
                id = s.id,
                uid = s.uid,
                pharmacyId = s.pharmacyId,
                cityCode = s.cityCode,
                name = s.name,
                address = s.address,
                lat = s.lat,
                lng = s.lng,
                coordCrs = s.coordCrs,
                isMedInsurance = s.isMedInsurance,
                note = s.note,
                lastPurchasedAt = s.lastPurchasedAt,
                createdAt = s.createdAt,
                metaJson = s.metaJson
            )
        }

        val rawPrescriptions = if (includePrescriptions) {
            prescriptionDao.getAllPrescriptions()
        } else {
            emptyList()
        }

        val partialExport = JournalExport(
            exportVersion = JournalExport.CURRENT_EXPORT_VERSION,
            minReaderVersion = JournalExport.CURRENT_EXPORT_VERSION,
            experiences = experiencesSerializable,
            substanceCompanions = experienceRepository.getAllSubstanceCompanions(),
            customSubstances = experienceRepository.getAllCustomSubstances(),
            customUnits = customUnitsSerializable,
            toleranceCustomizations = toleranceCustomizations,
            medicationSchedules = schedulesSerializable,
            routineOccurrences = occurrencesSerializable,
            pkCustomizations = pkCustomizations,
            userProfiles = userProfiles,
            inventoryBatches = batches,
            inventoryTransactions = txs,
            replenishmentPolicies = policies,
            memoryStateTransitions = transitions,
            savedPharmacies = savedPharmacies
        )
        partialExport to rawPrescriptions
    }
        return ExportSnapshot(baseExport = baseExport, rawPrescriptions = rawPrescriptions)
    }

    /**
     * 在锁外解密处方原图并编码为 Base64，避免导出 200 张大图时长时间占用 RoutineSchedulerManager.syncMutex。
     */
    suspend fun attachPrescriptionPhotos(
        snapshot: ExportSnapshot,
        includePrescriptions: Boolean
    ): JournalExport {
        val baseExport = snapshot.baseExport
        val rawPrescriptions = snapshot.rawPrescriptions
        if (!includePrescriptions || rawPrescriptions.isEmpty()) {
            return baseExport
        }

        val encoder = Base64.getEncoder()
        val exportedPrescriptions = rawPrescriptions.map { rx ->
            val fileNames = PrescriptionSnapshotCodec.decodeStringList(rx.photoFilesJson)
            val photosBase64 = fileNames.mapNotNull { fileName ->
                prescriptionPhotoVault.readDecryptedPhotoBytes(fileName)
                    ?.let { encoder.encodeToString(it) }
            }
            PrescriptionRecordSerializable(
                id = rx.id,
                uid = rx.uid,
                profileId = rx.profileId,
                title = rx.title,
                hospitalName = rx.hospitalName,
                prescriptionDateEpochDay = rx.prescriptionDateEpochDay,
                isFavorite = rx.isFavorite,
                itemsSnapshotJson = rx.itemsSnapshotJson,
                linkedBatchUidsJson = rx.linkedBatchUidsJson,
                contentFingerprint = rx.contentFingerprint,
                note = rx.note,
                createdAt = rx.createdAt,
                updatedAt = rx.updatedAt,
                photosBase64 = photosBase64
            )
        }
        return baseExport.copy(prescriptions = exportedPrescriptions)
    }

    suspend fun replaceEverythingV2(journalExport: JournalExport) {
        val oldPhotoFiles = prescriptionDao.getAllPrescriptions()
            .flatMap { PrescriptionSnapshotCodec.decodeStringList(it.photoFilesJson) }
            .distinct()

        // 预先将导入备份中的处方图片用新前缀写入加密仓库，确保事务失败时不损毁既有照片
        val decoder = Base64.getDecoder()
        val importBatchSuffix = UUID.randomUUID().toString().take(8)
        val newlyWrittenFiles = ArrayList<String>()
        val preparedPrescriptions = ArrayList<Pair<PrescriptionRecordSerializable, List<String>>>()
        val seenPrescriptionUids = HashSet<String>()
        var importedPhotoCount = 0
        var importedPhotoTotalBytes = 0L

        try {
            for (rx in journalExport.prescriptions) {
                val safeUid = rx.uid.takeIf { it.isNotBlank() && seenPrescriptionUids.add(it) }
                    ?: UUID.randomUUID().toString()
                val writtenForRx = ArrayList<String>()
                for ((idx, b64) in rx.photosBase64.withIndex()) {
                    if (b64.isBlank()) continue
                    if (importedPhotoCount >= MAX_IMPORT_PHOTO_COUNT) {
                        Log.w(TAG, "Skipping prescription photo at index=$idx for uid=$safeUid: reached max photo count ($MAX_IMPORT_PHOTO_COUNT)")
                        break
                    }
                    val trimmedB64 = b64.trim()
                    val estimatedDecodedBytes = (trimmedB64.length.toLong() * 3L) / 4L
                    if (estimatedDecodedBytes > MAX_SINGLE_PHOTO_BYTES) {
                        Log.w(TAG, "Skipping oversized prescription photo at index=$idx for uid=$safeUid: estimatedBytes=$estimatedDecodedBytes")
                        continue
                    }
                    if (importedPhotoTotalBytes + estimatedDecodedBytes > MAX_TOTAL_PHOTO_BYTES) {
                        Log.w(TAG, "Skipping prescription photo at index=$idx for uid=$safeUid: total photo import limit ($MAX_TOTAL_PHOTO_BYTES bytes) exceeded")
                        continue
                    }
                    val bytes = try {
                        decoder.decode(trimmedB64)
                    } catch (e: IllegalArgumentException) {
                        Log.w(TAG, "Skipping invalid Base64 prescription photo at index=$idx for uid=$safeUid: ${e.message}")
                        continue
                    }
                    if (bytes.isEmpty()) continue
                    if (bytes.size > MAX_SINGLE_PHOTO_BYTES) {
                        Log.w(TAG, "Skipping oversized decoded prescription photo at index=$idx for uid=$safeUid: size=${bytes.size}")
                        continue
                    }
                    if (importedPhotoTotalBytes + bytes.size > MAX_TOTAL_PHOTO_BYTES) {
                        Log.w(TAG, "Skipping prescription photo at index=$idx for uid=$safeUid: decoded total exceeds $MAX_TOTAL_PHOTO_BYTES bytes")
                        continue
                    }
                    val fileName = prescriptionPhotoVault.savePrecompressedBytes(
                        prescriptionUid = "${safeUid.take(36)}_$importBatchSuffix",
                        pageIndex = idx,
                        jpegBytes = bytes
                    )
                    writtenForRx += fileName
                    newlyWrittenFiles += fileName
                    importedPhotoCount++
                    importedPhotoTotalBytes += bytes.size
                }
                preparedPrescriptions += rx.copy(uid = safeUid) to writtenForRx
            }

            appDatabase.withTransaction {
            // 1. 按外键反向顺序清空 v2 个人业务表（严禁触碰物理隔离的 AnonymousContributionOutbox）
            clearV2PersonalTablesLocked()

            // 2. 还原旧表（Experience / Ingestion / CustomUnit / MedicationSchedule / RoutineOccurrence）并获取重映射表
            val idMap = experienceRepository.replaceEverythingWithMapping(journalExport)

            // 3. 还原 UserProfile（兼容旧版 v1 JSON 备份，始终确保 "self" 存在，收集有效 profileId 集合）
            val validProfileIds = LinkedHashSet<String>().apply {
                add(UserProfile.DEFAULT_ID)
            }
            journalExport.userProfiles
                .filter { it.id.isNotBlank() }
                .forEach { p ->
                    val normalizedId = p.id.trim()
                    validProfileIds.add(normalizedId)
                    userProfileDao.upsert(
                        UserProfile(
                            id = normalizedId,
                            displayName = p.displayName.ifBlank { normalizedId },
                            avatarColor = p.avatarColor,
                            isDefault = p.isDefault,
                            isArchived = p.isArchived,
                            createdAt = p.createdAt,
                            metaJson = p.metaJson
                        )
                    )
                }
            userProfileDao.insertIgnore(
                UserProfile(
                    id = UserProfile.DEFAULT_ID,
                    displayName = UnitAndProfileLocalization.DEFAULT_PROFILE_STORAGE_NAME,
                    isDefault = true
                )
            )

            // 预加载当前事务内有效的 ingestionId 集合，避免循环内 N+1 查询
            val validIngestionIds = routineDao.getAllIngestionIds().toSet()

            // 4. 还原 InventoryBatch 并建立 oldBatchId -> newBatchId 映射
            val batchIdMap = HashMap<Long, Long>()
            val seenBatchUids = HashSet<String>()
            for (b in journalExport.inventoryBatches) {
                val safeUid = b.uid.takeIf { it.isNotBlank() && seenBatchUids.add(it) }
                    ?: UUID.randomUUID().toString()
                val newId = inventoryDao.insertBatch(
                    InventoryBatch(
                        id = 0L,
                        uid = safeUid,
                        profileId = resolveValidProfileId(b.profileId, validProfileIds),
                        groupKey = b.groupKey.ifBlank { b.legacyName ?: "unknown" },
                        formulationId = b.formulationId,
                        variantId = b.variantId,
                        legacyName = b.legacyName,
                        originType = b.originType.ifBlank { "UNKNOWN" },
                        snapshotJson = b.snapshotJson,
                        codeType = parseEnumOrDefault(b.codeType, BatchCodeType.OCR_BOX),
                        traceCode = b.traceCode,
                        lotNumber = b.lotNumber,
                        expiryEpochDay = b.expiryEpochDay,
                        expirySource = parseEnumOrDefault(b.expirySource, ExpirySource.MANUAL),
                        traceSyncState = parseEnumOrDefault(b.traceSyncState, TraceSyncState.NOT_NEEDED),
                        initialQty = b.initialQty.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                        currentQty = b.currentQty.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                        qtyUnit = b.qtyUnit.ifBlank {
                            UnitAndProfileLocalization.localizeUnit(
                                "tablet",
                                isZh = SubstanceLocalizationHelper.isChinese()
                            )
                        },
                        strengthPerUnit = b.strengthPerUnit?.takeIf { it.isFinite() && it > 0.0 },
                        strengthUnit = b.strengthUnit,
                        pharmacyId = b.pharmacyId,
                        pharmacyName = b.pharmacyName,
                        isArchived = b.isArchived,
                        createdAt = b.createdAt,
                        updatedAt = b.updatedAt,
                        metaJson = b.metaJson
                    )
                )
                if (b.id > 0L) {
                    batchIdMap[b.id] = newId
                }
            }

            // 5. 还原 InventoryTransaction（重映射 batchId / ingestionId，未知枚举或孤儿 batchId 安全跳过）
            val txIdMap = HashMap<Long, Long>()
            val seenTxUids = HashSet<String>()
            for (t in journalExport.inventoryTransactions) {
                val mappedBatchId = batchIdMap[t.batchId] ?: continue
                val txType = runCatching { InventoryTxType.valueOf(t.txType.trim().uppercase(Locale.ROOT)) }.getOrNull()
                    ?: continue
                val safeUid = t.uid.takeIf { it.isNotBlank() && seenTxUids.add(it) }
                    ?: UUID.randomUUID().toString()
                val validIngestionId = resolveRemappedIngestionId(
                    oldIngestionId = t.ingestionId,
                    ingestionIdMap = idMap.ingestionIdMap,
                    validIngestionIds = validIngestionIds
                )
                val newTxId = inventoryDao.insertTransaction(
                    InventoryTransaction(
                        id = 0L,
                        uid = safeUid,
                        profileId = resolveValidProfileId(t.profileId, validProfileIds),
                        batchId = mappedBatchId,
                        ingestionId = validIngestionId,
                        txType = txType,
                        deltaQty = t.deltaQty.takeIf { it.isFinite() } ?: 0.0,
                        balanceAfter = t.balanceAfter.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                        reasonCode = t.reasonCode,
                        note = t.note,
                        createdAt = t.createdAt,
                        metaJson = t.metaJson
                    )
                )
                if (t.id > 0L) {
                    txIdMap[t.id] = newTxId
                }
            }

            // 6. 还原 InventoryReplenishmentPolicy
            val seenPolicyUids = HashSet<String>()
            for (p in journalExport.replenishmentPolicies) {
                if (p.targetKey.isBlank()) continue
                val safeUid = p.uid.takeIf { it.isNotBlank() && seenPolicyUids.add(it) }
                    ?: UUID.randomUUID().toString()
                inventoryDao.upsertPolicy(
                    InventoryReplenishmentPolicy(
                        id = 0L,
                        uid = safeUid,
                        profileId = resolveValidProfileId(p.profileId, validProfileIds),
                        targetScope = parseEnumOrDefault(p.targetScope, ReplenishScope.GROUP),
                        targetKey = p.targetKey,
                        baselineMode = parseEnumOrDefault(p.baselineMode, StockBaselineMode.ACTIVE_BATCHES_INITIAL),
                        targetQty = p.targetQty?.takeIf { it.isFinite() && it > 0.0 },
                        lowPercent = p.lowPercent.takeIf { it.isFinite() && it in 0.0..100.0 } ?: 20.0,
                        lowDays = p.lowDays.coerceAtLeast(0),
                        lookbackDays = p.lookbackDays.coerceIn(1, 365),
                        lowAbsQty = p.lowAbsQty?.takeIf { it.isFinite() && it >= 0.0 },
                        expiryWarnDays = p.expiryWarnDays.coerceAtLeast(0),
                        notifyEnabled = p.notifyEnabled,
                        mutedUntil = p.mutedUntil,
                        updatedAt = p.updatedAt,
                        metaJson = p.metaJson
                    )
                )
            }

            // 7. 还原 MemoryStateTransition（优先精确 ID 映射，其次结合 scheduleIdMap + (scheduledEpochMillis, slotId) 定位）
            val currentSchedules = routineDao.getAllSchedulesSorted()
            val validScheduleIds = currentSchedules.map { it.id }.toSet()
            val currentOccurrences = routineDao.getAllOccurrencesSorted()
            val validOccurrenceIds = currentOccurrences.map { it.id }.toSet()
            val currentOccurrencesById = currentOccurrences.associateBy { it.id }

            val oldOccKeyById = journalExport.routineOccurrences
                .filter { it.id > 0 }
                .associate { it.id to Triple(it.scheduleId, it.scheduledEpochMillis, it.slotId) }
            val currentOccByComposite = currentOccurrences.associateBy {
                Triple(it.scheduleId, it.scheduledEpochMillis, it.slotId)
            }

            val seenTransitionUids = HashSet<String>()
            for (m in journalExport.memoryStateTransitions) {
                val resolvedTarget = resolveTransitionTarget(
                    oldOccurrenceId = m.occurrenceId,
                    oldScheduleId = m.scheduleId,
                    occurrenceIdMap = idMap.occurrenceIdMap,
                    scheduleIdMap = idMap.scheduleIdMap,
                    oldOccKeyById = oldOccKeyById,
                    currentOccurrencesById = currentOccurrencesById,
                    currentOccByComposite = currentOccByComposite,
                    validScheduleIds = validScheduleIds,
                    validOccurrenceIds = validOccurrenceIds
                ) ?: continue
                val (targetScheduleId, targetOccId) = resolvedTarget

                val toState = runCatching { MedicationMemoryState.valueOf(m.toState.trim().uppercase(Locale.ROOT)) }.getOrNull()
                    ?: continue
                val fromState = m.fromState?.let {
                    runCatching { MedicationMemoryState.valueOf(it.trim().uppercase(Locale.ROOT)) }.getOrNull()
                }
                val trigger = parseEnumOrDefault(m.triggerSource, MemoryTriggerSource.USER)
                val safeUid = m.uid.takeIf { it.isNotBlank() && seenTransitionUids.add(it) }
                    ?: UUID.randomUUID().toString()
                val validIngestionId = resolveRemappedIngestionId(
                    oldIngestionId = m.ingestionId,
                    ingestionIdMap = idMap.ingestionIdMap,
                    validIngestionIds = validIngestionIds
                )
                val mappedTxId = m.inventoryTxId?.let { txIdMap[it] }
                memoryTransitionDao.insert(
                    MemoryStateTransition(
                        id = 0L,
                        uid = safeUid,
                        profileId = resolveValidProfileId(m.profileId, validProfileIds),
                        scheduleId = targetScheduleId,
                        occurrenceId = targetOccId,
                        ingestionId = validIngestionId,
                        inventoryTxId = mappedTxId,
                        fromState = fromState,
                        toState = toState,
                        eventType = m.eventType.ifBlank { "IMPORTED" },
                        triggerSource = trigger,
                        warningSnapshotJson = m.warningSnapshotJson,
                        createdAt = m.createdAt,
                        isArchived = m.isArchived,
                        metaJson = m.metaJson
                    )
                )
            }

            // 8. 还原 SavedPharmacy
            val seenPharmacyUids = HashSet<String>()
            for (s in journalExport.savedPharmacies) {
                if (s.pharmacyId.isBlank() || s.name.isBlank()) continue
                val safeUid = s.uid.takeIf { it.isNotBlank() && seenPharmacyUids.add(it) }
                    ?: UUID.randomUUID().toString()
                savedPharmacyDao.upsert(
                    SavedPharmacy(
                        id = 0L,
                        uid = safeUid,
                        pharmacyId = s.pharmacyId,
                        cityCode = s.cityCode.ifBlank { "cn-shanghai" },
                        name = s.name,
                        address = s.address,
                        lat = s.lat,
                        lng = s.lng,
                        coordCrs = s.coordCrs.ifBlank { "WGS84" },
                        isMedInsurance = s.isMedInsurance,
                        note = s.note,
                        lastPurchasedAt = s.lastPurchasedAt,
                        createdAt = s.createdAt,
                        metaJson = s.metaJson
                    )
                )
            }

            // 9. 还原 PrescriptionRecord
            for ((rx, photoFiles) in preparedPrescriptions) {
                prescriptionDao.insertPrescription(
                    PrescriptionRecord(
                        id = 0L,
                        uid = rx.uid,
                        profileId = resolveValidProfileId(rx.profileId, validProfileIds),
                        title = rx.title.ifBlank { "Prescription" },
                        hospitalName = rx.hospitalName,
                        prescriptionDateEpochDay = rx.prescriptionDateEpochDay,
                        isFavorite = rx.isFavorite,
                        photoFilesJson = PrescriptionSnapshotCodec.encodeStringList(photoFiles),
                        itemsSnapshotJson = rx.itemsSnapshotJson.ifBlank { "[]" },
                        linkedBatchUidsJson = rx.linkedBatchUidsJson.ifBlank { "[]" },
                        contentFingerprint = rx.contentFingerprint,
                        note = rx.note,
                        createdAt = rx.createdAt,
                        updatedAt = rx.updatedAt
                    )
                )
            }
        }
        } catch (e: Exception) {
            if (newlyWrittenFiles.isNotEmpty()) {
                withContext(NonCancellable) {
                    runCatching { prescriptionPhotoVault.deletePhotoFiles(newlyWrittenFiles) }
                }
            }
            throw e
        }

        val obsoleteFiles = oldPhotoFiles.filterNot { it in newlyWrittenFiles }
        if (obsoleteFiles.isNotEmpty()) {
            runCatching { prescriptionPhotoVault.deletePhotoFiles(obsoleteFiles) }
        }
    }

    suspend fun deleteAllPersonalTables() {
        appDatabase.withTransaction {
            clearV2PersonalTablesLocked()
            experienceRepository.deleteEverything()
            userProfileDao.insertIgnore(
                UserProfile(
                    id = UserProfile.DEFAULT_ID,
                    displayName = UnitAndProfileLocalization.DEFAULT_PROFILE_STORAGE_NAME,
                    isDefault = true
                )
            )
        }
        runCatching { prescriptionPhotoVault.clearAll() }
    }

    private suspend fun clearV2PersonalTablesLocked() {
        memoryTransitionDao.deleteAll()
        inventoryDao.deleteAllTransactions()
        inventoryDao.deleteAllBatches()
        inventoryDao.deleteAllPolicies()
        savedPharmacyDao.deleteAll()
        prescriptionDao.deleteAllPrescriptions()
        userProfileDao.deleteAll()
    }

    private fun resolveValidProfileId(raw: String, validProfileIds: Set<String>): String {
        val trimmed = raw.trim()
        return if (trimmed.isNotEmpty() && trimmed in validProfileIds) trimmed else UserProfile.DEFAULT_ID
    }

    private inline fun <reified T : Enum<T>> parseEnumOrDefault(raw: String?, defaultValue: T): T {
        if (raw.isNullOrBlank()) return defaultValue
        return runCatching { enumValueOf<T>(raw.trim().uppercase(Locale.ROOT)) }.getOrDefault(defaultValue)
    }

    companion object {
        private const val TAG = "JournalBackupCoord"
        internal const val MAX_IMPORT_PHOTO_COUNT = 200
        internal const val MAX_SINGLE_PHOTO_BYTES = 10 * 1024 * 1024
        internal const val MAX_TOTAL_PHOTO_BYTES = 64L * 1024L * 1024L

        internal fun resolveRemappedIngestionId(
            oldIngestionId: Int?,
            ingestionIdMap: Map<Int, Int>,
            validIngestionIds: Set<Int>
        ): Int? = oldIngestionId
            ?.let { ingestionIdMap[it] }
            ?.takeIf { it in validIngestionIds }

        internal fun resolveTransitionTarget(
            oldOccurrenceId: Int,
            oldScheduleId: Int,
            occurrenceIdMap: Map<Int, Int>,
            scheduleIdMap: Map<Int, Int>,
            oldOccKeyById: Map<Int, Triple<Int, Long, String>>,
            currentOccurrencesById: Map<Int, com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence>,
            currentOccByComposite: Map<Triple<Int, Long, String>, com.isaakhanimann.journal.data.room.experiences.entities.RoutineOccurrence>,
            validScheduleIds: Set<Int>,
            validOccurrenceIds: Set<Int>
        ): Pair<Int, Int>? {
            val mappedOccById = occurrenceIdMap[oldOccurrenceId]?.let { currentOccurrencesById[it] }
            val mappedScheduleId = scheduleIdMap[oldScheduleId]
            val resolvedOcc = mappedOccById ?: oldOccKeyById[oldOccurrenceId]?.let { key ->
                val resolvedOldScheduleId = scheduleIdMap[key.first] ?: mappedScheduleId
                if (resolvedOldScheduleId != null) {
                    currentOccByComposite[Triple(resolvedOldScheduleId, key.second, key.third)]
                } else {
                    null
                }
            } ?: return null
            val targetOccId = resolvedOcc.id.takeIf { it in validOccurrenceIds } ?: return null
            val targetScheduleId = resolvedOcc.scheduleId.takeIf { it in validScheduleIds } ?: return null
            return targetScheduleId to targetOccId
        }
    }
}
