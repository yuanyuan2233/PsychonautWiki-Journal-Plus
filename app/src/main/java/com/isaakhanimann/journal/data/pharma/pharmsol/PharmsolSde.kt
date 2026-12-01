/*
 * Derived from LAPKB/pharmsol (https://github.com/LAPKB/pharmsol)
 * Upstream commit: 15940d9eea724d379645509950e8f493b616273f
 * Upstream module: src/simulator/equation/sde/
 * License: GNU General Public License v3.0 (GPL-3.0)
 */

package com.isaakhanimann.journal.data.pharma.pharmsol

import kotlin.math.exp
import kotlin.math.expm1
import kotlin.math.sqrt

data class SdeMoments(
    val time: Double,
    val mean: Double,
    val variance: Double,
    val sd: Double
)

/**
 * 一房室几何布朗运动随机消除 SDE：
 * `dA = -ke * A * dt + sigma * A * dW`（Itô 解释）
 *
 * 解析矩公式：
 * - `E[A(t)] = A0 * exp(-ke * t)`
 * - `Var[A(t)] = A0^2 * exp(-2 * ke * t) * (exp(sigma^2 * t) - 1)`
 * - `SD[A(t)] = sqrt(Var[A(t)])`
 */
object PharmsolSde {

    fun geometricBrownianMoments(
        a0: Double,
        ke: Double,
        sigma: Double,
        time: Double
    ): SdeMoments {
        val mean = a0 * exp(-ke * time)
        val variance = (mean * mean) * expm1(sigma * sigma * time)
        val safeVar = variance.coerceAtLeast(0.0)
        return SdeMoments(
            time = time,
            mean = mean,
            variance = safeVar,
            sd = sqrt(safeVar)
        )
    }
}
