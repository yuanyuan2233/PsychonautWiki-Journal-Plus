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

package com.isaakhanimann.journal.ui.tabs.search

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.isaakhanimann.journal.data.room.experiences.ExperienceRepository
import com.isaakhanimann.journal.data.substances.repositories.SearchRepository
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepository
import com.isaakhanimann.journal.ui.tabs.search.groups.SubstanceCategoryGroups
import com.isaakhanimann.journal.ui.tabs.search.groups.SubstanceGroupSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SearchViewModel @Inject constructor(
    experienceRepo: ExperienceRepository,
    substanceRepo: SubstanceRepository,
    searchRepository: SearchRepository
) : ViewModel() {

    private val _searchTextFlow = MutableStateFlow("")
    val searchTextFlow = _searchTextFlow.asStateFlow()

    private val filtersFlow = MutableStateFlow(emptyList<String>())

    private val customChipName = "custom"

    private val isShowingCustomSubstancesFlow = MutableStateFlow(false)

    fun onFilterTapped(filterName: String) {
        viewModelScope.launch {
            if (filterName == customChipName) {
                isShowingCustomSubstancesFlow.emit(isShowingCustomSubstancesFlow.value.not())
            }
            val filters = filtersFlow.value.toMutableList()
            if (filters.contains(filterName)) {
                filters.remove(filterName)
            } else {
                filters.add(filterName)
            }
            filtersFlow.emit(filters)
        }
    }

    fun clearAllFilters() {
        viewModelScope.launch {
            isShowingCustomSubstancesFlow.emit(false)
            filtersFlow.emit(emptyList())
        }
    }

    val isGlobalSearchActiveFlow: StateFlow<Boolean> = combine(
        searchTextFlow,
        filtersFlow,
    ) { searchText, filters ->
        searchText.isNotBlank() || filters.isNotEmpty()
    }.stateIn(
        initialValue = false,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val chipCategoriesFlow: StateFlow<List<CategoryChipModel>> = combine(
        filtersFlow,
        isShowingCustomSubstancesFlow,
        substanceRepo.catalogRevisionFlow
    ) { filters, isShowingCustom, _ ->
        val chips = substanceRepo.getAllCategories().map { category ->
            val isActive = filters.contains(category.name)
            CategoryChipModel(
                chipName = category.name, color = category.color, isActive = isActive
            )
        }.toMutableList()
        chips.add(
            0, CategoryChipModel(
                chipName = customChipName, color = customColor, isActive = isShowingCustom
            )
        )
        return@combine chips
    }.flowOn(Dispatchers.Default)
        .stateIn(
            initialValue = emptyList(),
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    private val recentNamesFlow = experienceRepo.getSortedLastUsedSubstanceNamesFlow(limit = 200)

    private val customSubstancesFlow = experienceRepo.getCustomSubstancesFlow()

    val groupSummariesFlow: StateFlow<List<SubstanceGroupSummary>> =
        substanceRepo.catalogRevisionFlow.map {
            SubstanceCategoryGroups.buildGroupSummaries(
                substanceRepo.getAllSubstancesWithCategories()
            )
        }.flowOn(Dispatchers.Default)
            .stateIn(
                initialValue = SubstanceCategoryGroups.ALL_GROUPS.map {
                    SubstanceGroupSummary(definition = it, count = 0)
                },
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000)
            )

    val totalSubstanceCountFlow: StateFlow<Int> = combine(
        substanceRepo.catalogRevisionFlow,
        customSubstancesFlow,
    ) { _, customs ->
        substanceRepo.getAllSubstancesWithCategories().size + customs.size
    }.flowOn(Dispatchers.Default)
        .stateIn(
            initialValue = 0,
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    val recentSubstancesFlow: StateFlow<List<SubstanceModel>> = combine(
        recentNamesFlow,
        substanceRepo.catalogRevisionFlow
    ) { recents, _ ->
        recents.asSequence()
            .mapNotNull { name -> substanceRepo.getSubstanceWithCategories(name)?.toSubstanceModel() }
            .distinctBy { it.name }
            .take(12)
            .toList()
    }.flowOn(Dispatchers.Default)
        .stateIn(
            initialValue = emptyList(),
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    val filteredSubstancesFlow = combine(
        searchTextFlow,
        filtersFlow,
        recentNamesFlow,
        substanceRepo.catalogRevisionFlow
    ) { searchText, filters, recents, _ ->
        val onlyCustomFilter = filters.size == 1 && filters.first() == customChipName
        if (onlyCustomFilter) {
            return@combine emptyList()
        }
        val nonCustomFilters = filters.filterNot { it == customChipName }
        searchRepository.getMatchingSubstances(
            searchText = searchText,
            filterCategories = nonCustomFilters,
            recentlyUsedSubstanceNamesSorted = recents
        ).map { it.toSubstanceModel() }
    }.flowOn(Dispatchers.Default)
        .stateIn(
            initialValue = emptyList(),
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    fun filterSubstances(searchText: String) {
        viewModelScope.launch {
            _searchTextFlow.emit(searchText)
        }
    }

    val totalCustomCountFlow: StateFlow<Int> = customSubstancesFlow
        .map { it.size }
        .stateIn(
            initialValue = 0,
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    val filteredCustomSubstancesFlow = combine(
        customSubstancesFlow,
        searchTextFlow,
        filtersFlow,
    ) { customSubstances, searchText, filters ->
        val hasNonCustomFilter = filters.any { it != customChipName }
        if (hasNonCustomFilter && customChipName !in filters) {
            return@combine emptyList()
        }
        customSubstances.filter { custom ->
            custom.name.contains(
                other = searchText, ignoreCase = true
            )
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(
            initialValue = emptyList(),
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )
}

val customColor = Color.Cyan

data class CategoryChipModel(
    val chipName: String, val color: Color, val isActive: Boolean
)

data class CategoryModel(
    val name: String, val color: Color
)
