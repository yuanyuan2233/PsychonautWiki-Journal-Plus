/*
 * Derived from LAPKB/pharmsol (https://github.com/LAPKB/pharmsol)
 * Upstream commit: 15940d9eea724d379645509950e8f493b616273f
 * Upstream files:
 *   - src/data/event.rs
 *   - src/simulator/equation/model.rs
 * License: GNU General Public License v3.0 (GPL-3.0)
 */

package com.isaakhanimann.journal.data.pharma.pharmsol

/**
 * 同时间点事件执行顺序（与 LAPKB/pharmsol SameTimeOrder 严格一致）：
 * 同一时刻先采样观测（Observation），再执行瞬间推注/给药（Bolus），最后启动零级输注（Infusion）。
 */
enum class SameTimeOrder(val rank: Int) {
    OBSERVATION(0),
    BOLUS(1),
    INFUSION(2)
}

/**
 * 同一时间戳下观测事件与给药事件的先后约定：
 * - [PRE_DOSE]：观测排在给药之前（LAPKB/pharmsol 默认，用于谷浓度采样）；
 * - [POST_DOSE]：给药排在观测之前（用于推注后瞬间 C(0+) 采样）。
 */
enum class DoseTimeConvention {
    PRE_DOSE,
    POST_DOSE
}

/**
 * 药代事件原语（对齐 LAPKB/pharmsol Event）。
 */
sealed interface PharmsolEvent {
    val time: Double

    /**
     * 瞬时给药事件（口服进入 gut 室或静脉推注直接进入 central 室）。
     * 经 lag 延迟时间平移、经 bioavailability (fa) 缩放。
     */
    data class Bolus(
        override val time: Double,
        val amount: Double,
        val input: Int = 0
    ) : PharmsolEvent

    /**
     * 恒速零级输入事件（覆盖静脉滴注 IV infusion 与缓/控释 ER/CR 零级释放段）。
     * 在 `[time, time + duration]` 区间内以恒定速率 `amount / duration` 注入。
     */
    data class Infusion(
        override val time: Double,
        val amount: Double,
        val duration: Double,
        val input: Int = 0
    ) : PharmsolEvent

    /**
     * 观测采样事件（输出指定 outeq 通道的浓度/效应预测值）。
     */
    data class Observation(
        override val time: Double,
        val outeq: Int = 0
    ) : PharmsolEvent
}

/**
 * 已校验并完成 lag/fa 预处理后的单条零级输注记录。
 */
data class PreparedInfusion(
    val time: Double,
    val duration: Double,
    val amount: Double,
    val input: Int
) {
    val end: Double get() = time + duration
    val rate: Double get() = amount / duration
}

/**
 * 经过 prepareSchedule 处理后的有序仿真步骤。
 */
sealed interface PreparedStep {
    val time: Double
    val sameTimeOrder: SameTimeOrder

    data class Bolus(
        override val time: Double,
        val input: Int,
        val amount: Double
    ) : PreparedStep {
        override val sameTimeOrder: SameTimeOrder = SameTimeOrder.BOLUS
    }

    data class Infusion(val dose: PreparedInfusion) : PreparedStep {
        override val time: Double get() = dose.time
        override val sameTimeOrder: SameTimeOrder = SameTimeOrder.INFUSION
    }

    data class Observation(
        override val time: Double,
        val outeq: Int
    ) : PreparedStep {
        override val sameTimeOrder: SameTimeOrder = SameTimeOrder.OBSERVATION
    }
}

data class PreparedSchedule(
    val steps: List<PreparedStep>,
    val infusions: List<PreparedInfusion>
)

/**
 * 单条观测采样点的仿真结果（同时保留该时刻完整房室状态向量，方便核查与次级分析）。
 */
data class PharmsolPrediction(
    val time: Double,
    val outeq: Int,
    val prediction: Double,
    val state: DoubleArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PharmsolPrediction) return false
        return time == other.time &&
            outeq == other.outeq &&
            prediction == other.prediction &&
            state.contentEquals(other.state)
    }

    override fun hashCode(): Int {
        var result = time.hashCode()
        result = 31 * result + outeq
        result = 31 * result + prediction.hashCode()
        result = 31 * result + state.contentHashCode()
        return result
    }
}

/**
 * 事件调度预处理与断点切分工具（严格对照 LAPKB/pharmsol prepare_occasion + fill_segment_rates）。
 */
object PharmsolScheduler {

    private const val BREAKPOINT_DEDUP_EPS = 1e-12

