package com.isaakhanimann.journal.di

import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.PackageCodeType
import com.isaakhanimann.journal.data.catalog.sqlite.SqliteClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.coordinator.DefaultMedicationActionCoordinator
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.datapack.DataPackEndpointProvider
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DefaultDataPackManager
import com.isaakhanimann.journal.data.datapack.RegionProfile
import com.isaakhanimann.journal.data.finder.DrugFinderRepository
import com.isaakhanimann.journal.data.finder.PharmacyDirectoryItem
import com.isaakhanimann.journal.data.finder.PharmacySearchFilter
import com.isaakhanimann.journal.data.inventory.DrugCodePreParser
import com.isaakhanimann.journal.data.inventory.ParsedDrugCode
import com.isaakhanimann.journal.data.inventory.ResolvedDrugCodeResult
import com.isaakhanimann.journal.data.inventory.TraceCodeResolver
import com.isaakhanimann.journal.data.memory.MedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.MedicationReminderController
import com.isaakhanimann.journal.data.memory.ReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationReminderController
import com.isaakhanimann.journal.data.memory.impl.DefaultReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.ocr.NcnnOfflineOcrEngine
import com.isaakhanimann.journal.data.ocr.OfflineOcrEngine
import com.isaakhanimann.journal.data.room.DatabaseOpenState
import com.isaakhanimann.journal.data.room.DatabaseOpenStateHolder
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import javax.inject.Singleton

/**
 * S2-MVP（S1-A/B/C 最小化验证）核心契约绑定模块：
 * - DataPackManager、ClinicalDrugCatalogReader、NcnnOfflineOcrEngine、
 *   MedicationActionCoordinator 与记忆/补药/静音三引擎均已切换为真实实现；
 * - DrugFinderRepository 按要求保留零副作用 Stub（本阶段不做找药单元）。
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
        impl: DefaultDataPackManager
    ): DataPackManager = impl

    @Singleton
    @Provides
    fun provideClinicalDrugCatalogReader(
        dataPackManager: DefaultDataPackManager
    ): ClinicalDrugCatalogReader =
        SqliteClinicalDrugCatalogReader.forLayeredPacks(
            dbFilesProvider = { dataPackManager.getActivePharmaPackFilesSync() }
        )

    @Singleton
    @Provides
    fun provideOfflineOcrEngine(
        impl: NcnnOfflineOcrEngine
    ): OfflineOcrEngine = impl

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
                BatchCodeType.NDC -> PackageCodeType.NDC
                BatchCodeType.JAN -> PackageCodeType.JAN
                BatchCodeType.OCR_BOX,
                BatchCodeType.OCR_PRESCRIPTION,
                BatchCodeType.MANUAL -> null
            }
            val directMapping = if (mappingType != null && !key.isNullOrBlank()) {
                catalogReader.resolvePackageCode(mappingType, key)
            } else {
                null
            }
            val mapping = directMapping ?: if (
                parsed.codeType == BatchCodeType.EAN_13 && !parsed.gtin.isNullOrBlank()
            ) {
                catalogReader.resolvePackageCode(PackageCodeType.GS1_GTIN, parsed.gtin)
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
    fun provideMedicationActionCoordinator(
        impl: DefaultMedicationActionCoordinator
    ): MedicationActionCoordinator = impl

    @Singleton
    @Provides
    fun provideMedicationMemoryEngine(
        impl: DefaultMedicationMemoryEngine
    ): MedicationMemoryEngine = impl

    @Singleton
    @Provides
    fun provideMedicationReminderController(
        impl: DefaultMedicationReminderController
    ): MedicationReminderController = impl

    @Singleton
    @Provides
    fun provideReplenishmentMemoryEngine(
        impl: DefaultReplenishmentMemoryEngine
    ): ReplenishmentMemoryEngine = impl
}
