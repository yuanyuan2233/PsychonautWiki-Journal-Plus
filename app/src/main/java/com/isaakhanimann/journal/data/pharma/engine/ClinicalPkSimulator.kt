package com.isaakhanimann.journal.data.pharma.engine

import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.MetaboliteRole
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolAnalyticalKernels
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolAnalyticalSolver
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolEvent
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolOdeSolver
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * 临床给药事件（单位：小时、mg）。
 */
data class ClinicalDoseEvent(
    val timeHours: Double,
    val doseMg: Double,
    val infusionDurationHours: Double = 0.0
)

/**
 * CYP450 / 酶促动力学动态修正因子（由相互作用引擎计算并喂给 PK 仿真器）。
 */
data class PkKineticModifier(
    val halfLifeMultiplier: Double = 1.0,
    val activeMetaboliteMultiplier: Double = 1.0,
    val isProdrugBlocked: Boolean = false
) {
    val keMultiplier: Double
        get() = if (halfLifeMultiplier > 0.0 && halfLifeMultiplier.isFinite()) {
            1.0 / halfLifeMultiplier
        } else {
            1.0
        }

    val isNeutral: Boolean
        get() = abs(halfLifeMultiplier - 1.0) < 1e-9 &&
            abs(activeMetaboliteMultiplier - 1.0) < 1e-9 &&
            !isProdrugBlocked
}

/**
 * 单个时间点的完整临床 PK 仿真输出。
 */
data class ClinicalPkPoint(
    val timeHours: Double,
    /** 中央室母体浓度（当 Vd=1 时数值等于中央室药量 mg） */
    val parentConcentration: Double,
    /** 各活性代谢物浓度映射：metaboliteId -> concentration */
    val metaboliteConcentrations: Map<String, Double>,
    /** 总活性组分等效暴露（母体 + 按 exposureRatio 加权的全部活性代谢物；前药可降低母体权重） */
    val totalActiveExposure: Double,
    /** 底层 pharmsol 完整状态向量快照 */
    val compartmentState: DoubleArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ClinicalPkPoint) return false
        return timeHours == other.timeHours &&
            parentConcentration == other.parentConcentration &&
            metaboliteConcentrations == other.metaboliteConcentrations &&
            totalActiveExposure == other.totalActiveExposure &&
            compartmentState.contentEquals(other.compartmentState)
    }

    override fun hashCode(): Int {
        var result = timeHours.hashCode()
        result = 31 * result + parentConcentration.hashCode()
        result = 31 * result + metaboliteConcentrations.hashCode()
        result = 31 * result + totalActiveExposure.hashCode()
        result = 31 * result + compartmentState.contentHashCode()
        return result
    }
}

data class ClinicalPkSimulationResult(
    val formulationId: String,
    val resolvedKaHoursInv: Double?,
    val resolvedKeHoursInv: Double,
    val effectiveHalfLifeHours: Double,
    val washoutHours: Double,
    val points: List<ClinicalPkPoint>
)

/**
 * 临床药代动力学仿真引擎（底层完全委托给 LAPKB/pharmsol 1/2/3 室解析核与同构 RK45 ODE 求解器）。
 */
object ClinicalPkSimulator {

    private val LN_2 = ln(2.0)

