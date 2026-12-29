package com.isaakhanimann.journal.ui.tabs.search.groups

import androidx.compose.ui.graphics.Color
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalCatalogSnapshot
import com.isaakhanimann.journal.data.substances.classes.Category
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.SubstanceFile
import com.isaakhanimann.journal.data.substances.classes.SubstanceWithCategories
import com.isaakhanimann.journal.data.substances.parse.SubstanceParser
import com.isaakhanimann.journal.data.substances.repositories.ClinicalCatalogSubstanceAdapter
import com.isaakhanimann.journal.ui.tabs.search.CategoryModel
import com.isaakhanimann.journal.ui.tabs.search.getCategoryStringRes
import com.isaakhanimann.journal.ui.tabs.search.resolveExtraCategoryDisplayName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SubstanceCategoryGroupsTest {

    private fun makeItem(
        name: String,
        categories: List<String>,
        commonNames: List<String> = emptyList(),
    ): SubstanceWithCategories {
        val sub = Substance(
            name = name,
            commonNames = commonNames,
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = categories,
            roas = emptyList(),
        )
        val cats = categories.map { Category(name = it, description = "", url = null, color = Color.Gray) }
        return SubstanceWithCategories(substance = sub, categories = cats)
    }

    @Test
    fun allGroups_hasExpected18GroupsAcrossTwoSections() {
        val all = SubstanceCategoryGroups.ALL_GROUPS
        assertEquals(18, all.size)
        assertEquals(18, all.map { it.id }.toSet().size)
        assertEquals(8, all.count { it.section == SubstanceGroupSection.PSYCHOACTIVE })
        assertEquals(10, all.count { it.section == SubstanceGroupSection.CLINICAL })
        assertEquals(1, all.count { it.isFallbackGroup })
    }

    @Test
    fun resolveGroups_supportsMultiGroupMembershipAndSeparatesAttributes() {
        val tramadolGroups = SubstanceCategoryGroups.resolveGroupsForCategories(
            listOf("opioid", "analgesic", "habit-forming", "common", "clinical")
        ).map { it.id }

        assertEquals(
            setOf(
                SubstanceCategoryGroups.GROUP_ID_OPIOID,
                SubstanceCategoryGroups.GROUP_ID_ANALGESIC_ANTI_INFLAM
            ),
            tramadolGroups.toSet()
        )

        // 仅含属性标签或空标签应兜底进入「补剂、中成药与其他」
        val onlyAttrGroups = SubstanceCategoryGroups.resolveGroupsForCategories(
            listOf("clinical", "common", "tentative")
        ).map { it.id }
        assertEquals(listOf(SubstanceCategoryGroups.GROUP_ID_SUPPLEMENTS_OTHER), onlyAttrGroups)

        val emptyGroups = SubstanceCategoryGroups.resolveGroupsForCategories(emptyList()).map { it.id }
        assertEquals(listOf(SubstanceCategoryGroups.GROUP_ID_SUPPLEMENTS_OTHER), emptyGroups)
    }

    @Test
    fun primaryDisplayCategories_filtersAttributeNoiseAndCapsCount() {
        val cats = listOf(
            CategoryModel("common", Color.Blue),
            CategoryModel("habit-forming", Color.Red),
            CategoryModel("benzodiazepine", Color.Cyan),
            CategoryModel("depressant", Color.Blue),
            CategoryModel("anxiolytic", Color.Green),
            CategoryModel("sedative", Color.Magenta),
            CategoryModel("clinical", Color.Gray),
        )
        val (visible, overflow) = SubstanceCategoryGroups.primaryDisplayCategories(cats, maxCount = 3)
        assertEquals(listOf("benzodiazepine", "depressant", "anxiolytic"), visible.map { it.name })
        assertEquals(1, overflow)
    }

    @Test
    fun realSubstancesJson_everySubstanceAssignedToAtLeastOneGroupWithUniqueKeys() {
        val assetCandidates = listOf(
            File("src/main/assets/Substances.json"),
            File("app/src/main/assets/Substances.json")
        )
        val assetFile = assetCandidates.firstOrNull { it.isFile } ?: return
        val file = SubstanceParser().parseSubstanceFile(assetFile.readText(Charsets.UTF_8))

        assertTrue(file.substancesWithCategories.isNotEmpty())
        for (item in file.substancesWithCategories) {
            val resolved = SubstanceCategoryGroups.resolveGroupsForCategories(item.substance.categories)
            assertTrue(
                "Substance ${item.substance.name} must belong to at least one group",
                resolved.isNotEmpty()
            )
        }

        val summaries = SubstanceCategoryGroups.buildGroupSummaries(file.substancesWithCategories)
        assertEquals(18, summaries.size)
        // 验证每个大类内名称唯一，防止 LazyColumn 重复 key 崩溃
        for (summary in summaries) {
            val inGroup = file.substancesWithCategories.filter {
                SubstanceCategoryGroups.matchesGroup(it.substance.categories, summary.definition.id)
            }
            assertEquals(summary.count, inGroup.size)
            assertEquals(inGroup.size, inGroup.map { it.substance.name }.toSet().size)
        }
    }

    @Test
    fun clinicalCatalogAdapter_mapsExtendedAtcSubcategoriesIntoAccurateClinicalGroups() {
        val base = SubstanceFile(categories = emptyList(), substances = emptyList())
        val snapshot = ClinicalCatalogSnapshot(
            moieties = listOf(
                ActiveMoietyDto(
                    moietyId = "moi:imatinib",
                    canonicalNameZh = "伊马替尼",
                    canonicalNameEn = "Imatinib",
                    innName = "Imatinib",
                    atcCode = "L01EA01",
                    pharmaClassCodesJson = """["KINASE_INHIBITOR"]""",
                ),
                ActiveMoietyDto(
                    moietyId = "moi:mometasone",
                    canonicalNameZh = "莫米松",
                    canonicalNameEn = "Mometasone",
                    innName = "Mometasone",
                    atcCode = "D07AC13",
                    pharmaClassCodesJson = """["TOPICAL_CORTICOSTEROID"]""",
                ),
                ActiveMoietyDto(
                    moietyId = "moi:albendazole",
                    canonicalNameZh = "阿苯达唑",
                    canonicalNameEn = "Albendazole",
                    innName = "Albendazole",
                    atcCode = "P02CA03",
                    pharmaClassCodesJson = """["ANTHELMINTIC"]""",
                ),
                ActiveMoietyDto(
                    moietyId = "moi:ferrous_sulfate",
                    canonicalNameZh = "硫酸亚铁",
                    canonicalNameEn = "Ferrous Sulfate",
                    innName = "Ferrous sulfate",
                    atcCode = "B03AA07",
                    pharmaClassCodesJson = """["ANTIANEMIC"]""",
                ),
                ActiveMoietyDto(
                    moietyId = "moi:latanoprost",
                    canonicalNameZh = "拉坦前列素",
                    canonicalNameEn = "Latanoprost",
                    innName = "Latanoprost",
                    atcCode = "S01EE01",
                    pharmaClassCodesJson = """["OPHTHALMIC"]""",
                ),
            ),
            metabolites = emptyList(),
            formulations = emptyList(),
            components = emptyList(),
            interactionRules = emptyList(),
            aliases = emptyList(),
            brandNamesByFormulationId = emptyMap(),
        )

        val mergedEn = ClinicalCatalogSubstanceAdapter.merge(base, snapshot, isZh = false)
        val cjkRegex = Regex("[\\u4E00-\\u9FFF]")

        val imatinib = mergedEn.substancesMap["Imatinib"]!!
        assertTrue(imatinib.categories.contains("oncology"))
        assertTrue(SubstanceCategoryGroups.matchesGroup(imatinib.categories, SubstanceCategoryGroups.GROUP_ID_IMMUNE_ONCOLOGY))

        val mometasone = mergedEn.substancesMap["Mometasone"]!!
        assertTrue(mometasone.categories.contains("dermatologic"))
        assertTrue(SubstanceCategoryGroups.matchesGroup(mometasone.categories, SubstanceCategoryGroups.GROUP_ID_URO_DERM_SENSORY))

        val albendazole = mergedEn.substancesMap["Albendazole"]!!
        assertTrue(albendazole.categories.contains("antiparasitic"))
        assertTrue(SubstanceCategoryGroups.matchesGroup(albendazole.categories, SubstanceCategoryGroups.GROUP_ID_ANTI_INFECTIVE))

        val ferrous = mergedEn.substancesMap["Ferrous Sulfate"]!!
        assertTrue(ferrous.categories.contains("hematologic"))
        assertTrue(SubstanceCategoryGroups.matchesGroup(ferrous.categories, SubstanceCategoryGroups.GROUP_ID_CARDIOVASCULAR_BLOOD))

        val latanoprost = mergedEn.substancesMap["Latanoprost"]!!
        assertTrue(latanoprost.categories.contains("ophthalmic-otic"))
        assertTrue(SubstanceCategoryGroups.matchesGroup(latanoprost.categories, SubstanceCategoryGroups.GROUP_ID_URO_DERM_SENSORY))

        // 英文模式下新增分类描述无中文泄漏
        for (catKey in listOf("oncology", "dermatologic", "antiparasitic", "hematologic", "ophthalmic-otic")) {
            val cat = mergedEn.categories.firstOrNull { it.name == catKey }
            assertTrue("Category $catKey should exist", cat != null)
            assertFalse("English description for $catKey leaked CJK", cjkRegex.containsMatchIn(cat!!.description))
        }
    }

    @Test
    fun groupFilterAndSort_combinesOrSubcategoriesAndAttributesAndSorting() {
        val sertraline = makeItem("Sertraline", listOf("antidepressant", "ssri", "common"), listOf("舍曲林", "Zoloft"))
        val venlafaxine = makeItem("Venlafaxine", listOf("antidepressant", "snri", "habit-forming"), listOf("文拉法辛"))
        val lithium = makeItem("Lithium", listOf("mood-stabilizer", "common"), listOf("碳酸锂"))
        val fluoxetine = makeItem("Fluoxetine", listOf("antidepressant", "ssri", "common"), listOf("氟西汀", "Prozac"))
        val items = listOf(sertraline, venlafaxine, lithium, fluoxetine)

        // 1. 多选子类采用 OR 并集（ssri + snri 命中 3 个，不含仅 mood-stabilizer 的 lithium）
        val subFiltered = SubstanceGroupViewModel.filterAndSortGroupSubstances(
            baseItems = items,
            searchText = "",
            selectedSubcategories = setOf("ssri", "snri"),
            selectedAttributes = emptySet(),
            sortMode = SubstanceSortMode.RECOMMENDED,
            recentlyUsedNames = emptyList(),
            displayNameResolver = { it.substance.name },
        )
        assertEquals(setOf("Sertraline", "Venlafaxine", "Fluoxetine"), subFiltered.map { it.substance.name }.toSet())

        // 2. 子类 OR 与 属性 AND 叠加（ssri/snri 中仅看 common）
        val attrFiltered = SubstanceGroupViewModel.filterAndSortGroupSubstances(
            baseItems = items,
            searchText = "",
            selectedSubcategories = setOf("ssri", "snri"),
            selectedAttributes = setOf("common"),
            sortMode = SubstanceSortMode.RECOMMENDED,
            recentlyUsedNames = listOf("Fluoxetine"),
            displayNameResolver = { it.substance.name },
        )
        // 最近使用的 Fluoxetine 排在最前
        assertEquals(listOf("Fluoxetine", "Sertraline"), attrFiltered.map { it.substance.name })

        // 3. 名称 A-Z 排序
        val alphaSorted = SubstanceGroupViewModel.filterAndSortGroupSubstances(
            baseItems = items,
            searchText = "",
            selectedSubcategories = emptySet(),
            selectedAttributes = emptySet(),
            sortMode = SubstanceSortMode.ALPHABETICAL,
            recentlyUsedNames = listOf("Venlafaxine"),
            displayNameResolver = { it.substance.name },
        )
        assertEquals(
            listOf("Fluoxetine", "Lithium", "Sertraline", "Venlafaxine"),
            alphaSorted.map { it.substance.name }
        )

        // 4. 别名搜索命中
        val aliasSearch = SubstanceGroupViewModel.filterAndSortGroupSubstances(
            baseItems = items,
            searchText = "prozac",
            selectedSubcategories = emptySet(),
            selectedAttributes = emptySet(),
            sortMode = SubstanceSortMode.RECOMMENDED,
            recentlyUsedNames = emptyList(),
            displayNameResolver = { it.substance.name },
        )
        assertEquals(listOf("Fluoxetine"), aliasSearch.map { it.substance.name })

        // 5. 英文界面快照（commonNames 不含中文、displayName 为英文）下输入中文通用名依然可通过等价名词典命中
        val enSnapshotFluoxetine = makeItem("Fluoxetine", listOf("antidepressant", "ssri"), listOf("Prozac"))
        val enSnapshotSertraline = makeItem("Sertraline", listOf("antidepressant", "ssri"), listOf("Zoloft"))
        val zhQueryOnEnItems = SubstanceGroupViewModel.filterAndSortGroupSubstances(
            baseItems = listOf(enSnapshotFluoxetine, enSnapshotSertraline),
            searchText = "舍曲林",
            selectedSubcategories = emptySet(),
            selectedAttributes = emptySet(),
            sortMode = SubstanceSortMode.RECOMMENDED,
            recentlyUsedNames = emptyList(),
            displayNameResolver = { it.substance.name },
        )
        assertEquals(listOf("Sertraline"), zhQueryOnEnItems.map { it.substance.name })
    }

    @Test
    fun allGroupMemberCategoriesAndAttributes_resolveBilingualDisplayNamesEvenWithHyphens() {
        val allKeys = buildSet {
            addAll(SubstanceCategoryGroups.ATTRIBUTE_CATEGORY_KEYS)
            SubstanceCategoryGroups.ALL_GROUPS.forEach { addAll(it.memberCategoryKeys) }
        }
        for (catKey in allKeys) {
            val resId = getCategoryStringRes(catKey)
            if (resId == null) {
                val zh = resolveExtraCategoryDisplayName(catKey, isZh = true)
                val en = resolveExtraCategoryDisplayName(catKey, isZh = false)
                assertNotNull("Missing ZH display name for category key '$catKey'", zh)
                assertNotNull("Missing EN display name for category key '$catKey'", en)
                assertFalse("ZH display name for '$catKey' must not fall back to raw hyphenated key", zh == catKey)
                assertFalse("EN display name for '$catKey' must not fall back to raw hyphenated key", en == catKey)
            }
        }
    }
}
