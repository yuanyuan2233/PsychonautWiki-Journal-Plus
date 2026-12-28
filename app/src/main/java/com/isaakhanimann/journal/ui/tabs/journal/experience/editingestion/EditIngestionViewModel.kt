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

package com.isaakhanimann.journal.ui.tabs.journal.experience.editingestion

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.FormulationBindingResolver
import com.isaakhanimann.journal.data.catalog.FormulationReleaseOption
import com.isaakhanimann.journal.data.coordinator.MedicationActionCoordinator
import com.isaakhanimann.journal.data.coordinator.UpdateIngestionRequest
import com.isaakhanimann.journal.data.room.experiences.ExperienceRepository
import com.isaakhanimann.journal.data.room.experiences.entities.AppColor
import com.isaakhanimann.journal.data.room.experiences.entities.CustomUnit
import com.isaakhanimann.journal.data.room.experiences.entities.Ingestion
import com.isaakhanimann.journal.data.room.experiences.entities.SubstanceCompanion
import com.isaakhanimann.journal.data.routine.RoutineSchedulerManager
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepositoryInterface
import com.isaakhanimann.journal.ui.main.navigation.graphs.EditIngestionRoute
import com.isaakhanimann.journal.ui.tabs.journal.addingestion.time.IngestionTimePickerOption
import com.isaakhanimann.journal.ui.tabs.search.substance.roa.toPreservedString
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import com.isaakhanimann.journal.ui.utils.getInstant
import com.isaakhanimann.journal.ui.utils.getLocalDateTime
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import javax.inject.Inject

