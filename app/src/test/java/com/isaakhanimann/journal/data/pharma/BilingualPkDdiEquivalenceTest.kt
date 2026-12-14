package com.isaakhanimann.journal.data.pharma

import com.isaakhanimann.journal.data.catalog.MetaboliteRole
import com.isaakhanimann.journal.data.pharma.engine.LegacySubstancePkAdapter
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.EnzymaticDdiModifier
import com.isaakhanimann.journal.data.substances.classes.ActiveMetabolite
import com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.parse.SubstanceParser
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * 中英双语药典 PK 与 CYP DDI 严格算法等价测试：
 * 验证全量 243 种含 PK 参数的物质在中文视图与英文覆盖层视图下，
 * 经 EnzymaticDdiModifier 与 LegacySubstancePkAdapter 计算出的规则与参数 100% 一致。
 */
class BilingualPkDdiEquivalenceTest {

    private fun resolveAssetFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/$name"),
            File("app/src/main/assets/$name"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("Asset $name not found from ${File(".").absolutePath}")
    }

    @Test
    fun allPkSubstances_produceIdenticalCypAndPkBundlesInChineseAndEnglish() {
        val parser = SubstanceParser()
        val zhFile = parser.parseSubstanceFile(resolveAssetFile("Substances.json").readText(Charsets.UTF_8))
        val enOriginal = parser.parseSubstanceFile(resolveAssetFile("Substances.original.json").readText(Charsets.UTF_8))
        val enFile = SubstanceRepository.mergeEnglishOverlay(baseFile = zhFile, englishOriginal = enOriginal)

        assertEquals(zhFile.substances.size, enFile.substances.size)

        val pkPairs = zhFile.substances.zip(enFile.substances)
            .filter { (zh, _) -> zh.pharmacokinetics != null }

        assertTrue("Expected at least 240 PK substances, got ${pkPairs.size}", pkPairs.size >= 240)

        val diffs = mutableListOf<String>()
        val originalLocale = Locale.getDefault()
        try {
            for ((zhSub, enSub) in pkPairs) {
                assertEquals(zhSub.name, enSub.name)

                Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
                val zhCyp = EnzymaticDdiModifier.extractStructuredCypProfile(zhSub)

                Locale.setDefault(Locale.US)
                val enCyp = EnzymaticDdiModifier.extractStructuredCypProfile(enSub)

                if (zhCyp.substrates.toSet() != enCyp.substrates.toSet()) {
                    diffs += "${zhSub.name}: substrates zh=${zhCyp.substrates} vs en=${enCyp.substrates}"
                }
                if (zhCyp.strongInhibitors.toSet() != enCyp.strongInhibitors.toSet()) {
                    diffs += "${zhSub.name}: strongInhibitors zh=${zhCyp.strongInhibitors} vs en=${enCyp.strongInhibitors}"
                }
                if (zhCyp.moderateInhibitors.toSet() != enCyp.moderateInhibitors.toSet()) {
                    diffs += "${zhSub.name}: moderateInhibitors zh=${zhCyp.moderateInhibitors} vs en=${enCyp.moderateInhibitors}"
                }
                if (zhCyp.strongInducers.toSet() != enCyp.strongInducers.toSet()) {
                    diffs += "${zhSub.name}: strongInducers zh=${zhCyp.strongInducers} vs en=${enCyp.strongInducers}"
                }
                if (zhCyp.moderateInducers.toSet() != enCyp.moderateInducers.toSet()) {
                    diffs += "${zhSub.name}: moderateInducers zh=${zhCyp.moderateInducers} vs en=${enCyp.moderateInducers}"
                }

                val routes = zhSub.roas.map { it.route }.ifEmpty { listOf(AdministrationRoute.ORAL) }
                for (route in routes) {
                    Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
                    val zhBundle = LegacySubstancePkAdapter.adapt(zhSub, route)

                    Locale.setDefault(Locale.US)
                    val enBundle = LegacySubstancePkAdapter.adapt(enSub, route)

                    if (zhBundle.formulation.pkRole != enBundle.formulation.pkRole) {
                        diffs += "${zhSub.name}[$route]: pkRole zh=${zhBundle.formulation.pkRole} vs en=${enBundle.formulation.pkRole}"
                    }
                    if (zhBundle.formulation.halfLifeHours != enBundle.formulation.halfLifeHours) {
                        diffs += "${zhSub.name}[$route]: halfLife zh=${zhBundle.formulation.halfLifeHours} vs en=${enBundle.formulation.halfLifeHours}"
                    }
                    if (zhBundle.formulation.tmaxHours != enBundle.formulation.tmaxHours) {
                        diffs += "${zhSub.name}[$route]: tmax zh=${zhBundle.formulation.tmaxHours} vs en=${enBundle.formulation.tmaxHours}"
                    }
                    if (zhBundle.activeMetabolites.size != enBundle.activeMetabolites.size) {
                        diffs += "${zhSub.name}[$route]: metabolite count zh=${zhBundle.activeMetabolites.size} vs en=${enBundle.activeMetabolites.size}"
                    } else {
                        for (i in zhBundle.activeMetabolites.indices) {
                            val zm = zhBundle.activeMetabolites[i]
                            val em = enBundle.activeMetabolites[i]
                            if (zm.pharmacologicalRole != em.pharmacologicalRole) {
                                diffs += "${zhSub.name}[$route] met[$i]: role zh=${zm.pharmacologicalRole} vs en=${em.pharmacologicalRole}"
                            }
                            if (zm.halfLifeHours != em.halfLifeHours || zm.exposureRatio != em.exposureRatio) {
                                diffs += "${zhSub.name}[$route] met[$i]: params mismatch"
                            }
                        }
                    }
                }
            }
        } finally {
            Locale.setDefault(originalLocale)
        }

        assertTrue(
            "Found ${diffs.size} bilingual PK/DDI equivalence mismatches:\n${diffs.take(30).joinToString("\n")}",
            diffs.isEmpty(),
        )
    }

