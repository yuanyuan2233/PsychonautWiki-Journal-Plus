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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Singleton

/**
 * 药理与药箱核心引擎依赖注入模块：
 * 绑定只读药理目录、本地离线数据包管理器、离线 OCR、追溯码解析、
 * 跨模块原子协调器以及服药记忆/补药/提醒引擎的正式实现。
 */
@Module
@InstallIn(SingletonComponent::class)
object PharmaCoreModule {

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
            val mapping = directMapping ?: when {
                parsed.codeType == BatchCodeType.EAN_13 && !parsed.gtin.isNullOrBlank() -> {
                    catalogReader.resolvePackageCode(PackageCodeType.GS1_GTIN, parsed.gtin)
                }
                parsed.codeType == BatchCodeType.GS1_DM &&
                    !parsed.gtin.isNullOrBlank() &&
                    parsed.gtin.length == 14 &&
                    parsed.gtin.startsWith('0') -> {
                    catalogReader.resolvePackageCode(PackageCodeType.EAN_13, parsed.gtin.substring(1))
                }
                else -> null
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
