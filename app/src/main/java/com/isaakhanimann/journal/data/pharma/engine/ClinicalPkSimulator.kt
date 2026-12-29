package com.isaakhanimann.journal.data.pharma.engine

import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.MetaboliteRole
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.pharma.pharmsol.AnalyticalDegenerateEigenException
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolAnalyticalKernels
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolAnalyticalSolver
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolEvent
import com.isaakhanimann.journal.data.pharma.pharmsol.PharmsolOdeSolver
import java.util.Locale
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
    /** 各活性/毒性代谢物浓度映射：metaboliteId -> concentration */
    val metaboliteConcentrations: Map<String, Double>,
    /** 总活性组分等效暴露（母体 + 活性代谢物；纯毒性代谢物不计入总活性） */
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
    val points: List<ClinicalPkPoint>,
    val methodology: PkModelMethodology = PkModelMethodology.CLINICAL_COMPARTMENT_V2,
    /** 全部消除参数缺失/无效时是否触发了 4.0h 默认半衰期回退 */
    val usedDefaultHalfLifeFallback: Boolean = false
)

/**
 * 临床药代动力学仿真引擎（底层委托给 LAPKB/pharmsol 1/2/3 室解析核与同构 RK45 ODE 求解器）。
 *
 * 支持两套明确区分的药代口径：
 * 1. [PkModelMethodology.CLINICAL_COMPARTMENT_V2]（新药标准）：严格采用串联房室 ODE（真实 fm + 独立效价权重）；
 * 2. [PkModelMethodology.LEGACY_EQUIVALENT_V1] / [PkModelMethodology.LEGACY_DURATION_FALLBACK]（存量老物质兼容）：
 *    母体由 s0 内核求解（含零级米氏饱和消除），活性代谢物保留旧版等效暴露口径避免双重加权与历史曲线跳变。
 */
object ClinicalPkSimulator {

    private val LN_2 = ln(2.0)
    private const val ZERO_ORDER_KM_FRACTION = 0.08
    private const val ALCOHOL_REFERENCE_DOSE_MG = 28_000.0

