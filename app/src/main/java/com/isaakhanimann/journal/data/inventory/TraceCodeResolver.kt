package com.isaakhanimann.journal.data.inventory

import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ManufacturedProductVariantDto
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.YearMonth

/**
 * 辅助条码预解析结果（纯 Kotlin，支持中国 20 位流转码 / 69 码 EAN-13 / 欧盟与国际 GS1 DataMatrix / 北美 NDC）。
 */
@Serializable
data class ParsedDrugCode(
    val rawCode: String,
    val codeType: BatchCodeType,
    val lookupKey: String? = null,
    val gtin: String? = null,
    val lotNumber: String? = null,
    val serialNumber: String? = null,
    val expiryEpochDay: Long? = null
)

@Serializable
data class ResolvedDrugCodeResult(
    val parsedCode: ParsedDrugCode,
    val matchedFormulation: ClinicalFormulationDto? = null,
    val matchedVariant: ManufacturedProductVariantDto? = null,
    val needsRemoteExpirySync: Boolean = false
)

/**
 * 辅助条码解析契约（作为拍药盒 OCR 主入口的并列辅助切换通道）。
 */
interface TraceCodeResolver {
    fun parseRawCode(rawCode: String): ParsedDrugCode
    suspend fun resolve(rawCode: String): ResolvedDrugCodeResult
}

/**
 * 纯 Kotlin 条码预解析工具（兼容 zxing-cpp 输出的 `]d2` / FNC1 ASCII 29 分隔符与可读括号格式）。
 */
object DrugCodePreParser {

    private const val GS_CHAR = '\u001D'
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val CN_TRACE_20_REGEX = Regex("""^8\d{19}$""")
    private val EAN_13_REGEX = Regex("""^\d{13}$""")
    private val UPC_A_REGEX = Regex("""^\d{12}$""")
    private val NDC_REGEX = Regex("""^\d{4,5}-\d{3,4}-\d{1,2}$""")
    private val BRACKET_AI_REGEX = Regex("""\((\d{2})\)([^(]+)""")

    fun parse(rawInput: String): ParsedDrugCode {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return ParsedDrugCode(rawCode = "", codeType = BatchCodeType.MANUAL)
        }

        // 1. 中国 20 位药品追溯码（8 开头 20 位数字，前 7 位为药品标识码）
        val digitsOnly = trimmed.replace(WHITESPACE_REGEX, "")
        if (CN_TRACE_20_REGEX.matches(digitsOnly)) {
            return ParsedDrugCode(
                rawCode = digitsOnly,
                codeType = BatchCodeType.CN_TRACE_20,
                lookupKey = digitsOnly.substring(0, 7)
            )
        }

        // 2. GS1 DataMatrix / GS1-128（含 ]d2 / ]C1 / FNC1 / 括号格式 (01)(17)(10)(21)）
        parseGs1IfApplicable(trimmed)?.let { return it }

        // 3. EAN-13（含中国 69 码）或 UPC-A（左补 0 归为 13 位）
        if (EAN_13_REGEX.matches(digitsOnly)) {
            return ParsedDrugCode(
                rawCode = digitsOnly,
                codeType = BatchCodeType.EAN_13,
                lookupKey = digitsOnly,
                gtin = "0$digitsOnly"
            )
        }
        if (UPC_A_REGEX.matches(digitsOnly)) {
            val ean13 = "0$digitsOnly"
            return ParsedDrugCode(
                rawCode = digitsOnly,
                codeType = BatchCodeType.EAN_13,
                lookupKey = ean13,
                gtin = "0$ean13"
            )
        }

        // 4. 北美 NDC 编码
        if (NDC_REGEX.matches(trimmed)) {
            return ParsedDrugCode(
                rawCode = trimmed,
                codeType = BatchCodeType.NDC,
                lookupKey = trimmed.replace("-", "")
            )
        }