    /**
     * 已知消除速率常数 [ke] 与一阶口服达峰时间 [tMax]，精确反解方程
     * `tMax = ln(ka / ke) / (ka - ke)` 求出吸收速率常数 `ka`。
     *
     * 若 `tMax * ke == 1`，精确解为 `ka = ke`；
     * 若 `tMax * ke < 1`，常规快吸收分支 `ka > ke`；
     * 若 `tMax * ke > 1`，翻转型（flip-flop，如长效肌注 Depot）分支 `0 < ka < ke`。
     */
    fun solveKaFromTmaxAndKe(tMaxHours: Double, keHoursInv: Double): Double {
        require(tMaxHours > 0.0 && tMaxHours.isFinite()) { "tMaxHours 必须为正有限数：$tMaxHours" }
        require(keHoursInv > 0.0 && keHoursInv.isFinite()) { "keHoursInv 必须为正有限数：$keHoursInv" }

        val product = keHoursInv * tMaxHours
        if (abs(product - 1.0) < 1e-8) {
            return keHoursInv
        }

        // f(r) = ln(r) / (r - 1) - ke * tMax = 0，其中 r = ka / ke > 0
        // g(r) = ln(r) / (r - 1) 在 (0, +inf) 上严格单调递减，g(1) = 1
        var low: Double
        var high: Double
        if (product < 1.0) {
            low = 1.0 + 1e-12
            high = 2.0
            while (ln(high) / (high - 1.0) > product && high < 1e9) {
                high *= 2.0
            }
        } else {
            high = 1.0 - 1e-12
            low = 0.5
            while (ln(low) / (low - 1.0) < product && low > 1e-9) {
                low *= 0.5
            }
        }

        repeat(80) {
            val mid = 0.5 * (low + high)
            val valMid = ln(mid) / (mid - 1.0)
            if (valMid > product) {
                low = mid
            } else {
                high = mid
            }
        }
        return 0.5 * (low + high) * keHoursInv
    }

    /**
     * 解析制剂基础消除速率常数 ke（1/h）。
     */
    fun resolveBaseKe(
        formulation: ClinicalFormulationDto,
        primaryMoiety: ActiveMoietyDto? = null
    ): Double {
        formulation.keHoursInv?.takeIf { it > 0.0 && it.isFinite() }?.let { return it }
        val cl = formulation.clearanceLPerH?.takeIf { it > 0.0 && it.isFinite() }
        val vc = formulation.vdCentralL?.takeIf { it > 0.0 && it.isFinite() }
        if (cl != null && vc != null) {
            return cl / vc
        }
        val hl = formulation.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
            ?: primaryMoiety?.referenceHalfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
            ?: 4.0
        return LN_2 / hl
    }

    /**
     * 执行临床制剂多剂次仿真：
     * - 无活性代谢物时：直接走 LAPKB/pharmsol 1/2/3 室闭式解析求解器（速度最快、零截断误差）；
     * - 存在活性代谢物时：走与 pharmsol 完全同构的 RK45 ODE 串联房室求解器（支持多条活性代谢物与前药阻断）。
     */
    fun simulate(
        formulation: ClinicalFormulationDto,
        doses: List<ClinicalDoseEvent>,
        sampleTimesHours: List<Double>,
        primaryMoiety: ActiveMoietyDto? = null,
        activeMetabolites: List<ActiveMetaboliteDto> = emptyList(),
        kineticModifier: PkKineticModifier = PkKineticModifier()
    ): ClinicalPkSimulationResult {
        val baseKe = resolveBaseKe(formulation, primaryMoiety)
        val effectiveKe = (baseKe * kineticModifier.keMultiplier).coerceAtLeast(1e-6)
        val vdCentral = formulation.vdCentralL?.takeIf { it > 0.0 && it.isFinite() } ?: 1.0
        val bioFraction = (formulation.bioavailabilityFraction ?: defaultBioavailability(formulation.route))
            .coerceIn(0.01, 1.0)
        val isIv = formulation.route.equals("INTRAVENOUS", ignoreCase = true) ||
            formulation.route.equals("IV", ignoreCase = true)
        val usesZeroOrderRelease = !isIv &&
            (formulation.releaseMechanism == ReleaseMechanism.ER ||
                formulation.releaseMechanism == ReleaseMechanism.CR) &&
            formulation.releaseDurationHours > 0.0
        val hasAbsorptionCompartment = !isIv && !usesZeroOrderRelease

        val resolvedKa = if (hasAbsorptionCompartment) {
            formulation.kaHoursInv?.takeIf { it > 0.0 && it.isFinite() }
                ?: run {
                    val tMax = formulation.tmaxHours?.takeIf { it > 0.0 && it.isFinite() }
                        ?: defaultTmaxHours(formulation.route, formulation.releaseMechanism)
                    solveKaFromTmaxAndKe(tMax, baseKe)
                }
        } else {
            null
        }

        val validMetabolites = activeMetabolites.filter { it.halfLifeHours > 0.0 && it.halfLifeHours.isFinite() }
        val lagTime = if (isIv) 0.0 else formulation.lagTimeHours.coerceAtLeast(0.0)

        val events = buildPharmsolEvents(
            doses = doses,
            sampleTimesHours = sampleTimesHours,
            isIv = isIv,
            usesZeroOrderRelease = usesZeroOrderRelease,
            releaseDurationHours = formulation.releaseDurationHours,
            hasAbsorptionCompartment = hasAbsorptionCompartment
        )

        val effectiveParentHl = LN_2 / effectiveKe
        val maxMetaboliteHl = validMetabolites.maxOfOrNull { it.halfLifeHours } ?: 0.0
        val overallEffectiveHl = max(effectiveParentHl, maxMetaboliteHl)
        val washoutHours = primaryMoiety?.defaultWashoutHours?.takeIf { it > 0.0 }
            ?: (overallEffectiveHl * 5.0)

        if (validMetabolites.isEmpty()) {
            val points = simulateAnalytical(
                formulation = formulation,
                events = events,
                ka = resolvedKa,
                ke = effectiveKe,
                vdCentral = vdCentral,
                lagTime = lagTime,
                bioFraction = if (isIv) 1.0 else bioFraction,
                hasAbsorptionCompartment = hasAbsorptionCompartment
            )
            return ClinicalPkSimulationResult(
                formulationId = formulation.formulationId,
                resolvedKaHoursInv = resolvedKa,
                resolvedKeHoursInv = effectiveKe,
                effectiveHalfLifeHours = overallEffectiveHl,
                washoutHours = washoutHours,
                points = points
            )
        }

        val points = simulateWithMetaboliteOde(
            formulation = formulation,
            events = events,
            ka = resolvedKa,
            ke = effectiveKe,
            vdCentral = vdCentral,
            lagTime = lagTime,
            bioFraction = if (isIv) 1.0 else bioFraction,
            hasAbsorptionCompartment = hasAbsorptionCompartment,
            metabolites = validMetabolites,
            kineticModifier = kineticModifier
        )
        return ClinicalPkSimulationResult(
            formulationId = formulation.formulationId,
            resolvedKaHoursInv = resolvedKa,
            resolvedKeHoursInv = effectiveKe,
            effectiveHalfLifeHours = overallEffectiveHl,
            washoutHours = washoutHours,
            points = points
        )
    }

