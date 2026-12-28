package com.isaakhanimann.journal.data.room.experiences.entities

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 基于色相环最大化最小间隔（Maximin Circular Hue Distance）的自动选色器。
 *
 * 目标：为新药物或时间轴笔记自动选择一个与用户已有颜色色相相差较大、视觉区分度高的颜色，
 * 同时兼容 51 种预设 [AdaptiveColor] 与用户自定义的十六进制 [AppColor]。
 */
object DistinctColorSelector {

    /** 低于此饱和度的颜色视作灰系（无明显色相），不参与色相角距离约束 */
    private const val CHROMATIC_SATURATION_THRESHOLD = 0.12f

    /** 当推荐主色（12 色）中所有未使用颜色的最大最小色相间隔均小于该阈值时，扩展至全量 51 色池 */
    private const val PREFERRED_POOL_MIN_HUE_GAP_DEG = 25f

    /** 色相最优容忍带：与最优色相间隔相差在此角度内的候选色视为同梯队，再按饱和度/全局分布及随机性挑选 */
    private const val PRIMARY_HUE_TOLERANCE_DEG = 12f

    /** 次级综合分最优容忍带，用于在对称空档间保留适度随机性 */
    private const val SECONDARY_SCORE_TOLERANCE = 6f

    /**
     * 从预设 [AdaptiveColor] 中选择一个与已有颜色色相差距最大的颜色。
     *
     * @param usedColors 全局已使用的颜色列表（例如所有已有 `SubstanceCompanion` 的颜色）。
     * @param priorityUsedColors 需重点避开的颜色列表（例如同一条体验中已出现的药物颜色）。
     * @param preferPreferredColors 是否优先从 12 种基础主色（`isPreferred = true`）中选取。
     * @param random 随机数源，便于单元测试注入确定性种子。
     */
    fun pickMostDistinctColor(
        usedColors: Collection<AppColor>,
        priorityUsedColors: Collection<AppColor> = emptyList(),
        preferPreferredColors: Boolean = true,
        random: Random = Random.Default
    ): AppColor {
        val allPresets = AdaptiveColor.entries.map { AppColor(it) }
        val usedKeys = buildUsedColorKeys(usedColors + priorityUsedColors)
        val unusedAll = allPresets.filterNot { isUsed(it, usedKeys) }
        val unusedPreferred = unusedAll.filter { it.isPreferred }

        val usedChromatic = extractChromaticHsl(usedColors)
        val priorityChromatic = extractChromaticHsl(priorityUsedColors)

        // 尚未有任何彩色记录时，直接从最高优先级候选池随机选 1 个
        if (usedChromatic.isEmpty() && priorityChromatic.isEmpty()) {
            val initialPool = when {
                preferPreferredColors && unusedPreferred.isNotEmpty() -> unusedPreferred
                unusedAll.isNotEmpty() -> unusedAll
                else -> allPresets
            }
            return initialPool[random.nextInt(initialPool.size)]
        }

        val effectiveGlobal = usedChromatic.ifEmpty { priorityChromatic }
        val candidatePool = selectCandidatePool(
            allPresets = allPresets,
            unusedAll = unusedAll,
            unusedPreferred = unusedPreferred,
            preferPreferredColors = preferPreferredColors,
            globalChromatic = effectiveGlobal,
            priorityChromatic = priorityChromatic
        )

        val scored = candidatePool.map { candidate ->
            scoreCandidate(
                candidate = candidate,
                globalChromatic = effectiveGlobal,
                priorityChromatic = priorityChromatic
            )
        }

        val bestPrimary = scored.maxOf { it.primaryHueGap }
        val topByHue = scored.filter { it.primaryHueGap >= bestPrimary - PRIMARY_HUE_TOLERANCE_DEG }

        // 在色相拉开程度同属第一梯队的候选中，优先过滤掉偏暗/偏灰的低饱和颜色（若有高饱和替代品）
        val vividTop = topByHue.filter { it.hsl.saturation >= 0.45f }
            .ifEmpty { topByHue }

        val bestSecondary = vividTop.maxOf { it.secondaryScore }
        val finalists = vividTop.filter { it.secondaryScore >= bestSecondary - SECONDARY_SCORE_TOLERANCE }

        return finalists[random.nextInt(finalists.size)].color
    }

    /**
     * 计算两个色相角（0..360）在色相环上的最小角差（0..180）。
     */
    internal fun circularHueDistance(hueA: Float, hueB: Float): Float {
        val diff = abs(hueA - hueB) % 360f
        return min(diff, 360f - diff)
    }

    internal fun appColorToHsl(color: AppColor): HslColor {
        val composeColor = color.getComposeColor(isDarkTheme = false)
        return rgbToHsl(composeColor.red, composeColor.green, composeColor.blue)
    }

    internal data class HslColor(
        val hue: Float,
        val saturation: Float,
        val lightness: Float
    )

    private data class ScoredCandidate(
        val color: AppColor,
        val hsl: HslColor,
        val primaryHueGap: Float,
        val secondaryScore: Float
    )

