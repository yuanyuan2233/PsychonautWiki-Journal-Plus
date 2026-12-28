package com.isaakhanimann.journal.ui.tabs.search.groups

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Biotech
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.LocalPharmacy
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.substances.classes.SubstanceWithCategories
import java.util.Locale

enum class SubstanceGroupSection {
    PSYCHOACTIVE,
    CLINICAL,
}

enum class SubstanceSortMode {
    RECOMMENDED,
    ALPHABETICAL,
}

data class SubstanceGroupDefinition(
    val id: String,
    val section: SubstanceGroupSection,
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
    val accentColor: Color,
    val icon: ImageVector,
    val memberCategoryKeys: Set<String>,
    val isFallbackGroup: Boolean = false,
)

data class SubstanceGroupSummary(
    val definition: SubstanceGroupDefinition,
    val count: Int,
)

object SubstanceCategoryGroups {

    const val GROUP_ID_CUSTOM = "special_custom"
    const val GROUP_ID_ALL = "special_all"

    const val GROUP_ID_PSYCHEDELIC = "psychedelic"
    const val GROUP_ID_STIMULANT = "stimulant"
    const val GROUP_ID_ENTACTOGEN = "entactogen"
    const val GROUP_ID_DEPRESSANT = "depressant"
    const val GROUP_ID_DISSOCIATIVE_DELIRIANT = "dissociative_deliriant"
    const val GROUP_ID_OPIOID = "opioid"
    const val GROUP_ID_CANNABINOID = "cannabinoid"
    const val GROUP_ID_NOOTROPIC = "nootropic"

    const val GROUP_ID_PSYCHIATRY_NEURO = "psychiatry_neuro"
    const val GROUP_ID_ENDOCRINE_HRT = "endocrine_hrt"
    const val GROUP_ID_ANALGESIC_ANTI_INFLAM = "analgesic_anti_inflam"
    const val GROUP_ID_CARDIOVASCULAR_BLOOD = "cardiovascular_blood"
    const val GROUP_ID_ANTI_INFECTIVE = "anti_infective"
    const val GROUP_ID_GI_METABOLIC = "gi_metabolic"
    const val GROUP_ID_RESPIRATORY_ALLERGY = "respiratory_allergy"
    const val GROUP_ID_IMMUNE_ONCOLOGY = "immune_oncology"
    const val GROUP_ID_URO_DERM_SENSORY = "uro_derm_sensory"
    const val GROUP_ID_SUPPLEMENTS_OTHER = "supplements_other"

    /**
     * 属性与来源标签：不参与 18 大类归属判定，单独抽离为属性筛选器与轻量徽标。
     */
    val ATTRIBUTE_CATEGORY_ORDER: List<String> = listOf(
        "common",
        "habit-forming",
        "research-chemical",
        "tentative",
        "clinical",
    )

    val ATTRIBUTE_CATEGORY_KEYS: Set<String> = ATTRIBUTE_CATEGORY_ORDER.toSet()

