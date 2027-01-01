/*
 * Derived from LAPKB/pharmsol (https://github.com/LAPKB/pharmsol)
 * Upstream commit: 15940d9eea724d379645509950e8f493b616273f
 * Upstream files:
 *   - src/simulator/equation/analytical/mod.rs
 *   - src/simulator/equation/ode/mod.rs
 * License: GNU General Public License v3.0 (GPL-3.0)
 */

package com.isaakhanimann.journal.data.pharma.pharmsol

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 基于 LAPKB/pharmsol 的闭式解析仿真驱动器（与 analytical/mod.rs 调度语义一致）。
 */
class PharmsolAnalyticalSolver(
    val nStates: Int,
    val nInputs: Int,
    val nOutputs: Int,
    val kernel: PharmsolAnalyticalKernelFn,
    val lag: (input: Int, time: Double, params: DoubleArray) -> Double = { _, _, _ -> 0.0 },
    val bioavailability: (input: Int, time: Double, params: DoubleArray) -> Double = { _, _, _ -> 1.0 },
    val init: (params: DoubleArray, x: DoubleArray) -> Unit = { _, x -> x.fill(0.0) },
    val applyBolus: (x: DoubleArray, input: Int, amount: Double) -> Unit = { x, input, amount ->
        x[input] += amount
    },
    val outputs: (x: DoubleArray, params: DoubleArray, time: Double, rates: DoubleArray, y: DoubleArray) -> Unit,
    val doseTimeConvention: DoseTimeConvention = DoseTimeConvention.PRE_DOSE,
    val covariateBreakpoints: DoubleArray = DoubleArray(0),
    val deriveParams: (time: Double, baseParams: DoubleArray) -> DoubleArray = { _, p -> p }
) {
    fun simulate(
        events: List<PharmsolEvent>,
        parameters: DoubleArray
    ): List<PharmsolPrediction> {
        val schedule = PharmsolScheduler.prepareSchedule(
            events = events,
            nInputs = nInputs,
            nOutputs = nOutputs,
            lag = lag,
            bioavailability = bioavailability,
            params = parameters,
            doseTimeConvention = doseTimeConvention
        )

        var x = DoubleArray(nStates)
        init(parameters, x)
        val rates = DoubleArray(nInputs)
        val y = DoubleArray(nOutputs)
        val predictions = ArrayList<PharmsolPrediction>()

        val steps = schedule.steps
        for (index in steps.indices) {
            when (val step = steps[index]) {
                is PreparedStep.Bolus -> {
                    applyBolus(x, step.input, step.amount)
                }

                is PreparedStep.Infusion -> {
                    // 零级输注在时间推进断点区间通过 rates 生效
                }

                is PreparedStep.Observation -> {
                    PharmsolScheduler.fillActiveRates(schedule.infusions, step.time, rates)
                    val pAtObs = deriveParams(step.time, parameters)
                    y.fill(0.0)
                    outputs(x, pAtObs, step.time, rates, y)
                    predictions += PharmsolPrediction(
                        time = step.time,
                        outeq = step.outeq,
                        prediction = y[step.outeq],
                        state = x.copyOf()
                    )
                }
            }

            if (index + 1 < steps.size) {
                val start = steps[index].time
                val end = steps[index + 1].time
                if (end > start) {
                    val breakpoints = PharmsolScheduler.buildSegmentBreakpoints(
                        start,
                        end,
                        schedule.infusions,
                        covariateBreakpoints
                    )
                    for (segIdx in 0 until breakpoints.lastIndex) {
                        val from = breakpoints[segIdx]
                        val to = breakpoints[segIdx + 1]
                        val dt = to - from
                        if (dt > 0.0) {
                            PharmsolScheduler.fillSegmentRates(schedule.infusions, from, to, rates)
                            val segmentParams = deriveParams(from, parameters)
                            x = kernel.step(x, segmentParams, dt, rates)
                        }
                    }
                }
            }
        }
        return predictions
    }
}

/**
 * 常微分方程右端函数接口：dx = f(x, p, t, rateiv)。
 */
fun interface PharmsolOdeRhs {
    fun evaluate(x: DoubleArray, p: DoubleArray, t: Double, rateiv: DoubleArray, dx: DoubleArray)
}

/**
 * 基于经典 Dormand-Prince RK45（自适应步长 5(4) 阶龙格-库塔法）的常微分方程仿真驱动器。
 *
 * 用途：
 * 1. 与 PharmsolAnalyticalSolver 在相同事件调度下逐点交叉验证（复刻 LAPKB/pharmsol 官方单测）；
 * 2. 驱动多条活性代谢物串联室与 CYP450 时变抑制/诱导消除率等非解析解临床模型。
 */