    fun prepareSchedule(
        events: List<PharmsolEvent>,
        nInputs: Int,
        nOutputs: Int,
        lag: (input: Int, time: Double, params: DoubleArray) -> Double = { _, _, _ -> 0.0 },
        bioavailability: (input: Int, time: Double, params: DoubleArray) -> Double = { _, _, _ -> 1.0 },
        params: DoubleArray,
        doseTimeConvention: DoseTimeConvention = DoseTimeConvention.PRE_DOSE
    ): PreparedSchedule {
        val steps = ArrayList<PreparedStep>(events.size)
        val infusions = ArrayList<PreparedInfusion>()

        for (event in events) {
            require(event.time.isFinite()) { "Event time must be finite: ${event.time}" }
            when (event) {
                is PharmsolEvent.Bolus -> {
                    require(event.input in 0 until nInputs) {
                        "Bolus input=${event.input} out of range [0, $nInputs)"
                    }
                    require(event.amount.isFinite()) { "Bolus amount must be finite: ${event.amount}" }
                    val lagTime = lag(event.input, event.time, params)
                    require(lagTime.isFinite() && lagTime >= 0.0) { "Invalid lag time: $lagTime" }
                    val laggedTime = event.time + lagTime
                    val fa = bioavailability(event.input, laggedTime, params)
                    require(fa.isFinite() && fa >= 0.0) { "Invalid bioavailability fa: $fa" }
                    steps += PreparedStep.Bolus(
                        time = laggedTime,
                        input = event.input,
                        amount = event.amount * fa
                    )
                }

                is PharmsolEvent.Infusion -> {
                    require(event.input in 0 until nInputs) {
                        "Infusion input=${event.input} out of range [0, $nInputs)"
                    }
                    require(event.amount.isFinite()) { "Infusion amount must be finite: ${event.amount}" }
                    require(event.duration.isFinite() && event.duration > 0.0) {
                        "Infusion duration must be positive and finite: ${event.duration}"
                    }
                    val lagTime = lag(event.input, event.time, params)
                    require(lagTime.isFinite() && lagTime >= 0.0) { "Invalid infusion lag time: $lagTime" }
                    val laggedTime = event.time + lagTime
                    val fa = bioavailability(event.input, laggedTime, params)
                    require(fa.isFinite() && fa >= 0.0) { "Invalid infusion bioavailability fa: $fa" }
                    val dose = PreparedInfusion(
                        time = laggedTime,
                        duration = event.duration,
                        amount = event.amount * fa,
                        input = event.input
                    )
                    infusions += dose
                    steps += PreparedStep.Infusion(dose)
                }

                is PharmsolEvent.Observation -> {
                    require(event.outeq in 0 until nOutputs) {
                        "Observation outeq=${event.outeq} out of range [0, $nOutputs)"
                    }
                    steps += PreparedStep.Observation(time = event.time, outeq = event.outeq)
                }
            }
        }

        steps.sortWith(
            compareBy<PreparedStep> { it.time }
                .thenBy { step ->
                    when (doseTimeConvention) {
                        DoseTimeConvention.PRE_DOSE -> step.sameTimeOrder.rank
                        DoseTimeConvention.POST_DOSE -> when (step.sameTimeOrder) {
                            SameTimeOrder.BOLUS -> 0
                            SameTimeOrder.INFUSION -> 1
                            SameTimeOrder.OBSERVATION -> 2
                        }
                    }
                }
        )
        return PreparedSchedule(steps = steps, infusions = infusions)
    }

    /**
     * 在区间 `[start, end]` 内收集全部落入开区间的输注起止断点及协变量跳变断点并去重，
     * 确保每段 `[from, to]` 输注速率与分段常数协变量均恒定。
     */
    fun buildSegmentBreakpoints(
        start: Double,
        end: Double,
        infusions: List<PreparedInfusion>,
        extraBreakpoints: DoubleArray = DoubleArray(0)
    ): DoubleArray {
        val raw = ArrayList<Double>(infusions.size * 2 + extraBreakpoints.size + 2)
        raw += start
        raw += end
        for (inf in infusions) {
            if (inf.time > start && inf.time < end) {
                raw += inf.time
            }
            if (inf.end > start && inf.end < end) {
                raw += inf.end
            }
        }
        for (bp in extraBreakpoints) {
            if (bp > start && bp < end) {
                raw += bp
            }
        }
        raw.sort()
        val deduped = ArrayList<Double>(raw.size)
        for (point in raw) {
            if (deduped.isEmpty() || kotlin.math.abs(point - deduped.last()) >= BREAKPOINT_DEDUP_EPS) {
                deduped += point
            }
        }
        if (deduped.size == 1 && end > start) {
            deduped += end
        } else if (deduped.isNotEmpty()) {
            deduped[deduped.lastIndex] = end
        }
        return deduped.toDoubleArray()
    }

    /**
     * 填充在整段 `[from, to]` 上持续活跃的零级输注速率总和（对应 pharmsol fill_segment_rates）。
     */
    fun fillSegmentRates(
        infusions: List<PreparedInfusion>,
        from: Double,
        to: Double,
        rates: DoubleArray
    ) {
        rates.fill(0.0)
        val eps = 1e-12
        for (inf in infusions) {
            if (from + eps >= inf.time && to - eps <= inf.end) {
                rates[inf.input] += inf.rate
            }
        }
    }

    /**
     * 填充在指定观测时刻 [time] 活跃的零级输注速率总和（对应 pharmsol fill_active_rates）。
     */
    fun fillActiveRates(
        infusions: List<PreparedInfusion>,
        time: Double,
        rates: DoubleArray
    ) {
        rates.fill(0.0)
        for (inf in infusions) {
            if (time >= inf.time && time < inf.end) {
                rates[inf.input] += inf.rate
            }
        }
    }
}