    val ALL_GROUPS: List<SubstanceGroupDefinition> = listOf(
        // ======================== 精神活性大类 (8) ========================
        SubstanceGroupDefinition(
            id = GROUP_ID_PSYCHEDELIC,
            section = SubstanceGroupSection.PSYCHOACTIVE,
            titleRes = R.string.substance_group_psychedelic,
            subtitleRes = R.string.substance_group_sub_psychedelic,
            accentColor = Color(0xFF9C27B0),
            icon = Icons.Outlined.AutoAwesome,
            memberCategoryKeys = setOf("psychedelic", "hallucinogen", "oneirogen"),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_STIMULANT,
            section = SubstanceGroupSection.PSYCHOACTIVE,
            titleRes = R.string.substance_group_stimulant,
            subtitleRes = R.string.substance_group_sub_stimulant,
            accentColor = Color(0xFFEF6C00),
            icon = Icons.Outlined.Bolt,
            memberCategoryKeys = setOf("stimulant", "eugeroic", "wakefulness", "adhd"),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_ENTACTOGEN,
            section = SubstanceGroupSection.PSYCHOACTIVE,
            titleRes = R.string.substance_group_entactogen,
            subtitleRes = R.string.substance_group_sub_entactogen,
            accentColor = Color(0xFFD81B60),
            icon = Icons.Outlined.FavoriteBorder,
            memberCategoryKeys = setOf("entactogen"),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_DEPRESSANT,
            section = SubstanceGroupSection.PSYCHOACTIVE,
            titleRes = R.string.substance_group_depressant,
            subtitleRes = R.string.substance_group_sub_depressant,
            accentColor = Color(0xFF3949AB),
            icon = Icons.Outlined.Bedtime,
            memberCategoryKeys = setOf(
                "depressant",
                "benzodiazepine",
                "barbiturate",
                "sedative",
                "hypnotic",
                "z-drug",
                "anxiolytic",
            ),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_DISSOCIATIVE_DELIRIANT,
            section = SubstanceGroupSection.PSYCHOACTIVE,
            titleRes = R.string.substance_group_dissociative_deliriant,
            subtitleRes = R.string.substance_group_sub_dissociative_deliriant,
            accentColor = Color(0xFF5E35B1),
            icon = Icons.Outlined.Science,
            memberCategoryKeys = setOf("dissociative", "deliriant"),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_OPIOID,
            section = SubstanceGroupSection.PSYCHOACTIVE,
            titleRes = R.string.substance_group_opioid,
            subtitleRes = R.string.substance_group_sub_opioid,
            accentColor = Color(0xFFC62828),
            icon = Icons.Outlined.LocalPharmacy,
            memberCategoryKeys = setOf("opioid"),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_CANNABINOID,
            section = SubstanceGroupSection.PSYCHOACTIVE,
            titleRes = R.string.substance_group_cannabinoid,
            subtitleRes = R.string.substance_group_sub_cannabinoid,
            accentColor = Color(0xFF2E7D32),
            icon = Icons.Outlined.Eco,
            memberCategoryKeys = setOf("cannabinoid"),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_NOOTROPIC,
            section = SubstanceGroupSection.PSYCHOACTIVE,
            titleRes = R.string.substance_group_nootropic,
            subtitleRes = R.string.substance_group_sub_nootropic,
            accentColor = Color(0xFF00838F),
            icon = Icons.Outlined.Psychology,
            memberCategoryKeys = setOf("nootropic"),
        ),

        // ======================== 临床与专科大类 (10) ========================
        SubstanceGroupDefinition(
            id = GROUP_ID_PSYCHIATRY_NEURO,
            section = SubstanceGroupSection.CLINICAL,
            titleRes = R.string.substance_group_psychiatry_neuro,
            subtitleRes = R.string.substance_group_sub_psychiatry_neuro,
            accentColor = Color(0xFF1565C0),
            icon = Icons.Outlined.Psychology,
            memberCategoryKeys = setOf(
                "antidepressant",
                "ssri",
                "snri",
                "tca",
                "maoi",
                "ndri",
                "nassa",
                "sari",
                "multimodal",
                "melatonergic",
                "antipsychotic",
                "atypical-antipsychotic",
                "typical-antipsychotic",
                "mood-stabilizer",
                "anticonvulsant",
                "antiepileptic",
                "antiparkinsonian",
                "antimigraine",
            ),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_ENDOCRINE_HRT,
            section = SubstanceGroupSection.CLINICAL,
            titleRes = R.string.substance_group_endocrine_hrt,
            subtitleRes = R.string.substance_group_sub_endocrine_hrt,
            accentColor = Color(0xFFAB47BC),
            icon = Icons.Outlined.Biotech,
            memberCategoryKeys = setOf(
                "hrt",
                "estrogen",
                "antiandrogen",
                "progestin",
                "androgen",
                "gnrh-agonist",
                "hormone",
                "endocrine",
            ),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_ANALGESIC_ANTI_INFLAM,
            section = SubstanceGroupSection.CLINICAL,
            titleRes = R.string.substance_group_analgesic_anti_inflam,
            subtitleRes = R.string.substance_group_sub_analgesic_anti_inflam,
            accentColor = Color(0xFFF4511E),
            icon = Icons.Outlined.Healing,
            memberCategoryKeys = setOf(
                "analgesic",
                "anti-inflammatory",
                "muscle-relaxant",
                "anesthetic",
            ),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_CARDIOVASCULAR_BLOOD,
            section = SubstanceGroupSection.CLINICAL,
            titleRes = R.string.substance_group_cardiovascular_blood,
            subtitleRes = R.string.substance_group_sub_cardiovascular_blood,
            accentColor = Color(0xFFE53935),
            icon = Icons.Outlined.MonitorHeart,
            memberCategoryKeys = setOf(
                "cardiovascular",
                "antihypertensive",
                "anticoagulant",
                "antiplatelet",
                "lipid-lowering",
                "hematologic",
            ),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_ANTI_INFECTIVE,
            section = SubstanceGroupSection.CLINICAL,
            titleRes = R.string.substance_group_anti_infective,
            subtitleRes = R.string.substance_group_sub_anti_infective,
            accentColor = Color(0xFF43A047),
            icon = Icons.Outlined.BugReport,
            memberCategoryKeys = setOf(
                "antibiotic",
                "antiviral",
                "antifungal",
                "antiparasitic",
            ),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_GI_METABOLIC,
            section = SubstanceGroupSection.CLINICAL,
            titleRes = R.string.substance_group_gi_metabolic,
            subtitleRes = R.string.substance_group_sub_gi_metabolic,
            accentColor = Color(0xFF00897B),
            icon = Icons.Outlined.Medication,
            memberCategoryKeys = setOf(
                "gastrointestinal",
                "antidiabetic",
                "antidiarrheal",
            ),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_RESPIRATORY_ALLERGY,
            section = SubstanceGroupSection.CLINICAL,
            titleRes = R.string.substance_group_respiratory_allergy,
            subtitleRes = R.string.substance_group_sub_respiratory_allergy,
            accentColor = Color(0xFF039BE5),
            icon = Icons.Outlined.Air,
            memberCategoryKeys = setOf("respiratory", "antihistamine"),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_IMMUNE_ONCOLOGY,
            section = SubstanceGroupSection.CLINICAL,
            titleRes = R.string.substance_group_immune_oncology,
            subtitleRes = R.string.substance_group_sub_immune_oncology,
            accentColor = Color(0xFF6A1B9A),
            icon = Icons.Outlined.Shield,
            memberCategoryKeys = setOf("immunosuppressant", "oncology", "antidote"),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_URO_DERM_SENSORY,
            section = SubstanceGroupSection.CLINICAL,
            titleRes = R.string.substance_group_uro_derm_sensory,
            subtitleRes = R.string.substance_group_sub_uro_derm_sensory,
            accentColor = Color(0xFF00ACC1),
            icon = Icons.Outlined.Visibility,
            memberCategoryKeys = setOf("urologic", "dermatologic", "ophthalmic-otic"),
        ),
        SubstanceGroupDefinition(
            id = GROUP_ID_SUPPLEMENTS_OTHER,
            section = SubstanceGroupSection.CLINICAL,
            titleRes = R.string.substance_group_supplements_other,
            subtitleRes = R.string.substance_group_sub_supplements_other,
            accentColor = Color(0xFF689F38),
            icon = Icons.Outlined.Spa,
            memberCategoryKeys = setOf("vitamin-supplement", "tcm-compound"),
            isFallbackGroup = true,
        ),
    )

