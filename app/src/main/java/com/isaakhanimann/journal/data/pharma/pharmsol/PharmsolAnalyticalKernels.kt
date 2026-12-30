/*
 * Derived from LAPKB/pharmsol (https://github.com/LAPKB/pharmsol)
 * Upstream commit: 15940d9eea724d379645509950e8f493b616273f
 * Upstream files:
 *   - src/simulator/equation/analytical/one_compartment_models.rs
 *   - src/simulator/equation/analytical/one_compartment_cl_models.rs
 *   - src/simulator/equation/analytical/two_compartment_models.rs
 *   - src/simulator/equation/analytical/two_compartment_cl_models.rs
 *   - src/simulator/equation/analytical/three_compartment_models.rs
 *   - src/simulator/equation/analytical/three_compartment_cl_models.rs
 * License: GNU General Public License v3.0 (GPL-3.0)
 */

package com.isaakhanimann.journal.data.pharma.pharmsol

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.expm1
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 解析核在遇到复根或近似重根奇点时抛出的受控退化信号（继承 [IllegalArgumentException] 保持兼容），
 * 供上层求解器无缝自动回退至同构 DOPRI45 ODE 数值积分。
 */
class AnalyticalDegenerateEigenException(message: String) : IllegalArgumentException(message)

/**
 * 1/2/3 室闭式解析核函数签名（对齐 LAPKB/pharmsol AnalyticalEq）：
 * 输入当前状态向量 [x]、模型参数向量 [p]、时间步长 [t]（dt >= 0）、当前常量输注速率向量 [rateiv]，
 * 返回推进 [t] 后的新状态向量。
 */
fun interface PharmsolAnalyticalKernelFn {
    fun step(x: DoubleArray, p: DoubleArray, t: Double, rateiv: DoubleArray): DoubleArray
}

/**
 * LAPKB/pharmsol 全部 12 个标准临床房室解析解（Kotlin 逐行移植版）。
 *
 * 数值稳定性说明：
 * - 非奇点处与上游 Rust 实现公式逐项完全一致；
 * - 针对浮点退化奇点（如 |ka - ke| < 1e-10 或 ke ≈ 0）补充严格洛必达极限，避免 0/0 NaN。
 */
object PharmsolAnalyticalKernels {

    private const val SINGULARITY_EPS = 1e-10
    private val SQRT_3 = sqrt(3.0)

    /**
     * 安全且无灾难性抵消地计算 (exp(-a*t) - exp(-b*t)) / (b - a)。
     *
     * 对称恒等变换（令 m = min(a, b), gap = |b - a|）：
     * (exp(-a*t) - exp(-b*t)) / (b - a) = -exp(-m*t) * expm1(-gap*t) / gap。
     * 由于 gap >= 0 且 t >= 0，expm1(-gap*t) 指数恒 <= 0 永不上溢，彻底杜绝 a > b 大步长时 0.0 * Infinity = NaN；
     * 当 |b - a| < 1e-12 时取精确洛必达极限 t * exp(-0.5*(a+b)*t)。
     */
    private fun expDiffOverDiff(a: Double, b: Double, t: Double): Double {
        if (t == 0.0) return 0.0
        val gap = abs(b - a)
        return if (gap < 1e-12) {
            t * exp(-0.5 * (a + b) * t)
        } else {
            val m = minOf(a, b)
            -exp(-m * t) * expm1(-gap * t) / gap
        }
    }

    /**
     * 安全且无灾难性抵消地计算 (1 - exp(-k*t)) / k = -expm1(-k*t) / k。
     */
    private fun oneMinusExpOverK(k: Double, t: Double): Double {
        if (t == 0.0) return 0.0
        return if (abs(k) < 1e-12) {
            t
        } else {
            -expm1(-k * t) / k
        }
    }

    // =========================================================================
    // 1. 一室模型（微常数 ke 与清除率 CL/V）
    // =========================================================================

    /**
     * 一室静脉模型（one_compartment）。
     * - `p`: `[ke]`
     * - `x`: `[central]`
     * - `rateiv`: `[rate_central]`
     */
    fun oneCompartment(x: DoubleArray, p: DoubleArray, t: Double, rateiv: DoubleArray): DoubleArray {
        val xout = x.copyOf()
        val ke = p[0]
        val expKeT = exp(-ke * t)
        xout[0] = x[0] * expKeT + rateiv[0] * oneMinusExpOverK(ke, t)
        return xout
    }

