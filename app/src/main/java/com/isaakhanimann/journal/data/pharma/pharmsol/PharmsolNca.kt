/*
 * Derived from LAPKB/pharmsol (https://github.com/LAPKB/pharmsol)
 * Upstream commit: 15940d9eea724d379645509950e8f493b616273f
 * Upstream files:
 *   - src/nca/calc.rs
 *   - src/nca/analyze.rs
 *   - src/data/auc.rs
 * License: GNU General Public License v3.0 (GPL-3.0)
 */

package com.isaakhanimann.journal.data.pharma.pharmsol

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

data class NcaPoint(
    val time: Double,
    val conc: Double
)

data class NcaLambdaZResult(
    val lambdaZ: Double,
    val halfLife: Double,
    val intercept: Double,
    val rSquared: Double,
    val adjRSquared: Double,
    val nPoints: Int,
    val startTime: Double,
    val endTime: Double,
    val clastPred: Double
)

data class NcaResult(
    val cmax: Double,
    val tmax: Double,
    val clast: Double,
    val tlast: Double,
    val c0: Double?,
    val terminal: NcaLambdaZResult?,
    val aucLastLinear: Double,
    val aucInfObsLinear: Double?,
    val aucLastLinUpLogDown: Double,
    val aucInfObsLinUpLogDown: Double?,
    val clFLinear: Double?,
    val vzFLinear: Double?,
    val clFLinUpLogDown: Double?,
    val vzFLinUpLogDown: Double?
)

/**
 * 非房室分析（NCA）纯 Kotlin 实现（对齐 LAPKB/pharmsol src/nca/calc.rs）。
 */
object PharmsolNca {

    private val LN_2 = ln(2.0)

    /**
     * Kahan 补偿求和（对齐 pharmsol::nca::calc::kahan_sum）。
     */
    private fun kahanSum(values: DoubleArray): Double {
        var sum = 0.0
        var comp = 0.0
        for (v in values) {
            val y = v - comp
            val t = sum + y
            comp = (t - sum) - y
            sum = t
        }
        return sum
    }

    /**
     * 数值稳定简单线性回归 y = intercept + slope * x（对齐 pharmsol linear_regression）。
     */
    private fun linearRegression(x: DoubleArray, y: DoubleArray): Triple<Double, Double, Double>? {
        val n = x.size.toDouble()
        if (x.size < 2 || x.size != y.size) return null

        val sumX = kahanSum(x)
        val sumY = kahanSum(y)
        val xy = DoubleArray(x.size) { i -> x[i] * y[i] }
        val x2 = DoubleArray(x.size) { i -> x[i] * x[i] }
        val sumXY = kahanSum(xy)
        val sumX2 = kahanSum(x2)

        val denom = n * sumX2 - sumX * sumX
        if (abs(denom) < 1e-15) return null

        val slope = (n * sumXY - sumX * sumY) / denom
        val intercept = (sumY - slope * sumX) / n

        val meanY = sumY / n
        val totTerms = DoubleArray(y.size) { i -> val d = y[i] - meanY; d * d }
        val resTerms = DoubleArray(y.size) { i ->
            val pred = intercept + slope * x[i]
            val d = y[i] - pred
            d * d
        }
        val ssTot = kahanSum(totTerms)
        val ssRes = kahanSum(resTerms)
        val rSquared = if (abs(ssTot) < 1e-15) 1.0 else (1.0 - ssRes / ssTot)
        return Triple(slope, intercept, rSquared)
    }

    /**
     * 线性梯形法 AUC（0 -> Tlast）。
     */
    fun aucLinear(points: List<NcaPoint>): Double {
        if (points.size < 2) return 0.0
        var auc = 0.0
        for (i in 0 until points.lastIndex) {
            val dt = points[i + 1].time - points[i].time
            if (dt > 0.0) {
                auc += 0.5 * (points[i].conc + points[i + 1].conc) * dt
            }
        }
        return auc
    }

    /**
     * 线性上升-对数下降（Linear-Up / Log-Down）梯形法 AUC。
     * - 当 `C[i+1] < C[i]` 且 `C[i] > 0 && C[i+1] > 0`：采用对数梯形 `(C[i] - C[i+1]) * dt / ln(C[i] / C[i+1])`；
     * - 否则采用线性梯形 `0.5 * (C[i] + C[i+1]) * dt`。
     */
    fun aucLinUpLogDown(points: List<NcaPoint>): Double {
        if (points.size < 2) return 0.0
        var auc = 0.0
        for (i in 0 until points.lastIndex) {
            val c1 = points[i].conc
            val c2 = points[i + 1].conc
            val dt = points[i + 1].time - points[i].time
            if (dt <= 0.0) continue
            auc += if (c2 < c1 && c1 > 0.0 && c2 > 0.0) {
                (c1 - c2) * dt / ln(c1 / c2)
            } else {
                0.5 * (c1 + c2) * dt
            }
        }
        return auc
    }

    /**
     * 静脉推注 C0 反推（对齐 pharmsol c0_logslope：取前两个下降正浓度点做半对数外推至 t=0）。
     */
    fun estimateIvBolusC0(points: List<NcaPoint>): Double? {
        val sorted = points.sortedBy { it.time }
        if (sorted.isEmpty()) return null
        if (abs(sorted[0].time) < 1e-10 && sorted[0].conc > 0.0) {
            return sorted[0].conc
        }
        val positives = sorted.filter { it.conc > 0.0 }
        if (positives.size < 2) return positives.firstOrNull()?.conc
        val p1 = positives[0]
        val p2 = positives[1]
        if (p2.conc >= p1.conc || abs(p2.time - p1.time) < 1e-10) {
            return p1.conc
        }
        val slope = (ln(p2.conc) - ln(p1.conc)) / (p2.time - p1.time)
        return exp(ln(p1.conc) - slope * p1.time)
    }

