/*
 * Copyright (c) 2022. Isaak Hanimann.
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

package com.isaakhanimann.journal.data.substances.repositories

import android.content.Context
import android.os.Looper
import android.util.Log
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DataPackType
import com.isaakhanimann.journal.data.datapack.InstalledDataPackState
import com.isaakhanimann.journal.data.i18n.UnitAndProfileLocalization
import com.isaakhanimann.journal.data.substances.classes.Category
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.SubstanceFile
import com.isaakhanimann.journal.data.substances.classes.SubstanceWithCategories
import com.isaakhanimann.journal.data.substances.parse.SubstanceParserInterface
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SubstanceRepository private constructor(
    private val assetTextProvider: (String) -> String,
    substanceParser: SubstanceParserInterface,
    private val clinicalCatalogReader: ClinicalDrugCatalogReader,
    private val dataPackManager: DataPackManager,
    ioDispatcher: CoroutineDispatcher,
) : SubstanceRepositoryInterface {

    @Inject
    constructor(
        @ApplicationContext appContext: Context,
        substanceParser: SubstanceParserInterface,
        clinicalCatalogReader: ClinicalDrugCatalogReader,
        dataPackManager: DataPackManager,
    ) : this(
        assetTextProvider = { fileName ->
            appContext.assets.open(fileName).bufferedReader().use { it.readText() }
        },
        substanceParser = substanceParser,
        clinicalCatalogReader = clinicalCatalogReader,
        dataPackManager = dataPackManager,
        ioDispatcher = Dispatchers.IO,
    )

    private data class LocalizedSubstanceFiles(
        val zhFile: SubstanceFile,
        val enFile: SubstanceFile,
    )

    private val loadScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val baseLoadDeferred = CompletableDeferred<LocalizedSubstanceFiles>()
    private val initialLoadDeferred = CompletableDeferred<LocalizedSubstanceFiles>()
    private val refreshMutex = Mutex()

    @Volatile
    private var baseSubstanceFiles: LocalizedSubstanceFiles? = null

    @Volatile
    private var cachedSubstanceFiles: LocalizedSubstanceFiles? = null

    // 仅在 refreshMutex 锁内读写，用于精确去重冷启动与热刷新签名
    private var lastMergedPackSignature: List<Triple<String, Int?, Long?>>? = null

    private val _catalogRevisionFlow = MutableStateFlow(0L)
    val catalogRevisionFlow: StateFlow<Long> = _catalogRevisionFlow.asStateFlow()

    init {
        loadScope.launch {
            try {
                val zhContent = assetTextProvider("Substances.json")
                val zhParsed = substanceParser.parseSubstanceFile(string = zhContent)
                val enParsed = runCatching {
                    val enOriginalContent = assetTextProvider("Substances.original.json")
                    val enOriginal = substanceParser.parseSubstanceFile(string = enOriginalContent)
                    mergeEnglishOverlay(baseFile = zhParsed, englishOriginal = enOriginal)
                }.getOrElse { e ->
                    if (e is CancellationException) throw e
                    logError("Failed to load Substances.original.json English overlay", e)
                    zhParsed
                }
                val baseFiles = LocalizedSubstanceFiles(zhFile = zhParsed, enFile = enParsed)
                baseSubstanceFiles = baseFiles
                // 基础 JSON 资产解析完毕后立即发布可读快照并唤醒基础加载句柄，避免同步读取方串行等待 SQLite 临床目录全量合库
                cachedSubstanceFiles = baseFiles
                baseLoadDeferred.complete(baseFiles)

                refreshMutex.withLock {
                    val signatureBefore = readCurrentPharmaPackSignature()
                    val mergedFiles = tryMergeWithClinicalCatalog(baseFiles)
                    val signatureAfter = readCurrentPharmaPackSignature()
                    val initialFiles = mergedFiles ?: baseFiles
                    if (mergedFiles != null) {
                        lastMergedPackSignature = when {
                            signatureBefore == signatureAfter -> signatureAfter
                            // 冷启动首次读取触发了内置核心包释放且已成功融合临床目录，记录释放后签名避免重复合库
                            signatureBefore.isEmpty() && signatureAfter.isNotEmpty() && mergedFiles !== baseFiles -> signatureAfter
                            // 若读取期间发生了并发包切换，则不前进至 signatureAfter，交由观察者立即补齐最新包
                            signatureBefore.isNotEmpty() -> signatureBefore
                            else -> null
                        }
                    }
                    cachedSubstanceFiles = initialFiles
                    initialLoadDeferred.complete(initialFiles)
                    _catalogRevisionFlow.update { it + 1L }
                }

                observeInstalledPharmaPacks()
            } catch (e: CancellationException) {
                baseLoadDeferred.cancel(e)
                initialLoadDeferred.cancel(e)
                throw e
            } catch (e: Exception) {
                logError("Failed to load Substances.json from assets", e)
                val empty = SubstanceFile(
                    categories = emptyList(),
                    substances = emptyList()
                )
                val emptyFiles = LocalizedSubstanceFiles(zhFile = empty, enFile = empty)
                baseSubstanceFiles = emptyFiles
                cachedSubstanceFiles = emptyFiles
                baseLoadDeferred.complete(emptyFiles)
                initialLoadDeferred.complete(emptyFiles)
            }
        }
    }

    private suspend fun tryMergeWithClinicalCatalog(
        baseFiles: LocalizedSubstanceFiles
    ): LocalizedSubstanceFiles? {
        val snapshot = try {
            clinicalCatalogReader.loadCatalogSnapshot()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("Failed to load clinical catalog snapshot for main encyclopedia", e)
            return null
        }
        if (snapshot.moieties.isEmpty() && snapshot.formulations.isEmpty()) {
            return baseFiles
        }
        return LocalizedSubstanceFiles(
            zhFile = ClinicalCatalogSubstanceAdapter.merge(baseFiles.zhFile, snapshot, isZh = true),
            enFile = ClinicalCatalogSubstanceAdapter.merge(baseFiles.enFile, snapshot, isZh = false),
        )
    }

    private fun extractPharmaPackSignature(
        packs: List<InstalledDataPackState>
    ): List<Triple<String, Int?, Long?>> {
        return packs.filter {
            it.packType == DataPackType.CORE_PHARMA ||
                it.packType == DataPackType.PHARMA_EXTENSION ||
                it.packType == DataPackType.PHARMA_OVERLAY
        }.map { Triple(it.packId, it.installedVersion, it.lastUpdatedEpochMillis) }
            .sortedBy { it.first }
    }

    private suspend fun readCurrentPharmaPackSignature(): List<Triple<String, Int?, Long?>> {
        val flow = dataPackManager.installedPacksFlow
        val packs = if (flow is StateFlow<List<InstalledDataPackState>>) {
            flow.value
        } else {
            flow.first()
        }
        return extractPharmaPackSignature(packs)
    }

    private fun observeInstalledPharmaPacks() {
        loadScope.launch {
            dataPackManager.installedPacksFlow
                .map(::extractPharmaPackSignature)
                .distinctUntilChanged()
                .conflate()
                .collect { signature ->
                    refreshMutex.withLock {
                        if (signature == lastMergedPackSignature) return@withLock
                        val base = baseSubstanceFiles ?: return@withLock
                        val refreshed = tryMergeWithClinicalCatalog(base)
                        if (refreshed != null) {
                            cachedSubstanceFiles = refreshed
                            lastMergedPackSignature = signature
                            _catalogRevisionFlow.update { it + 1L }
                        }
                    }
                }
        }
    }

    internal fun closeForTest() {
        loadScope.cancel()
    }

    companion object {
        private const val TAG = "SubstanceRepository"
        private val CJK_REGEX = Regex("[\u4E00-\u9FFF]")

        internal fun createForTest(
            assetTextProvider: (String) -> String,
            substanceParser: SubstanceParserInterface,
            clinicalCatalogReader: ClinicalDrugCatalogReader,
            dataPackManager: DataPackManager,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): SubstanceRepository = SubstanceRepository(
            assetTextProvider = assetTextProvider,
            substanceParser = substanceParser,
            clinicalCatalogReader = clinicalCatalogReader,
            dataPackManager = dataPackManager,
            ioDispatcher = ioDispatcher,
        )

        internal fun mergeEnglishOverlay(
            baseFile: SubstanceFile,
            englishOriginal: SubstanceFile,
        ): SubstanceFile {
            val enCategories = baseFile.categories.map { baseCategory ->
                val key = SubstanceFile.normalizeCategoryKey(baseCategory.name)
                val enMatch = englishOriginal.categoriesByKey[key]
                if (enMatch != null && enMatch.description.isNotBlank()) {
                    baseCategory.copy(description = enMatch.description)
                } else {
                    baseCategory
                }
            }
            val enSubstances = baseFile.substances.map { baseSub ->
                val enMatch = englishOriginal.substancesMap[baseSub.name]
                    ?: englishOriginal.substancesLowerMap[baseSub.name.lowercase(Locale.ROOT)]
                if (enMatch != null) {
                    val localizedRoas = baseSub.roas.map { baseRoa ->
                        val baseDose = baseRoa.roaDose
                        val units = baseDose?.units
                        if (baseDose != null && !units.isNullOrBlank() && CJK_REGEX.containsMatchIn(units)) {
                            val enUnits = enMatch.getRoa(baseRoa.route)?.roaDose?.units
                                ?.takeIf { it.isNotBlank() && !CJK_REGEX.containsMatchIn(it) }
                                ?: UnitAndProfileLocalization.localizeUnit(units, isZh = false)
                            baseRoa.copy(roaDose = baseDose.copy(units = enUnits))
                        } else {
                            baseRoa
                        }
                    }
                    baseSub.copy(
                        summary = enMatch.summary ?: baseSub.summary,
                        effectsSummary = enMatch.effectsSummary ?: baseSub.effectsSummary,
                        dosageRemark = enMatch.dosageRemark ?: baseSub.dosageRemark,
                        generalRisks = enMatch.generalRisks ?: baseSub.generalRisks,
                        longtermRisks = enMatch.longtermRisks ?: baseSub.longtermRisks,
                        saferUse = enMatch.saferUse.ifEmpty { baseSub.saferUse },
                        addictionPotential = enMatch.addictionPotential ?: baseSub.addictionPotential,
                        toxicities = enMatch.toxicities.ifEmpty { baseSub.toxicities },
                        tolerance = enMatch.tolerance ?: baseSub.tolerance,
                        interactions = enMatch.interactions ?: baseSub.interactions,
                        pharmacokinetics = enMatch.pharmacokinetics ?: baseSub.pharmacokinetics,
                        roas = localizedRoas,
                    )
                } else {
                    baseSub
                }
            }
            return SubstanceFile(categories = enCategories, substances = enSubstances)
        }
    }

    suspend fun awaitLoaded() {
        if (initialLoadDeferred.isCompleted) return
        initialLoadDeferred.await()
    }

    private fun getSubstanceFile(): SubstanceFile {
        // 优先命中非阻塞内存缓存；冷启动尚未完成基础 JSON 加载时：
        // - 主线程直接返回空快照，严禁在 UI 线程 runBlocking 阻塞引发 ANR；
        // - 后台线程仅等待轻量的 baseLoadDeferred（不串行阻塞于 SQLite 临床目录全量合库），且绝不回写旧快照。
        val files = cachedSubstanceFiles ?: if (isOnMainThread()) {
            Log.w(TAG, "SubstanceRepository accessed on main thread before base preload finished; returning empty snapshot")
            return SubstanceFile(categories = emptyList(), substances = emptyList())
        } else {
            runBlocking {
                val baseLoaded = baseLoadDeferred.await()
                cachedSubstanceFiles ?: baseLoaded
            }
        }
        return if (SubstanceLocalizationHelper.isChinese()) files.zhFile else files.enFile
    }

    private fun isOnMainThread(): Boolean {
        return try {
            val mainLooper = Looper.getMainLooper()
            mainLooper != null && Looper.myLooper() === mainLooper
        } catch (_: Throwable) {
            false
        }
    }

    override fun getAllSubstances(): List<Substance> {
        return getSubstanceFile().substances
    }

    override fun getAllSubstancesWithCategories(): List<SubstanceWithCategories> {
        return getSubstanceFile().substancesWithCategories
    }

    override fun getAllCategories(): List<Category> {
        return getSubstanceFile().categories
    }

    override fun getSubstance(substanceName: String): Substance? {
        val file = getSubstanceFile()
        return findSubstance(file, substanceName)
    }

    override fun getCategory(categoryName: String): Category? {
        val normalized = SubstanceFile.normalizeCategoryKey(categoryName)
        return getSubstanceFile().categoriesByKey[normalized]
    }

    override fun getSubstanceWithCategories(substanceName: String): SubstanceWithCategories? {
        val file = getSubstanceFile()
        val substance = findSubstance(file, substanceName) ?: return null
        return file.substancesWithCategoriesMap[substance.name]
    }

    private fun findSubstance(file: SubstanceFile, rawName: String): Substance? {
        file.substancesMap[rawName]?.let { return it }
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) return null
        file.substancesMap[trimmed]?.let { return it }
        val trimmedLower = trimmed.lowercase(Locale.ROOT)
        file.substancesLowerMap[trimmedLower]?.let { return it }

        val canonicalEn = SubstanceLocalizationHelper.getCanonicalEnglishName(trimmed)
        if (!canonicalEn.isNullOrBlank()) {
            file.substancesMap[canonicalEn]?.let { return it }
            val canonicalLower = canonicalEn.lowercase(Locale.ROOT)
            file.substancesLowerMap[canonicalLower]?.let { return it }
            file.substanceByLowerAlias[canonicalLower]?.let { return it }
        }

        return file.substanceByLowerAlias[trimmedLower]
    }

    private fun logError(message: String, throwable: Throwable) {
        try {
            Log.e(TAG, message, throwable)
        } catch (_: RuntimeException) {
            System.err.println("$TAG: $message (${throwable.message})")
        }
    }
}