    /**
     * 已知消除速率常数 [ke] 与一阶口服达峰时间 [tMax]，精确反解方程
     * `tMax = ln(ka / ke) / (ka - ke)` 求出吸收速率常数 `ka`。
     *
     * 若 `tMax * ke == 1`，精确解为 `ka = ke`；
     * 若 `tMax * ke < 1`，常规快吸收分支 `ka > ke`；
     * 若 `tMax * ke > 1`，翻转型（flip-flop，如长效肌注 Depot）分支 `0 < ka < ke`。
     */
    fun solveKaFromTmaxAndKe(tMaxHours: Double, keHoursInv: Double): Double {
        require(tMaxHours > 0.0 && tMaxHours.isFinite()) { "tMaxHours must be positive and finite: $tMaxHours" }
        require(keHoursInv > 0.0 && keHoursInv.isFinite()) { "keHoursInv must be positive and finite: $keHoursInv" }

        val product = keHoursInv * tMaxHours
        if (abs(product - 1.0) < 1e-8) {
            return keHoursInv
        }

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
     * 常规快吸收分支反解：当非 Depot 药物因旧药典 Tmax 指向活性代谢物而出现 `ke * tMax >= 0.96` 时，
     * 限制在快吸收安全边界 `ka = 1.05 * ke`，避免误入极端 `ka -> 0` 翻转分支导致药物滞留胃肠道。
     */
    private fun solveKaSafely(
        tMaxHours: Double,
        keHoursInv: Double,
        allowFlipFlop: Boolean
    ): Double {
        if (!allowFlipFlop && keHoursInv * tMaxHours >= 0.96) {
            return keHoursInv * 1.05
        }
        return solveKaFromTmaxAndKe(tMaxHours, keHoursInv)
    }

    /**
     * 解析制剂基础消除速率常数 ke（1/h），并显式返回是否触发了 4.0h 默认半衰期回退。
     */
    fun resolveBaseKeWithFallbackFlag(
        formulation: ClinicalFormulationDto,
        primaryMoiety: ActiveMoietyDto? = null
    ): Pair<Double, Boolean> {
        formulation.keHoursInv?.takeIf { it > 0.0 && it.isFinite() }?.let { return it to false }
        val cl = formulation.clearanceLPerH?.takeIf { it > 0.0 && it.isFinite() }
        val vc = formulation.vdCentralL?.takeIf { it > 0.0 && it.isFinite() }
        if (cl != null && vc != null) {
            return (cl / vc) to false
        }
        val hl = formulation.halfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
            ?: primaryMoiety?.referenceHalfLifeHours?.takeIf { it > 0.0 && it.isFinite() }
        return if (hl != null) {
            (LN_2 / hl) to false
        } else {
            (LN_2 / 4.0) to true
        }
    }

    /**
     * 解析制剂基础消除速率常数 ke（1/h）。
     */
    fun resolveBaseKe(
        formulation: ClinicalFormulationDto,
        primaryMoiety: ActiveMoietyDto? = null
    ): Double = resolveBaseKeWithFallbackFlag(formulation, primaryMoiety).first

    /**
     * 执行临床制剂多剂次仿真。
     *
     * @param methodology 模型计算口径：新增临床药物使用 [PkModelMethodology.CLINICAL_COMPARTMENT_V2]；
     *   存量旧药典适配物质传入 [PkModelMethodology.LEGACY_EQUIVALENT_V1] 或 [PkModelMethodology.LEGACY_DURATION_FALLBACK]。
     * @param zeroOrderReferenceDoseMg 零级/米氏饱和消除的标定参考剂量（mg），缺省时大剂量克级物质（如乙醇）按 28,000 mg 标定（对应人体 Vmax ≈ 7.8 g/h）。
     */
    fun simulate(
        formulation: ClinicalFormulationDto,
        doses: List<ClinicalDoseEvent>,
        sampleTimesHours: List<Double>,
        primaryMoiety: ActiveMoietyDto? = null,
        activeMetabolites: List<ActiveMetaboliteDto> = emptyList(),
        kineticModifier: PkKineticModifier = PkKineticModifier(),
        methodology: PkModelMethodology = PkModelMethodology.CLINICAL_COMPARTMENT_V2,
        zeroOrderReferenceDoseMg: Double? = null
    ): ClinicalPkSimulationResult {
        val (baseKe, usedDefaultHlFallback) = resolveBaseKeWithFallbackFlag(formulation, primaryMoiety)
        val effectiveKe = (baseKe * kineticModifier.keMultiplier).takeIf { it.isFinite() }?.coerceAtLeast(1e-6) ?: 1e-6
        val vdCentral = formulation.vdCentralL?.takeIf { it > 0.0 && it.isFinite() } ?: 1.0
        val bioFraction = (formulation.bioavailabilityFraction?.takeIf { it.isFinite() }
            ?: defaultBioavailability(formulation.route))
            .coerceIn(0.01, 1.0)
        val isIv = formulation.route.equals("INTRAVENOUS", ignoreCase = true) ||
            formulation.route.equals("IV", ignoreCase = true)
        val safeReleaseDurationHours = formulation.releaseDurationHours
            .takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val usesZeroOrderRelease = !isIv &&
            (formulation.releaseMechanism == ReleaseMechanism.ER ||
                formulation.releaseMechanism == ReleaseMechanism.CR) &&
            safeReleaseDurationHours > 0.0
        val hasAbsorptionCompartment = !isIv && !usesZeroOrderRelease
        val allowFlipFlop = formulation.pkRole == ClinicalPkRole.DEPOT_FLIP_FLOP ||
            formulation.releaseMechanism == ReleaseMechanism.DEPOT

        val resolvedKa = if (hasAbsorptionCompartment) {
            formulation.kaHoursInv?.takeIf { it > 0.0 && it.isFinite() }
                ?: run {
                    val tMax = formulation.tmaxHours?.takeIf { it > 0.0 && it.isFinite() }
                        ?: defaultTmaxHours(formulation.route, formulation.releaseMechanism)
                    solveKaSafely(tMax, baseKe, allowFlipFlop = allowFlipFlop)
                }
        } else {
            null
        }

        val validDoses = doses.filter {
            it.timeHours.isFinite() &&
                it.doseMg.isFinite() &&
                it.doseMg > 0.0 &&
                it.infusionDurationHours.isFinite() &&
                it.infusionDurationHours >= 0.0
        }
        val validSampleTimes = sampleTimesHours.filter { it.isFinite() }
        val validMetabolites = activeMetabolites
            .filter { it.halfLifeHours.isFinite() && it.halfLifeHours > 0.0 }
            .distinctBy { it.metaboliteId }
        val lagTime = if (isIv) 0.0 else (formulation.lagTimeHours.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0)
        val effectiveBio = if (isIv) 1.0 else bioFraction
        val safeKa = resolvedKa ?: solveKaSafely(
            defaultTmaxHours(formulation.route, formulation.releaseMechanism),
            baseKe,
            allowFlipFlop = allowFlipFlop
        )
        val hasNonIvProlongedIntake = hasAbsorptionCompartment &&
            validDoses.any { it.infusionDurationHours > 0.0 }

        val events = buildPharmsolEvents(
            doses = validDoses,
            sampleTimesHours = validSampleTimes,
            isIv = isIv,
            usesZeroOrderRelease = usesZeroOrderRelease,
            releaseDurationHours = safeReleaseDurationHours,
            hasAbsorptionCompartment = hasAbsorptionCompartment
        )

        val safeHlMult = kineticModifier.halfLifeMultiplier.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val isDepotForm = formulation.pkRole == ClinicalPkRole.DEPOT_FLIP_FLOP ||
            formulation.releaseMechanism == ReleaseMechanism.DEPOT
        val eliminationParentHl = LN_2 / effectiveKe
        val depotAbsorptionHl = if (isDepotForm && hasAbsorptionCompartment && safeKa > 0.0 && safeKa.isFinite()) {
            LN_2 / safeKa
        } else {
            0.0
        }
        val effectiveParentHl = max(eliminationParentHl, depotAbsorptionHl)
        val maxActiveMetHl = (validMetabolites
            .filter { it.pharmacologicalRole != MetaboliteRole.TOXIC_METABOLITE }
            .maxOfOrNull { it.halfLifeHours } ?: 0.0) * safeHlMult
        val overallEffectiveHl = max(effectiveParentHl, maxActiveMetHl)
        val defaultL1Washout = primaryMoiety?.defaultWashoutHours?.takeIf { it.isFinite() && it > 0.0 }
        val adjustedL1Washout = defaultL1Washout?.let { it * safeHlMult }
        val washoutHours = if (isDepotForm) {
            max(adjustedL1Washout ?: 0.0, overallEffectiveHl * 5.0)
        } else {
            adjustedL1Washout ?: (overallEffectiveHl * 5.0)
        }

        // 路径 A：零级 / 米氏饱和消除（如乙醇 Alcohol）
        if (formulation.pkRole == ClinicalPkRole.ZERO_ORDER) {
            val points = simulateZeroOrderParent(
                formulation = formulation,
                doses = validDoses,
                sampleTimesHours = validSampleTimes,
                events = events,
                ka = resolvedKa,
                baseKe = baseKe,
                effectiveKe = effectiveKe,
                vdCentral = vdCentral,
                lagTime = lagTime,
                bioFraction = effectiveBio,
                hasAbsorptionCompartment = hasAbsorptionCompartment,
                metabolites = validMetabolites,
                kineticModifier = kineticModifier,
                methodology = methodology,
                zeroOrderReferenceDoseMg = zeroOrderReferenceDoseMg
            )
            return ClinicalPkSimulationResult(
                formulationId = formulation.formulationId,
                resolvedKaHoursInv = resolvedKa,
                resolvedKeHoursInv = effectiveKe,
                effectiveHalfLifeHours = overallEffectiveHl,
                washoutHours = washoutHours,
                points = points,
                methodology = methodology,
                usedDefaultHalfLifeFallback = usedDefaultHlFallback
            )
        }

        // 路径 B：存量老物质兼容口径（母体由 s0 内核求解，活性代谢物按旧版等效暴露独立卷积，零双重加权）
        if (methodology.isLegacyCompatible && validMetabolites.isNotEmpty()) {
            val parentPoints = if (hasNonIvProlongedIntake) {
                simulateParentOdeWithGutInfusion(
                    formulation = formulation,
                    events = events,
                    ka = safeKa,
                    ke = effectiveKe,
                    vdCentral = vdCentral,
                    lagTime = lagTime,
                    bioFraction = effectiveBio
                )
            } else {
                simulateAnalytical(
                    formulation = formulation,
                    events = events,
                    ka = resolvedKa,
                    ke = effectiveKe,
                    vdCentral = vdCentral,
                    lagTime = lagTime,
                    bioFraction = effectiveBio,
                    hasAbsorptionCompartment = hasAbsorptionCompartment
                )
            }
            val merged = attachLegacyEquivalentMetabolites(
                parentPoints = parentPoints,
                formulation = formulation,
                doses = validDoses,
                baseKe = baseKe,
                vdCentral = vdCentral,
                lagTime = lagTime,
                bioFraction = effectiveBio,
                metabolites = validMetabolites,
                kineticModifier = kineticModifier
            )
            return ClinicalPkSimulationResult(
                formulationId = formulation.formulationId,
                resolvedKaHoursInv = resolvedKa,
                resolvedKeHoursInv = effectiveKe,
                effectiveHalfLifeHours = overallEffectiveHl,
                washoutHours = washoutHours,
                points = merged,
                methodology = methodology,
                usedDefaultHalfLifeFallback = usedDefaultHlFallback
            )
        }

        // 路径 C：无活性代谢物（解析核优先；若非 IV 含持续摄入区间则用同构 ODE 注入吸收室）
        if (validMetabolites.isEmpty()) {
            val points = if (hasNonIvProlongedIntake) {
                simulateParentOdeWithGutInfusion(
                    formulation = formulation,
                    events = events,
                    ka = safeKa,
                    ke = effectiveKe,
                    vdCentral = vdCentral,
                    lagTime = lagTime,
                    bioFraction = effectiveBio
                )
            } else {
                simulateAnalytical(
                    formulation = formulation,
                    events = events,
                    ka = resolvedKa,
                    ke = effectiveKe,
                    vdCentral = vdCentral,
                    lagTime = lagTime,
                    bioFraction = effectiveBio,
                    hasAbsorptionCompartment = hasAbsorptionCompartment
                )
            }
            return ClinicalPkSimulationResult(
                formulationId = formulation.formulationId,
                resolvedKaHoursInv = resolvedKa,
                resolvedKeHoursInv = effectiveKe,
                effectiveHalfLifeHours = overallEffectiveHl,
                washoutHours = washoutHours,
                points = points,
                methodology = methodology,
                usedDefaultHalfLifeFallback = usedDefaultHlFallback
            )
        }

        // 路径 D：新药标准临床房室口径（母体 + 串联活性代谢物 RK45 ODE，fm 与 potencyWeight 解耦）
        val points = simulateWithMetaboliteOde(
            formulation = formulation,
            events = events,
            ka = resolvedKa,
            ke = effectiveKe,
            vdCentral = vdCentral,
            lagTime = lagTime,
            bioFraction = effectiveBio,
            hasAbsorptionCompartment = hasAbsorptionCompartment,
            hasNonIvProlongedIntake = hasNonIvProlongedIntake,
            metabolites = validMetabolites,
            kineticModifier = kineticModifier
        )
        return ClinicalPkSimulationResult(
            formulationId = formulation.formulationId,
            resolvedKaHoursInv = resolvedKa,
            resolvedKeHoursInv = effectiveKe,
            effectiveHalfLifeHours = overallEffectiveHl,
            washoutHours = washoutHours,
            points = points,
            methodology = methodology,
            usedDefaultHalfLifeFallback = usedDefaultHlFallback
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
        val safeReleaseDuration = releaseDurationHours.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val events = ArrayList<PharmsolEvent>(doses.size + sampleTimesHours.size)
        for (dose in doses) {
            if (!dose.timeHours.isFinite() ||
                !dose.doseMg.isFinite() ||
                dose.doseMg <= 0.0 ||
                !dose.infusionDurationHours.isFinite() ||
                dose.infusionDurationHours < 0.0
            ) {
                continue
            }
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

                usesZeroOrderRelease && safeReleaseDuration > 0.0 -> {
                    val effectiveDuration = max(safeReleaseDuration, dose.infusionDurationHours)
                    events += PharmsolEvent.Infusion(
                        time = dose.timeHours,
                        amount = dose.doseMg,
                        duration = effectiveDuration,
                        input = 0
                    )
                }

                hasAbsorptionCompartment && dose.infusionDurationHours > 0.0 -> {
                    events += PharmsolEvent.Infusion(
                        time = dose.timeHours,
                        amount = dose.doseMg,
                        duration = dose.infusionDurationHours,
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
            if (t.isFinite()) {
                events += PharmsolEvent.Observation(time = t, outeq = 0)
            }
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
            formulation.compartmentCount >= 3 && kcp != null && kpc != null && k13 != null && k31 != null -> 3
            formulation.compartmentCount >= 2 && kcp != null && kpc != null -> 2
            else -> 1
        }

        val centralIndex = if (hasAbsorptionCompartment) 1 else 0
        val nStates = effectiveCompartments + if (hasAbsorptionCompartment) 1 else 0
        val safeKa = ka ?: solveKaSafely(defaultTmaxHours(formulation.route, formulation.releaseMechanism), ke, allowFlipFlop = false)

        val (kernel, params) = when {
            effectiveCompartments == 1 && !hasAbsorptionCompartment ->
                PharmsolAnalyticalKernels::oneCompartment to doubleArrayOf(ke)

            effectiveCompartments == 1 && hasAbsorptionCompartment ->
                PharmsolAnalyticalKernels::oneCompartmentWithAbsorption to doubleArrayOf(safeKa, ke)

            effectiveCompartments == 2 && !hasAbsorptionCompartment ->
                PharmsolAnalyticalKernels::twoCompartments to doubleArrayOf(ke, kcp ?: 0.0, kpc ?: 0.0)

            effectiveCompartments == 2 && hasAbsorptionCompartment ->
                PharmsolAnalyticalKernels::twoCompartmentsWithAbsorption to doubleArrayOf(ke, safeKa, kcp ?: 0.0, kpc ?: 0.0)

            effectiveCompartments == 3 && !hasAbsorptionCompartment ->
                PharmsolAnalyticalKernels::threeCompartments to doubleArrayOf(
                    ke,
                    kcp ?: 0.0,
                    k13 ?: 0.0,
                    kpc ?: 0.0,
                    k31 ?: 0.0
                )

            else ->
                PharmsolAnalyticalKernels::threeCompartmentsWithAbsorption to doubleArrayOf(
                    safeKa,
                    ke,
                    kcp ?: 0.0,
                    k13 ?: 0.0,
                    kpc ?: 0.0,
                    k31 ?: 0.0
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

        val predictions = try {
            val analyticalPreds = solver.simulate(events, params)
            if (analyticalPreds.any { !it.prediction.isFinite() }) {
                return simulateParentCompartmentOdeFallback(
                    events = events,
                    effectiveCompartments = effectiveCompartments,
                    hasAbsorptionCompartment = hasAbsorptionCompartment,
                    ka = safeKa,
                    ke = ke,
                    kcp = kcp ?: 0.0,
                    kpc = kpc ?: 0.0,
                    k13 = k13 ?: 0.0,
                    k31 = k31 ?: 0.0,
                    vdCentral = vdCentral,
                    lagTime = lagTime,
                    bioFraction = bioFraction
                )
            }
            analyticalPreds
        } catch (_: AnalyticalDegenerateEigenException) {
            return simulateParentCompartmentOdeFallback(
                events = events,
                effectiveCompartments = effectiveCompartments,
                hasAbsorptionCompartment = hasAbsorptionCompartment,
                ka = safeKa,
                ke = ke,
                kcp = kcp ?: 0.0,
                kpc = kpc ?: 0.0,
                k13 = k13 ?: 0.0,
                k31 = k31 ?: 0.0,
                vdCentral = vdCentral,
                lagTime = lagTime,
                bioFraction = bioFraction
            )
        }
        return predictions.map { pred ->
            val parentConc = pred.prediction.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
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
     * 解析核遭遇近似重根奇点或非有限输出时的同构 DOPRI45 ODE 数值回退（支持 1/2/3 室、有无吸收室）。
     */
    private fun simulateParentCompartmentOdeFallback(
        events: List<PharmsolEvent>,
        effectiveCompartments: Int,
        hasAbsorptionCompartment: Boolean,
        ka: Double,
        ke: Double,
        kcp: Double,
        kpc: Double,
        k13: Double,
        k31: Double,
        vdCentral: Double,
        lagTime: Double,
        bioFraction: Double
    ): List<ClinicalPkPoint> {
        val gutIdx = if (hasAbsorptionCompartment) 0 else -1
        val centralIdx = if (hasAbsorptionCompartment) 1 else 0
        val periph1Idx = if (effectiveCompartments >= 2) centralIdx + 1 else -1
        val periph2Idx = if (effectiveCompartments >= 3) centralIdx + 2 else -1
        val nStates = effectiveCompartments + if (hasAbsorptionCompartment) 1 else 0

        val odeSolver = PharmsolOdeSolver(
            nStates = nStates,
            nInputs = 1,
            nOutputs = 1,
            rhs = { x, _, _, rateiv, dx ->
                dx.fill(0.0)
                var inflowToCentral = rateiv[0]
                if (gutIdx >= 0) {
                    val absRate = ka * x[gutIdx]
                    dx[gutIdx] = -absRate
                    inflowToCentral += absRate
                }
                dx[centralIdx] = inflowToCentral - ke * x[centralIdx]
                if (periph1Idx >= 0) {
                    val cToP1 = kcp * x[centralIdx]
                    val p1ToC = kpc * x[periph1Idx]
                    dx[centralIdx] += p1ToC - cToP1
                    dx[periph1Idx] = cToP1 - p1ToC
                }
                if (periph2Idx >= 0) {
                    val cToP2 = k13 * x[centralIdx]
                    val p2ToC = k31 * x[periph2Idx]
                    dx[centralIdx] += p2ToC - cToP2
                    dx[periph2Idx] = cToP2 - p2ToC
                }
            },
            lag = { _, _, _ -> lagTime },
            bioavailability = { _, _, _ -> bioFraction },
            applyBolus = { x, _, amount ->
                if (gutIdx >= 0) x[gutIdx] += amount else x[centralIdx] += amount
            },
            outputs = { x, _, _, _, y -> y[0] = x[centralIdx] / vdCentral }
        )

        val predictions = odeSolver.simulate(events, doubleArrayOf())
        return predictions.map { pred ->
            val parentConc = pred.prediction.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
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
     * 非静脉途径存在持续摄入区间（如口服慢饮 2h）时的同构 ODE 求解器（完整支持 1/2/3 室）：
     * 恒定速率注入 gut 室，再按一阶吸收常数 ka 流入 central 室。
     */
    private fun simulateParentOdeWithGutInfusion(
        formulation: ClinicalFormulationDto,
        events: List<PharmsolEvent>,
        ka: Double,
        ke: Double,
        vdCentral: Double,
        lagTime: Double,
        bioFraction: Double
    ): List<ClinicalPkPoint> {
        val kcp = formulation.kcpHoursInv?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val kpc = formulation.kpcHoursInv?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val k13 = formulation.k13HoursInv?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val k31 = formulation.k31HoursInv?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val hasPeriph1 = formulation.compartmentCount >= 2 && kcp > 0.0 && kpc > 0.0
        val hasPeriph2 = formulation.compartmentCount >= 3 && hasPeriph1 && k13 > 0.0 && k31 > 0.0
        val periph1Idx = if (hasPeriph1) 2 else -1
        val periph2Idx = if (hasPeriph2) 3 else -1
        val nStates = 2 + (if (hasPeriph1) 1 else 0) + (if (hasPeriph2) 1 else 0)

        val solver = PharmsolOdeSolver(
            nStates = nStates,
            nInputs = 1,
            nOutputs = 1,
            rhs = { x, _, _, rateiv, dx ->
                dx.fill(0.0)
                val absRate = ka * x[0]
                dx[0] = rateiv[0] - absRate
                dx[1] = absRate - ke * x[1]
                if (periph1Idx >= 0) {
                    val cToP1 = kcp * x[1]
                    val p1ToC = kpc * x[periph1Idx]
                    dx[1] += p1ToC - cToP1
                    dx[periph1Idx] = cToP1 - p1ToC
                }
                if (periph2Idx >= 0) {
                    val cToP2 = k13 * x[1]
                    val p2ToC = k31 * x[periph2Idx]
                    dx[1] += p2ToC - cToP2
                    dx[periph2Idx] = cToP2 - p2ToC
                }
            },
            lag = { _, _, _ -> lagTime },
            bioavailability = { _, _, _ -> bioFraction },
            applyBolus = { x, _, amount -> x[0] += amount },
            outputs = { x, _, _, _, y -> y[0] = x[1] / vdCentral }
        )

        val predictions = solver.simulate(events, doubleArrayOf())
        return predictions.map { pred ->
            val parentConc = pred.prediction.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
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
     * 零级 / 米氏饱和消除模型（Michaelis-Menten，典型如乙醇 Alcohol）：
     * - 高药量下按近似恒定速率 Vmax 线性清除（清除时间随剂量成正比延长）；
     * - 低药量下（A << Km）平滑过渡为一级指数尾段，杜绝负浓度奇点。
     */
    private fun simulateZeroOrderParent(
        formulation: ClinicalFormulationDto,
        doses: List<ClinicalDoseEvent>,
        sampleTimesHours: List<Double>,
        events: List<PharmsolEvent>,
        ka: Double?,
        baseKe: Double,
        effectiveKe: Double,
        vdCentral: Double,
        lagTime: Double,
        bioFraction: Double,
        hasAbsorptionCompartment: Boolean,
        metabolites: List<ActiveMetaboliteDto>,
        kineticModifier: PkKineticModifier,
        methodology: PkModelMethodology,
        zeroOrderReferenceDoseMg: Double?
    ): List<ClinicalPkPoint> {
        val safeDoses = doses.filter {
            it.timeHours.isFinite() &&
                it.doseMg.isFinite() &&
                it.doseMg > 0.0 &&
                it.infusionDurationHours.isFinite() &&
                it.infusionDurationHours >= 0.0
        }

        val nominalHl = (LN_2 / effectiveKe).coerceAtLeast(0.1)
        val maxDoseMg = safeDoses.maxOfOrNull { it.doseMg } ?: 0.0
        val refDoseMg = zeroOrderReferenceDoseMg?.takeIf { it > 0.0 && it.isFinite() }
            ?: if (maxDoseMg >= 1000.0) ALCOHOL_REFERENCE_DOSE_MG else max(maxDoseMg, 1.0)
        val kmAmount = (ZERO_ORDER_KM_FRACTION * refDoseMg).coerceAtLeast(1e-6)
        val vMaxAmountPerH = ((0.5 + ZERO_ORDER_KM_FRACTION * LN_2) * refDoseMg) / nominalHl

        val safeMetabolites = metabolites
            .filter { it.halfLifeHours.isFinite() && it.halfLifeHours > 0.0 }
            .distinctBy { it.metaboliteId }
        val gutIdx = if (hasAbsorptionCompartment) 0 else -1
        val centralIdx = if (hasAbsorptionCompartment) 1 else 0
        val hasInlineClinicalMets = !methodology.isLegacyCompatible && safeMetabolites.isNotEmpty()
        val metStartIdx = centralIdx + 1
        val nStates = if (hasInlineClinicalMets) metStartIdx + safeMetabolites.size else centralIdx + 1

        val safeKeMult = kineticModifier.keMultiplier.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val safeKa = ka ?: solveKaSafely(defaultTmaxHours(formulation.route, formulation.releaseMechanism), baseKe, allowFlipFlop = false)
        val metKe = DoubleArray(safeMetabolites.size) { i -> (LN_2 / safeMetabolites[i].halfLifeHours) * safeKeMult }
        val metFm = DoubleArray(safeMetabolites.size) { i ->
            resolveMetaboliteFormationMultiplier(safeMetabolites[i], kineticModifier)
        }
        val routeInfusionToGut = hasAbsorptionCompartment &&
            gutIdx >= 0 &&
            safeDoses.any { it.infusionDurationHours > 0.0 }

        val solver = PharmsolOdeSolver(
            nStates = nStates,
            nInputs = 1,
            nOutputs = 1,
            rhs = { x, _, _, rateiv, dx ->
                dx.fill(0.0)
                var inflowToCentral = if (routeInfusionToGut) 0.0 else rateiv[0]
                if (gutIdx >= 0) {
                    val gutRateIn = if (routeInfusionToGut) rateiv[0] else 0.0
                    val absRate = safeKa * x[gutIdx]
                    dx[gutIdx] = gutRateIn - absRate
                    inflowToCentral += absRate
                }
                val centralAmt = x[centralIdx].coerceAtLeast(0.0)
                val elimRate = (vMaxAmountPerH * centralAmt) / (kmAmount + centralAmt)
                dx[centralIdx] = inflowToCentral - elimRate
                if (hasInlineClinicalMets) {
                    for (i in safeMetabolites.indices) {
                        val mIdx = metStartIdx + i
                        dx[mIdx] = metFm[i] * elimRate - metKe[i] * x[mIdx]
                    }
                }
            },
            lag = { _, _, _ -> lagTime },
            bioavailability = { _, _, _ -> bioFraction },
            applyBolus = { x, _, amount ->
                if (gutIdx >= 0) x[gutIdx] += amount else x[centralIdx] += amount
            },
            outputs = { x, _, _, _, y -> y[0] = x[centralIdx].coerceAtLeast(0.0) / vdCentral }
        )

        val predictions = solver.simulate(events, doubleArrayOf())
        if (methodology.isLegacyCompatible && safeMetabolites.isNotEmpty()) {
            val parentOnly = predictions.map { pred ->
                val parentConc = pred.prediction.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
                ClinicalPkPoint(
                    timeHours = pred.time,
                    parentConcentration = parentConc,
                    metaboliteConcentrations = emptyMap(),
                    totalActiveExposure = parentConc,
                    compartmentState = pred.state
                )
            }
            return attachLegacyEquivalentMetabolites(
                parentPoints = parentOnly,
                formulation = formulation,
                doses = safeDoses,
                baseKe = baseKe,
                vdCentral = vdCentral,
                lagTime = lagTime,
                bioFraction = bioFraction,
                metabolites = safeMetabolites,
                kineticModifier = kineticModifier
            )
        }

        return predictions.map { pred ->
            val parentConc = (pred.state[centralIdx] / vdCentral).takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
            if (!hasInlineClinicalMets) {
                ClinicalPkPoint(
                    timeHours = pred.time,
                    parentConcentration = parentConc,
                    metaboliteConcentrations = emptyMap(),
                    totalActiveExposure = parentConc,
                    compartmentState = pred.state
                )
            } else {
                val hasAnyNonToxicMet = safeMetabolites.any { it.pharmacologicalRole != MetaboliteRole.TOXIC_METABOLITE }
                val effectiveParentWeight = resolveProdrugParentWeight(formulation.pkRole, hasAnyNonToxicMet)
                val metMap = LinkedHashMap<String, Double>(safeMetabolites.size)
                var metWeightedSum = 0.0
                for (i in safeMetabolites.indices) {
                    // 契约约定：ActiveMetaboliteDto 无独立 Vd 字段，以母体 vdCentral 折算表观等效浓度
                    val conc = (pred.state[metStartIdx + i] / vdCentral).takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
                    val met = safeMetabolites[i]
                    metMap[met.metaboliteId] = conc
                    if (met.pharmacologicalRole != MetaboliteRole.TOXIC_METABOLITE) {
                        val weight = met.potencyWeight?.takeIf { it.isFinite() && it >= 0.0 }
                            ?: met.exposureRatio.takeIf { it.isFinite() && it >= 0.0 }
                            ?: 0.0
                        metWeightedSum += conc * weight
                    }
                }
                ClinicalPkPoint(
                    timeHours = pred.time,
                    parentConcentration = parentConc,
                    metaboliteConcentrations = metMap,
                    totalActiveExposure = parentConc * effectiveParentWeight + metWeightedSum,
                    compartmentState = pred.state
                )
            }
        }
    }

    /**
     * 老物质等效暴露兼容口径：
     * 严格对齐旧版 `PkCurveCalculator` 相对暴露语义（AUC_met / AUC_parent == exposureRatio），
     * 利用 `tmaxHours` 反解生成速率 `kf` 并仅乘一次 `exposureRatio`，彻底消除双重缩放与反相漂移；
     * 纯毒性代谢物（TOXIC_METABOLITE）单独输出但排除出 `totalActiveExposure`。
     */
    private fun attachLegacyEquivalentMetabolites(
        parentPoints: List<ClinicalPkPoint>,
        formulation: ClinicalFormulationDto,
        doses: List<ClinicalDoseEvent>,
        baseKe: Double,
        vdCentral: Double,
        lagTime: Double,
        bioFraction: Double,
        metabolites: List<ActiveMetaboliteDto>,
        kineticModifier: PkKineticModifier
    ): List<ClinicalPkPoint> {
        val safeMetabolites = metabolites
            .filter { it.halfLifeHours.isFinite() && it.halfLifeHours > 0.0 }
            .distinctBy { it.metaboliteId }
        if (safeMetabolites.isEmpty()) return parentPoints

        val safeKeMult = kineticModifier.keMultiplier.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val metKe = DoubleArray(safeMetabolites.size) { i -> (LN_2 / safeMetabolites[i].halfLifeHours) * safeKeMult }
        val metKf = DoubleArray(safeMetabolites.size) { i ->
            val metTmax = safeMetabolites[i].tmaxHours?.takeIf { it > 0.0 && it.isFinite() }
            if (metTmax != null) {
                solveKaSafely(metTmax, metKe[i], allowFlipFlop = false)
            } else {
                baseKe
            }
        }
        val safeActiveMetMult = kineticModifier.activeMetaboliteMultiplier.takeIf { it.isFinite() } ?: 1.0
        val metEffectiveRatio = DoubleArray(safeMetabolites.size) { i ->
            val met = safeMetabolites[i]
            val baseRatio = met.exposureRatio.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val mult = if (kineticModifier.isProdrugBlocked &&
                met.pharmacologicalRole == MetaboliteRole.PRODRUG_ACTIVE
            ) {
                safeActiveMetMult.coerceIn(0.0, 1.0)
            } else if (!kineticModifier.isNeutral) {
                safeActiveMetMult.coerceAtLeast(0.0)
            } else {
                1.0
            }
            baseRatio * mult
        }

        // 将每个给药事件展开（支持区间缓慢给药的微段积分，保证与母体一致）
        val microDoses = ArrayList<Pair<Double, Double>>(doses.size)
        for (dose in doses) {
            if (!dose.timeHours.isFinite() ||
                !dose.doseMg.isFinite() ||
                dose.doseMg <= 0.0 ||
                !dose.infusionDurationHours.isFinite() ||
                dose.infusionDurationHours < 0.0
            ) {
                continue
            }
            val absorbedConcUnit = (dose.doseMg * bioFraction) / (vdCentral * baseKe)
            if (dose.infusionDurationHours > 0.0) {
                val steps = kotlin.math.ceil(dose.infusionDurationHours * 4.0).toInt().coerceIn(8, 48)
                val stepUnit = absorbedConcUnit / steps.toDouble()
                for (k in 0 until steps) {
                    val tMicro = dose.timeHours + lagTime +
                        dose.infusionDurationHours * ((k + 0.5) / steps.toDouble())
                    microDoses += tMicro to stepUnit
                }
            } else {
                microDoses += (dose.timeHours + lagTime) to absorbedConcUnit
            }
        }

        val hasAnyNonToxicMet = safeMetabolites.any { it.pharmacologicalRole != MetaboliteRole.TOXIC_METABOLITE }
        val effectiveParentWeight = resolveProdrugParentWeight(formulation.pkRole, hasAnyNonToxicMet)

        return parentPoints.map { pt ->
            val metMap = LinkedHashMap<String, Double>(safeMetabolites.size)
            var metActiveSum = 0.0
            for (i in safeMetabolites.indices) {
                var sum = 0.0
                val kf = metKf[i]
                val keM = metKe[i]
                val ratio = metEffectiveRatio[i]
                if (ratio > 0.0) {
                    for ((doseTime, concUnit) in microDoses) {
                        val dt = pt.timeHours - doseTime
                        if (dt <= 0.0) continue
                        sum += concUnit * ratio * unitBateman(dt, kf, keM)
                    }
                }
                val safeConc = sum.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
                val met = safeMetabolites[i]
                metMap[met.metaboliteId] = safeConc
                if (met.pharmacologicalRole != MetaboliteRole.TOXIC_METABOLITE) {
                    val potencyWeight = met.potencyWeight?.takeIf { it.isFinite() && it >= 0.0 } ?: 1.0
                    metActiveSum += safeConc * potencyWeight
                }
            }
            val totalActive = pt.parentConcentration * effectiveParentWeight + metActiveSum
            pt.copy(
                metaboliteConcentrations = metMap,
                totalActiveExposure = totalActive
            )
        }
    }

    /**
     * 新药标准路径：母体（完整支持 1/2/3 室 + 可选吸收室）串联 M 条活性代谢物室的 ODE 联合仿真。
     * `formationFraction` 仅控制代谢物室生成速率，`potencyWeight`（回退 `exposureRatio`）仅控制总活性效价加权。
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
        hasNonIvProlongedIntake: Boolean,
        metabolites: List<ActiveMetaboliteDto>,
        kineticModifier: PkKineticModifier
    ): List<ClinicalPkPoint> {
        val safeMetabolites = metabolites
            .filter { it.halfLifeHours.isFinite() && it.halfLifeHours > 0.0 }
            .distinctBy { it.metaboliteId }
        val kcp = formulation.kcpHoursInv?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val kpc = formulation.kpcHoursInv?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val k13 = formulation.k13HoursInv?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val k31 = formulation.k31HoursInv?.takeIf { it > 0.0 && it.isFinite() } ?: 0.0
        val hasPeriph1 = formulation.compartmentCount >= 2 && kcp > 0.0 && kpc > 0.0
        val hasPeriph2 = formulation.compartmentCount >= 3 && hasPeriph1 && k13 > 0.0 && k31 > 0.0

        val gutIdx = if (hasAbsorptionCompartment) 0 else -1
        val centralIdx = if (hasAbsorptionCompartment) 1 else 0
        var nextIdx = centralIdx + 1
        val periph1Idx = if (hasPeriph1) nextIdx++ else -1
        val periph2Idx = if (hasPeriph2) nextIdx++ else -1
        val metStartIdx = nextIdx
        val nStates = metStartIdx + safeMetabolites.size

        val safeKeMult = kineticModifier.keMultiplier.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val safeKa = ka ?: solveKaSafely(defaultTmaxHours(formulation.route, formulation.releaseMechanism), ke, allowFlipFlop = false)
        val metKe = DoubleArray(safeMetabolites.size) { i -> (LN_2 / safeMetabolites[i].halfLifeHours) * safeKeMult }
        val metFm = DoubleArray(safeMetabolites.size) { i ->
            resolveMetaboliteFormationMultiplier(safeMetabolites[i], kineticModifier)
        }
        val routeInfusionToGut = hasNonIvProlongedIntake && gutIdx >= 0

        val solver = PharmsolOdeSolver(
            nStates = nStates,
            nInputs = 1,
            nOutputs = 1,
            rhs = { x, _, _, rateiv, dx ->
                dx.fill(0.0)
                var inflowToCentral = if (routeInfusionToGut) 0.0 else rateiv[0]
                if (gutIdx >= 0) {
                    val gutRateIn = if (routeInfusionToGut) rateiv[0] else 0.0
                    val absRate = safeKa * x[gutIdx]
                    dx[gutIdx] = gutRateIn - absRate
                    inflowToCentral += absRate
                }
                val elimRate = ke * x[centralIdx]
                dx[centralIdx] = inflowToCentral - elimRate
                if (periph1Idx >= 0) {
                    val cToP1 = kcp * x[centralIdx]
                    val p1ToC = kpc * x[periph1Idx]
                    dx[centralIdx] += p1ToC - cToP1
                    dx[periph1Idx] = cToP1 - p1ToC
                }
                if (periph2Idx >= 0) {
                    val cToP2 = k13 * x[centralIdx]
                    val p2ToC = k31 * x[periph2Idx]
                    dx[centralIdx] += p2ToC - cToP2
                    dx[periph2Idx] = cToP2 - p2ToC
                }
                for (i in safeMetabolites.indices) {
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
        val hasAnyNonToxicMet = safeMetabolites.any { it.pharmacologicalRole != MetaboliteRole.TOXIC_METABOLITE }
        val effectiveParentWeight = resolveProdrugParentWeight(formulation.pkRole, hasAnyNonToxicMet)

        return predictions.map { pred ->
            val parentConc = (pred.state[centralIdx] / vdCentral).takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
            val metMap = LinkedHashMap<String, Double>(safeMetabolites.size)
            var metWeightedSum = 0.0
            for (i in safeMetabolites.indices) {
                // 契约约定：ActiveMetaboliteDto 无独立 Vd 字段，以母体 vdCentral 折算表观等效浓度
                val conc = (pred.state[metStartIdx + i] / vdCentral).takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
                val met = safeMetabolites[i]
                metMap[met.metaboliteId] = conc
                if (met.pharmacologicalRole != MetaboliteRole.TOXIC_METABOLITE) {
                    val weight = met.potencyWeight?.takeIf { it.isFinite() && it >= 0.0 }
                        ?: met.exposureRatio.takeIf { it.isFinite() && it >= 0.0 }
                        ?: 0.0
                    metWeightedSum += conc * weight
                }
            }
            val totalExposure = parentConc * effectiveParentWeight + metWeightedSum
            ClinicalPkPoint(
                timeHours = pred.time,
                parentConcentration = parentConc,
                metaboliteConcentrations = metMap,
                totalActiveExposure = totalExposure,
                compartmentState = pred.state
            )
        }
    }

    private fun resolveProdrugParentWeight(
        pkRole: ClinicalPkRole,
        hasAnyNonToxicMetabolite: Boolean
    ): Double {
        return if (pkRole == ClinicalPkRole.PRODRUG && hasAnyNonToxicMetabolite) 0.0 else 1.0
    }

    private fun resolveMetaboliteFormationMultiplier(
        met: ActiveMetaboliteDto,
        kineticModifier: PkKineticModifier
    ): Double {
        val baseFm = met.formationFraction.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
        val safeMult = kineticModifier.activeMetaboliteMultiplier.takeIf { it.isFinite() } ?: 1.0
        val mult = if (kineticModifier.isProdrugBlocked &&
            met.pharmacologicalRole == MetaboliteRole.PRODRUG_ACTIVE
        ) {
            safeMult.coerceIn(0.0, 1.0)
        } else {
            safeMult.coerceAtLeast(0.0)
        }
        return baseFm * mult
    }

    private fun unitBateman(t: Double, k1: Double, k2: Double): Double {
        if (t <= 0.0 || k1 <= 0.0 || k2 <= 0.0) return 0.0
        val diff = k1 - k2
        val raw = if (abs(diff) < 1e-6 * max(k1, k2)) {
            k1 * k1 * t * exp(-k1 * t)
        } else {
            (k1 * k2 / diff) * (exp(-k2 * t) - exp(-k1 * t))
        }
        return if (raw.isFinite() && raw > 0.0) raw else 0.0
    }

    private fun defaultBioavailability(route: String): Double {
        return when (route.trim().uppercase(Locale.ROOT)) {
            "INTRAVENOUS", "IV" -> 1.0
            "INTRAMUSCULAR", "IM", "SUBCUTANEOUS", "SC" -> 0.9
            "INHALED", "SMOKED" -> 0.7
            "INSUFFLATED", "RECTAL", "SUBLINGUAL", "BUCCAL" -> 0.65
            else -> 0.55
        }
    }

    private fun defaultTmaxHours(route: String, release: ReleaseMechanism): Double {
        val normRoute = route.trim().uppercase(Locale.ROOT)
        if (normRoute == "INTRAVENOUS" || normRoute == "IV") return 0.05
        if (release == ReleaseMechanism.ER || release == ReleaseMechanism.CR) return 4.0
        return when (normRoute) {
            "SMOKED", "INHALED" -> 0.1
            "INSUFFLATED", "SUBLINGUAL", "BUCCAL" -> 0.35
            "INTRAMUSCULAR", "IM", "RECTAL" -> 0.75
            "SUBCUTANEOUS", "SC" -> 1.0
            "TRANSDERMAL" -> 8.0
            else -> 1.5
        }
    }
}
