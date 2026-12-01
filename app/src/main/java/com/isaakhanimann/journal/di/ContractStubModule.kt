package com.isaakhanimann.journal.di

import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.PackageCodeType
import com.isaakhanimann.journal.data.catalog.sqlite.SqliteClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.coordinator.AdjustBatchRequest
import com.isaakhanimann.journal.data.coordinator.ConfirmDoseRequest
import com.isaakhanimann.journal.data.coordinator.CoordinatorActionResult
import com.isaakhanimann.journal.data.coordinator.DiscardBatchRequest
import com.isaakhanimann.journal.data.coordinator.InboundBatchRequest
import com.isaakhanimann.journal.data.coordinator.LateTakeDoseRequest
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.coordinator.RevertDoseRequest
import com.isaakhanimann.journal.data.datapack.DataPackEndpointProvider
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DataPackSyncResult
import com.isaakhanimann.journal.data.datapack.DataPackType
import com.isaakhanimann.journal.data.datapack.InstalledDataPackState
import com.isaakhanimann.journal.data.datapack.RegionProfile
import com.isaakhanimann.journal.data.finder.DrugFinderRepository
import com.isaakhanimann.journal.data.finder.PharmacyDirectoryItem
import com.isaakhanimann.journal.data.finder.PharmacySearchFilter
import com.isaakhanimann.journal.data.inventory.DrugCodePreParser
import com.isaakhanimann.journal.data.inventory.ParsedDrugCode
import com.isaakhanimann.journal.data.inventory.ResolvedDrugCodeResult
import com.isaakhanimann.journal.data.inventory.TraceCodeResolver
import com.isaakhanimann.journal.data.memory.MedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem
import com.isaakhanimann.journal.data.memory.MedicationMemoryTransitionDecision
import com.isaakhanimann.journal.data.memory.MedicationReminderController
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertDto
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.data.memory.ReplenishmentEvaluationInput
import com.isaakhanimann.journal.data.memory.ReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.memory.isValidMedicationMemoryTransition
import com.isaakhanimann.journal.data.ocr.DrugBoxTextBlock
import com.isaakhanimann.journal.data.ocr.OfflineOcrEngine
import com.isaakhanimann.journal.data.ocr.OfflineOcrFrameInput
import com.isaakhanimann.journal.data.room.DatabaseOpenState
import com.isaakhanimann.journal.data.room.DatabaseOpenStateHolder
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.MedicationMemoryState
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import java.io.File
import java.time.Instant
import javax.inject.Singleton

/**
 * Stage 0 契约接口绑定与零副作用 Stub 模块。
 * - 只读药理库直接绑定真实多库叠读实现 [SqliteClinicalDrugCatalogReader]；
 * - 其余 Stage 1/2 契约在此提供安全默认绑定，Stage 1 各分支严禁重复提供同接口的 Hilt @Provides/@Binds，
 *   待 Stage 2 统一替换为真实协调器与热更实现。
 */
@Module
@InstallIn(SingletonComponent::class)
object ContractStubModule {

    @Singleton
    @Provides
    fun provideDatabaseOpenStateHolder(): DatabaseOpenStateHolder = object : DatabaseOpenStateHolder {
        private val _state = MutableStateFlow<DatabaseOpenState>(DatabaseOpenState.Healthy)
        override val state: StateFlow<DatabaseOpenState> = _state.asStateFlow()

        override fun reportHealthy() {
            _state.value = DatabaseOpenState.Healthy
        }

        override fun reportFailed(reason: String, bakFilePath: String?) {
            _state.value = DatabaseOpenState.Failed(reason = reason, bakFilePath = bakFilePath)
        }
    }

    @Singleton
    @Provides
    fun provideDataPackEndpointProvider(): DataPackEndpointProvider = object : DataPackEndpointProvider {
        override fun getManifestUrl(regionProfile: RegionProfile): String = ""
    }