    /**
     * 一室清除率参数化静脉模型（one_compartment_cl）。
     * - `p`: `[CL, V]`
     * - `x`: `[central]`
     */
    fun oneCompartmentCl(x: DoubleArray, p: DoubleArray, t: Double, rateiv: DoubleArray): DoubleArray {
        val cl = p[0]
        val v = p[1]
        val ke = cl / v
        return oneCompartment(x, doubleArrayOf(ke), t, rateiv)
    }

    /**
     * 一室一阶吸收模型（one_compartment_with_absorption）。
     * - `p`: `[ka, ke]`（注意与 pharmsol 参数顺序完全一致：p[0]=ka, p[1]=ke）
     * - `x`: `[gut, central]`
     * - `rateiv`: `[rate_central]`
     */
    fun oneCompartmentWithAbsorption(
        x: DoubleArray,
        p: DoubleArray,
        t: Double,
        rateiv: DoubleArray
    ): DoubleArray {
        val xout = x.copyOf()
        val ka = p[0]
        val ke = p[1]

        xout[0] = x[0] * exp(-ka * t)
        xout[1] = x[1] * exp(-ke * t) +
            rateiv[0] * oneMinusExpOverK(ke, t) +
            ka * x[0] * expDiffOverDiff(ke, ka, t)
        return xout
    }

    /**
     * 一室清除率参数化一阶吸收模型（one_compartment_cl_with_absorption）。
     * - `p`: `[ka, CL, V]`
     * - `x`: `[gut, central]`
     */
    fun oneCompartmentClWithAbsorption(
        x: DoubleArray,
        p: DoubleArray,
        t: Double,
        rateiv: DoubleArray
    ): DoubleArray {
        val ka = p[0]
        val cl = p[1]
        val v = p[2]
        val ke = cl / v
        return oneCompartmentWithAbsorption(x, doubleArrayOf(ka, ke), t, rateiv)
    }

    // =========================================================================
    // 2. 二室模型（微常数 ke/kcp/kpc 与清除率 CL/Q/Vc/Vp）
    // =========================================================================

    /**
     * 二室静脉模型（two_compartments）。
     * - `p`: `[ke, kcp, kpc]`
     * - `x`: `[central, peripheral]`
     * - `rateiv`: `[rate_central]`
     */
    fun twoCompartments(x: DoubleArray, p: DoubleArray, t: Double, rateiv: DoubleArray): DoubleArray {
        val ke = p[0]
        val kcp = p[1]
        val kpc = p[2]

        val sumK = ke + kcp + kpc
        val disc = sumK * sumK - 4.0 * ke * kpc
        if (!disc.isFinite() || disc < 0.0) {
            throw AnalyticalDegenerateEigenException(
                "Two-compartment analytical characteristic discriminant is negative (complex roots): disc=$disc"
            )
        }
        val sqrtDisc = sqrt(disc)
        val l1 = (sumK + sqrtDisc) / 2.0
        val l2 = (sumK - sqrtDisc) / 2.0
        val lDiff = l1 - l2
        if (!lDiff.isFinite() || abs(lDiff) < SINGULARITY_EPS) {
            throw AnalyticalDegenerateEigenException(
                "Two-compartment analytical eigenvalues coincide: l1=$l1, l2=$l2"
            )
        }

        val expL1T = exp(-l1 * t)
        val expL2T = exp(-l2 * t)

        val m00 = (l1 - kpc) * expL1T + (kpc - l2) * expL2T
        val m01 = -kpc * expL1T + kpc * expL2T
        val m10 = -kcp * expL1T + kcp * expL2T
        val m11 = (l1 - ke - kcp) * expL1T + (ke + kcp - l2) * expL2T

        val nonZero0 = (m00 * x[0] + m01 * x[1]) / lDiff
        val nonZero1 = (m10 * x[0] + m11 * x[1]) / lDiff

        val inf0 = (((l1 - kpc) * oneMinusExpOverK(l1, t)) + ((kpc - l2) * oneMinusExpOverK(l2, t))) *
            (rateiv[0] / lDiff)
        val inf1 = ((-kcp * oneMinusExpOverK(l1, t)) + (kcp * oneMinusExpOverK(l2, t))) *
            (rateiv[0] / lDiff)

        val xout = x.copyOf()
        xout[0] = nonZero0 + inf0
        xout[1] = nonZero1 + inf1
        return xout
    }