@HiltViewModel
class EditIngestionViewModel @Inject constructor(
    private val experienceRepo: ExperienceRepository,
    private val userPreferences: UserPreferences,
    private val medicationActionCoordinator: MedicationActionCoordinator,
    private val substanceRepo: SubstanceRepositoryInterface,
    private val clinicalCatalogReader: ClinicalDrugCatalogReader,
    state: SavedStateHandle
) : ViewModel() {
    private var ingestionFlow: MutableStateFlow<Ingestion?> = MutableStateFlow(null)
    var ingestion: Ingestion? = null
    var note by mutableStateOf("")
    var isEstimate by mutableStateOf(false)
    var isConfirmed by mutableStateOf(true)
    var isRoutineLinked by mutableStateOf(false)
    var isKnown by mutableStateOf(true)
    var dose by mutableStateOf("")
    var estimatedDoseStandardDeviation by mutableStateOf("")
    var units by mutableStateOf("")
    var experienceId by mutableIntStateOf(1)
    var formulationOptions by mutableStateOf<List<FormulationReleaseOption>>(emptyList())
        private set
    var selectedFormulationOption by mutableStateOf<FormulationReleaseOption?>(null)
        private set
    private var initialFormulationId: String? = null
    val ingestionTimePickerOptionFlow = MutableStateFlow(IngestionTimePickerOption.POINT_IN_TIME)
    var localDateTimeStartFlow = MutableStateFlow(LocalDateTime.now())
    var localDateTimeEndFlow = MutableStateFlow(LocalDateTime.now())
    var consumerName by mutableStateOf("")
    var customUnit: CustomUnit? by mutableStateOf(null)
    val otherCustomUnits = experienceRepo.getAllCustomUnitsFlow().combine(ingestionFlow) { customUnits, ing ->
        customUnits.filter {customUnit ->
            customUnit.administrationRoute == ing?.administrationRoute && customUnit.substanceName == ing.substanceName && customUnit.id != ing.customUnitId
        }
    }.stateIn(
        initialValue = emptyList(),
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    fun onDoseChange(newDoseText: String) {
        dose = newDoseText
    }

    fun onChangeEstimatedDoseStandardDeviation(newEstimatedDoseStandardDeviation: String) {
        estimatedDoseStandardDeviation = newEstimatedDoseStandardDeviation
    }

    init {
        val editIngestionRoute = state.toRoute<EditIngestionRoute>()
        viewModelScope.launch {
            val ingestionAndCustomUnit =
                experienceRepo.getIngestionFlow(id = editIngestionRoute.ingestionId).first() ?: return@launch
            val ing = ingestionAndCustomUnit.ingestion
            ingestionFlow.emit(ing)
            ingestion = ing
            note = ing.notes ?: ""
            isEstimate = ing.isDoseAnEstimate
            isConfirmed = ing.isConfirmed
            isRoutineLinked = ing.routineScheduleId != null || !ing.isConfirmed
            estimatedDoseStandardDeviation = ing.estimatedDoseStandardDeviation?.toPreservedString() ?: ""
            experienceId = ing.experienceId
            dose = ing.dose?.toPreservedString() ?: ""
            isKnown = ing.dose != null
            units = ing.units ?: ""
            consumerName = ing.consumerName ?: ""
            localDateTimeStartFlow.emit(ing.time.getLocalDateTime())
            val endTime = ing.endTime
            if (endTime != null) {
                ingestionTimePickerOptionFlow.emit(IngestionTimePickerOption.TIME_RANGE)
                localDateTimeEndFlow.emit(endTime.getLocalDateTime())
            } else {
                localDateTimeEndFlow.emit(ing.time.plus(30, ChronoUnit.MINUTES).getLocalDateTime())
            }
            customUnit = ingestionAndCustomUnit.customUnit
            initialFormulationId = ing.formulationId
            val options = FormulationBindingResolver.loadReleaseOptionsForIngestion(
                substanceName = ing.substanceName,
                currentFormulationId = ing.formulationId,
                substanceRepo = substanceRepo,
                catalogReader = clinicalCatalogReader,
            )
            formulationOptions = options
            if (options.isNotEmpty()) {
                val currentDetail = ing.formulationId?.takeIf { it.isNotBlank() }?.let { fid ->
                    runCatching { clinicalCatalogReader.getFormulationDetail(fid) }.getOrNull()
                }
                val currentBucket = if (currentDetail != null) {
                    FormulationBindingResolver.releaseBucketKey(
                        currentDetail.formulation.releaseMechanism,
                        currentDetail.formulation.pkRole
                    )
                } else {
                    val sub = substanceRepo.getSubstance(ing.substanceName)
                    FormulationBindingResolver.releaseBucketKeyFromRaw(
                        rawRelease = sub?.clinicalReleaseMechanism ?: sub?.pharmacokinetics?.releaseMechanism,
                        rawPkRole = sub?.pharmacokinetics?.pkRole,
                    )
                }
                selectedFormulationOption = options.firstOrNull { it.formulationId == ing.formulationId }
                    ?: options.firstOrNull { it.releaseBucketKey == currentBucket }
                    ?: options.firstOrNull()
            }
        }
    }

    fun onSelectFormulationOption(option: FormulationReleaseOption) {
        selectedFormulationOption = option
    }

    val sortedConsumerNamesFlow =
        experienceRepo.getSortedIngestions(limit = 200).map { ingestions ->
            return@map ingestions.mapNotNull { it.consumerName }.distinct()
        }.stateIn(
            initialValue = emptyList(),
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    fun onChangeCustomUnit(newCustomUnit: CustomUnit?) {
        customUnit = newCustomUnit
        newCustomUnit?.unit?.let {
            units = it
        }
    }

    fun onChangeTimePickerOption(ingestionTimePickerOption: IngestionTimePickerOption) =
        viewModelScope.launch {
            ingestionTimePickerOptionFlow.emit(ingestionTimePickerOption)
        }

    fun onChangeStartTime(newLocalDateTime: LocalDateTime) = viewModelScope.launch {
        localDateTimeStartFlow.emit(newLocalDateTime)
        val startTime = newLocalDateTime.atZone(ZoneId.systemDefault()).toInstant()
        val endTime = localDateTimeEndFlow.first().atZone(ZoneId.systemDefault()).toInstant()
        if (startTime > endTime) {
            val newEndTime = startTime.plus(30, ChronoUnit.MINUTES)
            localDateTimeEndFlow.emit(newEndTime.getLocalDateTime())
        }
    }

    fun onChangeEndTime(newLocalDateTime: LocalDateTime) = viewModelScope.launch {
        localDateTimeEndFlow.emit(newLocalDateTime)
        val endTime = newLocalDateTime.atZone(ZoneId.systemDefault()).toInstant()
        val startTime =
            localDateTimeStartFlow.first().atZone(ZoneId.systemDefault()).toInstant()
        if (startTime > endTime) {
            val newStartTime = endTime.minus(30, ChronoUnit.MINUTES)
            localDateTimeStartFlow.emit(newStartTime.getLocalDateTime())
        }
    }

    fun onChangeConsumerName(newName: String) {
        consumerName = newName
    }

    fun toggleIsKnown() {
        isKnown = isKnown.not()
    }

    fun onChangeIsEstimate(newIsEstimate: Boolean) {
        isEstimate = newIsEstimate
    }

    fun onChangeIsConfirmed(newIsConfirmed: Boolean) {
        isConfirmed = newIsConfirmed
    }

    fun saveClonedIngestionTime() = viewModelScope.launch {
        userPreferences.saveClonedIngestionTime(ingestion?.time)
    }

    val relevantExperiences: StateFlow<List<ExperienceOption>> = localDateTimeStartFlow.map {
        val selectedInstant = it.getInstant()
        val fromDate = selectedInstant.minus(2, ChronoUnit.DAYS)
        val toDate = selectedInstant.plus(2, ChronoUnit.DAYS)
        return@map experienceRepo.getIngestionsWithExperiencesFlow(fromDate, toDate).firstOrNull()
            ?: emptyList()
    }.map { list ->
        return@map list.map {
            ExperienceOption(id = it.experience.id, title = it.experience.title)
        }.distinct()
    }.stateIn(
        initialValue = emptyList(),
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    fun onDoneTap(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val selectedStartInstant = localDateTimeStartFlow.firstOrNull()?.getInstant() ?: return@launch
            val selectedEndInstant = localDateTimeEndFlow.firstOrNull()?.getInstant()
            val timePickerOption = ingestionTimePickerOptionFlow.first()
            val endTime = if (timePickerOption == IngestionTimePickerOption.TIME_RANGE) selectedEndInstant else null
            ingestion?.let {
                val parsedDose = if (isKnown) dose.replace(',', '.').trim().toDoubleOrNull()?.takeIf { d -> d.isFinite() && d >= 0.0 } else null
                val chosenOption = selectedFormulationOption
                val formulationChanged = chosenOption != null &&
                    chosenOption.formulationId != initialFormulationId
                val updatedSubstanceName = if (formulationChanged && !chosenOption?.linkedSubstanceName.isNullOrBlank()) {
                    chosenOption!!.linkedSubstanceName!!
                } else {
                    it.substanceName
                }
                val resolvedFormulationId = if (chosenOption != null) {
                    val targetSub = chosenOption.linkedSubstanceName?.let { n -> substanceRepo.getSubstance(n) }
                    if (formulationChanged && targetSub != null) {
                        FormulationBindingResolver.resolveBestFormulationId(
                            substance = targetSub,
                            dose = parsedDose,
                            units = units,
                            route = it.administrationRoute,
                            catalogReader = clinicalCatalogReader,
                        ) ?: chosenOption.formulationId
                    } else {
                        chosenOption.formulationId
                    }
                } else {
                    it.formulationId
                }
                val updated = it.copy(
                    substanceName = updatedSubstanceName,
                    notes = note,
                    isDoseAnEstimate = isEstimate,
                    isConfirmed = isConfirmed,
                    experienceId = experienceId,
                    dose = parsedDose,
                    estimatedDoseStandardDeviation = if (isEstimate) estimatedDoseStandardDeviation.replace(',', '.').trim().toDoubleOrNull()?.takeIf { s -> s.isFinite() && s >= 0.0 } else null,
                    units = units,
                    customUnitId = customUnit?.id,
                    time = selectedStartInstant,
                    endTime = endTime,
                    consumerName = consumerName.ifBlank { null },
                    formulationId = resolvedFormulationId,
                    variantId = if (formulationChanged) null else it.variantId,
                )
                ingestion = updated
                if (updatedSubstanceName != it.substanceName) {
                    val targetCompanion = experienceRepo.getSubstanceCompanionFlow(updatedSubstanceName).firstOrNull()
                    if (targetCompanion == null) {
                        val oldColor = experienceRepo.getSubstanceCompanionFlow(it.substanceName).firstOrNull()?.color
                            ?: AppColor.BLUE
                        experienceRepo.insert(SubstanceCompanion(substanceName = updatedSubstanceName, color = oldColor))
                    }
                }
                medicationActionCoordinator.updateIngestionWithInventory(
                    UpdateIngestionRequest(updatedIngestion = updated)
                )
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                onDone()
            }
        }
    }

    fun deleteIngestion(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            ingestion?.let {
                medicationActionCoordinator.deleteIngestionWithInventory(it.id)
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                onDone()
            }
        }
    }
}

data class ExperienceOption(
    val id: Int,
    val title: String
)