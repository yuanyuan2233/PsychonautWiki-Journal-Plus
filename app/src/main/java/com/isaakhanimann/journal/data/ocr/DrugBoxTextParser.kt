package com.isaakhanimann.journal.data.ocr

import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import java.time.LocalDate
import java.time.YearMonth

/**
 * 纯 Kotlin 中英双语药盒/药瓶 OCR 文本解析器（零 Android 依赖）：
 * - 中文药盒：国药准字/进口注册证号、通用名、缓控释/肠溶/口崩/注射剂型、含量规格、盒装数量、批号与有效期；
 * - 国际/北美药瓶标签：NDC 编号、IR/ER/XR/SR/CR/DR/EC/ODT、mg/mcg/mL、QTY 数量、LOT 与 EXP / Discard After 效期；
 * - 支持「主信息面 + 补拍效期面」非空覆盖合并。
 */
object DrugBoxTextParser {

    private val CN_APPROVAL_REGEX = Regex(
        """(国药准字\s*[A-Za-z]{1,2}\s*\d{8}|(?:进口药品|医药产品)注册证号[:：\s]*[A-Za-z]{1,3}\d{6,10})""",
        RegexOption.IGNORE_CASE
    )
    private val US_NDC_REGEX = Regex(
        """(?:NDC[:：\s#]*)(\d{4,5}-\d{3,4}-\d{1,2})""",
        RegexOption.IGNORE_CASE
    )
    private val STRENGTH_REGEX = Regex(
        """(\d+(?:\.\d+)?)\s*(mg|g|mcg|μg|ug|ml|mL|IU|毫克|微克|克|毫升)\b""",
        RegexOption.IGNORE_CASE
    )
    private val CN_PACK_QTY_REGEX = Regex(
        """(?:[×xX*]\s*)?(\d+(?:\.\d+)?)\s*(片|粒|丸|袋|支|瓶|贴|枚|颗)""",
        RegexOption.IGNORE_CASE
    )
    private val EN_PACK_QTY_REGEX = Regex(
        """(?:QTY[:：\s]*(\d+(?:\.\d+)?)|(\d+(?:\.\d+)?)\s*(tablets?|tabs?|capsules?|caps?|pills?|patches?|vials?|sachets?))\b""",
        RegexOption.IGNORE_CASE
    )
    private val LOT_REGEX = Regex(
        """(?:产品批号|批\s*号|LOT|BATCH|BN)\s*[:：#]?\s*([A-Za-z0-9][A-Za-z0-9\-/]{2,24})""",
        RegexOption.IGNORE_CASE
    )
    private val EXPIRY_YMD_REGEX = Regex(
        """(?:有效期至?|失效期|EXP(?:IRES|IRY)?|DISCARD\s+AFTER|USE\s+BY)\s*[:：]?\s*(\d{4})\s*[./\-年]\s*(\d{1,2})(?:\s*[./\-月]\s*(\d{1,2})\s*日?)?""",
        RegexOption.IGNORE_CASE
    )
    private val EXPIRY_MY_REGEX = Regex(
        """(?:有效期至?|EXP(?:IRES|IRY)?|DISCARD\s+AFTER|USE\s+BY)\s*[:：]?\s*(\d{1,2})\s*[./\-]\s*(\d{4})""",
        RegexOption.IGNORE_CASE
    )
    private val EXPIRY_MDY_REGEX = Regex(
        """(?:EXP(?:IRES|IRY)?|DISCARD\s+AFTER|USE\s+BY)\s*[:：]?\s*(\d{1,2})/(\d{1,2})/(\d{4})""",
        RegexOption.IGNORE_CASE
    )
    private val CN_MANUFACTURER_REGEX = Regex(
        """(?:生产企业|上市许可持有人|生产厂家|制造企业)\s*[:：]?\s*([^\n]{2,40})"""
    )
    private val CN_COMPANY_LINE_REGEX = Regex(
        """([\u4e00-\u9fa5A-Za-z0-9（）()]{2,32}(?:制药|药业|医药|生物技术|股份有限公司|有限公司))"""
    )
    private val CN_GENERIC_LABEL_REGEX = Regex(
        """(?:通用名称?|药品名称?)\s*[:：]?\s*([^\n]{2,36})"""
    )
    private val CN_DOSAGE_SUFFIX_REGEX = Regex(
        """([\u4e00-\u9fa5A-Za-z0-9\-（）()]{2,28}(?:缓释片|缓释胶囊|控释片|肠溶片|肠溶胶囊|口崩片|分散片|咀嚼片|泡腾片|口服溶液|口服液|注射液|混悬液|滴眼液|气雾剂|贴剂|颗粒|胶囊|片|丸|散|栓))"""
    )