    private fun selectCandidatePool(
        allPresets: List<AppColor>,
        unusedAll: List<AppColor>,
        unusedPreferred: List<AppColor>,
        preferPreferredColors: Boolean,
        globalChromatic: List<HslColor>,
        priorityChromatic: List<HslColor>
    ): List<AppColor> {
        if (unusedAll.isEmpty()) {
            return allPresets
        }
        if (!preferPreferredColors || unusedPreferred.isEmpty()) {
            return unusedAll
        }
        // 若未使用的基础主色中仍有色相间隔足够大的选项，优先保持基础主色池
        val bestPreferredGap = unusedPreferred.maxOf { candidate ->
            computePrimaryHueGap(
                hsl = appColorToHsl(candidate),
                globalChromatic = globalChromatic,
                priorityChromatic = priorityChromatic
            )
        }
        return if (bestPreferredGap >= PREFERRED_POOL_MIN_HUE_GAP_DEG) {
            unusedPreferred
        } else {
            unusedAll
        }
    }

    private fun scoreCandidate(
        candidate: AppColor,
        globalChromatic: List<HslColor>,
        priorityChromatic: List<HslColor>
    ): ScoredCandidate {
        val hsl = appColorToHsl(candidate)
        val globalMinGap = globalChromatic.minOf { circularHueDistance(hsl.hue, it.hue) }
        val primaryHueGap = computePrimaryHueGap(
            hsl = hsl,
            globalChromatic = globalChromatic,
            priorityChromatic = priorityChromatic
        )

        val avgHueGap = globalChromatic
            .map { circularHueDistance(hsl.hue, it.hue) }
            .average()
            .toFloat()

        // 当色相环较密集时，综合明度与饱和度三维差异提升视觉区分度
        val minPerceptualGap = globalChromatic.minOf { used ->
            val hueTerm = circularHueDistance(hsl.hue, used.hue) / 180f
            val satTerm = abs(hsl.saturation - used.saturation)
            val lightTerm = abs(hsl.lightness - used.lightness)
            sqrt(hueTerm * hueTerm * 0.65f + lightTerm * lightTerm * 0.25f + satTerm * satTerm * 0.10f) * 100f
        }

        val secondaryScore =
            primaryHueGap * 0.50f +
                globalMinGap * 0.20f +
                avgHueGap * 0.15f +
                minPerceptualGap * 0.10f +
                hsl.saturation * 5f

        return ScoredCandidate(
            color = candidate,
            hsl = hsl,
            primaryHueGap = primaryHueGap,
            secondaryScore = secondaryScore
        )
    }

    private fun computePrimaryHueGap(
        hsl: HslColor,
        globalChromatic: List<HslColor>,
        priorityChromatic: List<HslColor>
    ): Float {
        val globalMinGap = globalChromatic.minOf { circularHueDistance(hsl.hue, it.hue) }
        if (priorityChromatic.isEmpty()) {
            return globalMinGap
        }
        val priorityMinGap = priorityChromatic.minOf { circularHueDistance(hsl.hue, it.hue) }
        // 全局较稀疏时尽量避开所有已有药物；全局较密时优先保证当前体验内同图不撞色
        return if (globalMinGap >= PREFERRED_POOL_MIN_HUE_GAP_DEG) {
            priorityMinGap * 0.55f + globalMinGap * 0.45f
        } else {
            priorityMinGap * 0.75f + globalMinGap * 0.25f
        }
    }

    private fun extractChromaticHsl(colors: Collection<AppColor>): List<HslColor> {
        return colors
            .distinctBy { colorKey(it) }
            .map { appColorToHsl(it) }
            .filter { it.saturation >= CHROMATIC_SATURATION_THRESHOLD }
    }

    private fun buildUsedColorKeys(colors: Collection<AppColor>): Set<String> {
        val keys = HashSet<String>(colors.size * 2)
        for (color in colors) {
            keys.add(colorKey(color))
            color.adaptiveColor?.let { keys.add("ADAPTIVE:${it.name}") }
            keys.add("HEX:${color.getComposeColor(isDarkTheme = false).toHex().uppercase()}")
        }
        return keys
    }

    private fun isUsed(candidate: AppColor, usedKeys: Set<String>): Boolean {
        if (colorKey(candidate) in usedKeys) return true
        val adaptive = candidate.adaptiveColor
        if (adaptive != null && "ADAPTIVE:${adaptive.name}" in usedKeys) return true
        val hexKey = "HEX:${candidate.getComposeColor(isDarkTheme = false).toHex().uppercase()}"
        return hexKey in usedKeys
    }

    private fun colorKey(color: AppColor): String {
        return color.adaptiveColor?.let { "ADAPTIVE:${it.name}" }
            ?: "RAW:${color.rawValue.trim().uppercase()}"
    }

    private fun rgbToHsl(r: Float, g: Float, b: Float): HslColor {
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val lightness = (max + min) / 2f
        val delta = max - min
        if (delta == 0f) {
            return HslColor(hue = 0f, saturation = 0f, lightness = lightness)
        }
        val rawHue = when (max) {
            r -> ((g - b) / delta) % 6f
            g -> ((b - r) / delta) + 2f
            else -> ((r - g) / delta) + 4f
        } * 60f
        val hue = if (rawHue < 0f) rawHue + 360f else rawHue
        val denom = 1f - abs(2f * lightness - 1f)
        val saturation = if (denom <= 0f) 0f else (delta / denom).coerceIn(0f, 1f)
        return HslColor(hue = hue, saturation = saturation, lightness = lightness)
    }
}
