package com.isaakhanimann.journal.data.room.experiences.entities

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DistinctColorSelectorTest {

    @Test
    fun emptyUsedColors_picksFromPreferredColors() {
        val picked = DistinctColorSelector.pickMostDistinctColor(
            usedColors = emptyList(),
            random = Random(42)
        )
        assertTrue("空库应优先从 12 个基础主色中选取，实际为 $picked", picked.isPreferred)
    }

    @Test
    fun singleRedUsed_picksOppositeHueRegion() {
        val used = listOf(AppColor.RED)
        val redHue = DistinctColorSelector.appColorToHsl(AppColor.RED).hue
        repeat(10) { seed ->
            val picked = DistinctColorSelector.pickMostDistinctColor(
                usedColors = used,
                random = Random(seed)
            )
            val pickedHue = DistinctColorSelector.appColorToHsl(picked).hue
            val gap = DistinctColorSelector.circularHueDistance(redHue, pickedHue)
            assertTrue(
                "已有 RED(${redHue}°) 时应选色相相差很大的互补色区，实际选中 $picked(${pickedHue}°)，角差=${gap}°",
                gap >= 150f
            )
        }
    }

    @Test
    fun singleBlueUsed_prefersVividWarmHueOverLowSaturationBrown() {
        val used = listOf(AppColor.BLUE)
        val blueHue = DistinctColorSelector.appColorToHsl(AppColor.BLUE).hue
        repeat(10) { seed ->
            val picked = DistinctColorSelector.pickMostDistinctColor(
                usedColors = used,
                random = Random(seed)
            )
            val hsl = DistinctColorSelector.appColorToHsl(picked)
            val gap = DistinctColorSelector.circularHueDistance(blueHue, hsl.hue)
            assertTrue("已有 BLUE 时应选暖色高区分度颜色，实际 $picked 角差=${gap}°", gap >= 145f)
            assertTrue("同等色相空档应优先高饱和度主色而非低饱和棕灰，实际 $picked sat=${hsl.saturation}", hsl.saturation >= 0.45f)
        }
    }

    @Test
    fun consecutivePicks_spreadAcrossHueWheel() {
        val used = mutableListOf(AppColor.RED)
        val rng = Random(123)
        repeat(4) {
            val next = DistinctColorSelector.pickMostDistinctColor(
                usedColors = used,
                random = rng
            )
            assertFalse("不应重复选择已用颜色：$next", next in used)
            val nextHue = DistinctColorSelector.appColorToHsl(next).hue
            val minGap = used.minOf {
                DistinctColorSelector.circularHueDistance(
                    nextHue,
                    DistinctColorSelector.appColorToHsl(it).hue
                )
            }
            assertTrue(
                "前 5 种药物的最小色相间隔应保持足够大（>= 35°），当前已用=$used，新选=$next，minGap=${minGap}°",
                minGap >= 35f
            )
            used.add(next)
        }
    }

    @Test
    fun customHexColor_isRespectedInHueAvoidance() {
        // 用户手选自定义纯绿 #00E640（色相约 137°）
        val customGreen = AppColor("#00E640")
        val greenHue = DistinctColorSelector.appColorToHsl(customGreen).hue
        val picked = DistinctColorSelector.pickMostDistinctColor(
            usedColors = listOf(customGreen),
            random = Random(7)
        )
        val pickedHue = DistinctColorSelector.appColorToHsl(picked).hue
        val gap = DistinctColorSelector.circularHueDistance(greenHue, pickedHue)
        assertTrue(
            "自定义 Hex 绿色(${greenHue}°) 应避开绿色系、选中红/紫/粉等对侧色相，实际 $picked(${pickedHue}°)，角差=${gap}°",
            gap >= 120f
        )
    }

    @Test
    fun crowdedPreferredPool_expandsToExtendedPaletteForLargerHueGap() {
        // 12 种主色中除 BROWN(33°) 外全部用完，此时 BROWN 离 ORANGE(35°) 仅差 2°
        val used = AdaptiveColor.entries
            .filter { it.isPreferred && it != AdaptiveColor.BROWN }
            .map { AppColor(it) }

        val picked = DistinctColorSelector.pickMostDistinctColor(
            usedColors = used,
            random = Random(1)
        )
        val pickedHue = DistinctColorSelector.appColorToHsl(picked).hue
        val minGap = used.minOf {
            DistinctColorSelector.circularHueDistance(
                pickedHue,
                DistinctColorSelector.appColorToHsl(it).hue
            )
        }
        assertTrue(
            "剩余主色色相过于接近时应自动扩展至 51 色池以获得更大色相间隔（>= 30°），实际选中 $picked，minGap=${minGap}°",
            minGap >= 30f
        )
    }

    @Test
    fun priorityUsedColors_avoidsCollisionWithinCurrentExperience() {
        // 全局已用全部 12 种主色，但当前体验只有 RED(3°) 和 ORANGE(35°)
        val globalUsed = AdaptiveColor.entries.filter { it.isPreferred }.map { AppColor(it) }
        val currentExpUsed = listOf(AppColor.RED, AppColor.ORANGE)
        val picked = DistinctColorSelector.pickMostDistinctColor(
            usedColors = globalUsed,
            priorityUsedColors = currentExpUsed,
            random = Random(9)
        )
        val pickedHue = DistinctColorSelector.appColorToHsl(picked).hue
        val expMinGap = currentExpUsed.minOf {
            DistinctColorSelector.circularHueDistance(
                pickedHue,
                DistinctColorSelector.appColorToHsl(it).hue
            )
        }
        assertTrue(
            "全局较密时应优先拉开与当前体验内药物的色相（>= 120°），实际 $picked(${pickedHue}°)，expMinGap=${expMinGap}°",
            expMinGap >= 120f
        )
    }

    @Test
    fun allPresetsExhausted_stillReturnsValidColorWithoutCrash() {
        val all = AdaptiveColor.entries.map { AppColor(it) }
        val picked = DistinctColorSelector.pickMostDistinctColor(
            usedColors = all,
            random = Random(0)
        )
        assertTrue(picked.adaptiveColor != null)
    }
}