    /**
     * 二室清除率参数化静脉模型（two_compartments_cl）。
     * - `p`: `[CL, Q, Vc, Vp]`
     * - `x`: `[central, peripheral]`
     */
    fun twoCompartmentsCl(x: DoubleArray, p: DoubleArray, t: Double, rateiv: DoubleArray): DoubleArray {
        val cl = p[0]
        val q = p[1]
        val vc = p[2]
        val vp = p[3]
        return twoCompartments(x, doubleArrayOf(cl / vc, q / vc, q / vp), t, rateiv)
    }

    /**
     * 二室一阶吸收模型（two_compartments_with_absorption）。
     * - `p`: `[ke, ka, kcp, kpc]`（注意与 pharmsol 原始顺序一致：p[0]=ke, p[1]=ka, p[2]=kcp, p[3]=kpc）
     * - `x`: `[gut, central, peripheral]`
     * - `rateiv`: `[rate_central]`
     */
    fun twoCompartmentsWithAbsorption(
        x: DoubleArray,
        p: DoubleArray,
        t: Double,
        rateiv: DoubleArray
    ): DoubleArray {
        val ke = p[0]
        val ka = p[1]
        val kcp = p[2]
        val kpc = p[3]

        val sumK = ke + kcp + kpc
        val disc = sumK * sumK - 4.0 * ke * kpc
        if (!disc.isFinite() || disc < 0.0) {
            throw AnalyticalDegenerateEigenException(
                "Two-compartment absorption characteristic discriminant is negative (complex roots): disc=$disc"
            )
        }
        val sqrtDisc = sqrt(disc)
        val l1 = (sumK + sqrtDisc) / 2.0
        val l2 = (sumK - sqrtDisc) / 2.0
        val lDiff = l1 - l2
        if (!lDiff.isFinite() || abs(lDiff) < SINGULARITY_EPS) {
            throw AnalyticalDegenerateEigenException(
                "Two-compartment absorption eigenvalues coincide: l1=$l1, l2=$l2"
            )
        }

        val expL1T = exp(-l1 * t)
        val expL2T = exp(-l2 * t)
        val expKaT = exp(-ka * t)

        val m00 = (l1 - kpc) * expL1T + (kpc - l2) * expL2T
        val m01 = -kpc * expL1T + kpc * expL2T
        val m10 = -kcp * expL1T + kcp * expL2T
        val m11 = (l1 - ke - kcp) * expL1T + (ke + kcp - l2) * expL2T

        val nonZero0 = (m00 * x[1] + m01 * x[2]) / lDiff
        val nonZero1 = (m10 * x[1] + m11 * x[2]) / lDiff

        val inf0 = (((l1 - kpc) * oneMinusExpOverK(l1, t)) + ((kpc - l2) * oneMinusExpOverK(l2, t))) *
            (rateiv[0] / lDiff)
        val inf1 = ((-kcp * oneMinusExpOverK(l1, t)) + (kcp * oneMinusExpOverK(l2, t))) *
            (rateiv[0] / lDiff)

        val termL1 = expDiffOverDiff(l1, ka, t)
        val termL2 = expDiffOverDiff(l2, ka, t)
        val absScale = (ka * x[0]) / lDiff
        val abs0 = ((l1 - kpc) * termL1 + (kpc - l2) * termL2) * absScale
        val abs1 = (-kcp * termL1 + kcp * termL2) * absScale

        val xout = x.copyOf()
        xout[0] = x[0] * expKaT
        xout[1] = nonZero0 + inf0 + abs0
        xout[2] = nonZero1 + inf1 + abs1
        return xout
    }