    @Singleton
    @Provides
    fun provideDataPackManager(
        userPreferences: UserPreferences
    ): DataPackManager = object : DataPackManager {
        override val isPureOfflineEnabledFlow: Flow<Boolean> = userPreferences.isPureOfflineModeEnabledFlow
        override val regionProfileFlow: Flow<RegionProfile> = userPreferences.regionProfileFlow
        override val installedPacksFlow: Flow<List<InstalledDataPackState>> = flowOf(emptyList())

        override suspend fun setPureOfflineEnabled(enabled: Boolean) {
            userPreferences.savePureOfflineModeEnabled(enabled)
        }

        override suspend fun setRegionProfile(profile: RegionProfile) {
            userPreferences.saveRegionProfile(profile)
        }

        override suspend fun refreshManifest(): DataPackSyncResult {
            return if (userPreferences.isPureOfflineModeEnabledFlow.first()) {
                DataPackSyncResult.BlockedPureOffline
            } else {
                DataPackSyncResult.Success(emptyList())
            }
        }

        override suspend fun installOrUpdatePack(packId: String): DataPackSyncResult {
            return if (userPreferences.isPureOfflineModeEnabledFlow.first()) {
                DataPackSyncResult.BlockedPureOffline
            } else {
                DataPackSyncResult.Failed("Stage 0 Stub")
            }
        }

        override suspend fun importLocalPackFile(
            filePath: String,
            packTypeHint: DataPackType?
        ): DataPackSyncResult = DataPackSyncResult.Failed("Stage 0 Stub")

        override suspend fun removePack(packId: String): Boolean = false
        override suspend fun getActivePackFilePath(packId: String): String? = null
        override suspend fun getActivePharmaPackPaths(): List<String> = emptyList()
    }

    @Singleton
    @Provides
    fun provideClinicalDrugCatalogReader(): ClinicalDrugCatalogReader =
        SqliteClinicalDrugCatalogReader.forLayeredPacks(
            dbFilesProvider = { emptyList<File>() }
        )

    @Singleton
    @Provides
    fun provideOfflineOcrEngine(): OfflineOcrEngine = object : OfflineOcrEngine {
        override suspend fun isModelReady(): Boolean = false
        override suspend fun recognizeTextBlocks(frame: OfflineOcrFrameInput): List<DrugBoxTextBlock> = emptyList()
    }

    @Singleton
    @Provides
    fun provideTraceCodeResolver(
        catalogReader: ClinicalDrugCatalogReader
    ): TraceCodeResolver = object : TraceCodeResolver {
        override fun parseRawCode(rawCode: String): ParsedDrugCode = DrugCodePreParser.parse(rawCode)

        override suspend fun resolve(rawCode: String): ResolvedDrugCodeResult {
            val parsed = parseRawCode(rawCode)
            val key = parsed.lookupKey
            val mappingType = when (parsed.codeType) {
                BatchCodeType.CN_TRACE_20 -> PackageCodeType.CN_7_PREFIX
                BatchCodeType.EAN_13 -> PackageCodeType.EAN_13
                BatchCodeType.GS1_DM -> PackageCodeType.GS1_GTIN
                else -> null
            }
            val mapping = if (mappingType != null && !key.isNullOrBlank()) {
                catalogReader.resolvePackageCode(mappingType, key)
            } else {
                null
            }
            val variant = mapping?.let { catalogReader.getVariantById(it.variantId) }
            val formulation = variant?.let { catalogReader.getFormulationDetail(it.formulationId)?.formulation }
            return ResolvedDrugCodeResult(
                parsedCode = parsed,
                matchedFormulation = formulation,
                matchedVariant = variant,
                needsRemoteExpirySync = parsed.codeType == BatchCodeType.CN_TRACE_20 && parsed.expiryEpochDay == null
            )
        }
    }

    @Singleton
    @Provides
    fun provideDrugFinderRepository(): DrugFinderRepository = object : DrugFinderRepository {
        override suspend fun searchPharmacies(filter: PharmacySearchFilter): List<PharmacyDirectoryItem> = emptyList()
        override suspend fun listAvailableCities(): List<String> = listOf("cn-shanghai")
        override fun observeSavedPharmacyIds(): Flow<Set<String>> = flowOf(emptySet())
        override suspend fun toggleSavedPharmacy(item: PharmacyDirectoryItem): Boolean = false
    }