    fun parse(blocks: List<DrugBoxTextBlock>): DrugBoxParsedDraft {
        val lines = blocks
            .map { normalizeFullWidth(it.text).trim() }
            .filter { it.isNotEmpty() }
        val joined = lines.joinToString("\n")

        val (approvalRaw, approvalNorm) = extractApprovalOrNdc(joined)
        val releaseMechanism = detectReleaseMechanism(joined)
        val (strengthVal, strengthUnit) = extractStrength(joined)
        val (packQty, qtyUnit) = extractPackQuantity(joined)
        val lotNumber = extractLotNumber(joined)
        val (expiryDay, expiryRaw) = extractExpiry(joined)
        val manufacturer = extractManufacturer(lines, joined)
        val genericName = extractGenericOrDrugName(lines, joined, approvalRaw, manufacturer)

        return DrugBoxParsedDraft(
            genericOrDrugName = genericName,
            approvalOrNdcNumber = approvalRaw,
            approvalOrNdcNormalized = approvalNorm,
            manufacturer = manufacturer,
            releaseMechanism = releaseMechanism,
            strengthPerUnit = strengthVal,
            strengthUnit = strengthUnit,
            packQuantity = packQty,
            quantityUnit = qtyUnit,
            lotNumber = lotNumber,
            expiryEpochDay = expiryDay,
            expiryRawText = expiryRaw,
            rawLines = lines
        )
    }

    /**
     * 主信息面 + 补拍效期面合并：
     * - 效期面的批号、效期、原始效期文本优先覆盖；
     * - 其余主面字段若主面已有值则保留主面，主面缺失时由效期面补齐。
     */
    fun mergeDrafts(
        primaryFace: DrugBoxParsedDraft?,
        expiryFace: DrugBoxParsedDraft?
    ): DrugBoxParsedDraft {
        if (primaryFace == null && expiryFace == null) return DrugBoxParsedDraft()
        if (primaryFace == null) return expiryFace!!
        if (expiryFace == null) return primaryFace

        return DrugBoxParsedDraft(
            genericOrDrugName = primaryFace.genericOrDrugName ?: expiryFace.genericOrDrugName,
            approvalOrNdcNumber = primaryFace.approvalOrNdcNumber ?: expiryFace.approvalOrNdcNumber,
            approvalOrNdcNormalized = primaryFace.approvalOrNdcNormalized ?: expiryFace.approvalOrNdcNormalized,
            manufacturer = primaryFace.manufacturer ?: expiryFace.manufacturer,
            releaseMechanism = primaryFace.releaseMechanism ?: expiryFace.releaseMechanism,
            strengthPerUnit = primaryFace.strengthPerUnit ?: expiryFace.strengthPerUnit,
            strengthUnit = primaryFace.strengthUnit ?: expiryFace.strengthUnit,
            packQuantity = primaryFace.packQuantity ?: expiryFace.packQuantity,
            quantityUnit = primaryFace.quantityUnit ?: expiryFace.quantityUnit,
            lotNumber = expiryFace.lotNumber ?: primaryFace.lotNumber,
            expiryEpochDay = expiryFace.expiryEpochDay ?: primaryFace.expiryEpochDay,
            expiryRawText = expiryFace.expiryRawText ?: primaryFace.expiryRawText,
            rawLines = (primaryFace.rawLines + expiryFace.rawLines).distinct()
        )
    }