    /**
     * 自动选择最佳末端相 λz（对齐 pharmsol lambda_z_candidates：最大化 Adj R²，同优偏向点数更多）。
     */
    fun estimateLambdaZ(
        points: List<NcaPoint>,
        isIvBolus: Boolean,
        minPoints: Int = 3,
        adjR2Factor: Double = 1e-4
    ): NcaLambdaZResult? {
        val sorted = points.sortedBy { it.time }
        val tlastIdx = sorted.indexOfLast { it.conc > 0.0 }
        if (tlastIdx < 0) return null

        var cmaxIdx = 0
        for (i in sorted.indices) {
            if (sorted[i].conc > sorted[cmaxIdx].conc) {
                cmaxIdx = i
            }
        }

        // 口服/血管外默认排除 Tmax（从 cmaxIdx + 1 起）；IV 推注可从首点（索引 0）起
        val startIdx = if (isIvBolus) 0 else cmaxIdx + 1
        if (tlastIdx < startIdx + minPoints - 1) return null

        val maxN = tlastIdx - startIdx + 1
        var best: NcaLambdaZResult? = null
        var bestScore = Double.NEGATIVE_INFINITY

        for (nPoints in minPoints..maxN) {
            val firstIdx = tlastIdx - nPoints + 1
            if (firstIdx < startIdx) continue

            val subTimes = ArrayList<Double>(nPoints)
            val subLogConcs = ArrayList<Double>(nPoints)
            for (i in firstIdx..tlastIdx) {
                if (sorted[i].conc > 0.0) {
                    subTimes += sorted[i].time
                    subLogConcs += ln(sorted[i].conc)
                }
            }
            if (subTimes.size < minPoints) continue

            val reg = linearRegression(subTimes.toDoubleArray(), subLogConcs.toDoubleArray()) ?: continue
            val (slope, intercept, r2) = reg
            val lambdaZ = -slope
            if (lambdaZ <= 0.0 || !lambdaZ.isFinite()) continue

            val n = subTimes.size.toDouble()
            val adjR2 = 1.0 - (1.0 - r2) * (n - 1.0) / (n - 2.0)
            val score = adjR2 + adjR2Factor * n
            if (score > bestScore) {
                bestScore = score
                best = NcaLambdaZResult(
                    lambdaZ = lambdaZ,
                    halfLife = LN_2 / lambdaZ,
                    intercept = intercept,
                    rSquared = r2,
                    adjRSquared = adjR2,
                    nPoints = subTimes.size,
                    startTime = subTimes.first(),
                    endTime = subTimes.last(),
                    clastPred = exp(intercept + slope * sorted[tlastIdx].time)
                )
            }
        }
        return best
    }

    /**
     * 执行完整单剂次非房室分析（支持口服血管外与静脉推注）。
     */
    fun analyze(
        observations: List<NcaPoint>,
        dose: Double,
        isIvBolus: Boolean = false
    ): NcaResult {
        val sorted = observations.sortedBy { it.time }
        require(sorted.isNotEmpty()) { "NCA observations must not be empty" }

        var cmaxPoint = sorted[0]
        for (pt in sorted) {
            if (pt.conc > cmaxPoint.conc) cmaxPoint = pt
        }
        val tlastIdx = sorted.indexOfLast { it.conc > 0.0 }
        val lastPositive = if (tlastIdx >= 0) sorted[tlastIdx] else sorted.last()
        val upToTlast = if (tlastIdx >= 0) sorted.subList(0, tlastIdx + 1) else sorted

        val c0 = if (isIvBolus) estimateIvBolusC0(sorted) else null
        val aucProfile = if (isIvBolus && c0 != null && sorted[0].time > 0.0) {
            listOf(NcaPoint(0.0, c0)) + upToTlast
        } else {
            upToTlast
        }

        val aucLastLinear = aucLinear(aucProfile)
        val aucLastLuld = aucLinUpLogDown(aucProfile)
        val terminal = estimateLambdaZ(sorted, isIvBolus = isIvBolus)

        val aucInfObsLinear = terminal?.let { aucLastLinear + lastPositive.conc / it.lambdaZ }
        val aucInfObsLuld = terminal?.let { aucLastLuld + lastPositive.conc / it.lambdaZ }

        val clFLinear = aucInfObsLinear?.takeIf { it > 0.0 }?.let { dose / it }
        val vzFLinear = if (terminal != null && aucInfObsLinear != null && aucInfObsLinear > 0.0) {
            dose / (terminal.lambdaZ * aucInfObsLinear)
        } else null

        val clFLuld = aucInfObsLuld?.takeIf { it > 0.0 }?.let { dose / it }
        val vzFLuld = if (terminal != null && aucInfObsLuld != null && aucInfObsLuld > 0.0) {
            dose / (terminal.lambdaZ * aucInfObsLuld)
        } else null

        return NcaResult(
            cmax = cmaxPoint.conc,
            tmax = cmaxPoint.time,
            clast = lastPositive.conc,
            tlast = lastPositive.time,
            c0 = c0,
            terminal = terminal,
            aucLastLinear = aucLastLinear,
            aucInfObsLinear = aucInfObsLinear,
            aucLastLinUpLogDown = aucLastLuld,
            aucInfObsLinUpLogDown = aucInfObsLuld,
            clFLinear = clFLinear,
            vzFLinear = vzFLinear,
            clFLinUpLogDown = clFLuld,
            vzFLinUpLogDown = vzFLuld
        )
    }
}
