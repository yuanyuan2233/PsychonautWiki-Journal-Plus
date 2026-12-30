package com.isaakhanimann.journal.ui.tabs.search.groups

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.isaakhanimann.journal.data.room.experiences.ExperienceRepository
import com.isaakhanimann.journal.data.room.experiences.entities.CustomSubstance
import com.isaakhanimann.journal.data.substances.classes.SubstanceWithCategories
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepository
import com.isaakhanimann.journal.ui.main.navigation.graphs.SubstanceGroupRoute
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import com.isaakhanimann.journal.ui.tabs.search.SubstanceModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.text.Collator
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class SubstanceGroupViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    experienceRepo: ExperienceRepository,
    substanceRepo: SubstanceRepository,
) : ViewModel() {

    val groupId: String = savedStateHandle.toRoute<SubstanceGroupRoute>().groupId

    val groupDefinition: SubstanceGroupDefinition? = SubstanceCategoryGroups.getGroupById(groupId)

    val isCustomOnlyView: Boolean = groupId == SubstanceCategoryGroups.GROUP_ID_CUSTOM

    val isAllView: Boolean = groupId == SubstanceCategoryGroups.GROUP_ID_ALL

    private val _searchTextFlow = MutableStateFlow("")
    val searchTextFlow: StateFlow<String> = _searchTextFlow.asStateFlow()

    private val _selectedSubcategoriesFlow = MutableStateFlow<Set<String>>(emptySet())
    val selectedSubcategoriesFlow: StateFlow<Set<String>> = _selectedSubcategoriesFlow.asStateFlow()

    private val _selectedAttributesFlow = MutableStateFlow<Set<String>>(emptySet())
    val selectedAttributesFlow: StateFlow<Set<String>> = _selectedAttributesFlow.asStateFlow()

    private val _sortModeFlow = MutableStateFlow(SubstanceSortMode.RECOMMENDED)
    val sortModeFlow: StateFlow<SubstanceSortMode> = _sortModeFlow.asStateFlow()

    fun updateSearchText(text: String) {
        _searchTextFlow.value = text
    }

    fun toggleSubcategory(categoryName: String) {
        val norm = SubstanceCategoryGroups.normalizeCategoryKey(categoryName)
        _selectedSubcategoriesFlow.update { current ->
            if (norm in current) current - norm else current + norm
        }
    }

    fun clearSubcategories() {
        _selectedSubcategoriesFlow.value = emptySet()
    }

    fun toggleAttribute(attributeKey: String) {
        val norm = SubstanceCategoryGroups.normalizeCategoryKey(attributeKey)
        _selectedAttributesFlow.update { current ->
            if (norm in current) current - norm else current + norm
        }
    }

    fun setSortMode(mode: SubstanceSortMode) {
        _sortModeFlow.value = mode
    }

    fun clearAllFilters() {
        _selectedSubcategoriesFlow.value = emptySet()
        _selectedAttributesFlow.value = emptySet()
    }

    private val groupBaseSubstancesFlow: StateFlow<List<SubstanceWithCategories>> =
        substanceRepo.catalogRevisionFlow.map {
            if (isCustomOnlyView) {
                emptyList()
            } else {
                val all = substanceRepo.getAllSubstancesWithCategories()
                if (isAllView) {
                    all
                } else {
                    all.filter { item ->
                        SubstanceCategoryGroups.matchesGroup(item.substance.categories, groupId)
                    }
                }
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(
                initialValue = emptyList(),
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000)
            )

    val availableSubcategoriesFlow: StateFlow<List<String>> =
        groupBaseSubstancesFlow.map { items ->
            if (isCustomOnlyView) emptyList()
            else SubstanceCategoryGroups.extractSubcategoriesForGroup(items, groupId)
        }.flowOn(Dispatchers.Default)
            .stateIn(
                initialValue = emptyList(),
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000)
            )

    val availableAttributesFlow: StateFlow<List<String>> =
        groupBaseSubstancesFlow.map { items ->
            if (isCustomOnlyView) emptyList()
            else SubstanceCategoryGroups.extractAvailableAttributes(items)
        }.flowOn(Dispatchers.Default)
            .stateIn(
                initialValue = emptyList(),
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000)
            )

    private val customSubstancesFlow = experienceRepo.getCustomSubstancesFlow()

    val totalCountFlow: StateFlow<Int> = combine(
        groupBaseSubstancesFlow,
        customSubstancesFlow,
    ) { base, customs ->
        when {
            isCustomOnlyView -> customs.size
            isAllView -> base.size + customs.size
            else -> base.size
        }
    }.stateIn(
        initialValue = 0,
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000)
    )

    val filteredCustomSubstancesFlow: StateFlow<List<CustomSubstance>> = combine(
        customSubstancesFlow,
        searchTextFlow,
        selectedSubcategoriesFlow,
        selectedAttributesFlow,
    ) { customs, searchText, selectedSubs, selectedAttrs ->
        if (!isCustomOnlyView && !isAllView) return@combine emptyList()
        if (isAllView && (selectedSubs.isNotEmpty() || selectedAttrs.isNotEmpty())) {
            return@combine emptyList()
        }
        val trimmed = searchText.trim()
        if (trimmed.isEmpty()) {
            customs
        } else {
            customs.filter { it.name.contains(trimmed, ignoreCase = true) }
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(
            initialValue = emptyList(),
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    private val filterCriteriaFlow = combine(
        searchTextFlow,
        selectedSubcategoriesFlow,
        selectedAttributesFlow,
        sortModeFlow,
    ) { searchText, selectedSubs, selectedAttrs, sortMode ->
        GroupFilterCriteria(
            searchText = searchText,
            selectedSubcategories = selectedSubs,
            selectedAttributes = selectedAttrs,
            sortMode = sortMode,
        )
    }

    val filteredSubstancesFlow: StateFlow<List<SubstanceModel>> = combine(
        groupBaseSubstancesFlow,
        filterCriteriaFlow,
        experienceRepo.getSortedLastUsedSubstanceNamesFlow(limit = 200),
    ) { baseItems, criteria, recents ->
        if (isCustomOnlyView || baseItems.isEmpty()) return@combine emptyList()
        filterAndSortGroupSubstances(
            baseItems = baseItems,
            searchText = criteria.searchText,
            selectedSubcategories = criteria.selectedSubcategories,
            selectedAttributes = criteria.selectedAttributes,
            sortMode = criteria.sortMode,
            recentlyUsedNames = recents,
        ).map { it.toSubstanceModel() }
    }.flowOn(Dispatchers.Default)
        .stateIn(
            initialValue = emptyList(),
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000)
        )

    private data class GroupFilterCriteria(
        val searchText: String,
        val selectedSubcategories: Set<String>,
        val selectedAttributes: Set<String>,
        val sortMode: SubstanceSortMode,
    )

    companion object {
        private val SEARCH_STRIP_REGEX = Regex("[-\\s_]")

        private fun stripAndLower(raw: String): String =
            SEARCH_STRIP_REGEX.replace(raw, "").lowercase(Locale.ROOT)

        /**
         * 纯函数大类内过滤与排序引擎（方便单测直接验证）：
         * - 二级子类筛选：多选时采用并集（OR），便于同时查看如 SSRI + SNRI；
         * - 属性筛选：采用交集（AND），如同时要求「常见 + 易成瘾」；
         * - 关键词匹配：支持中英文显示名、规范名与全部别名，前缀命中优先于子串；
         * - 排序：推荐排序（最近使用 > 常见 > 原顺序）或名称排序（按本地化名称 Collator 排序）。
         */
        internal fun filterAndSortGroupSubstances(
            baseItems: List<SubstanceWithCategories>,
            searchText: String,
            selectedSubcategories: Set<String>,
            selectedAttributes: Set<String>,
            sortMode: SubstanceSortMode,
            recentlyUsedNames: List<String>,
            displayNameResolver: (SubstanceWithCategories) -> String = { item ->
                SubstanceLocalizationHelper.getSubstanceDisplayName(
                    item.substance.name,
                    item.substance.commonNames
                )
            },
        ): List<SubstanceWithCategories> {
            val tagFiltered = if (selectedSubcategories.isEmpty() && selectedAttributes.isEmpty()) {
                baseItems
            } else {
                baseItems.filter { item ->
                    val normKeys = item.substance.categories
                        .mapTo(HashSet(item.substance.categories.size * 2)) {
                            SubstanceCategoryGroups.normalizeCategoryKey(it)
                        }
                    val matchesSub = selectedSubcategories.isEmpty() ||
                        selectedSubcategories.any { it in normKeys }
                    val matchesAttr = selectedAttributes.isEmpty() ||
                        selectedAttributes.all { it in normKeys }
                    matchesSub && matchesAttr
                }
            }

            val query = stripAndLower(searchText.trim())
            val searchFiltered = if (query.isEmpty()) {
                tagFiltered
            } else {
                val mainPrefix = ArrayList<SubstanceWithCategories>()
                val aliasPrefix = ArrayList<SubstanceWithCategories>()
                val substring = ArrayList<SubstanceWithCategories>()
                for (item in tagFiltered) {
                    val sub = item.substance
                    val mainLower = stripAndLower(sub.name)
                    val localizedLower = stripAndLower(displayNameResolver(item))
                    val allAliases = buildList {
                        sub.commonNames.forEach { add(stripAndLower(it)) }
                        SubstanceLocalizationHelper.getEquivalentNames(sub.name).forEach { eq ->
                            val stripped = stripAndLower(eq)
                            if (stripped.isNotEmpty() && stripped != mainLower && stripped != localizedLower) {
                                add(stripped)
                            }
                        }
                    }
                    when {
                        mainLower.startsWith(query) || localizedLower.startsWith(query) -> mainPrefix.add(item)
                        allAliases.any { it.startsWith(query) } -> aliasPrefix.add(item)
                        mainLower.contains(query) ||
                            localizedLower.contains(query) ||
                            allAliases.any { it.contains(query) } -> substring.add(item)
                    }
                }
                ArrayList<SubstanceWithCategories>(mainPrefix.size + aliasPrefix.size + substring.size).apply {
                    addAll(mainPrefix)
                    addAll(aliasPrefix)
                    addAll(substring)
                }
            }

            val uniqueSearchFiltered = ArrayList<SubstanceWithCategories>(searchFiltered.size).also { out ->
                val emitted = HashSet<String>(searchFiltered.size * 2)
                for (item in searchFiltered) {
                    if (emitted.add(item.substance.name)) {
                        out.add(item)
                    }
                }
            }

            if (uniqueSearchFiltered.size <= 1) return uniqueSearchFiltered

            return when (sortMode) {
                SubstanceSortMode.ALPHABETICAL -> {
                    val collator = Collator.getInstance(Locale.getDefault()).apply {
                        strength = Collator.PRIMARY
                    }
                    uniqueSearchFiltered.sortedWith { a, b ->
                        val cmp = collator.compare(displayNameResolver(a), displayNameResolver(b))
                        if (cmp != 0) cmp else a.substance.name.compareTo(b.substance.name, ignoreCase = true)
                    }
                }
                SubstanceSortMode.RECOMMENDED -> {
                    fun stripAndLower(s: String): String =
                        s.trim().lowercase(Locale.ROOT).replace("-", "").replace(" ", "")

                    val aliasToCanonical = HashMap<String, String>(uniqueSearchFiltered.size * 6)
                    for (item in uniqueSearchFiltered) {
                        val sub = item.substance
                        val nameLower = sub.name.trim().lowercase(Locale.ROOT)
                        aliasToCanonical[nameLower] = sub.name
                        aliasToCanonical.putIfAbsent(stripAndLower(sub.name), sub.name)
                        val displayLower = displayNameResolver(item).trim().lowercase(Locale.ROOT)
                        if (displayLower.isNotEmpty()) {
                            aliasToCanonical.putIfAbsent(displayLower, sub.name)
                            aliasToCanonical.putIfAbsent(stripAndLower(displayLower), sub.name)
                        }
                    }
                    for (item in uniqueSearchFiltered) {
                        val sub = item.substance
                        for (alias in sub.commonNames) {
                            val lower = alias.trim().lowercase(Locale.ROOT)
                            if (lower.isNotEmpty()) {
                                aliasToCanonical.putIfAbsent(lower, sub.name)
                                aliasToCanonical.putIfAbsent(stripAndLower(lower), sub.name)
                            }
                        }
                        for (eq in SubstanceLocalizationHelper.getEquivalentNames(sub.name)) {
                            val lower = eq.trim().lowercase(Locale.ROOT)
                            if (lower.isNotEmpty()) {
                                aliasToCanonical.putIfAbsent(lower, sub.name)
                                aliasToCanonical.putIfAbsent(stripAndLower(lower), sub.name)
                            }
                        }
                    }
                    val recentRank = HashMap<String, Int>(recentlyUsedNames.size * 2)
                    recentlyUsedNames.forEachIndexed { idx, rawName ->
                        val trimmed = rawName.trim()
                        if (trimmed.isEmpty()) return@forEachIndexed
                        val lower = trimmed.lowercase(Locale.ROOT)
                        val stripped = stripAndLower(trimmed)
                        val canonical = aliasToCanonical[lower]
                            ?: aliasToCanonical[stripped]
                            ?: SubstanceLocalizationHelper.getCanonicalEnglishName(trimmed)
                                ?.let { canonEn ->
                                    aliasToCanonical[canonEn.trim().lowercase(Locale.ROOT)]
                                        ?: aliasToCanonical[stripAndLower(canonEn)]
                                }
                        if (canonical != null) {
                            recentRank.putIfAbsent(canonical, idx)
                        }
                    }
                    val recentItems = ArrayList<SubstanceWithCategories>()
                    val commonItems = ArrayList<SubstanceWithCategories>()
                    val restItems = ArrayList<SubstanceWithCategories>()
                    for (item in uniqueSearchFiltered) {
                        val name = item.substance.name
                        when {
                            name in recentRank -> recentItems.add(item)
                            item.substance.categories.any {
                                SubstanceCategoryGroups.normalizeCategoryKey(it) == "common"
                            } -> commonItems.add(item)
                            else -> restItems.add(item)
                        }
                    }
                    recentItems.sortBy { recentRank[it.substance.name] ?: Int.MAX_VALUE }
                    ArrayList<SubstanceWithCategories>(uniqueSearchFiltered.size).apply {
                        addAll(recentItems)
                        addAll(commonItems)
                        addAll(restItems)
                    }
                }
            }
        }
    }
}