    private fun buildPharmsolEvents(
        doses: List<ClinicalDoseEvent>,
        sampleTimesHours: List<Double>,
        isIv: Boolean,
        usesZeroOrderRelease: Boolean,
        releaseDurationHours: Double,
        hasAbsorptionCompartment: Boolean
    ): List<PharmsolEvent> {
        val events = ArrayList<PharmsolEvent>(doses.size + sampleTimesHours.size)
        for (dose in doses) {
            if (dose.doseMg <= 0.0 || !dose.doseMg.isFinite()) continue
            when {
                isIv && dose.infusionDurationHours > 0.0 -> {
                    events += PharmsolEvent.Infusion(
                        time = dose.timeHours,
                        amount = dose.doseMg,
                        duration = dose.infusionDurationHours,
                        input = 0
                    )
                }

                isIv -> {
                    events += PharmsolEvent.Bolus(
                        time = dose.timeHours,
                        amount = dose.doseMg,
                        input = 0
                    )
                }

                usesZeroOrderRelease -> {
                    events += PharmsolEvent.Infusion(
                        time = dose.timeHours,
                        amount = dose.doseMg,
                        duration = releaseDurationHours,
                        input = 0
                    )
                }

                hasAbsorptionCompartment -> {
                    events += PharmsolEvent.Bolus(
                        time = dose.timeHours,
                        amount = dose.doseMg,
                        input = 0
                    )
                }
            }
        }
        for (t in sampleTimesHours) {
            events += PharmsolEvent.Observation(time = t, outeq = 0)
        }
        return events
    }

