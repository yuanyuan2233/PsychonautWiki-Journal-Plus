package com.isaakhanimann.journal.data.pharma

import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.MetaboliteRole
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.pharma.engine.ClinicalDoseEvent
import com.isaakhanimann.journal.data.pharma.engine.ClinicalInteractionAndSafetyEngine
import com.isaakhanimann.journal.data.pharma.engine.ClinicalPkSimulator
import com.isaakhanimann.journal.data.pharma.engine.DoseUnitConversionKind
import com.isaakhanimann.journal.data.pharma.engine.LegacySubstancePkAdapter
import com.isaakhanimann.journal.data.pharma.engine.PkModelMethodology
import com.isaakhanimann.journal.data.pharma.engine.PkModelMethodologyInfo
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.EnzymaticDdiModifier
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.SubstanceFile
import com.isaakhanimann.journal.data.substances.parse.SubstanceParser
import com.isaakhanimann.journal.ui.tabs.search.substance.PkChartMode
import com.isaakhanimann.journal.ui.tabs.search.substance.PkCurveCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

class LegacyPharmaParityAndEdgeCaseTest {

    companion object {
        private lateinit var substanceFile: SubstanceFile

        @JvmStatic
        @BeforeClass
        fun loadCatalog() {
            val assetsFile = File("src/main/assets/Substances.json")
            assertTrue("未找到 Substances.json：${assetsFile.absolutePath}", assetsFile.exists())
            substanceFile = SubstanceParser().parseSubstanceFile(assetsFile.readText(Charsets.UTF_8))
            assertTrue("药典解析结果为空", substanceFile.substances.size > 400)
        }

        private fun resolve(name: String): Substance {
            val trimmed = name.trim()
            val lower = trimmed.lowercase(Locale.ROOT)
            return substanceFile.substancesMap[trimmed]
                ?: substanceFile.substancesLowerMap[lower]
                ?: substanceFile.substanceByLowerAlias[lower]
                ?: error("药典中未找到物质：$name")
        }

        private fun pearson(a: DoubleArray, b: DoubleArray): Double {
            val ma = a.average()
            val mb = b.average()
            var num = 0.0
            var da = 0.0
            var db = 0.0
            for (i in a.indices) {
                val xa = a[i] - ma
                val xb = b[i] - mb
                num += xa * xb
                da += xa * xa
                db += xb * xb
            }
            val denom = sqrt(da * db)
            return if (denom > 1e-15) num / denom else 0.0
        }
    }

    @Test
    fun legacySubstancesKeepExactParityWithLegacyCalculatorOnRealEmulatorDrugs() {
        val realDrugs = listOf(
            "Risperidone" to 1.0,
            "卡利哌嗪" to 1.5,
            "Quetiapine" to 100.0,
            "1,4-Butanediol" to 1.0,
            "Clonazepam" to 2.0,
            "Alprazolam" to 1.0,
            "Lorazepam" to 1.0,
            "Pregabalin" to 300.0,
            "amantadine" to 600.0
        )

        for ((rawName, doseMg) in realDrugs) {
            val sub = resolve(rawName)
            val pk = sub.pharmacokinetics!!
            val adapted = LegacySubstancePkAdapter.adapt(sub, AdministrationRoute.ORAL)
            assertEquals(PkModelMethodology.LEGACY_EQUIVALENT_V1, adapted.methodology)

            val oldSim = PkCurveCalculator.simulate(pk, "Parent", "Total", PkChartMode.SINGLE_DOSE)!!
            val parentSeries = oldSim.series.first { it.isParent }
            val totalSeries = oldSim.series.firstOrNull { it.isTotalActive } ?: parentSeries
            val sampleTimes = parentSeries.points.map { it.first }

            val newSim = ClinicalPkSimulator.simulate(
                formulation = adapted.formulation,
                doses = listOf(ClinicalDoseEvent(0.0, doseMg)),
                sampleTimesHours = sampleTimes,
                primaryMoiety = adapted.moiety,
                activeMetabolites = adapted.activeMetabolites,
                methodology = adapted.methodology
            )
            assertEquals(PkModelMethodology.LEGACY_EQUIVALENT_V1, newSim.methodology)

            val oldTotal = totalSeries.points.map { it.second }.toDoubleArray()
            val newTotal = newSim.points.map { it.totalActiveExposure }.toDoubleArray()
            val oldMax = oldTotal.maxOrNull() ?: 0.0
            val newMax = newTotal.maxOrNull() ?: 0.0
            val oldNorm = oldTotal.map { it / oldMax }.toDoubleArray()
            val newNorm = newTotal.map { it / newMax }.toDoubleArray()

            val r = pearson(oldNorm, newNorm)
            val maxDiff = oldNorm.indices.maxOf { abs(oldNorm[it] - newNorm[it]) }
            assertTrue("$rawName 归一化总活性曲线相关性应 >= 0.999，实测 r=$r", r >= 0.999)
            assertTrue("$rawName 归一化总活性曲线最大偏差应 <= 0.01，实测 maxDiff=$maxDiff", maxDiff <= 0.01)
        }
    }