class PharmsolOdeSolver(
    val nStates: Int,
    val nInputs: Int,
    val nOutputs: Int,
    val rhs: PharmsolOdeRhs,
    val lag: (input: Int, time: Double, params: DoubleArray) -> Double = { _, _, _ -> 0.0 },
    val bioavailability: (input: Int, time: Double, params: DoubleArray) -> Double = { _, _, _ -> 1.0 },
    val init: (params: DoubleArray, x: DoubleArray) -> Unit = { _, x -> x.fill(0.0) },
    val applyBolus: (x: DoubleArray, input: Int, amount: Double) -> Unit = { x, input, amount ->
        x[input] += amount
    },
    val outputs: (x: DoubleArray, params: DoubleArray, time: Double, rates: DoubleArray, y: DoubleArray) -> Unit,
    val rtol: Double = 1e-8,
    val atol: Double = 1e-10,
    val doseTimeConvention: DoseTimeConvention = DoseTimeConvention.PRE_DOSE,
    val covariateBreakpoints: DoubleArray = DoubleArray(0),
    val deriveParams: (time: Double, baseParams: DoubleArray) -> DoubleArray = { _, p -> p }
) {
    fun simulate(
        events: List<PharmsolEvent>,
        parameters: DoubleArray
    ): List<PharmsolPrediction> {
        val schedule = PharmsolScheduler.prepareSchedule(
            events = events,
            nInputs = nInputs,
            nOutputs = nOutputs,
            lag = lag,
            bioavailability = bioavailability,
            params = parameters,
            doseTimeConvention = doseTimeConvention
        )

        val x = DoubleArray(nStates)
        init(parameters, x)
        val rates = DoubleArray(nInputs)
        val y = DoubleArray(nOutputs)
        val predictions = ArrayList<PharmsolPrediction>()

        val steps = schedule.steps
        for (index in steps.indices) {
            when (val step = steps[index]) {
                is PreparedStep.Bolus -> {
                    applyBolus(x, step.input, step.amount)
                }

                is PreparedStep.Infusion -> Unit

                is PreparedStep.Observation -> {
                    PharmsolScheduler.fillActiveRates(schedule.infusions, step.time, rates)
                    val pAtObs = deriveParams(step.time, parameters)
                    y.fill(0.0)
                    outputs(x, pAtObs, step.time, rates, y)
                    predictions += PharmsolPrediction(
                        time = step.time,
                        outeq = step.outeq,
                        prediction = y[step.outeq],
                        state = x.copyOf()
                    )
                }
            }

            if (index + 1 < steps.size) {
                val start = steps[index].time
                val end = steps[index + 1].time
                if (end > start) {
                    val breakpoints = PharmsolScheduler.buildSegmentBreakpoints(
                        start,
                        end,
                        schedule.infusions,
                        covariateBreakpoints
                    )
                    for (segIdx in 0 until breakpoints.lastIndex) {
                        val from = breakpoints[segIdx]
                        val to = breakpoints[segIdx + 1]
                        if (to > from) {
                            PharmsolScheduler.fillSegmentRates(schedule.infusions, from, to, rates)
                            val segmentParams = deriveParams(from, parameters)
                            integrateDormandPrince45(x, segmentParams, rates, from, to)
                        }
                    }
                }
            }
        }
        return predictions
    }

    private fun integrateDormandPrince45(
        x: DoubleArray,
        p: DoubleArray,
        rates: DoubleArray,
        tStart: Double,
        tEnd: Double
    ) {
        val n = x.size
        val k1 = DoubleArray(n)
        val k2 = DoubleArray(n)
        val k3 = DoubleArray(n)
        val k4 = DoubleArray(n)
        val k5 = DoubleArray(n)
        val k6 = DoubleArray(n)
        val k7 = DoubleArray(n)
        val xTmp = DoubleArray(n)
        val xNext = DoubleArray(n)

        var t = tStart
        var h = min(tEnd - tStart, max(1e-4, (tEnd - tStart) * 0.1))
        val hMin = 1e-12
        var maxSteps = 200_000

        rhs.evaluate(x, p, t, rates, k1)
        if (hasNonFinite(x) || hasNonFinite(k1)) return

        while (t < tEnd && maxSteps-- > 0) {
            if (!h.isFinite() || h <= 0.0) break
            if (t + h > tEnd) {
                h = tEnd - t
            }
            if (!h.isFinite() || h <= 0.0) break

            for (i in 0 until n) xTmp[i] = x[i] + h * (A21 * k1[i])
            rhs.evaluate(xTmp, p, t + C2 * h, rates, k2)

            for (i in 0 until n) xTmp[i] = x[i] + h * (A31 * k1[i] + A32 * k2[i])
            rhs.evaluate(xTmp, p, t + C3 * h, rates, k3)

            for (i in 0 until n) xTmp[i] = x[i] + h * (A41 * k1[i] + A42 * k2[i] + A43 * k3[i])
            rhs.evaluate(xTmp, p, t + C4 * h, rates, k4)

            for (i in 0 until n) {
                xTmp[i] = x[i] + h * (A51 * k1[i] + A52 * k2[i] + A53 * k3[i] + A54 * k4[i])
            }
            rhs.evaluate(xTmp, p, t + C5 * h, rates, k5)

            for (i in 0 until n) {
                xTmp[i] = x[i] + h * (A61 * k1[i] + A62 * k2[i] + A63 * k3[i] + A64 * k4[i] + A65 * k5[i])
            }
            rhs.evaluate(xTmp, p, t + h, rates, k6)

            for (i in 0 until n) {
                xNext[i] = x[i] + h * (B1 * k1[i] + B3 * k3[i] + B4 * k4[i] + B5 * k5[i] + B6 * k6[i])
            }
            if (hasNaN(xNext)) break
            if (hasNonFinite(xNext)) {
                if (h > hMin) {
                    h = max(hMin, h * 0.25)
                    continue
                }
                break
            }
            rhs.evaluate(xNext, p, t + h, rates, k7)
            if (hasNaN(k7)) break
            if (hasNonFinite(k7)) {
                if (h > hMin) {
                    h = max(hMin, h * 0.25)
                    continue
                }
                break
            }

            var errNormSq = 0.0
            for (i in 0 until n) {
                val err = h * (E1 * k1[i] + E3 * k3[i] + E4 * k4[i] + E5 * k5[i] + E6 * k6[i] + E7 * k7[i])
                val scale = atol + rtol * max(abs(x[i]), abs(xNext[i]))
                val ratio = err / scale
                errNormSq += ratio * ratio
            }
            val errNorm = kotlin.math.sqrt(errNormSq / n)
            if (errNorm.isNaN()) break
            if (!errNorm.isFinite()) {
                if (h > hMin) {
                    h = max(hMin, h * 0.25)
                    continue
                }
                break
            }

            if (errNorm <= 1.0 || h <= hMin) {
                System.arraycopy(xNext, 0, x, 0, n)
                System.arraycopy(k7, 0, k1, 0, n)
                t += h
                val factor = if (errNorm == 0.0) {
                    5.0
                } else {
                    min(5.0, max(0.2, 0.9 * errNorm.pow(-0.2)))
                }
                h = max(hMin, h * factor)
            } else {
                val factor = max(0.1, min(0.5, 0.9 * errNorm.pow(-0.25)))
                h = max(hMin, h * factor)
            }
        }
    }

    private fun hasNaN(values: DoubleArray): Boolean {
        for (v in values) {
            if (v.isNaN()) return true
        }
        return false
    }

    private fun hasNonFinite(values: DoubleArray): Boolean {
        for (v in values) {
            if (!v.isFinite()) return true
        }
        return false
    }

    private companion object {
        private const val C2 = 1.0 / 5.0
        private const val C3 = 3.0 / 10.0
        private const val C4 = 4.0 / 5.0
        private const val C5 = 8.0 / 9.0

        private const val A21 = 1.0 / 5.0
        private const val A31 = 3.0 / 40.0
        private const val A32 = 9.0 / 40.0
        private const val A41 = 44.0 / 45.0
        private const val A42 = -56.0 / 15.0
        private const val A43 = 32.0 / 9.0
        private const val A51 = 19372.0 / 6561.0
        private const val A52 = -25360.0 / 2187.0
        private const val A53 = 64448.0 / 6561.0
        private const val A54 = -212.0 / 729.0
        private const val A61 = 9017.0 / 3168.0
        private const val A62 = -355.0 / 33.0
        private const val A63 = 46732.0 / 5247.0
        private const val A64 = 49.0 / 176.0
        private const val A65 = -5103.0 / 18656.0

        private const val B1 = 35.0 / 384.0
        private const val B3 = 500.0 / 1113.0
        private const val B4 = 125.0 / 192.0
        private const val B5 = -2187.0 / 6784.0
        private const val B6 = 11.0 / 84.0

        private const val E1 = B1 - 5179.0 / 57600.0
        private const val E3 = B3 - 7571.0 / 16695.0
        private const val E4 = B4 - 393.0 / 640.0
        private const val E5 = B5 - (-92097.0 / 339200.0)
        private const val E6 = B6 - 187.0 / 2100.0
        private const val E7 = -1.0 / 40.0
    }
}
