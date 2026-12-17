package com.isaakhanimann.journal.data.pharma.engine

import androidx.annotation.StringRes
import com.isaakhanimann.journal.R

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
    @StringRes val badgeRes: Int,
    @StringRes val summaryRes: Int,
    @StringRes val detailRes: Int,
    val badgeEn: String,
    val summaryEn: String,
    val detailEn: String,
)

/**
 * 应用内统一展示的模型口径差异与含义说明（药典详情页与体验实时曲线共用）。
 * 本地化文案全部由 `strings_i18n.xml`（`pk_method_*`）提供。
 */
object PkModelMethodologyInfo {

    fun copyFor(methodology: PkModelMethodology): PkModelMethodologyCopy {
        return when (methodology) {
            PkModelMethodology.CLINICAL_COMPARTMENT_V2 -> PkModelMethodologyCopy(
                badgeRes = R.string.pk_method_clinical_badge,
                summaryRes = R.string.pk_method_clinical_summary,
                detailRes = R.string.pk_method_clinical_detail,
                badgeEn = "Clinical Compartment Model (New Standard)",
                summaryEn = "Uses the s0 compartment/ODE cascade solver with separated formation fraction (fm) and potency weight.",
                detailEn = "• Scope: Standard model for all newly added clinical drugs.\n" +
                    "• Method: 1/2/3-compartment analytical/ODE cascade where active metabolites form from parent elimination via formation fraction (fm) and aggregate via independent potency weights (toxic metabolites excluded from active total).\n" +
                    "• Difference vs Legacy: Existing Substances.json entries retain the legacy equivalent-exposure convention to preserve historical curve continuity."
            )

            PkModelMethodology.LEGACY_EQUIVALENT_V1 -> PkModelMethodologyCopy(
                badgeRes = R.string.pk_method_legacy_badge,
                summaryRes = R.string.pk_method_legacy_summary,
                detailRes = R.string.pk_method_legacy_detail,
                badgeEn = "Legacy Equivalent Model (Existing Catalog)",
                summaryEn = "Existing catalog substances keep the legacy equivalent-exposure convention for continuity with prior curves.",
                detailEn = "• Scope: Preserved for existing legacy Substances.json entries.\n" +
                    "• Method: Parent runs on the s0 kernel (including zero-order saturation & CYP DDI), while active metabolites convolve using legacy Tmax and single exposureRatio weighting without double-scaling.\n" +
                    "• Difference vs New Drugs: Newly added clinical drugs exclusively use the Clinical Compartment Model with explicit formation fraction (fm) and potency weight."
            )

            PkModelMethodology.LEGACY_DURATION_FALLBACK -> PkModelMethodologyCopy(
                badgeRes = R.string.pk_method_fallback_badge,
                summaryRes = R.string.pk_method_fallback_summary,
                detailRes = R.string.pk_method_fallback_detail,
                badgeEn = "Duration-Derived Fallback (No PK Data)",
                summaryEn = "No measured human PK parameters available; curve is approximated from subjective duration ranges.",
                detailEn = "• Scope: Legacy entries lacking measured human half-life/Tmax.\n" +
                    "• Method: Approximates Tmax and half-life from legacy subjective duration windows.\n" +
                    "• Difference vs New Drugs: Newly added clinical drugs require authoritative PK parameters and always use the Clinical Compartment Model."
            )
        }
    }

    @StringRes
    fun mixedLegendNoteRes(): Int = R.string.pk_method_mixed_note
}
