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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SubstanceRepository @Inject constructor(
    @ApplicationContext private val appContext: Context,
    substanceParser: SubstanceParserInterface,
) : SubstanceRepositoryInterface {

    private data class LocalizedSubstanceFiles(
        val zhFile: SubstanceFile,
        val enFile: SubstanceFile,
    )

    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val substanceFilesDeferred = CompletableDeferred<LocalizedSubstanceFiles>()

    @Volatile
    private var cachedSubstanceFiles: LocalizedSubstanceFiles? = null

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
                val loaded = LocalizedSubstanceFiles(zhFile = zhParsed, enFile = enParsed)
                cachedSubstanceFiles = loaded
                substanceFilesDeferred.complete(loaded)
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
                cachedSubstanceFiles = emptyFiles
                substanceFilesDeferred.complete(emptyFiles)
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
        substanceFilesDeferred.await()
    }

    private fun getSubstanceFile(): SubstanceFile {
        val files = cachedSubstanceFiles ?: if (isOnMainThread()) {
            Log.w(TAG, "SubstanceRepository accessed on main thread before async preload finished; returning empty snapshot")
            return SubstanceFile(categories = emptyList(), substances = emptyList())
        } else {
            runBlocking {
                val loaded = substanceFilesDeferred.await()
                cachedSubstanceFiles ?: loaded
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