    /**
     * 二室清除率参数化一阶吸收模型（two_compartments_cl_with_absorption）。
     * - `p`: `[ka, CL, Q, Vc, Vp]`（注意与 pharmsol 原始顺序一致）
     * - `x`: `[gut, central, peripheral]`
     */
    fun twoCompartmentsClWithAbsorption(
        x: DoubleArray,
        p: DoubleArray,
        t: Double,
        rateiv: DoubleArray
    ): DoubleArray {
        val ka = p[0]
        val cl = p[1]
        val q = p[2]
        val vc = p[3]
        val vp = p[4]
        return twoCompartmentsWithAbsorption(x, doubleArrayOf(cl / vc, ka, q / vc, q / vp), t, rateiv)
    }

    // =========================================================================
    // 3. 三室模型（微常数 k10/k12/k13/k21/k31 与清除率 CL/Q2/Q3/Vc/V2/V3）
    // =========================================================================

    private data class ThreeCmtEigen(
        val l1: Double,
        val l2: Double,
        val l3: Double,
        val c: DoubleArray // 1-indexed 映射为 0..26，对应 pharmsol c1..c27
    )

    private fun computeThreeCmtEigen(
        k10: Double,
        k12: Double,
        k13: Double,
        k21: Double,
        k31: Double
    ): ThreeCmtEigen {
        val a = k10 + k12 + k13 + k21 + k31
        val b = k10 * k21 + k13 * k21 + k10 * k31 + k12 * k31 + k21 * k31
        val cTerm = k10 * k21 * k31

        val m = (3.0 * b - a * a) / 3.0
        val n = (2.0 * a * a * a - 9.0 * a * b + 27.0 * cTerm) / 27.0
        val q = (n * n) / 4.0 + (m * m * m) / 27.0
        val qScale = maxOf(1.0, abs(m * m * m / 27.0), abs(n * n / 4.0))
        val qTol = 1e-12 * qScale
        if (!q.isFinite() || q > qTol) {
            throw AnalyticalDegenerateEigenException(
                "Three-compartment analytical characteristic equation has complex roots: q=$q"
            )
        }
        val qClamped = minOf(0.0, q)

        val alpha = sqrt(-qClamped)
        val beta = -n / 2.0
        val gamma = sqrt(beta * beta + alpha * alpha)
        val theta = atan2(alpha, beta)
        val gammaCbrt = gamma.pow(1.0 / 3.0)
        val cosThird = cos(theta / 3.0)
        val sinThird = sin(theta / 3.0)

        val l1 = a / 3.0 + gammaCbrt * (cosThird + SQRT_3 * sinThird)
        val l2 = a / 3.0 + gammaCbrt * (cosThird - SQRT_3 * sinThird)
        val l3 = a / 3.0 - (2.0 * gammaCbrt * cosThird)

        val minEigenGap = minOf(abs(l2 - l1), abs(l3 - l1), abs(l3 - l2))
        val eigenScale = maxOf(1.0, abs(l1), abs(l2), abs(l3))
        if (!minEigenGap.isFinite() || minEigenGap < SINGULARITY_EPS * eigenScale) {
            throw AnalyticalDegenerateEigenException(
                "Three-compartment analytical eigenvalues coincide or near-degenerate: l1=$l1, l2=$l2, l3=$l3"
            )
        }

        val d1 = (l2 - l1) * (l3 - l1)
        val d2 = (l1 - l2) * (l3 - l2)
        val d3 = (l1 - l3) * (l2 - l3)
        if (!d1.isFinite() || !d2.isFinite() || !d3.isFinite() ||
            abs(d1) < SINGULARITY_EPS * SINGULARITY_EPS ||
            abs(d2) < SINGULARITY_EPS * SINGULARITY_EPS ||
            abs(d3) < SINGULARITY_EPS * SINGULARITY_EPS
        ) {
            throw AnalyticalDegenerateEigenException(
                "Three-compartment partial fraction denominator degenerate: d1=$d1, d2=$d2, d3=$d3"
            )
        }
        val k1Sum = k10 + k12 + k13

        val coef = doubleArrayOf(
            // c1..c3
            (k21 - l1) * (k31 - l1) / d1,
            (k21 - l2) * (k31 - l2) / d2,
            (k21 - l3) * (k31 - l3) / d3,
            // c4..c6
            k21 * (k31 - l1) / d1,
            k21 * (k31 - l2) / d2,
            k21 * (k31 - l3) / d3,
            // c7..c9
            k31 * (k21 - l1) / d1,
            k31 * (k21 - l2) / d2,
            k31 * (k21 - l3) / d3,
            // c10..c12
            k12 * (k31 - l1) / d1,
            k12 * (k31 - l2) / d2,
            k12 * (k31 - l3) / d3,
            // c13..c15
            ((k1Sum - l1) * (k31 - l1) - (k13 * k31)) / d1,
            ((k1Sum - l2) * (k31 - l2) - (k13 * k31)) / d2,
            ((k1Sum - l3) * (k31 - l3) - (k13 * k31)) / d3,
            // c16..c18
            k12 * k31 / d1,
            k12 * k31 / d2,
            k12 * k31 / d3,
            // c19..c21
            k13 * (k21 - l1) / d1,
            k13 * (k21 - l2) / d2,
            k13 * (k21 - l3) / d3,
            // c22..c24
            k21 * k13 / d1,
            k21 * k13 / d2,
            k21 * k13 / d3,
            // c25..c27
            ((k1Sum - l1) * (k21 - l1) - (k12 * k21)) / d1,
            ((k1Sum - l2) * (k21 - l2) - (k12 * k21)) / d2,
            ((k1Sum - l3) * (k21 - l3) - (k12 * k21)) / d3
        )
        return ThreeCmtEigen(l1, l2, l3, coef)
    }