    private fun simulateAnalytical(
        formulation: ClinicalFormulationDto,
        events: List<PharmsolEvent>,
        ka: Double?,
        ke: Double,
        vdCentral: Double,
        lagTime: Double,
        bioFraction: Double,
        hasAbsorptionCompartment: Boolean
    ): List<ClinicalPkPoint> {
        val kcp = formulation.kcpHoursInv?.takeIf { it > 0.0 && it.isFinite() }
        val kpc = formulation.kpcHoursInv?.takeIf { it > 0.0 && it.isFinite() }
        val k13 = formulation.k13HoursInv?.takeIf { it > 0.0 && it.isFinite() }
        val k31 = formulation.k31HoursInv?.takeIf { it > 0.0 && it.isFinite() }

        val effectiveCompartments = when {
            formulation.compartmentCount == 3 && kcp != null && kpc != null && k13 != null && k31 != null -> 3
            formulation.compartmentCount >= 2 && kcp != null && kpc != null -> 2
            else -> 1
        }

        val centralIndex = if (hasAbsorptionCompartment) 1 else 0
        val nStates = effectiveCompartments + if (hasAbsorptionCompartment) 1 else 0

        val (kernel, params) = when {
            effectiveCompartments == 1 && !hasAbsorptionCompartment ->
                PharmsolAnalyticalKernels::oneCompartment to doubleArrayOf(ke)

            effectiveCompartments == 1 && hasAbsorptionCompartment ->
                PharmsolAnalyticalKernels::oneCompartmentWithAbsorption to doubleArrayOf(ka!!, ke)

            effectiveCompartments == 2 && !hasAbsorptionCompartment ->
                PharmsolAnalyticalKernels::twoCompartments to doubleArrayOf(ke, kcp!!, kpc!!)

            effectiveCompartments == 2 && hasAbsorptionCompartment ->
                PharmsolAnalyticalKernels::twoCompartmentsWithAbsorption to doubleArrayOf(ke, ka!!, kcp!!, kpc!!)

            effectiveCompartments == 3 && !hasAbsorptionCompartment ->
                PharmsolAnalyticalKernels::threeCompartments to doubleArrayOf(ke, kcp!!, k13!!, kpc!!, k31!!)

            else ->
                PharmsolAnalyticalKernels::threeCompartmentsWithAbsorption to doubleArrayOf(
                    ka!!, ke, kcp!!, k13!!, kpc!!, k31!!
                )
        }

        val solver = PharmsolAnalyticalSolver(
            nStates = nStates,
            nInputs = 1,
            nOutputs = 1,
            kernel = kernel,
            lag = { _, _, _ -> lagTime },
            bioavailability = { _, _, _ -> bioFraction },
            outputs = { x, _, _, _, y -> y[0] = x[centralIndex] / vdCentral }
        )

        val predictions = solver.simulate(events, params)
        return predictions.map { pred ->
            val parentConc = pred.prediction.coerceAtLeast(0.0)
            ClinicalPkPoint(
                timeHours = pred.time,
                parentConcentration = parentConc,
                metaboliteConcentrations = emptyMap(),
                totalActiveExposure = parentConc,
                compartmentState = pred.state
            )
        }
    }

