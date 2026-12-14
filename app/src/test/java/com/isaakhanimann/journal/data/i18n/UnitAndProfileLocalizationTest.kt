package com.isaakhanimann.journal.data.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnitAndProfileLocalizationTest {

    @Test
    fun normalizeAndLocalizeUnit_coversAllStandardUnitsBidirectionally() {
        val cases = listOf(
            Triple("片", "tablet", "tablet"),
            Triple("粒", "capsule", "capsule"),
            Triple("袋", "sachet", "sachet"),
            Triple("支", "ampoule", "ampoule"),
            Triple("瓶", "bottle", "bottle"),
            Triple("盒", "box", "box"),
            Triple("贴", "patch", "patch"),
            Triple("滴", "drop", "drop"),
            Triple("丸", "pill", "pill"),
            Triple("喷", "spray", "spray"),
            Triple("毫升", "mL", "mL"),
            Triple("毫克", "mg", "mg"),
            Triple("微克", "mcg", "mcg"),
            Triple("克", "g", "g"),
        )

        for ((zh, en, expectedCode) in cases) {
            assertEquals("normalize zh=$zh", expectedCode, UnitAndProfileLocalization.normalizeUnitCode(zh))
            assertEquals("normalize en=$en", expectedCode, UnitAndProfileLocalization.normalizeUnitCode(en))
            assertEquals("localize zh->en ($zh)", en, UnitAndProfileLocalization.localizeUnit(zh, isZh = false))
            assertEquals("localize en->zh ($en)", zh, UnitAndProfileLocalization.localizeUnit(en, isZh = true))
            assertEquals("localize zh->zh ($zh)", zh, UnitAndProfileLocalization.localizeUnit(zh, isZh = true))
            assertEquals("localize en->en ($en)", en, UnitAndProfileLocalization.localizeUnit(en, isZh = false))
        }
    }

    @Test
    fun normalizeAndLocalizeUnit_handlesSpecialMixedLabelsAndCustomUnits() {
        assertEquals("tablet", UnitAndProfileLocalization.normalizeUnitCode("片 (tablet)"))
        assertEquals("tablet", UnitAndProfileLocalization.localizeUnit("片 (tablet)", isZh = false))
        assertEquals("seeds", UnitAndProfileLocalization.normalizeUnitCode("粒 (seeds)"))
        assertEquals("seeds", UnitAndProfileLocalization.localizeUnit("粒 (seeds)", isZh = false))
        assertEquals("mcg", UnitAndProfileLocalization.normalizeUnitCode("µg"))
        assertEquals("mL", UnitAndProfileLocalization.normalizeUnitCode("ml"))

        // Unknown custom units pass through untouched
        assertEquals("scoop", UnitAndProfileLocalization.normalizeUnitCode("  scoop  "))
        assertEquals("scoop", UnitAndProfileLocalization.localizeUnit("scoop", isZh = true))
        assertEquals("勺", UnitAndProfileLocalization.localizeUnit("勺", isZh = false))
        assertEquals("", UnitAndProfileLocalization.localizeUnit("   ", isZh = false))
    }

    @Test
    fun resolveProfileDisplayName_localizesDefaultSelfAndPreservesCustomNames() {
        assertEquals("本人", UnitAndProfileLocalization.resolveProfileDisplayName("self", "本人", isZh = true))
        assertEquals("Self", UnitAndProfileLocalization.resolveProfileDisplayName("self", "本人", isZh = false))
        assertEquals("本人", UnitAndProfileLocalization.resolveProfileDisplayName("self", "Self", isZh = true))
        assertEquals("Self", UnitAndProfileLocalization.resolveProfileDisplayName("self", "self", isZh = false))
        assertEquals("本人", UnitAndProfileLocalization.resolveProfileDisplayName("self", "", isZh = true))
        assertEquals("Self", UnitAndProfileLocalization.resolveProfileDisplayName("self", "   ", isZh = false))

        // Custom renamed self profile stays verbatim
        assertEquals("Alex", UnitAndProfileLocalization.resolveProfileDisplayName("self", "Alex", isZh = true))
        assertEquals("小明", UnitAndProfileLocalization.resolveProfileDisplayName("self", "小明", isZh = false))

        // Non-self profiles stay verbatim
        assertEquals("本人", UnitAndProfileLocalization.resolveProfileDisplayName("member-2", "本人", isZh = false))
        assertEquals("Mom", UnitAndProfileLocalization.resolveProfileDisplayName("member-3", "Mom", isZh = true))
    }

    @Test
    fun isChineseReferenceUrl_detectsFreeOdWikiAndChinesePaths() {
        assertTrue(UnitAndProfileLocalization.isChineseReferenceUrl("https://freeodwiki.org/wiki/Something"))
        assertTrue(UnitAndProfileLocalization.isChineseReferenceUrl("https://example.org/wiki/%E8%8D%AF%E7%89%A9/Test"))
        assertTrue(UnitAndProfileLocalization.isChineseReferenceUrl("https://example.org/wiki/阿司匹林"))

        assertFalse(UnitAndProfileLocalization.isChineseReferenceUrl("https://psychonautwiki.org/wiki/LSD"))
        assertFalse(UnitAndProfileLocalization.isChineseReferenceUrl("https://en.wikipedia.org/wiki/Fluoxetine"))
        assertFalse(UnitAndProfileLocalization.isChineseReferenceUrl(""))
    }
}
