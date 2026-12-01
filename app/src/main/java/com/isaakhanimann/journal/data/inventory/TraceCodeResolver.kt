package com.isaakhanimann.journal.data.inventory

import kotlinx.serialization.Serializable

/**
 * 药品包装码类型。
 */
@Serializable
enum class DrugCodeType {
    CN_TRACE_20,
    EAN_13,
    GS1_DATAMATRIX,
    MANUAL
}

/**
 * 离线纯本地码串结构化解析结果（零网络依赖）。
 */
@Serializable
data class ParsedDrugCode(
    val codeType: DrugCodeType,
    val rawCode: String,
    val normalizedLookupKey: String? = null,
    val traceCode20: String? = null,
    val cn7Prefix: String? = null,
    val ean13: String? = null,
    val gtin14: String? = null,
    val lotNumber: String? = null,
    val expiryEpochDay: Long? = null,
    val gs1Serial: String? = null
)

/**
 * 码串解析与只读药理库匹配结果。
 */
@Serializable
data class ResolvedDrugCodeResult(
    val parsedCode: ParsedDrugCode,
    val conceptId: String? = null,
    val variantId: String? = null,
    val displayNameZh: String? = null,
    val specLabelZh: String? = null,
    val doseUnitZh: String? = null,
    val packQuantity: Double? = null
)

/**
 * 药品追溯码 / 69 码 / GS1 DataMatrix 解析与匹配契约。
 */
interface TraceCodeResolver {
    fun parseRawCode(rawCode: String): ParsedDrugCode
    suspend fun resolve(rawCode: String): ResolvedDrugCodeResult
}
