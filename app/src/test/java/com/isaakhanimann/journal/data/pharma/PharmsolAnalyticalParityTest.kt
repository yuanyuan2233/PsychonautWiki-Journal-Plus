/*
 * Parity tests ported directly from LAPKB/pharmsol (commit 15940d9eea724d379645509950e8f493b616273f)
 * Verifies all 12 analytical compartment kernels against RK45 ODE integration on identical dosing schedules.
 */

package com.isaakhanimann.journal.data.pharma

import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.pharma.engine.ClinicalDoseEvent
import com.isaakhanimann.journal.data.pharma.engine.ClinicalPkSimulator
import com.isaakhanimann.journal.data.pharma.pharmsol.AnalyticalDegenerateEigenException
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolAnalyticalKernels
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolAnalyticalSolver
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolEvent
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolOdeSolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

class PharmsolAnalyticalParityTest {

    /**
     * 复刻 LAPKB/pharmsol SubjectInfo::InfusionDosing
     */
    private fun infusionDosingEvents(): List<PharmsolEvent> = listOf(
        PharmsolEvent.Bolus(time = 0.0, amount = 100.0, input = 0),
        PharmsolEvent.Infusion(time = 24.0, amount = 150.0, duration = 3.0, input = 0),
        PharmsolEvent.Observation(0.0),
        PharmsolEvent.Observation(1.0),
        PharmsolEvent.Observation(2.0),
        PharmsolEvent.Observation(4.0),
        PharmsolEvent.Observation(8.0),
        PharmsolEvent.Observation(12.0),
        PharmsolEvent.Observation(24.0),
        PharmsolEvent.Observation(25.0),
        PharmsolEvent.Observation(26.0),
        PharmsolEvent.Observation(27.0),
        PharmsolEvent.Observation(28.0),
        PharmsolEvent.Observation(32.0),
        PharmsolEvent.Observation(36.0)
    )

    /**
     * 复刻 LAPKB/pharmsol SubjectInfo::OralInfusionDosage
     * input=0 -> gut 室（口服），input=1 -> central 室（静推），infusion input=0 -> central rateiv[0]
     */
    private fun oralInfusionDosingEvents(): List<PharmsolEvent> = listOf(
        PharmsolEvent.Bolus(time = 0.0, amount = 100.0, input = 1),
        PharmsolEvent.Infusion(time = 24.0, amount = 150.0, duration = 3.0, input = 0),
        PharmsolEvent.Bolus(time = 48.0, amount = 100.0, input = 0),
        PharmsolEvent.Observation(0.0),
        PharmsolEvent.Observation(1.0),
        PharmsolEvent.Observation(2.0),
        PharmsolEvent.Observation(4.0),
        PharmsolEvent.Observation(8.0),
        PharmsolEvent.Observation(12.0),
        PharmsolEvent.Observation(24.0),
        PharmsolEvent.Observation(25.0),
        PharmsolEvent.Observation(26.0),
        PharmsolEvent.Observation(27.0),
        PharmsolEvent.Observation(28.0),
        PharmsolEvent.Observation(32.0),
        PharmsolEvent.Observation(36.0),
        PharmsolEvent.Observation(48.0),
        PharmsolEvent.Observation(49.0),
        PharmsolEvent.Observation(50.0),
        PharmsolEvent.Observation(52.0),
        PharmsolEvent.Observation(56.0),
        PharmsolEvent.Observation(60.0)
    )

    private fun assertSeriesMatches(
        label: String,
        odeValues: List<Double>,
        analyticalValues: List<Double>,
        maxRelative: Double = 1e-6,
        absEps: Double = 1e-6
    ) {
        assertEquals("$label 观测点数不一致", odeValues.size, analyticalValues.size)
        for (i in odeValues.indices) {
            val od = odeValues[i]
            val an = analyticalValues[i]
            assertTrue("$label 点 $i 解析解非有限值：$an", an.isFinite())
            val tol = max(absEps, maxRelative * max(abs(od), abs(an)))
            assertEquals("$label 点 $i 解析解与 ODE 偏差过大 (ode=$od, analytical=$an)", od, an, tol)
        }
    }

    @Test
    fun oneCompartmentMatchesOde() {
        val events = infusionDosingEvents()
        val params = doubleArrayOf(0.1, 1.0) // [ke, v]

        val ode = PharmsolOdeSolver(
            nStates = 1,
            nInputs = 1,
            nOutputs = 1,
            rhs = { x, p, _, rateiv, dx -> dx[0] = -p[0] * x[0] + rateiv[0] },
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[1] }
        ).simulate(events, params).map { it.prediction }