        return ParsedDrugCode(
            rawCode = trimmed,
            codeType = BatchCodeType.MANUAL,
            lookupKey = trimmed
        )
    }

    private fun parseGs1IfApplicable(raw: String): ParsedDrugCode? {
        // 括号可读格式：(01)04012345678901(17)270831(10)LOT123(21)SER99
        if (raw.contains("(01)")) {
            val ais = LinkedHashMap<String, String>()
            BRACKET_AI_REGEX.findAll(raw).forEach { m ->
                ais[m.groupValues[1]] = m.groupValues[2].trim()
            }
            val gtin = ais["01"]?.takeIf { it.length == 14 && it.all(Char::isDigit) } ?: return null
            return ParsedDrugCode(
                rawCode = raw,
                codeType = BatchCodeType.GS1_DM,
                lookupKey = gtin,
                gtin = gtin,
                expiryEpochDay = parseGs1Yymmdd(ais["17"]),
                lotNumber = ais["10"]?.takeIf { it.isNotEmpty() },
                serialNumber = ais["21"]?.takeIf { it.isNotEmpty() }
            )
        }

        // 原始扫描器/zxing-cpp 格式：可能带 ]d2 / ]C1 / ]Q3 前缀及 ASCII 29 (GS) 分隔符
        val stripped = when {
            raw.startsWith("]d2") || raw.startsWith("]C1") || raw.startsWith("]Q3") -> raw.substring(3)
            raw.startsWith(GS_CHAR) -> raw.substring(1)
            raw.startsWith("01") && raw.length >= 16 && raw.substring(2, 16).all(Char::isDigit) -> raw
            else -> return null
        }
        if (!stripped.startsWith("01") || stripped.length < 16) return null
        val gtinCandidate = stripped.substring(2, 16)
        if (!gtinCandidate.all(Char::isDigit)) return null

        val ais = LinkedHashMap<String, String>()
        var idx = 0
        while (idx < stripped.length) {
            if (stripped[idx] == GS_CHAR) {
                idx++
                continue
            }
            if (idx + 2 > stripped.length) break
            val ai = stripped.substring(idx, idx + 2)
            idx += 2
            when (ai) {
                "01" -> {
                    if (idx + 14 > stripped.length) break
                    ais["01"] = stripped.substring(idx, idx + 14)
                    idx += 14
                }
                "17", "11", "13", "15" -> {
                    if (idx + 6 > stripped.length) break
                    ais[ai] = stripped.substring(idx, idx + 6)
                    idx += 6
                }
                "10", "21" -> {
                    val nextGs = stripped.indexOf(GS_CHAR, idx)
                    val end = if (nextGs >= 0) nextGs else stripped.length
                    ais[ai] = stripped.substring(idx, end)
                    idx = if (nextGs >= 0) nextGs + 1 else stripped.length
                }
                else -> break
            }
        }
        val gtin = ais["01"] ?: return null
        return ParsedDrugCode(
            rawCode = raw,
            codeType = BatchCodeType.GS1_DM,
            lookupKey = gtin,
            gtin = gtin,
            expiryEpochDay = parseGs1Yymmdd(ais["17"]),
            lotNumber = ais["10"]?.takeIf { it.isNotEmpty() },
            serialNumber = ais["21"]?.takeIf { it.isNotEmpty() }
        )
    }

    private fun parseGs1Yymmdd(yymmdd: String?): Long? {
        if (yymmdd == null || yymmdd.length != 6 || !yymmdd.all(Char::isDigit)) return null
        val year = 2000 + yymmdd.substring(0, 2).toInt()
        val month = yymmdd.substring(2, 4).toInt()
        val day = yymmdd.substring(4, 6).toInt()
        if (month !in 1..12) return null
        return runCatching {
            if (day == 0) {
                YearMonth.of(year, month).atEndOfMonth().toEpochDay()
            } else {
                LocalDate.of(year, month, day).toEpochDay()
            }
        }.getOrNull()
    }
}