    @Test
    fun alcoholZeroOrderSaturationScalesClearanceWithDoseAndExcludesToxicAcetaldehyde() {
        val alcohol = resolve("Alcohol")
        val adapted = LegacySubstancePkAdapter.adapt(alcohol, AdministrationRoute.ORAL)
        assertEquals(ClinicalPkRole.ZERO_ORDER, adapted.formulation.pkRole)
        assertEquals(1, adapted.activeMetabolites.size)
        assertEquals(MetaboliteRole.TOXIC_METABOLITE, adapted.activeMetabolites.first().pharmacologicalRole)

        val times = (0..240).map { it * 0.1 }
        val sim10g = ClinicalPkSimulator.simulate(
            formulation = adapted.formulation,
            doses = listOf(ClinicalDoseEvent(0.0, 10_000.0)),
            sampleTimesHours = times,
            primaryMoiety = adapted.moiety,
            activeMetabolites = adapted.activeMetabolites,
            methodology = adapted.methodology
        )
        val sim63g = ClinicalPkSimulator.simulate(
            formulation = adapted.formulation,
            doses = listOf(ClinicalDoseEvent(0.0, 63_000.0)),
            sampleTimesHours = times,
            primaryMoiety = adapted.moiety,
            activeMetabolites = adapted.activeMetabolites,
            methodology = adapted.methodology
        )

        val peak10 = sim10g.points.maxBy { it.parentConcentration }
        val peak63 = sim63g.points.maxBy { it.parentConcentration }
        val tHalf10 = sim10g.points.first { it.timeHours > peak10.timeHours && it.parentConcentration <= peak10.parentConcentration * 0.5 }.timeHours
        val tHalf63 = sim63g.points.first { it.timeHours > peak63.timeHours && it.parentConcentration <= peak63.parentConcentration * 0.5 }.timeHours

        assertTrue(
            "零级饱和消除下 63g 乙醇半数清除时间($tHalf63 h)必须显著长于 10g($tHalf10 h)",
            tHalf63 > tHalf10 * 2.0
        )
        // 纯毒性代谢物（乙醛）保留在 metaboliteConcentrations 中，但不计入 totalActiveExposure
        val samplePt = sim63g.points[20]
        assertTrue(samplePt.metaboliteConcentrations.values.first() > 0.0)
        assertEquals(samplePt.parentConcentration, samplePt.totalActiveExposure, 1e-9)
    }