    private val GROUPS_BY_ID: Map<String, SubstanceGroupDefinition> = ALL_GROUPS.associateBy { it.id }

    private val NON_FALLBACK_GROUPS: List<SubstanceGroupDefinition> =
        ALL_GROUPS.filterNot { it.isFallbackGroup }

    private val FALLBACK_GROUP: SubstanceGroupDefinition =
        ALL_GROUPS.first { it.isFallbackGroup }

    private val CATEGORY_TO_GROUPS: Map<String, List<SubstanceGroupDefinition>> = buildMap {
        val mutable = HashMap<String, MutableList<SubstanceGroupDefinition>>()
        for (group in ALL_GROUPS) {
            for (catKey in group.memberCategoryKeys) {
                mutable.getOrPut(catKey) { ArrayList() }.add(group)
            }
        }
        putAll(mutable)
    }

    fun normalizeCategoryKey(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace(' ', '-')

    fun isAttributeCategory(rawCategory: String): Boolean =
        normalizeCategoryKey(rawCategory) in ATTRIBUTE_CATEGORY_KEYS

    fun getGroupById(groupId: String): SubstanceGroupDefinition? = GROUPS_BY_ID[groupId]

    /**
     * 解析一种物质归属的所有一级大类（允许跨大类多归属）：
     * - 忽略属性/来源标签（common、habit-forming、research-chemical、tentative、clinical）；
     * - 若命中明确药理/临床标签，返回所有命中的大类；
     * - 若未命中任何大类（包括无标签、仅有属性标签或未来扩展包引入未映射标签），兜底归入「补剂、中成药与其他」。
     */
    fun resolveGroupsForCategories(rawCategories: Collection<String>): List<SubstanceGroupDefinition> {
        if (rawCategories.isEmpty()) return listOf(FALLBACK_GROUP)
        val matched = LinkedHashSet<SubstanceGroupDefinition>()
        for (raw in rawCategories) {
            val norm = normalizeCategoryKey(raw)
            if (norm.isEmpty() || norm in ATTRIBUTE_CATEGORY_KEYS) continue
            val mappedGroups = CATEGORY_TO_GROUPS[norm]
            if (mappedGroups != null) {
                matched.addAll(mappedGroups)
            }
        }
        if (matched.isEmpty()) {
            matched.add(FALLBACK_GROUP)
        }
        return matched.toList()
    }

    fun matchesGroup(rawCategories: Collection<String>, groupId: String): Boolean {
        if (groupId == GROUP_ID_ALL) return true
        val resolved = resolveGroupsForCategories(rawCategories)
        return resolved.any { it.id == groupId }
    }

    fun buildGroupSummaries(
        allSubstances: List<SubstanceWithCategories>
    ): List<SubstanceGroupSummary> {
        val counts = HashMap<String, Int>(ALL_GROUPS.size * 2)
        for (item in allSubstances) {
            val groups = resolveGroupsForCategories(item.substance.categories)
            for (group in groups) {
                counts[group.id] = (counts[group.id] ?: 0) + 1
            }
        }
        return ALL_GROUPS.map { def ->
            SubstanceGroupSummary(
                definition = def,
                count = counts[def.id] ?: 0
            )
        }
    }

    /**
     * 提取某个大类内实际存在的二级细分标签（按物质数量降序），自动排除属性标签。
     * 对于兜底大类，还会动态收录任何未映射的新扩展包细分类标签。
     */
    fun extractSubcategoriesForGroup(
        groupSubstances: List<SubstanceWithCategories>,
        groupId: String,
    ): List<String> {
        val groupDef = GROUPS_BY_ID[groupId]
        val counts = LinkedHashMap<String, Int>()
        val originalNameByNorm = HashMap<String, String>()

        for (item in groupSubstances) {
            val seenInSubstance = HashSet<String>()
            for (cat in item.categories) {
                val norm = normalizeCategoryKey(cat.name)
                if (norm.isEmpty() || norm in ATTRIBUTE_CATEGORY_KEYS) continue
                val belongsToThisGroup = when {
                    groupDef == null -> true // GROUP_ID_ALL
                    groupDef.isFallbackGroup -> {
                        norm in groupDef.memberCategoryKeys ||
                            NON_FALLBACK_GROUPS.none { norm in it.memberCategoryKeys }
                    }
                    else -> norm in groupDef.memberCategoryKeys
                }
                if (!belongsToThisGroup) continue
                if (seenInSubstance.add(norm)) {
                    counts[norm] = (counts[norm] ?: 0) + 1
                    originalNameByNorm.putIfAbsent(norm, cat.name)
                }
            }
        }
        return counts.entries
            .sortedByDescending { it.value }
            .map { originalNameByNorm[it.key] ?: it.key }
    }

    /**
     * 提取当前列表实际存在的属性标签（按固定优先顺序）。
     */
    fun extractAvailableAttributes(substances: List<SubstanceWithCategories>): List<String> {
        val present = HashSet<String>()
        for (item in substances) {
            for (cat in item.substance.categories) {
                val norm = normalizeCategoryKey(cat)
                if (norm in ATTRIBUTE_CATEGORY_KEYS) {
                    present.add(norm)
                }
            }
        }
        return ATTRIBUTE_CATEGORY_ORDER.filter { it in present }
    }

    /**
     * 过滤掉属性标签，返回更适合展示在卡片上的核心药理/临床分类胶囊（优先非属性，不足时保留首个标签）。
     */
    fun primaryDisplayCategories(
        categories: List<com.isaakhanimann.journal.ui.tabs.search.CategoryModel>,
        maxCount: Int = 3
    ): Pair<List<com.isaakhanimann.journal.ui.tabs.search.CategoryModel>, Int> {
        val nonAttr = categories.filterNot { isAttributeCategory(it.name) }
        val source = if (nonAttr.isNotEmpty()) nonAttr else categories
        val visible = source.take(maxCount)
        val overflow = (source.size - visible.size).coerceAtLeast(0)
        return visible to overflow
    }
}