    /**
     * 三室静脉模型（three_compartments）。
     * - `p`: `[k10, k12, k13, k21, k31]`
     * - `x`: `[central, peripheral1, peripheral2]`
     * - `rateiv`: `[rate_central]`
     */
    fun threeCompartments(x: DoubleArray, p: DoubleArray, t: Double, rateiv: DoubleArray): DoubleArray {
        val eigen = computeThreeCmtEigen(p[0], p[1], p[2], p[3], p[4])
        val l1 = eigen.l1
        val l2 = eigen.l2
        val l3 = eigen.l3
        val c = eigen.c

        val e1 = exp(-l1 * t)
        val e2 = exp(-l2 * t)
        val e3 = exp(-l3 * t)

        val m00 = c[0] * e1 + c[1] * e2 + c[2] * e3
        val m01 = c[3] * e1 + c[4] * e2 + c[5] * e3
        val m02 = c[6] * e1 + c[7] * e2 + c[8] * e3
        val m10 = c[9] * e1 + c[10] * e2 + c[11] * e3
        val m11 = c[12] * e1 + c[13] * e2 + c[14] * e3
        val m12 = c[15] * e1 + c[16] * e2 + c[17] * e3
        val m20 = c[18] * e1 + c[19] * e2 + c[20] * e3
        val m21 = c[21] * e1 + c[22] * e2 + c[23] * e3
        val m22 = c[24] * e1 + c[25] * e2 + c[26] * e3

        val nz0 = m00 * x[0] + m01 * x[1] + m02 * x[2]
        val nz1 = m10 * x[0] + m11 * x[1] + m12 * x[2]
        val nz2 = m20 * x[0] + m21 * x[1] + m22 * x[2]

        val g1 = oneMinusExpOverK(l1, t)
        val g2 = oneMinusExpOverK(l2, t)
        val g3 = oneMinusExpOverK(l3, t)
        val rate = rateiv[0]

        val inf0 = (g1 * c[0] + g2 * c[1] + g3 * c[2]) * rate
        val inf1 = (g1 * c[9] + g2 * c[10] + g3 * c[11]) * rate
        val inf2 = (g1 * c[18] + g2 * c[19] + g3 * c[20]) * rate

        val xout = x.copyOf()
        xout[0] = nz0 + inf0
        xout[1] = nz1 + inf1
        xout[2] = nz2 + inf2
        return xout
    }

    /**
     * 三室清除率参数化静脉模型（three_compartments_cl）。
     * - `p`: `[CL, Q2, Q3, Vc, V2, V3]`
     * - `x`: `[central, peripheral1, peripheral2]`
     */
    fun threeCompartmentsCl(
        x: DoubleArray,
        p: DoubleArray,
        t: Double,
        rateiv: DoubleArray
    ): DoubleArray {
        val cl = p[0]
        val q2 = p[1]
        val q3 = p[2]
        val vc = p[3]
        val v2 = p[4]
        val v3 = p[5]
        return threeCompartments(x, doubleArrayOf(cl / vc, q2 / vc, q3 / vc, q2 / v2, q3 / v3), t, rateiv)
    }