    @Test
    fun legacyAdapterBridgesCyp450ProfilesIntoClinicalInteractionEngine() {
        val pairs = listOf(
            "Fluoxetine" to "Codeine",
            "Fluoxetine" to "Risperidone",
            "Carbamazepine" to "Cariprazine",
            "Carbamazepine" to "Quetiapine",
            "Carbamazepine" to "Clonazepam",
            "Bupropion" to "Dextromethorphan"
        )
        for ((perpName, vicName) in pairs) {
            val perp = resolve(perpName)
            val vic = resolve(vicName)
            val oldFindings = EnzymaticDdiModifier.analyzeCoAdministeredSubstances(listOf(perp, vic))
            assertTrue("基线旧引擎应检出 $perpName + $vicName", oldFindings.isNotEmpty())

            val a = LegacySubstancePkAdapter.adapt(perp, AdministrationRoute.ORAL)
            val b = LegacySubstancePkAdapter.adapt(vic, AdministrationRoute.ORAL)
            val newReport = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
                activeMoieties = listOf(a.moiety, b.moiety),
                rules = emptyList()
            )
            assertTrue(
                "适配后新引擎必须检出 $perpName + $vicName 的 CYP 相互作用，实测 findings=0 (aCyp=${a.moiety.cyp450ProfileJson}, bCyp=${b.moiety.cyp450ProfileJson})",
                newReport.findings.isNotEmpty()
            )
            assertNotNull(
                "应生成受害药 $vicName 的动力学修正因子",
                newReport.kineticModifiersByMoiety[b.moiety.moietyId]
            )
        }
    }

    @Test
    fun doseUnitParsingAndProlongedNonIvIntakeWorkForRealEmulatorCases() {
        // 雷电实机：amantadine 6.0 × "100mg" = 600mg
        val amantadine = LegacySubstancePkAdapter.adaptDoseEvent(
            timeHours = 0.0,
            dose = 6.0,
            units = "100mg"
        )
        assertEquals(DoseUnitConversionKind.EXACT_MG, amantadine.conversionKind)
        assertEquals(600.0, amantadine.event.doseMg, 1e-6)

        // 雷电实机：1,4-Butanediol 1.0 mL
        val bdo = LegacySubstancePkAdapter.adaptDoseEvent(
            timeHours = 0.0,
            dose = 1.0,
            units = "mL"
        )
        assertEquals(DoseUnitConversionKind.RELATIVE_NON_MASS, bdo.conversionKind)
        assertEquals(1.0, bdo.event.doseMg, 1e-6)

        // 非 IV 持续摄入区间（口服慢饮 2h）不应被静默忽略，达峰应晚于瞬时口服
        val pregabalin = LegacySubstancePkAdapter.adapt(resolve("Pregabalin"), AdministrationRoute.ORAL)
        val times = (0..120).map { it * 0.1 }
        val instantSim = ClinicalPkSimulator.simulate(
            formulation = pregabalin.formulation,
            doses = listOf(ClinicalDoseEvent(0.0, 300.0, infusionDurationHours = 0.0)),
            sampleTimesHours = times,
            primaryMoiety = pregabalin.moiety,
            methodology = pregabalin.methodology
        )
        val slowSim = ClinicalPkSimulator.simulate(
            formulation = pregabalin.formulation,
            doses = listOf(ClinicalDoseEvent(0.0, 300.0, infusionDurationHours = 2.0)),
            sampleTimesHours = times,
            primaryMoiety = pregabalin.moiety,
            methodology = pregabalin.methodology
        )
        val instantPeak = instantSim.points.maxBy { it.parentConcentration }
        val slowPeak = slowSim.points.maxBy { it.parentConcentration }
        assertTrue("2h 持续口服达峰(${slowPeak.timeHours}h)应晚于瞬时口服(${instantPeak.timeHours}h)", slowPeak.timeHours > instantPeak.timeHours + 0.5)
        assertTrue("2h 持续口服峰浓度(${slowPeak.parentConcentration})应低于瞬时口服(${instantPeak.parentConcentration})", slowPeak.parentConcentration < instantPeak.parentConcentration)
    }

    @Test
    fun fullCatalog488SubstancesPassSafetyAndRoleInvariants() {
        var totalPairs = 0
        for (sub in substanceFile.substances) {
            val pk = sub.pharmacokinetics
            val routes = if (sub.roas.isNotEmpty()) sub.roas.map { it.route } else listOf(AdministrationRoute.ORAL)
            for (route in routes) {
                totalPairs++
                val adapted = LegacySubstancePkAdapter.adapt(sub, route)
                if (pk != null) {
                    if (pk.pkRole == "IRREVERSIBLE_PD") {
                        assertEquals("${sub.name} IRREVERSIBLE_PD 不得丢失", ClinicalPkRole.IRREVERSIBLE_INHIBITOR, adapted.formulation.pkRole)
                    }
                    if (pk.pkRole == "ZERO_ORDER") {
                        assertEquals("${sub.name} ZERO_ORDER 不得丢失", ClinicalPkRole.ZERO_ORDER, adapted.formulation.pkRole)
                    }
                    if (pk.pkRole == "PRODRUG" && adapted.activeMetabolites.isNotEmpty()) {
                        assertTrue(
                            "${sub.name} 前药应至少包含 1 个 PRODRUG_ACTIVE 代谢物",
                            adapted.activeMetabolites.any { it.pharmacologicalRole == MetaboliteRole.PRODRUG_ACTIVE }
                        )
                    }
                    if (pk.pkRole == "DEPOT_FLIP_FLOP" && route == AdministrationRoute.ORAL) {
                        assertEquals("${sub.name} 口服途径不得误标为 DEPOT", ReleaseMechanism.IR, adapted.formulation.releaseMechanism)
                    }
                }
                val sim = ClinicalPkSimulator.simulate(
                    formulation = adapted.formulation,
                    doses = listOf(ClinicalDoseEvent(0.0, 100.0)),
                    sampleTimesHours = listOf(0.0, 0.5, 1.0, 2.0, 4.0, 8.0, 24.0),
                    primaryMoiety = adapted.moiety,
                    activeMetabolites = adapted.activeMetabolites,
                    methodology = adapted.methodology
                )
                assertTrue("${sub.name}($route) 存在非有限输出", sim.points.all { it.parentConcentration.isFinite() && it.totalActiveExposure.isFinite() })
                if (adapted.formulation.pkRole != ClinicalPkRole.DEPOT_FLIP_FLOP && sim.resolvedKaHoursInv != null) {
                    assertTrue(
                        "${sub.name}($route) 非 Depot 物质误入极端慢吸收翻转：ka=${sim.resolvedKaHoursInv}, ke=${sim.resolvedKeHoursInv}",
                        sim.resolvedKaHoursInv >= sim.resolvedKeHoursInv
                    )
                }
            }
        }
        assertTrue("全药典组合数应大于 600，实测 $totalPairs", totalPairs > 600)

        // 专项确认：Fentanyl 透皮采用 20h 表观半衰期，Cariprazine 中文名正确保留
        val fentanylTd = LegacySubstancePkAdapter.adapt(resolve("Fentanyl"), AdministrationRoute.TRANSDERMAL)
        assertEquals(20.0, fentanylTd.formulation.halfLifeHours!!, 1e-6)
        val cariprazine = LegacySubstancePkAdapter.adapt(resolve("Cariprazine"), AdministrationRoute.ORAL)
        assertTrue("应保留规范中文名", cariprazine.moiety.canonicalNameZh.contains("卡利哌嗪"))
    }

    @Test
    fun newClinicalCompartmentMethodologyDecouplesFormationFractionAndPotencyWeight() {
        val formulation = ClinicalFormulationDto(
            formulationId = "frm:new_clinical_drug:ir",
            genericNameZh = "新型临床测试药",
            dosageForm = "片剂",
            releaseMechanism = ReleaseMechanism.IR,
            route = "ORAL",
            halfLifeHours = 4.0,
            tmaxHours = 1.0,
            bioavailabilityFraction = 0.8
        )
        val met = ActiveMetaboliteDto(
            metaboliteId = "met:active_1",
            parentMoietyId = "moi:new_drug",
            nameZh = "活性代谢物A",
            formationFraction = 0.4,
            halfLifeHours = 12.0,
            potencyWeight = 1.5,
            exposureRatio = 1.0,
            pharmacologicalRole = MetaboliteRole.ACTIVE_METABOLITE
        )
        val res = ClinicalPkSimulator.simulate(
            formulation = formulation,
            doses = listOf(ClinicalDoseEvent(0.0, 100.0)),
            sampleTimesHours = listOf(0.0, 1.0, 4.0, 12.0, 24.0),
            activeMetabolites = listOf(met),
            methodology = PkModelMethodology.CLINICAL_COMPARTMENT_V2
        )
        assertEquals(PkModelMethodology.CLINICAL_COMPARTMENT_V2, res.methodology)
        val pt12 = res.points.first { it.timeHours == 12.0 }
        val metConc = pt12.metaboliteConcentrations["met:active_1"]!!
        assertEquals(pt12.parentConcentration + metConc * 1.5, pt12.totalActiveExposure, 1e-9)

        // 校验全部模型口径均有完整资源绑定与英文兜底文案
        for (m in PkModelMethodology.entries) {
            val copy = PkModelMethodologyInfo.copyFor(m)
            assertTrue(copy.badgeRes != 0 && copy.summaryRes != 0 && copy.detailRes != 0)
            assertTrue(copy.badgeEn.isNotBlank() && copy.detailEn.isNotBlank())
        }
    }
}
