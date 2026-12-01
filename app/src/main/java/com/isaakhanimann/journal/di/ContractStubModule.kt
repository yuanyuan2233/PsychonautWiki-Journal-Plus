package com.isaakhanimann.journal.di

import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalDrugConceptDto
import com.isaakhanimann.journal.data.catalog.ClinicalDrugDetailDto
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.ManufacturedProductVariantDto
import com.isaakhanimann.journal.data.catalog.PackageCodeMappingDto
import com.isaakhanimann.journal.data.catalog.PackageCodeType
import com.isaakhanimann.journal.data.catalog.PsychoactiveProfileDto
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
import com.isaakhanimann.journal.data.datapack.InstalledDataPackState
import com.isaakhanimann.journal.data.inventory.DrugCodeType
import com.isaakhanimann.journal.data.inventory.ParsedDrugCode
import com.isaakhanimann.journal.data.inventory.ResolvedDrugCodeResult
import com.isaakhanimann.journal.data.inventory.TraceCodeResolver
import com.isaakhanimann.journal.data.map.CloudMapStyleConfig
import com.isaakhanimann.journal.data.map.CloudMapStyleProvider
import com.isaakhanimann.journal.data.map.DrugMapRepository
import com.isaakhanimann.journal.data.map.MapCameraBounds
import com.isaakhanimann.journal.data.map.PharmacyCatalogHintDto
import com.isaakhanimann.journal.data.map.PharmacyPoiDto
import com.isaakhanimann.journal.data.map.PharmacyQueryFilter
import com.isaakhanimann.journal.data.memory.MedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem
import com.isaakhanimann.journal.data.memory.MedicationMemoryState
import com.isaakhanimann.journal.data.memory.MedicationMemoryTransitionDecision
import com.isaakhanimann.journal.data.memory.MedicationReminderController
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertDto
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.data.memory.ReplenishmentEvaluationInput
import com.isaakhanimann.journal.data.memory.ReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.memory.isValidMedicationMemoryTransition
import com.isaakhanimann.journal.data.room.DatabaseOpenState
import com.isaakhanimann.journal.data.room.DatabaseOpenStateHolder
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import java.time.Instant
import javax.inject.Singleton