    /**
     * 三室一阶吸收模型（three_compartments_with_absorption）。
     * - `p`: `[ka, k10, k12, k13, k21, k31]`
     * - `x`: `[gut, central, peripheral1, peripheral2]`
     * - `rateiv`: `[rate_central]`
     */
    fun threeCompartmentsWithAbsorption(
        x: DoubleArray,
        p: DoubleArray,
        t: Double,
        rateiv: DoubleArray
    ): DoubleArray {
        val ka = p[0]
        val eigen = computeThreeCmtEigen(p[1], p[2], p[3], p[4], p[5])
        val l1 = eigen.l1
        val l2 = eigen.l2
        val l3 = eigen.l3
        val c = eigen.c

        val e1 = exp(-l1 * t)
        val e2 = exp(-l2 * t)
        val e3 = exp(-l3 * t)
        val eKa = exp(-ka * t)

        val m00 = c[0] * e1 + c[1] * e2 + c[2] * e3
        val m01 = c[3] * e1 + c[4] * e2 + c[5] * e3
        val m02 = c[6] * e1 + c[7] * e2 + c[8] * e3
        val m10 = c[9] * e1 + c[10] * e2 + c[11] * e3
        val m11 = c[12] * e1 + c[13] * e2 + c[14] * e3
        val m12 = c[15] * e1 + c[16] * e2 + c[17] * e3
        val m20 = c[18] * e1 + c[19] * e2 + c[20] * e3
        val m21 = c[21] * e1 + c[22] * e2 + c[23] * e3
        val m22 = c[24] * e1 + c[25] * e2 + c[26] * e3

        val nz0 = m00 * x[1] + m01 * x[2] + m02 * x[3]
        val nz1 = m10 * x[1] + m11 * x[2] + m12 * x[3]
        val nz2 = m20 * x[1] + m21 * x[2] + m22 * x[3]

        val g1 = oneMinusExpOverK(l1, t)
        val g2 = oneMinusExpOverK(l2, t)
        val g3 = oneMinusExpOverK(l3, t)
        val rate = rateiv[0]

        val inf0 = (g1 * c[0] + g2 * c[1] + g3 * c[2]) * rate
        val inf1 = (g1 * c[9] + g2 * c[10] + g3 * c[11]) * rate
        val inf2 = (g1 * c[18] + g2 * c[19] + g3 * c[20]) * rate

        val a1 = expDiffOverDiff(l1, ka, t)
        val a2 = expDiffOverDiff(l2, ka, t)
        val a3 = expDiffOverDiff(l3, ka, t)
        val absScale = ka * x[0]

        val abs0 = (a1 * c[0] + a2 * c[1] + a3 * c[2]) * absScale
        val abs1 = (a1 * c[9] + a2 * c[10] + a3 * c[11]) * absScale
        val abs2 = (a1 * c[18] + a2 * c[19] + a3 * c[20]) * absScale

        val xout = x.copyOf()
        xout[0] = x[0] * eKa
        xout[1] = nz0 + inf0 + abs0
        xout[2] = nz1 + inf1 + abs1
        xout[3] = nz2 + inf2 + abs2
        return xout
    }

    /**
     * 三室清除率参数化一阶吸收模型（three_compartments_cl_with_absorption）。
     * - `p`: `[ka, CL, Q2, Q3, Vc, V2, V3]`
     * - `x`: `[gut, central, peripheral1, peripheral2]`
     */
    fun threeCompartmentsClWithAbsorption(
        x: DoubleArray,
        p: DoubleArray,
        t: Double,
        rateiv: DoubleArray
    ): DoubleArray {
        val ka = p[0]
        val cl = p[1]
        val q2 = p[2]
        val q3 = p[3]
        val vc = p[4]
        val v2 = p[5]
        val v3 = p[6]
        return threeCompartmentsWithAbsorption(
            x,
            doubleArrayOf(ka, cl / vc, q2 / vc, q3 / vc, q2 / v2, q3 / v3),
            t,
            rateiv
        )
    }
}
