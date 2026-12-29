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

package com.isaakhanimann.journal.ui.tabs.search.custom

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import androidx.room.withTransaction
import com.isaakhanimann.journal.data.room.AppDatabase
import com.isaakhanimann.journal.data.room.experiences.ExperienceRepository
import com.isaakhanimann.journal.data.room.v2.InventoryDao
import com.isaakhanimann.journal.data.routine.RoutineSchedulerManager
import com.isaakhanimann.journal.data.substances.PkCustomizationStore
import com.isaakhanimann.journal.ui.main.navigation.graphs.EditCustomSubstanceRoute
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxGroupKeyResolver
import com.isaakhanimann.journal.ui.tabs.stats.tolerance.ToleranceCustomizationStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class EditCustomSubstanceViewModel @Inject constructor(
    val experienceRepo: ExperienceRepository,
    private val appDatabase: AppDatabase,
    private val inventoryDao: InventoryDao,
    private val routineSchedulerManager: RoutineSchedulerManager,
    private val pkCustomizationStore: PkCustomizationStore,
    private val toleranceCustomizationStore: ToleranceCustomizationStore,
    state: SavedStateHandle
) : ViewModel() {

    var id = 0
    var name by mutableStateOf("")
    var units by mutableStateOf("")
    var description by mutableStateOf("")
    val pkFormState = CustomSubstancePkFormState()
    private var originalName = ""

    val isValid get() = name.isNotBlank() && units.isNotBlank() && pkFormState.isValid

    init {
        val editCustomSubstanceRoute = state.toRoute<EditCustomSubstanceRoute>()
        val customSubstanceId = editCustomSubstanceRoute.customSubstanceId
        viewModelScope.launch {
            val customSubstance =
                experienceRepo.getCustomSubstanceFlow(customSubstanceId).firstOrNull() ?: return@launch
            id = customSubstanceId
            originalName = customSubstance.name
            name = customSubstance.name
            units = customSubstance.units
            description = customSubstance.description
            pkFormState.populateFrom(customSubstance)
        }
    }

    fun onDoneTap(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val cleanName = name.trim()
            val cleanUnits = units.trim()
            if (cleanName.isBlank() || cleanUnits.isBlank() || !pkFormState.isValid) return@launch
            val existing = experienceRepo.getCustomSubstance(cleanName)
            if (existing != null && existing.id != id) return@launch
            val customSubstance = pkFormState.buildCustomSubstance(
                id = id,
                name = cleanName,
                units = cleanUnits,
                description = description
            )
            if (id > 0) {
                val renamed = originalName.isNotBlank() && originalName != cleanName
                if (renamed) {
                    val oldLegacyKey = MedicineBoxGroupKeyResolver.buildLegacyGroupKey(originalName)
                    val newLegacyKey = MedicineBoxGroupKeyResolver.buildLegacyGroupKey(cleanName)
                    val nowMillis = System.currentTimeMillis()
                    routineSchedulerManager.runWithSyncLock(reconcileAfter = false) {
                        appDatabase.withTransaction {
                            experienceRepo.renameCustomSubstanceAndReferences(
                                customSubstance = customSubstance,
                                oldName = originalName
                            )
                            inventoryDao.renameLegacyBatches(
                                oldName = originalName,
                                newName = cleanName,
                                oldLegacyGroupKey = oldLegacyKey,
                                newLegacyGroupKey = newLegacyKey,
                                updatedAt = nowMillis
                            )
                            inventoryDao.renameLegacyPolicyTargetKey(
                                oldLegacyGroupKey = oldLegacyKey,
                                newLegacyGroupKey = newLegacyKey,
                                updatedAt = nowMillis
                            )
                        }
                    }
                    pkCustomizationStore.renameKey(originalName, cleanName)
                    toleranceCustomizationStore.renameKey(originalName, cleanName)
                } else {
                    experienceRepo.renameCustomSubstanceAndReferences(
                        customSubstance = customSubstance,
                        oldName = originalName
                    )
                }
            } else {
                experienceRepo.insert(customSubstance)
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                onDone()
            }
        }
    }

    fun deleteCustomSubstance(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            if (id > 0) {
                experienceRepo.delete(
                    pkFormState.buildCustomSubstance(
                        id = id,
                        name = originalName.ifBlank { name },
                        units = units,
                        description = description
                    )
                )
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                onDone()
            }
        }
    }
}