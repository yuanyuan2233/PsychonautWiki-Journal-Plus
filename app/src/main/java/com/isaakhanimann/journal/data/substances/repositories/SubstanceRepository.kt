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
import android.util.Log
import com.isaakhanimann.journal.data.catalog.ClinicalCatalogSnapshot
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DataPackType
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SubstanceRepository @Inject constructor(
    @ApplicationContext private val appContext: Context,
    substanceParser: SubstanceParserInterface,
    private val clinicalCatalogReader: ClinicalDrugCatalogReader,
    private val dataPackManager: DataPackManager,
) : SubstanceRepositoryInterface {

    private data class LocalizedSubstanceFiles(
        val zhFile: SubstanceFile,
        val enFile: SubstanceFile,
    )

    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val substanceFilesDeferred = CompletableDeferred<LocalizedSubstanceFiles>()

    @Volatile
    private var baseSubstanceFiles: LocalizedSubstanceFiles? = null

    @Volatile
    private var cachedSubstanceFiles: LocalizedSubstanceFiles? = null

    private val _catalogRevisionFlow = MutableStateFlow(0L)
    val catalogRevisionFlow: StateFlow<Long> = _catalogRevisionFlow.asStateFlow()

    init {
        loadScope.launch {
            try {
                val zhContent = getAssetsFileContent("Substances.json")
                val zhParsed = substanceParser.parseSubstanceFile(string = zhContent)
                val enParsed = runCatching {
                    val enOriginalContent = getAssetsFileContent("Substances.original.json")
                    val enOriginal = substanceParser.parseSubstanceFile(string = enOriginalContent)
                    mergeEnglishOverlay(baseFile = zhParsed, englishOriginal = enOriginal)
                }.getOrElse { e ->
                    logError("Failed to load Substances.original.json English overlay", e)
                    zhParsed
                }
                val baseFiles = LocalizedSubstanceFiles(zhFile = zhParsed, enFile = enParsed)
                baseSubstanceFiles = baseFiles

                val mergedFiles = mergeWithClinicalCatalog(baseFiles)
                cachedSubstanceFiles = mergedFiles
                substanceFilesDeferred.complete(mergedFiles)
                _catalogRevisionFlow.value = _catalogRevisionFlow.value + 1L

                observeInstalledPharmaPacks()
            } catch (e: CancellationException) {
                substanceFilesDeferred.cancel(e)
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
                substanceFilesDeferred.complete(emptyFiles)
            }
        }
    }

    private suspend fun mergeWithClinicalCatalog(
        baseFiles: LocalizedSubstanceFiles
    ): LocalizedSubstanceFiles {
        val snapshot = runCatching {
            clinicalCatalogReader.loadCatalogSnapshot()
        }.getOrElse { e ->
            logError("Failed to load clinical catalog snapshot for main encyclopedia", e)
            ClinicalCatalogSnapshot.EMPTY
        }
        if (snapshot.moieties.isEmpty() && snapshot.formulations.isEmpty()) {
            return baseFiles
        }
        return LocalizedSubstanceFiles(
            zhFile = ClinicalCatalogSubstanceAdapter.merge(baseFiles.zhFile, snapshot, isZh = true),
            enFile = ClinicalCatalogSubstanceAdapter.merge(baseFiles.enFile, snapshot, isZh = false),
        )
    }

    private fun observeInstalledPharmaPacks() {
        loadScope.launch {
            var initialized = false
            dataPackManager.installedPacksFlow
                .map { packs ->
                    packs.filter {
                        it.packType == DataPackType.CORE_PHARMA ||
                            it.packType == DataPackType.PHARMA_EXTENSION ||
                            it.packType == DataPackType.PHARMA_OVERLAY
                    }.map { Triple(it.packId, it.installedVersion, it.lastUpdatedEpochMillis) }
                        .sortedBy { it.first }
                }
                .distinctUntilChanged()
                .collect { signature ->
                    if (!initialized) {
                        initialized = true
                        if (signature.isEmpty()) return@collect
                    }
                    val base = baseSubstanceFiles ?: return@collect
                    val refreshed = mergeWithClinicalCatalog(base)
                    cachedSubstanceFiles = refreshed
                    _catalogRevisionFlow.value = _catalogRevisionFlow.value + 1L
                }
        }
    }

    private fun getAssetsFileContent(fileName: String): String {
        return appContext.assets.open(fileName).bufferedReader().use { it.readText() }
    }

    companion object {
        private const val TAG = "SubstanceRepository"
        private val CJK_REGEX = Regex("[\u4E00-\u9FFF]")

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
        if (cachedSubstanceFiles != null) return
        cachedSubstanceFiles = substanceFilesDeferred.await()
    }

    private fun getSubstanceFile(): SubstanceFile {
        val files = cachedSubstanceFiles ?: runBlocking {
            substanceFilesDeferred.await()
        }.also {
            cachedSubstanceFiles = it
        }
        return if (SubstanceLocalizationHelper.isChinese()) files.zhFile else files.enFile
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