package com.isaakhanimann.journal.data.i18n

import com.isaakhanimann.journal.data.substances.AdministrationRoute
import java.util.Locale

/**
 * 常用药品计数/剂量单位与默认个人档案名的纯 JVM 双语辅助工具。
 *
 * 兼容历史已落盘中文值（如 `'片'`、`'粒'`、`profile_id = "self"` + `'本人'`），
 * 不破坏旧数据库与旧备份数据。
 */
object UnitAndProfileLocalization {

    const val DEFAULT_PROFILE_STORAGE_NAME = "本人"

    private data class UnitPair(
        val code: String,
        val zh: String,
        val en: String,
        val aliases: Set<String>,
    )

    private val unitTable: List<UnitPair> = listOf(
        UnitPair("tablet", "片", "tablet", setOf("片", "tablet", "tablets", "tab", "tabs", "片 (tablet)")),
        UnitPair("capsule", "粒", "capsule", setOf("粒", "胶囊", "capsule", "capsules", "cap", "caps")),
        UnitPair("sachet", "袋", "sachet", setOf("袋", "包", "sachet", "sachets", "packet", "packets")),
        UnitPair("ampoule", "支", "ampoule", setOf("支", "ampoule", "ampoules", "amp", "vial", "vials")),
        UnitPair("bottle", "瓶", "bottle", setOf("瓶", "bottle", "bottles")),
        UnitPair("box", "盒", "box", setOf("盒", "box", "boxes")),
        UnitPair("patch", "贴", "patch", setOf("贴", "片贴", "patch", "patches")),
        UnitPair("drop", "滴", "drop", setOf("滴", "drop", "drops")),
        UnitPair("pill", "丸", "pill", setOf("丸", "pill", "pills")),
        UnitPair("spray", "喷", "spray", setOf("喷", "按", "spray", "sprays", "puff", "puffs")),
        UnitPair("mL", "毫升", "mL", setOf("毫升", "ml", "mL")),
        UnitPair("L", "升", "L", setOf("升", "l", "L", "liter", "liters")),
        UnitPair("IU", "国际单位", "IU", setOf("国际单位", "iu", "IU")),
        UnitPair("blister", "板", "blister", setOf("板", "blister", "blisters")),
        UnitPair("pack", "盒", "pack", setOf("pack", "packs")),
        UnitPair("mg", "毫克", "mg", setOf("毫克", "mg")),
        UnitPair("mcg", "微克", "mcg", setOf("微克", "mcg", "µg", "μg", "ug")),
        UnitPair("g", "克", "g", setOf("克", "g", "gram", "grams")),
        UnitPair("seeds", "粒", "seeds", setOf("seeds", "seed", "粒 (seeds)")),
    )

    private val aliasToUnitPair: Map<String, UnitPair> = buildMap {
        for (pair in unitTable) {
            putIfAbsent(pair.code.lowercase(Locale.ROOT), pair)
            putIfAbsent(pair.zh.lowercase(Locale.ROOT), pair)
            putIfAbsent(pair.en.lowercase(Locale.ROOT), pair)
            for (alias in pair.aliases) {
                putIfAbsent(alias.lowercase(Locale.ROOT), pair)
            }
        }
    }

    private val CJK_REGEX = Regex("[\u4E00-\u9FFF]")
    private val PERCENT_ENCODED_UTF8_CJK_REGEX = Regex("%[Ee][4-9]%[89ABab][0-9A-Fa-f]%[89ABab][0-9A-Fa-f]")

    /**
     * 将常见中英文单位别名归一化为标准英文代码（如 `"片"` -> `"tablet"`、`"mg"` -> `"mg"`）。
     * 未命中的自定义单位去首尾空白后原样返回。
     */
    fun normalizeUnitCode(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val matched = aliasToUnitPair[trimmed.lowercase(Locale.ROOT)]
        return matched?.code ?: trimmed
    }

    /**
     * 按目标语言将常见单位字符串本地化展示；未知自定义单位原样透传。
     */
    fun localizeUnit(raw: String, isZh: Boolean): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val matched = aliasToUnitPair[trimmed.lowercase(Locale.ROOT)] ?: return trimmed
        return if (isZh) matched.zh else matched.en
    }

    /**
     * 解析个人档案显示名称：
     * - 当 `profileId == "self"` 且存储名称为空、`"本人"` 或 `"Self"`（忽略大小写）时，
     *   按当前语言返回 `"本人"` 或 `"Self"`；
     * - 若用户已自定义改名（或非 `self` 档案），严格原样展示。
     */
    fun resolveProfileDisplayName(
        profileId: String,
        storedName: String,
        isZh: Boolean,
    ): String {
        val trimmed = storedName.trim()
        val isDefaultSelfName = profileId == "self" && (
            trimmed.isEmpty() ||
                trimmed == "本人" ||
                trimmed.equals("self", ignoreCase = true)
            )
        return if (isDefaultSelfName) {
            if (isZh) "本人" else "Self"
        } else {
            trimmed
        }
    }

    private val ROUTE_BIOAVAILABILITY_KEYWORDS: Map<AdministrationRoute, List<String>> = mapOf(
        AdministrationRoute.ORAL to listOf("口服", "oral"),
        AdministrationRoute.SUBLINGUAL to listOf("舌下", "sublingual"),
        AdministrationRoute.BUCCAL to listOf("颊", "口腔黏膜", "口腔粘膜", "buccal"),
        AdministrationRoute.INSUFFLATED to listOf("鼻吸", "鼻腔", "鼻用", "snort", "insufflat"),
        AdministrationRoute.RECTAL to listOf("直肠", "塞肛", "肛门", "rectal"),
        AdministrationRoute.TRANSDERMAL to listOf("透皮", "经皮", "贴剂", "transdermal"),
        AdministrationRoute.SUBCUTANEOUS to listOf("皮下", "subcutaneous"),
        AdministrationRoute.INTRAMUSCULAR to listOf("肌注", "肌内", "intramuscular"),
        AdministrationRoute.INTRAVENOUS to listOf("静脉", "intravenous"),
        AdministrationRoute.SMOKED to listOf("抽吸", "烟吸", "吸食", "雾化", "smok", "vapor"),
        AdministrationRoute.INHALED to listOf("吸入", "inhal"),
    )

    fun routeBioavailabilityKeywords(route: AdministrationRoute): List<String> =
        ROUTE_BIOAVAILABILITY_KEYWORDS[route].orEmpty()

    /**
     * 判断外部参考链接是否指向中文源（含汉字、UTF-8 百分号编码中文路径或 FreeODwiki 域名）。
     */
    fun isChineseReferenceUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.contains("freeodwiki", ignoreCase = true)) return true
        if (CJK_REGEX.containsMatchIn(trimmed)) return true
        if (PERCENT_ENCODED_UTF8_CJK_REGEX.containsMatchIn(trimmed)) return true
        return false
    }

    /**
     * 构造包含明确临床作用方向（强/中度抑制或诱导）的 CYP 交互中文摘要。
     */
    fun formatCypInteractionSummaryZh(
        perpetratorZh: String,
        enzymeCode: String,
        victimZh: String,
        isInduction: Boolean,
        isStrong: Boolean,
    ): String {
        val directionZh = when {
            isInduction && isStrong -> "强诱导"
            isInduction -> "中度诱导"
            isStrong -> "强抑制"
            else -> "中度抑制"
        }
        return "$perpetratorZh $directionZh $enzymeCode，可能影响 $victimZh 代谢清除（非处方参考）"
    }
}