    /**
     * 母体（1/2 室 + 可选吸收室）串联 M 条活性代谢物室的 ODE 联合仿真。
     */
    private fun simulateWithMetaboliteOde(
        formulation: ClinicalFormulationDto,
        events: List<PharmsolEvent>,
        ka: Double?,
        ke: Double,
        vdCentral: Double,
        lagTime: Double,
        bioFraction: Double,
        hasAbsorptionCompartment: Boolean,
        metabolites: List<ActiveMetaboliteDto>,
        kineticModifier: PkKineticModifier
    ): List<ClinicalPkPoint> {
        val kcp = formulation.kcpHoursInv?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val kpc = formulation.kpcHoursInv?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val hasPeripheral = formulation.compartmentCount >= 2 && kcp > 0.0 && kpc > 0.0

        val gutIdx = if (hasAbsorptionCompartment) 0 else -1
        val centralIdx = if (hasAbsorptionCompartment) 1 else 0
        val periphIdx = if (hasPeripheral) centralIdx + 1 else -1
        val metStartIdx = if (hasPeripheral) periphIdx + 1 else centralIdx + 1
        val nStates = metStartIdx + metabolites.size

        val metKe = DoubleArray(metabolites.size) { i -> LN_2 / metabolites[i].halfLifeHours }
        val metFm = DoubleArray(metabolites.size) { i ->
            val baseFm = metabolites[i].formationFraction.coerceIn(0.0, 1.0)
            val mult = if (kineticModifier.isProdrugBlocked &&
                metabolites[i].pharmacologicalRole == MetaboliteRole.PRODRUG_ACTIVE
            ) {
                kineticModifier.activeMetaboliteMultiplier.coerceIn(0.0, 1.0)
            } else {
                kineticModifier.activeMetaboliteMultiplier.coerceAtLeast(0.0)
            }
            baseFm * mult
        }

        val solver = PharmsolOdeSolver(
            nStates = nStates,
            nInputs = 1,
            nOutputs = 1,
            rhs = { x, _, _, rateiv, dx ->
                dx.fill(0.0)
                var inflowToCentral = rateiv[0]
                if (gutIdx >= 0) {
                    val absRate = ka!! * x[gutIdx]
                    dx[gutIdx] = -absRate
                    inflowToCentral += absRate
                }
                val elimRate = ke * x[centralIdx]
                dx[centralIdx] = inflowToCentral - elimRate
                if (periphIdx >= 0) {
                    val cToP = kcp * x[centralIdx]
                    val pToC = kpc * x[periphIdx]
                    dx[centralIdx] += pToC - cToP
                    dx[periphIdx] = cToP - pToC
                }
                for (i in metabolites.indices) {
                    val mIdx = metStartIdx + i
                    dx[mIdx] = metFm[i] * elimRate - metKe[i] * x[mIdx]
                }
            },
            lag = { _, _, _ -> lagTime },
            bioavailability = { _, _, _ -> bioFraction },
            applyBolus = { x, _, amount ->
                if (gutIdx >= 0) {
                    x[gutIdx] += amount
                } else {
                    x[centralIdx] += amount
                }
            },
            outputs = { x, _, _, _, y -> y[0] = x[centralIdx] / vdCentral }
        )

        val predictions = solver.simulate(events, doubleArrayOf())
        val parentWeight = if (formulation.pkRole == ClinicalPkRole.PRODRUG) 0.15 else 1.0

        return predictions.map { pred ->
            val parentConc = (pred.state[centralIdx] / vdCentral).coerceAtLeast(0.0)
            val metMap = LinkedHashMap<String, Double>(metabolites.size)
            var metWeightedSum = 0.0
            for (i in metabolites.indices) {
                val conc = (pred.state[metStartIdx + i] / vdCentral).coerceAtLeast(0.0)
                val met = metabolites[i]
                metMap[met.metaboliteId] = conc
                metWeightedSum += conc * met.exposureRatio.coerceAtLeast(0.0)
            }
            val totalExposure = parentConc * parentWeight + metWeightedSum
            ClinicalPkPoint(
                timeHours = pred.time,
                parentConcentration = parentConc,
                metaboliteConcentrations = metMap,
                totalActiveExposure = totalExposure,
                compartmentState = pred.state
            )
        }
    }

    private fun defaultBioavailability(route: String): Double {
        return when (route.uppercase()) {
            "INTRAVENOUS", "IV" -> 1.0
            "INTRAMUSCULAR", "IM", "SUBCUTANEOUS", "SC" -> 0.9
            "INHALED", "SMOKED" -> 0.7
            "INSUFFLATED", "RECTAL", "SUBLINGUAL", "BUCCAL" -> 0.65
            else -> 0.55
        }
    }

    private fun defaultTmaxHours(route: String, release: ReleaseMechanism): Double {
        if (release == ReleaseMechanism.ER || release == ReleaseMechanism.CR) return 4.0
        return when (route.uppercase()) {
            "INTRAVENOUS", "IV" -> 0.05
            "SMOKED", "INHALED" -> 0.1
            "INSUFFLATED", "SUBLINGUAL", "BUCCAL" -> 0.35
            "INTRAMUSCULAR", "IM", "RECTAL" -> 0.75
            "SUBCUTANEOUS", "SC" -> 1.0
            "TRANSDERMAL" -> 8.0
            else -> 1.5
        }
    }
}