/**
 * Stage 0 契约接口零副作用内存 Stub 模块。
 * 确保在 Stage 1 各分支接入真实实现之前，Hilt 依赖图完整可编译、应用可启动且 5 个 Tab 与二级路由无崩溃。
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
    fun provideClinicalDrugCatalogReader(): ClinicalDrugCatalogReader = object : ClinicalDrugCatalogReader {
        override suspend fun isReady(): Boolean = false
        override suspend fun searchConcepts(query: String, limit: Int): List<ClinicalDrugConceptDto> = emptyList()
        override suspend fun getConceptDetail(conceptId: String): ClinicalDrugDetailDto? = null
        override suspend fun getVariantById(variantId: String): ManufacturedProductVariantDto? = null
        override suspend fun findVariantsByConceptId(conceptId: String): List<ManufacturedProductVariantDto> = emptyList()
        override suspend fun resolvePackageCode(codeType: PackageCodeType, codePrefixOrGtin: String): PackageCodeMappingDto? = null
        override suspend fun resolveLegacySubstanceName(substanceName: String): ClinicalDrugConceptDto? = null
        override suspend fun findInteractionsBetweenMoieties(moietyIds: Set<String>): List<DrugInteractionRuleDto> = emptyList()
        override suspend fun getPsychoactiveProfile(moietyId: String): PsychoactiveProfileDto? = null
    }

    @Singleton
    @Provides
    fun provideDataPackEndpointProvider(): DataPackEndpointProvider = object : DataPackEndpointProvider {
        override fun getManifestUrl(): String = ""
        override fun resolveArtifactUrl(rawUrl: String): String = rawUrl
        override fun getTrustedPublicKeyBase64(keyId: String): String? = null
    }

    @Singleton
    @Provides
    fun provideDataPackManager(): DataPackManager = object : DataPackManager {
        private val pureOffline = MutableStateFlow(true)
        override val isPureOfflineEnabledFlow: Flow<Boolean> = pureOffline.asStateFlow()
        override val installedPacksFlow: Flow<List<InstalledDataPackState>> = flowOf(emptyList())

        override suspend fun setPureOfflineEnabled(enabled: Boolean) {
            pureOffline.value = enabled
        }

        override suspend fun refreshManifest(): DataPackSyncResult = DataPackSyncResult.SkippedPureOffline
        override suspend fun installOrUpdatePack(packId: String): DataPackSyncResult = DataPackSyncResult.SkippedPureOffline
        override suspend fun removePack(packId: String): Boolean = false
        override suspend fun getActivePackFilePath(packId: String): String? = null
    }

    @Singleton
    @Provides
    fun provideCloudMapStyleProvider(): CloudMapStyleProvider = object : CloudMapStyleProvider {
        override suspend fun getStyleConfig(isDarkTheme: Boolean): CloudMapStyleConfig {
            return CloudMapStyleConfig(styleId = if (isDarkTheme) "stub-dark" else "stub-light")
        }
    }

    @Singleton
    @Provides
    fun provideDrugMapRepository(): DrugMapRepository = object : DrugMapRepository {
        override val availableRegionsFlow: Flow<List<String>> = flowOf(emptyList())
        override suspend fun queryPharmacies(filter: PharmacyQueryFilter): List<PharmacyPoiDto> = emptyList()
        override suspend fun getPharmacyById(pharmacyId: String): PharmacyPoiDto? = null
        override suspend fun getCatalogHintsForPharmacy(pharmacyId: String): List<PharmacyCatalogHintDto> = emptyList()
        override suspend fun getRegionDefaultBounds(regionCode: String): MapCameraBounds? = null
    }

    @Singleton
    @Provides
    fun provideTraceCodeResolver(): TraceCodeResolver = object : TraceCodeResolver {
        override fun parseRawCode(rawCode: String): ParsedDrugCode =
            ParsedDrugCode(codeType = DrugCodeType.MANUAL, rawCode = rawCode)

        override suspend fun resolve(rawCode: String): ResolvedDrugCodeResult =
            ResolvedDrugCodeResult(parsedCode = parseRawCode(rawCode))
    }

    @Singleton
    @Provides
    fun provideMedicationActionCoordinator(): MedicationActionCoordinator = object : MedicationActionCoordinator {
        override suspend fun confirmDoseOnTime(request: ConfirmDoseRequest): CoordinatorActionResult =
            CoordinatorActionResult.Rejected("Stage 0 Stub")

        override suspend fun confirmLateDose(request: LateTakeDoseRequest): CoordinatorActionResult =
            CoordinatorActionResult.Rejected("Stage 0 Stub")

        override suspend fun revertConfirmedDose(request: RevertDoseRequest): CoordinatorActionResult =
            CoordinatorActionResult.Rejected("Stage 0 Stub")

        override suspend fun inboundBatch(request: InboundBatchRequest): CoordinatorActionResult =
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
    fun provideMedicationReminderController(): MedicationReminderController = object : MedicationReminderController {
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
            val baseline = input.userTargetStockQuantity ?: input.activeBatchesInitialQuantity
            val ratio = if (baseline > 0.0) (input.currentRemainingQuantity / baseline).coerceAtLeast(0.0) else 1.0
            return ReplenishmentAlertDto(
                profileId = input.profileId,
                targetKey = input.targetKey,
                substanceName = input.substanceName,
                conceptId = input.conceptId,
                unit = input.unit,
                remainingQuantity = input.currentRemainingQuantity,
                baselineQuantity = baseline,
                remainingRatio = ratio,
                alertLevel = ReplenishmentAlertLevel.OK,
                isSnoozed = false
            )
        }

        override fun observeActiveAlerts(profileId: String): Flow<List<ReplenishmentAlertDto>> =
            flowOf(emptyList())
    }
}
