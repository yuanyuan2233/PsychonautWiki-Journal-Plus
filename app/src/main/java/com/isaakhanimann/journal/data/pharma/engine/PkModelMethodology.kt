package com.isaakhanimann.journal.data.pharma.engine

/**
 * 药代动力学计算口径枚举：
 * - [CLINICAL_COMPARTMENT_V2]：后续新增临床药物统一采用的 s0 临床房室串联模型（真实转化分数 fm 与独立药理效价权重解耦）；
 * - [LEGACY_EQUIVALENT_V1]：存量旧药典（Substances.json）物质保持的等效暴露兼容口径（延续历史曲线直观比例，避免老用户认知跳变）；
 * - [LEGACY_DURATION_FALLBACK]：缺乏实测 PK 参数的旧物质，基于主观五段式药效时程反推的兜底估算口径。
 */
enum class PkModelMethodology {
    CLINICAL_COMPARTMENT_V2,
    LEGACY_EQUIVALENT_V1,
    LEGACY_DURATION_FALLBACK;

    val isLegacyCompatible: Boolean
        get() = this == LEGACY_EQUIVALENT_V1 || this == LEGACY_DURATION_FALLBACK
}

data class PkModelMethodologyCopy(
    val badgeZh: String,
    val badgeEn: String,
    val summaryZh: String,
    val summaryEn: String,
    val detailZh: String,
    val detailEn: String,
)

/**
 * 应用内统一展示的模型口径差异与含义说明（药典详情页与体验实时曲线共用）。
 */
object PkModelMethodologyInfo {

    fun copyFor(methodology: PkModelMethodology): PkModelMethodologyCopy {
        return when (methodology) {
            PkModelMethodology.CLINICAL_COMPARTMENT_V2 -> PkModelMethodologyCopy(
                badgeZh = "临床房室模型（新药标准）",
                badgeEn = "Clinical Compartment Model (New Standard)",
                summaryZh = "采用 s0 房室解析/ODE 串联动力学，严格分离代谢转化分数与药理效价权重。",
                summaryEn = "Uses the s0 compartment/ODE cascade solver with separated formation fraction (fm) and potency weight.",
                detailZh = "· 适用范围：后续新增临床药物均统一采用此模型。\n" +
                    "· 计算口径：母体经 1/2/3 室与滞后/缓释动力学求解，活性代谢物按真实转化分数 (fm) 从母体消除流串联生成，再以独立药理效价权重汇总总活性暴露（纯毒性代谢物单列不计入总活性）。\n" +
                    "· 与存量旧药典的区别：存量老物质为保持历史曲线连续性仍沿用「旧版等效模型」；两者仅代表数据颗粒度与代谢物加权口径不同，均仅供非指令性药理参考。",
                detailEn = "• Scope: Standard model for all newly added clinical drugs.\n" +
                    "• Method: 1/2/3-compartment analytical/ODE cascade where active metabolites form from parent elimination via formation fraction (fm) and aggregate via independent potency weights (toxic metabolites excluded from active total).\n" +
                    "• Difference vs Legacy: Existing Substances.json entries retain the legacy equivalent-exposure convention to preserve historical curve continuity."
            )

            PkModelMethodology.LEGACY_EQUIVALENT_V1 -> PkModelMethodologyCopy(
                badgeZh = "旧版等效模型（存量老物质）",
                badgeEn = "Legacy Equivalent Model (Existing Catalog)",
                summaryZh = "存量老物质保留旧版等效暴露口径，确保多代谢物与跨日曲线与历史视图一致。",
                summaryEn = "Existing catalog substances keep the legacy equivalent-exposure convention for continuity with prior curves.",
                detailZh = "· 适用范围：存量旧药典（Substances.json）已收录物质统一保留本口径。\n" +
                    "· 计算口径：母体由 s0 药理内核求解（含零级饱和消除与 CYP 酶促修正），活性代谢物按旧版「达峰时间 + 单次等效暴露比 (exposureRatio)」独立卷积叠加，避免因缺乏实测转化分数 (fm) 而造成代谢物权重失真。\n" +
                    "· 与后续新增药物的区别：后续新增临床药物将统一采用「临床房室模型（新药标准）」，以真实串联转化分数 (fm) 与独立效价权重建模；两套口径并存并在卡片中明确标注。",
                detailEn = "• Scope: Preserved for existing legacy Substances.json entries.\n" +
                    "• Method: Parent runs on the s0 kernel (including zero-order saturation & CYP DDI), while active metabolites convolve using legacy Tmax and single exposureRatio weighting without double-scaling.\n" +
                    "• Difference vs New Drugs: Newly added clinical drugs exclusively use the Clinical Compartment Model with explicit formation fraction (fm) and potency weight."
            )

            PkModelMethodology.LEGACY_DURATION_FALLBACK -> PkModelMethodologyCopy(
                badgeZh = "时程反推兜底（缺实测 PK）",
                badgeEn = "Duration-Derived Fallback (No PK Data)",
                summaryZh = "该存量物质缺少权威人体半衰期/达峰实测，曲线由旧版药效时长反推仅供粗略参考。",
                summaryEn = "No measured human PK parameters available; curve is approximated from subjective duration ranges.",
                detailZh = "· 适用范围：仅用于未收录权威半衰期/Tmax 的旧药典物质。\n" +
                    "· 计算口径：按旧版起效/爬坡/总时长估算近似 Tmax 与半衰期并交由 s0 一室模型推演。\n" +
                    "· 与新药标准的区别：后续新增药物均要求具备权威临床 PK 参数并采用「临床房室模型」，不再依赖主观五段式时长反推。",
                detailEn = "• Scope: Legacy entries lacking measured human half-life/Tmax.\n" +
                    "• Method: Approximates Tmax and half-life from legacy subjective duration windows.\n" +
                    "• Difference vs New Drugs: Newly added clinical drugs require authoritative PK parameters and always use the Clinical Compartment Model."
            )
        }
    }

    fun mixedLegendNote(isZh: Boolean): String {
        return if (isZh) {
            "口径说明：存量旧药典物质采用「旧版等效模型」以维持历史曲线连续性；后续新增临床药物统一采用「临床房室模型（s0 标准）」，按真实代谢转化分数 (fm) 与独立效价权重串联计算。"
        } else {
            "Methodology: Existing substances keep the Legacy Equivalent Model for historical continuity; newly added clinical drugs use the Clinical Compartment Model (s0) with explicit fm and potency weights."
        }
    }
}