        val analytical = PharmsolAnalyticalSolver(
            nStates = 1,
            nInputs = 1,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::oneCompartment,
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[1] }
        ).simulate(events, params).map { it.prediction }

        assertSeriesMatches("one_compartment", ode, analytical)
    }

    @Test
    fun oneCompartmentClMatchesOde() {
        val events = infusionDosingEvents()
        val params = doubleArrayOf(0.1, 1.0) // [cl, v]

        val ode = PharmsolOdeSolver(
            nStates = 1,
            nInputs = 1,
            nOutputs = 1,
            rhs = { x, p, _, rateiv, dx -> dx[0] = -(p[0] / p[1]) * x[0] + rateiv[0] },
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[1] }
        ).simulate(events, params).map { it.prediction }

        val analytical = PharmsolAnalyticalSolver(
            nStates = 1,
            nInputs = 1,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::oneCompartmentCl,
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[1] }
        ).simulate(events, params).map { it.prediction }

        assertSeriesMatches("one_compartment_cl", ode, analytical)
    }

    @Test
    fun oneCompartmentWithAbsorptionMatchesOde() {
        val events = oralInfusionDosingEvents()
        val params = doubleArrayOf(1.0, 0.1, 1.0) // [ka, ke, v]

        val ode = PharmsolOdeSolver(
            nStates = 2,
            nInputs = 2,
            nOutputs = 1,
            rhs = { x, p, _, rateiv, dx ->
                dx[0] = -p[0] * x[0]
                dx[1] = p[0] * x[0] - p[1] * x[1] + rateiv[0]
            },
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[2] }
        ).simulate(events, params).map { it.prediction }

        val analytical = PharmsolAnalyticalSolver(
            nStates = 2,
            nInputs = 2,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::oneCompartmentWithAbsorption,
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[2] }
        ).simulate(events, params).map { it.prediction }

        assertSeriesMatches("one_compartment_with_absorption", ode, analytical)
    }

    @Test
    fun oneCompartmentClWithAbsorptionMatchesOde() {
        val events = oralInfusionDosingEvents()
        val params = doubleArrayOf(1.0, 0.1, 1.0) // [ka, cl, v]

        val ode = PharmsolOdeSolver(
            nStates = 2,
            nInputs = 2,
            nOutputs = 1,
            rhs = { x, p, _, rateiv, dx ->
                val ke = p[1] / p[2]
                dx[0] = -p[0] * x[0]
                dx[1] = p[0] * x[0] - ke * x[1] + rateiv[0]
            },
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[2] }
        ).simulate(events, params).map { it.prediction }

        val analytical = PharmsolAnalyticalSolver(
            nStates = 2,
            nInputs = 2,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::oneCompartmentClWithAbsorption,
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[2] }
        ).simulate(events, params).map { it.prediction }

        assertSeriesMatches("one_compartment_cl_with_absorption", ode, analytical)
    }

    @Test
    fun twoCompartmentsMatchesOde() {
        val events = infusionDosingEvents()
        val params = doubleArrayOf(0.1, 3.0, 1.0, 1.0) // [ke, kcp, kpc, v]

        val ode = PharmsolOdeSolver(
            nStates = 2,
            nInputs = 1,
            nOutputs = 1,
            rhs = { x, p, _, rateiv, dx ->
                dx[0] = rateiv[0] - p[0] * x[0] - p[1] * x[0] + p[2] * x[1]
                dx[1] = p[1] * x[0] - p[2] * x[1]
            },
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[3] }
        ).simulate(events, params).map { it.prediction }

        val analytical = PharmsolAnalyticalSolver(
            nStates = 2,
            nInputs = 1,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::twoCompartments,
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[3] }
        ).simulate(events, params).map { it.prediction }

        assertSeriesMatches("two_compartments", ode, analytical)
    }

    @Test
    fun twoCompartmentsClMatchesOde() {
        val events = infusionDosingEvents()
        val params = doubleArrayOf(0.1, 3.0, 1.0, 3.0) // [cl, q, vc, vp]

        val ode = PharmsolOdeSolver(
            nStates = 2,
            nInputs = 2,
            nOutputs = 1,
            rhs = { x, p, _, rateiv, dx ->
                val ke = p[0] / p[2]
                val kcp = p[1] / p[2]
                val kpc = p[1] / p[3]
                dx[0] = rateiv[0] - ke * x[0] - kcp * x[0] + kpc * x[1]
                dx[1] = kcp * x[0] - kpc * x[1]
            },
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[2] }
        ).simulate(events, params).map { it.prediction }

        val analytical = PharmsolAnalyticalSolver(
            nStates = 2,
            nInputs = 2,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::twoCompartmentsCl,
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[2] }
        ).simulate(events, params).map { it.prediction }

        assertSeriesMatches("two_compartments_cl", ode, analytical)
    }

    @Test
    fun twoCompartmentsWithAbsorptionMatchesOde() {
        val events = oralInfusionDosingEvents()
        val params = doubleArrayOf(0.1, 1.0, 3.0, 1.0, 1.0) // [ke, ka, kcp, kpc, v]

        val ode = PharmsolOdeSolver(
            nStates = 3,
            nInputs = 2,
            nOutputs = 1,
            rhs = { x, p, _, rateiv, dx ->
                dx[0] = -p[1] * x[0]
                dx[1] = rateiv[0] - p[0] * x[1] + p[1] * x[0] - p[2] * x[1] + p[3] * x[2]
                dx[2] = p[2] * x[1] - p[3] * x[2]
            },
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[4] }
        ).simulate(events, params).map { it.prediction }

        val analytical = PharmsolAnalyticalSolver(
            nStates = 3,
            nInputs = 2,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::twoCompartmentsWithAbsorption,
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[4] }
        ).simulate(events, params).map { it.prediction }

        assertSeriesMatches("two_compartments_with_absorption", ode, analytical)
    }

    @Test
    fun twoCompartmentsClWithAbsorptionMatchesOde() {
        val events = oralInfusionDosingEvents()
        val params = doubleArrayOf(1.0, 0.1, 3.0, 1.0, 3.0) // [ka, cl, q, vc, vp]

        val ode = PharmsolOdeSolver(
            nStates = 3,
            nInputs = 3,
            nOutputs = 1,
            rhs = { x, p, _, rateiv, dx ->
                val ka = p[0]
                val ke = p[1] / p[3]
                val kcp = p[2] / p[3]
                val kpc = p[2] / p[4]
                dx[0] = -ka * x[0]
                dx[1] = rateiv[0] - ke * x[1] + ka * x[0] - kcp * x[1] + kpc * x[2]
                dx[2] = kcp * x[1] - kpc * x[2]
            },
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[3] }
        ).simulate(events, params).map { it.prediction }

        val analytical = PharmsolAnalyticalSolver(
            nStates = 3,
            nInputs = 3,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::twoCompartmentsClWithAbsorption,
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[3] }
        ).simulate(events, params).map { it.prediction }

        assertSeriesMatches("two_compartments_cl_with_absorption", ode, analytical)
    }

    @Test
    fun threeCompartmentsAndClMatchOde() {
        val events = infusionDosingEvents()
        // CL=0.1, Q2=3.0, Q3=2.0, Vc=1.0, V2=3.0, V3=4.0 => k10=0.1, k12=3.0, k13=2.0, k21=1.0, k31=0.5
        val paramsMicro = doubleArrayOf(0.1, 3.0, 2.0, 1.0, 0.5, 1.0)
        val paramsCl = doubleArrayOf(0.1, 3.0, 2.0, 1.0, 3.0, 4.0)

        val ode = PharmsolOdeSolver(
            nStates = 3,
            nInputs = 3,
            nOutputs = 1,
            rhs = { x, p, _, rateiv, dx ->
                val k10 = p[0] / p[3]
                val k12 = p[1] / p[3]
                val k13 = p[2] / p[3]
                val k21 = p[1] / p[4]
                val k31 = p[2] / p[5]
                dx[0] = rateiv[0] - (k10 + k12 + k13) * x[0] + k21 * x[1] + k31 * x[2]
                dx[1] = k12 * x[0] - k21 * x[1]
                dx[2] = k13 * x[0] - k31 * x[2]
            },
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[3] }
        ).simulate(events, paramsCl).map { it.prediction }

        val analyticalMicro = PharmsolAnalyticalSolver(
            nStates = 3,
            nInputs = 3,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::threeCompartments,
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[5] }
        ).simulate(events, paramsMicro).map { it.prediction }

        val analyticalCl = PharmsolAnalyticalSolver(
            nStates = 3,
            nInputs = 3,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::threeCompartmentsCl,
            outputs = { x, p, _, _, y -> y[0] = x[0] / p[3] }
        ).simulate(events, paramsCl).map { it.prediction }

        assertSeriesMatches("three_compartments", ode, analyticalMicro)
        assertSeriesMatches("three_compartments_cl", ode, analyticalCl)
    }

    @Test
    fun threeCompartmentsWithAbsorptionAndClMatchOde() {
        val events = oralInfusionDosingEvents()
        val paramsMicro = doubleArrayOf(1.0, 0.1, 3.0, 2.0, 1.0, 0.5, 1.0)
        val paramsCl = doubleArrayOf(1.0, 0.1, 3.0, 2.0, 1.0, 3.0, 4.0)

        val ode = PharmsolOdeSolver(
            nStates = 4,
            nInputs = 4,
            nOutputs = 1,
            rhs = { x, p, _, rateiv, dx ->
                val ka = p[0]
                val k10 = p[1] / p[4]
                val k12 = p[2] / p[4]
                val k13 = p[3] / p[4]
                val k21 = p[2] / p[5]
                val k31 = p[3] / p[6]
                dx[0] = -ka * x[0]
                dx[1] = rateiv[0] - (k10 + k12 + k13) * x[1] + ka * x[0] + k21 * x[2] + k31 * x[3]
                dx[2] = k12 * x[1] - k21 * x[2]
                dx[3] = k13 * x[1] - k31 * x[3]
            },
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[4] }
        ).simulate(events, paramsCl).map { it.prediction }

        val analyticalMicro = PharmsolAnalyticalSolver(
            nStates = 4,
            nInputs = 4,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::threeCompartmentsWithAbsorption,
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[6] }
        ).simulate(events, paramsMicro).map { it.prediction }

        val analyticalCl = PharmsolAnalyticalSolver(
            nStates = 4,
            nInputs = 4,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::threeCompartmentsClWithAbsorption,
            outputs = { x, p, _, _, y -> y[0] = x[1] / p[4] }
        ).simulate(events, paramsCl).map { it.prediction }

        assertSeriesMatches("three_compartments_with_absorption", ode, analyticalMicro)
        assertSeriesMatches("three_compartments_cl_with_absorption", ode, analyticalCl)
    }

    @Test
    fun singularityKaEqualsKeMatchesExactLimitAndOde() {
        val events = listOf(
            PharmsolEvent.Bolus(time = 0.0, amount = 100.0, input = 0),
            PharmsolEvent.Observation(0.5),
            PharmsolEvent.Observation(1.0),
            PharmsolEvent.Observation(2.0),
            PharmsolEvent.Observation(5.0),
            PharmsolEvent.Observation(10.0)
        )
        val params = doubleArrayOf(0.5, 0.5) // ka == ke == 0.5

        val ode = PharmsolOdeSolver(
            nStates = 2,
            nInputs = 1,
            nOutputs = 1,
            rhs = { x, p, _, _, dx ->
                dx[0] = -p[0] * x[0]
                dx[1] = p[0] * x[0] - p[1] * x[1]
            },
            outputs = { x, _, _, _, y -> y[0] = x[1] }
        ).simulate(events, params).map { it.prediction }

        val analytical = PharmsolAnalyticalSolver(
            nStates = 2,
            nInputs = 1,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::oneCompartmentWithAbsorption,
            outputs = { x, _, _, _, y -> y[0] = x[1] }
        ).simulate(events, params).map { it.prediction }

        assertSeriesMatches("ka_equals_ke_singularity", ode, analytical)
    }

    @Test
    fun lagTimeAndBioavailabilityScaleBolusCorrectly() {
        val events = listOf(
            PharmsolEvent.Bolus(time = 0.0, amount = 200.0, input = 0),
            PharmsolEvent.Observation(0.5),
            PharmsolEvent.Observation(1.0), // 等于 lagTime，Observation 排在 Bolus 之前 -> 仍为 0
            PharmsolEvent.Observation(2.0)
        )
        val params = doubleArrayOf(1.2, 0.2)

        val result = PharmsolAnalyticalSolver(
            nStates = 2,
            nInputs = 1,
            nOutputs = 1,
            kernel = PharmsolAnalyticalKernels::oneCompartmentWithAbsorption,
            lag = { _, _, _ -> 1.0 },
            bioavailability = { _, _, _ -> 0.5 },
            outputs = { x, _, _, _, y -> y[0] = x[1] }
        ).simulate(events, params)

        assertEquals(0.0, result[0].prediction, 1e-12)
        assertEquals(0.0, result[1].prediction, 1e-12)
        assertTrue("t=2.0 时滞后吸收应已生效且按 F=0.5 缩放", result[2].prediction > 40.0 && result[2].prediction < 80.0)
    }

    @Test
    fun threeCompartmentDegenerateCoincidentEigenvalues_fallsBackToOdeSeamlessly() {
        // k10 == k21 == k31 == 0.5 且 k12 = k13 = 1e-13 产生近三重根奇点：解析核应抛出受控退化信号，ClinicalPkSimulator 自动无缝回退至 ODE
        var caughtDegenerate = false
        try {
            PharmsolAnalyticalKernels.threeCompartments(
                x = doubleArrayOf(100.0, 0.0, 0.0),
                p = doubleArrayOf(0.5, 1e-13, 1e-13, 0.5, 0.5),
                t = 1.0,
                rateiv = doubleArrayOf(0.0)
            )
        } catch (_: AnalyticalDegenerateEigenException) {
            caughtDegenerate = true
        }
        assertTrue("Expected AnalyticalDegenerateEigenException on degenerate 3-cmt roots", caughtDegenerate)

        val degenerateForm = ClinicalFormulationDto(
            formulationId = "form_3cmt_degenerate",
            genericNameZh = "对称三室测试药",
            dosageForm = "注射液",
            route = "INTRAVENOUS",
            compartmentCount = 3,
            keHoursInv = 0.5,
            kcpHoursInv = 1e-13,
            kpcHoursInv = 0.5,
            k13HoursInv = 1e-13,
            k31HoursInv = 0.5,
            vdCentralL = 1.0
        )
        val sim = ClinicalPkSimulator.simulate(
            formulation = degenerateForm,
            doses = listOf(ClinicalDoseEvent(timeHours = 0.0, doseMg = 100.0)),
            sampleTimesHours = listOf(0.0, 0.5, 1.0, 2.0, 6.0)
        )
        assertEquals(5, sim.points.size)
        assertTrue(sim.points.all { it.parentConcentration.isFinite() })
        assertTrue("Fallback ODE must preserve non-zero positive curve", sim.points[2].parentConcentration > 20.0)
    }

    @Test
    fun odeSolver_breaksImmediatelyOnNanRhsWithoutSpinning200kSteps() {
        var evalCount = 0
        val solver = PharmsolOdeSolver(
            nStates = 1,
            nInputs = 1,
            nOutputs = 1,
            rhs = { _, _, _, _, dx ->
                evalCount++
                dx[0] = Double.NaN
            },
            outputs = { x, _, _, _, y -> y[0] = x[0] }
        )
        val events = listOf(
            PharmsolEvent.Bolus(time = 0.0, amount = 10.0),
            PharmsolEvent.Observation(time = 24.0)
        )
        val startNs = System.nanoTime()
        solver.simulate(events, doubleArrayOf())
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertTrue("Expected immediate NaN short-circuit (< 20 RHS evals), got $evalCount", evalCount < 20)
        assertTrue("Expected fast exit (< 500ms), took ${elapsedMs}ms", elapsedMs < 500L)
    }

    @Test
    fun expDiffOverDiff_flipFlopLargeStepDoesNotProduceZeroTimesInfinityNan() {
        // Flip-Flop：ke = 10.0 > ka = 0.05，单步 t = 80h，此时 exp(-10*80)=0.0 且旧公式 expm1(9.95*80)=+Infinity -> NaN
        val out = PharmsolAnalyticalKernels.oneCompartmentWithAbsorption(
            x = doubleArrayOf(100.0, 0.0),
            p = doubleArrayOf(0.05, 10.0, 1.0),
            t = 80.0,
            rateiv = doubleArrayOf(0.0)
        )
        assertTrue("Depot state must remain finite", out[0].isFinite() && out[0] > 0.0)
        assertTrue("Central state must remain finite (not NaN)", out[1].isFinite() && out[1] > 0.0)
        val expectedCentral = 100.0 * (0.05 / (10.0 - 0.05)) * kotlin.math.exp(-0.05 * 80.0)
        assertEquals(expectedCentral, out[1], 1e-6)
    }

    @Test
    fun odeSolver_shrinksStepOnTrialOverflowInsteadOfFreezingConcentration() {
        // 刚性快消除 k = 50/h，在 t = 100h 长步长下初始 h = 10h 会导致显式 RK45 试探步上溢，缩步重试后应正确衰减至 0
        val solver = PharmsolOdeSolver(
            nStates = 1,
            nInputs = 1,
            nOutputs = 1,
            rhs = { x, p, _, _, dx -> dx[0] = -p[0] * x[0] },
            outputs = { x, _, _, _, y -> y[0] = x[0] }
        )
        val events = listOf(
            PharmsolEvent.Bolus(time = 0.0, amount = 100.0),
            PharmsolEvent.Observation(time = 100.0)
        )
        val out = solver.simulate(events, doubleArrayOf(50.0))
        assertTrue("Result must be finite", out[0].prediction.isFinite())
        assertTrue("Concentration must decay near 0 instead of freezing at 100.0, got ${out[0].prediction}", out[0].prediction < 1e-3)
    }
}