    fun normalizeApprovalOrNdc(raw: String): String {
        return normalizeFullWidth(raw)
            .uppercase()
            .replace(Regex("""^(?:进口药品|医药产品)注册证号[:：\s]*"""), "")
            .replace(Regex("""^NDC[:：\s#]*"""), "")
            .replace(Regex("""[\s\-—–_]+"""), "")
            .trim()
    }

    private fun extractApprovalOrNdc(text: String): Pair<String?, String?> {
        CN_APPROVAL_REGEX.find(text)?.let { match ->
            val raw = match.groupValues[1].trim()
            return raw to normalizeApprovalOrNdc(raw)
        }
        US_NDC_REGEX.find(text)?.let { match ->
            val raw = match.groupValues[1].trim()
            return raw to normalizeApprovalOrNdc(raw)
        }
        return null to null
    }

    private fun detectReleaseMechanism(text: String): ReleaseMechanism? {
        val upper = text.uppercase()
        return when {
            text.contains("控释") || Regex("""\bCR\b""").containsMatchIn(upper) -> ReleaseMechanism.CR
            text.contains("缓释") || Regex("""\b(?:ER|XR|SR|XL|LA)\b""").containsMatchIn(upper) -> ReleaseMechanism.ER
            text.contains("肠溶") || Regex("""\b(?:EC|DR)\b""").containsMatchIn(upper) -> ReleaseMechanism.EC
            text.contains("口崩") || text.contains("口腔崩解") || Regex("""\bODT\b""").containsMatchIn(upper) -> ReleaseMechanism.ODT
            text.contains("长效注射") || text.contains("微球注射") || Regex("""\bDEPOT\b""").containsMatchIn(upper) -> ReleaseMechanism.DEPOT
            text.contains("片") || text.contains("胶囊") || Regex("""\b(?:IR|TABLET|CAPSULE)\b""").containsMatchIn(upper) -> ReleaseMechanism.IR
            else -> null
        }
    }

    private fun extractStrength(text: String): Pair<Double?, String?> {
        val match = STRENGTH_REGEX.find(text) ?: return null to null
        val value = match.groupValues[1].toDoubleOrNull() ?: return null to null
        val normalizedUnit = when (match.groupValues[2].lowercase()) {
            "mg", "毫克" -> "mg"
            "g", "克" -> "g"
            "mcg", "μg", "ug", "微克" -> "mcg"
            "ml", "毫升" -> "mL"
            "iu" -> "IU"
            else -> match.groupValues[2]
        }
        return value to normalizedUnit
    }

    private fun extractPackQuantity(text: String): Pair<Double?, String?> {
        CN_PACK_QTY_REGEX.find(text)?.let { m ->
            val qty = m.groupValues[1].toDoubleOrNull()
            val unit = m.groupValues[2]
            if (qty != null && qty > 0.0) return qty to unit
        }
        EN_PACK_QTY_REGEX.find(text)?.let { m ->
            val qtyFromLabel = m.groupValues[1].toDoubleOrNull()
            if (qtyFromLabel != null && qtyFromLabel > 0.0) return qtyFromLabel to "tablets"
            val qtyFromNoun = m.groupValues[2].toDoubleOrNull()
            val unit = m.groupValues[3].lowercase().ifBlank { "tablets" }
            if (qtyFromNoun != null && qtyFromNoun > 0.0) return qtyFromNoun to unit
        }
        return null to null
    }