    @Test
    fun englishCypAndToxicMetabolitePhrases_matchChineseParserSemantics() {
        val enSub = Substance(
            name = "SyntheticTestDrug",
            commonNames = emptyList(),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = Pharmacokinetics(
                halfLifeHours = 6.0,
                tMaxHours = 1.5,
                cypEnzymes = listOf(
                    "CYP2D6 (strong mechanism-based inhibitor; also substrate)",
                    "CYP3A4 (negligible <5%)",
                    "CYP1A2 (does not inhibit)",
                    "Non-CYP renal excretion (does not rely on CYP450)",
                ),
                activeMetabolites = listOf(
                    ActiveMetabolite(
                        name = "Normetabolite-X",
                        halfLifeHours = 12.0,
                        pharmacologicalRole = "Toxic metabolite only; negligible analgesic benefit and risk of cardiac sodium channel block",
                    ),
                ),
            ),
        )

        val cyp = EnzymaticDdiModifier.extractStructuredCypProfile(enSub)
        assertEquals(setOf("CYP2D6"), cyp.strongInhibitors.toSet())
        assertTrue("CYP2D6 should be detected as substrate", "CYP2D6" in cyp.substrates)
        assertTrue("CYP3A4 negligible should be skipped", "CYP3A4" !in cyp.substrates)
        assertTrue("CYP1A2 does not inhibit should not be inhibitor", "CYP1A2" !in cyp.moderateInhibitors)

        val bundle = LegacySubstancePkAdapter.adapt(enSub, AdministrationRoute.ORAL)
        assertEquals(1, bundle.activeMetabolites.size)
        assertEquals(MetaboliteRole.TOXIC_METABOLITE, bundle.activeMetabolites.first().pharmacologicalRole)
    }
}