    @Singleton
    @Provides
    fun provideMedicationActionCoordinator(): MedicationActionCoordinator = object : MedicationActionCoordinator {
        override suspend fun inboundBatch(request: InboundBatchRequest): CoordinatorActionResult =
            CoordinatorActionResult.Rejected("Stage 0 Stub")

        override suspend fun confirmDoseOnTime(request: ConfirmDoseRequest): CoordinatorActionResult =
            CoordinatorActionResult.Rejected("Stage 0 Stub")

        override suspend fun confirmLateTakeDose(request: LateTakeDoseRequest): CoordinatorActionResult =
            CoordinatorActionResult.Rejected("Stage 0 Stub")

        override suspend fun revertConfirmedDose(request: RevertDoseRequest): CoordinatorActionResult =
            CoordinatorActionResult.Rejected("Stage 0 Stub")

        override suspend fun adjustBatchQuantity(request: AdjustBatchRequest): CoordinatorActionResult =
            CoordinatorActionResult.Rejected("Stage 0 Stub")

        override suspend fun discardExpiredBatch(request: DiscardBatchRequest): CoordinatorActionResult =
            CoordinatorActionResult.Rejected("Stage 0 Stub")
    }

    @Singleton
    @Provides
    fun provideMedicationMemoryEngine(): MedicationMemoryEngine = object : MedicationMemoryEngine {
        override fun evaluateTransition(
            fromState: MedicationMemoryState,
            targetState: MedicationMemoryState,
            scheduledEpochMillis: Long,
            nextScheduledEpochMillis: Long?,
            minIntervalHoursRef: Double?,
            actionTime: Instant
        ): MedicationMemoryTransitionDecision {
            val allowed = isValidMedicationMemoryTransition(fromState, targetState)
            return MedicationMemoryTransitionDecision(
                allowed = allowed,
                fromState = fromState,
                targetState = targetState,
                rejectionReason = if (allowed) null else "Illegal transition: $fromState -> $targetState"
            )
        }

        override fun evaluateTimeWindowState(
            currentState: MedicationMemoryState,
            scheduledEpochMillis: Long,
            nextScheduledEpochMillis: Long?,
            now: Instant
        ): MedicationMemoryState = currentState

        override fun observePendingMemoryItems(profileId: String): Flow<List<MedicationMemoryPendingItem>> =
            flowOf(emptyList())
    }

    @Singleton
    @Provides
    fun provideMedicationReminderController(
        userPreferences: UserPreferences
    ): MedicationReminderController = object : MedicationReminderController {
        override val isDiscreetNotificationEnabledFlow: Flow<Boolean> =
            userPreferences.isDiscreetNotificationsEnabledFlow

        override suspend fun setDiscreetNotificationEnabled(enabled: Boolean) {
            userPreferences.saveDiscreetNotificationsEnabled(enabled)
        }

        override suspend fun muteOccurrence(occurrenceId: Int, muted: Boolean) = Unit
        override suspend fun muteScheduleUntil(scheduleId: Int, mutedUntilEpochMillis: Long?) = Unit
        override suspend fun muteProfileGloballyUntil(profileId: String, mutedUntilEpochMillis: Long?) = Unit
        override suspend fun isReminderMuted(
            occurrenceId: Int,
            scheduleId: Int,
            profileId: String,
            nowEpochMillis: Long
        ): Boolean = false
    }

    @Singleton
    @Provides
    fun provideReplenishmentMemoryEngine(): ReplenishmentMemoryEngine = object : ReplenishmentMemoryEngine {
        override fun evaluateSingle(
            input: ReplenishmentEvaluationInput,
            now: Instant
        ): ReplenishmentAlertDto {
            val baseline = input.userTargetStockQty ?: input.activeBatchesInitialQty
            val ratio = if (baseline > 0.0) (input.currentRemainingQty / baseline).coerceAtLeast(0.0) else 1.0
            return ReplenishmentAlertDto(
                profileId = input.profileId,
                targetKey = input.targetKey,
                displayName = input.displayName,
                formulationId = input.formulationId,
                unit = input.unit,
                remainingQty = input.currentRemainingQty,
                baselineQty = baseline,
                remainingRatio = ratio,
                alertLevel = ReplenishmentAlertLevel.OK,
                isSnoozed = false
            )
        }

        override fun observeActiveAlerts(profileId: String): Flow<List<ReplenishmentAlertDto>> =
            flowOf(emptyList())
    }
}