    private fun extractLotNumber(text: String): String? {
        return LOT_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun extractExpiry(text: String): Pair<Long?, String?> {
        EXPIRY_MDY_REGEX.find(text)?.let { m ->
            val month = m.groupValues[1].toIntOrNull()
            val day = m.groupValues[2].toIntOrNull()
            val year = m.groupValues[3].toIntOrNull()
            val date = safeLocalDate(year, month, day)
            if (date != null) return date.toEpochDay() to m.value.trim()
        }
        EXPIRY_YMD_REGEX.find(text)?.let { m ->
            val year = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull()
            val day = m.groupValues[3].toIntOrNull()
            val date = if (day != null) {
                safeLocalDate(year, month, day)
            } else {
                safeEndOfMonth(year, month)
            }
            if (date != null) return date.toEpochDay() to m.value.trim()
        }
        EXPIRY_MY_REGEX.find(text)?.let { m ->
            val month = m.groupValues[1].toIntOrNull()
            val year = m.groupValues[2].toIntOrNull()
            val date = safeEndOfMonth(year, month)
            if (date != null) return date.toEpochDay() to m.value.trim()
        }
        return null to null
    }

    private fun extractManufacturer(lines: List<String>, joined: String): String? {
        CN_MANUFACTURER_REGEX.find(joined)?.let { m ->
            val v = m.groupValues[1].trim()
            if (v.isNotEmpty()) return v
        }
        for (line in lines) {
            CN_COMPANY_LINE_REGEX.find(line)?.let { m ->
                return m.groupValues[1].trim()
            }
        }
        return null
    }

    private fun extractGenericOrDrugName(
        lines: List<String>,
        joined: String,
        approvalRaw: String?,
        manufacturer: String?
    ): String? {
        CN_GENERIC_LABEL_REGEX.find(joined)?.let { m ->
            val v = m.groupValues[1].trim()
            if (v.isNotEmpty()) return v
        }
        for (line in lines) {
            if (approvalRaw != null && line.contains(approvalRaw)) continue
            if (manufacturer != null && line.contains(manufacturer)) continue
            CN_DOSAGE_SUFFIX_REGEX.find(line)?.let { m ->
                return m.groupValues[1].trim()
            }
        }
        // 英文药瓶/药盒回退：寻找包含剂型或剂量单位的首行药品标题
        for (line in lines) {
            if (approvalRaw != null && line.contains(approvalRaw)) continue
            if (line.startsWith("RX", ignoreCase = true) || line.startsWith("QTY", ignoreCase = true)) continue
            if (line.startsWith("LOT", ignoreCase = true) || line.startsWith("EXP", ignoreCase = true)) continue
            if (line.startsWith("DISCARD", ignoreCase = true)) continue
            val hasLetter = line.any { it.isLetter() }
            if (hasLetter && (STRENGTH_REGEX.containsMatchIn(line) || Regex("""\b(TABLET|CAPSULE|SOLUTION|INJECTION|ER|XR|SR|DR|ODT)\b""", RegexOption.IGNORE_CASE).containsMatchIn(line))) {
                return line.replace(STRENGTH_REGEX, "").trim().trimEnd('-', ',')
                    .ifBlank { line }
            }
        }
        return lines.firstOrNull { line ->
            (approvalRaw == null || !line.contains(approvalRaw)) &&
                (manufacturer == null || !line.contains(manufacturer)) &&
                line.length in 2..36
        }
    }

    private fun safeLocalDate(year: Int?, month: Int?, day: Int?): LocalDate? {
        if (year == null || month == null || day == null) return null
        if (year !in 2000..2100 || month !in 1..12 || day !in 1..31) return null
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    private fun safeEndOfMonth(year: Int?, month: Int?): LocalDate? {
        if (year == null || month == null) return null
        if (year !in 2000..2100 || month !in 1..12) return null
        return runCatching { YearMonth.of(year, month).atEndOfMonth() }.getOrNull()
    }

    private fun normalizeFullWidth(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when {
                ch == '\u3000' -> sb.append(' ')
                ch in '\uFF01'..'\uFF5E' -> sb.append((ch.code - 0xFEE0).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
