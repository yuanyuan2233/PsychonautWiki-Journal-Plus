package com.isaakhanimann.journal.data.ocr

import com.isaakhanimann.journal.data.catalog.ProductOriginType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

/**
 * 纯 Kotlin 中英双语药盒/药瓶 OCR 文本解析器（零 Android 依赖）：
 * - 中文药盒：国药准字/进口注册证号、通用名、缓控释/肠溶/口崩/注射剂型、含量规格、盒装数量、批号与多形态有效期；
 * - 国际/北美/加拿大药瓶标签：NDC/DIN 编号、IR/ER/XR/SR/CR/DR/EC/ODT、mg/mcg/mL、QTY 数量、LOT 与 EXP/Discard After/英文月效期；
 * - 严格过滤纯剂量/纯数字/标语行（杜绝 "18mg" 被误判为药名）；
 * - 支持跨行效期、无分隔符 YYYYMM / YYYYMMDD 与效期面最晚合理日期兜底。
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
    private val CA_DIN_REGEX = Regex(
        """(?:DIN[:：\s#]*)(\d{8})(?![0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val STRENGTH_REGEX = Regex(
        """(?<![A-Za-z0-9.])(\d+(?:\.\d+)?)\s*(?:(mg|g|mcg|μg|ug|ml|mL|IU)(?![A-Za-z])|(毫克|微克|克|毫升))""",
        RegexOption.IGNORE_CASE
    )
    private val SPEC_LINE_REGEX = Regex(
        """(?:规格|每片|每粒|每丸|每袋|每支|每贴|PER\s+TABLET|PER\s+CAPSULE|STRENGTH)""",
        RegexOption.IGNORE_CASE
    )
    private val TOTAL_PACK_PREFIX_REGEX = Regex(
        """(?:每盒|总含量|总重|净含量|整盒|TOTAL)\s*[:：]?\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val PER_UNIT_AFTER_REGEX = Regex(
        """^(?:\s*[×xX*]\s*\d|\s*/\s*(?:片|粒|丸|袋|支|贴|tablet|cap))""",
        RegexOption.IGNORE_CASE
    )
    private val CN_PACK_QTY_REGEX = Regex(
        """(?:[×xX*]\s*)?(\d+(?:\.\d+)?)\s*(片|粒|丸|袋|支|瓶|贴|枚|颗)""",
        RegexOption.IGNORE_CASE
    )
    private val EN_PACK_QTY_REGEX = Regex(
        """(?:(?<![A-Za-z0-9])QTY[:：\s]*(\d+(?:\.\d+)?)(?![0-9.])|(\d+(?:\.\d+)?)\s*(tablets?|tabs?|capsules?|caps?|pills?|patches?|vials?|sachets?)(?![A-Za-z]))""",
        RegexOption.IGNORE_CASE
    )
    private val LOT_REGEX = Regex(
        """(?:产品批号|生产批号|批\s*号|LOT|BATCH|BN)\s*[:：#]?\s*([A-Za-z0-9][A-Za-z0-9\-/]{2,24})""",
        RegexOption.IGNORE_CASE
    )

    // 效期关键词（支持单行与跨行前导）
    private val EXPIRY_KEYWORD_REGEX = Regex(
        """(?:有效期\s*至?|有\s*效\s*期|失效期|效\s*期|EXP(?:IRES|IRY|\.)?|DISCARD\s+AFTER|USE\s+BY|BEST\s+BEFORE)""",
        RegexOption.IGNORE_CASE
    )
    private val MFG_KEYWORD_REGEX = Regex(
        """(?:生产日期|制造日期|MFG|MFD|PACKED)""",
        RegexOption.IGNORE_CASE
    )

    // 1) 带关键字的 YYYY-MM-DD / YYYY.MM / YYYY年MM月 / YYYY MM / YYYY,MM（单行水平空白，日分隔符禁止纯空格避免吞同行装量如 "2027.02 30片"）
    private val EXPIRY_YMD_REGEX = Regex(
        """(?:有效期[ \t]*至?|有[ \t]*效[ \t]*期|失效期|效[ \t]*期|EXP(?:IRES|IRY|\.)?|DISCARD[ \t]+AFTER|USE[ \t]+BY)[ \t]*[:：]?[ \t]*(\d{4})[ \t]*[./\-年,，。: \t][ \t]*(0?[1-9]|1[0-2])(?:[ \t]*[./\-月,，。:][ \t]*(0?[1-9]|[12]\d|3[01])[ \t]*日?)?(?!\d)""",
        RegexOption.IGNORE_CASE
    )
    // 2) 带关键字的无分隔符 6 位或 8 位数字（如 有效期至202705 / 有效期至20270531，仅限单行空白）
    private val EXPIRY_COMPACT_REGEX = Regex(
        """(?:有效期[ \t]*至?|有[ \t]*效[ \t]*期|失效期|效[ \t]*期|EXP(?:IRES|IRY|\.)?)[ \t]*[:：]?[ \t]*(20\d{2})(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])?(?!\d)""",
        RegexOption.IGNORE_CASE
    )
    // 3) 带关键字的 MM/YYYY 或 MM.YYYY 或 MM/YY（仅限单行空白且尾部禁跟数字）
    private val EXPIRY_MY_REGEX = Regex(
        """(?:有效期[ \t]*至?|有[ \t]*效[ \t]*期|EXP(?:IRES|IRY|\.)?|DISCARD[ \t]+AFTER|USE[ \t]+BY)[ \t]*[:：]?[ \t]*(\d{1,2})[ \t]*[./\-][ \t]*(\d{2,4})(?!\d)""",
        RegexOption.IGNORE_CASE
    )
    // 4) 美/加常见 MM/DD/YYYY（仅限单行空白且尾部禁跟数字）
    private val EXPIRY_MDY_REGEX = Regex(
        """(?:EXP(?:IRES|IRY|\.)?|DISCARD[ \t]+AFTER|USE[ \t]+BY)[ \t]*[:：]?[ \t]*(\d{1,2})[/\-](\d{1,2})[/\-](\d{4})(?!\d)""",
        RegexOption.IGNORE_CASE
    )
    // 5) 英文月份格式（如 EXP MAY 2027 / 2027-MAY-31 / 2027 OCT）
    private val EXPIRY_EN_MONTH_REGEX = Regex(
        """(?:(20\d{2})[ \t]*[./\- \t][ \t]*(JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|SEPT|OCT|NOV|DEC)[A-Z]*(?:[ \t]*[./\-][ \t]*(\d{1,2})(?!\d))?|(JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|SEPT|OCT|NOV|DEC)[A-Z]*[ \t]*[./\- \t][ \t]*(20\d{2})(?!\d))""",
        RegexOption.IGNORE_CASE
    )

    // 独立日期提取（用于跨行紧跟在“有效期至”之后，或效期面兜底；单行水平空白且日分隔符禁止纯空格）
    private val STANDALONE_YMD_REGEX = Regex(
        """(?<!\d)(20\d{2})[ \t]*[./\-年,，。: \t][ \t]*(0?[1-9]|1[0-2])(?:[ \t]*[./\-月,，。:][ \t]*(0?[1-9]|[12]\d|3[01])[ \t]*日?)?(?!\d)"""
    )
    private val STANDALONE_COMPACT_REGEX = Regex(
        """(?<!\d)(20\d{2})(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])?(?!\d)"""
    )
    private val STANDALONE_MY_REGEX = Regex(
        """(?<!\d)(0?[1-9]|1[0-2])\s*[./\-]\s*(20\d{2})(?!\d)"""
    )
    private val VALID_EXPIRY_YEAR_RANGE = 2000..2100

    private val CN_MANUFACTURER_REGEX = Regex(
        """(?:生产企业|上市许可持有人|生产厂家|制造企业)\s*[:：]?\s*([^\n]{2,80})"""
    )
    private val CN_COMPANY_LINE_REGEX = Regex(
        """([\u4e00-\u9fa5A-Za-z0-9（）()]{2,48}(?:制药|药业|医药|生物技术|股份有限公司|有限公司))"""
    )
    private val CN_GENERIC_LABEL_REGEX = Regex(
        """(?:通用名称?|药品名称?)\s*[:：]?\s*([^\n]{2,96})"""
    )
    private val CN_DOSAGE_SUFFIX_REGEX = Regex(
        """([\u4e00-\u9fa5A-Za-z0-9\-（）()]{2,72}(?:缓释片|缓释胶囊|控释片|肠溶片|肠溶胶囊|口崩片|分散片|咀嚼片|泡腾片|口服溶液|口服液|注射液|混悬液|滴眼液|气雾剂|贴剂|颗粒|胶囊|片|丸|散|栓))"""
    )

    private val IMPORT_REG_PREFIX_REGEX = Regex("""^(?:进口药品|医药产品)注册证号[:：\s]*""")
    private val NDC_DIN_PREFIX_REGEX = Regex("""^(?:NDC|DIN)[:：\s#]*""")
    private val APPROVAL_SEPARATOR_REGEX = Regex("""[\s\-—–_]+""")
    // 严禁使用 \b：Android ICU 引擎下汉字与拉丁字母同属 \w，中英粘连（如 "思瑞康XR片"）会导致 \b 失效
    private val RELEASE_CR_REGEX = Regex("""(?<![A-Za-z0-9])CR(?![A-Za-z0-9])""")
    private val RELEASE_ER_REGEX = Regex("""(?<![A-Za-z0-9])(?:ER|XR|SR|XL|LA|OSMOTIC)(?![A-Za-z0-9])""")
    private val RELEASE_EC_REGEX = Regex("""(?<![A-Za-z0-9])(?:EC|DR)(?![A-Za-z0-9])""")
    private val RELEASE_ODT_REGEX = Regex("""(?<![A-Za-z0-9])ODT(?![A-Za-z0-9])""")
    private val RELEASE_DEPOT_REGEX = Regex("""(?<![A-Za-z0-9])DEPOT(?![A-Za-z0-9])""")
    private val RELEASE_IR_REGEX = Regex("""(?<![A-Za-z0-9])(?:IR|TABLET|CAPSULE)(?![A-Za-z0-9])""")
    private val LOT_LABEL_ONLY_REGEX = Regex("""(?:产品批号|生产批号|批\s*号|LOT|BATCH|BN)\s*[:：#]?$""", RegexOption.IGNORE_CASE)
    private val LOT_VALUE_ONLY_REGEX = Regex("""^[A-Za-z0-9][A-Za-z0-9\-/]{3,24}$""")
    private val EN_DRUG_HINT_REGEX = Regex(
        """(?<![A-Za-z0-9])(TABLET|CAPSULE|SOLUTION|INJECTION|ER|XR|SR|DR|ODT|CONCERTA|RITALIN)(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val PACK_MUL_REGEX = Regex("""[×xX*]\s*\d+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val UNIT_TOKEN_REGEX = Regex("""(?i)(?<![A-Za-z0-9])(mg|mcg|ug|ml|iu|tab|tabs|cap|caps|qty|otc|rx|er|xr|ir|sr|cr|ec|dr|odt)(?![A-Za-z0-9])""")
    private val PUNCT_DIGIT_STRIP_REGEX = Regex("""[\d\s.\-/,*×xX+()（）\[\]:：]+""")
    private val ALPHA_WORD_REGEX = Regex("""[A-Za-z]{3,}""")

    private val NOISE_LINE_KEYWORDS = listOf(
        "请仔细阅读说明书", "凭医师处方", "在医师指导下", "处方药", "非处方药",
        "不良反应", "注意事项", "用法用量", "贮藏", "密封", "避光", "阴凉处",
        "执行标准", "批准文号", "药品上市许可", "有效期", "生产日期", "产品批号",
        "生产批号", "规格", "包装", "成分", "性状", "适应症", "禁忌",
        "KEEP OUT OF REACH", "RX ONLY", "DISPENSE", "REFILL", "PHARMACY", "DR."
    )

    fun parse(blocks: List<DrugBoxTextBlock>): DrugBoxParsedDraft =
        parse(blocks, DrugBoxFaceRole.PRIMARY_INFO_FACE)

    fun parse(
        blocks: List<DrugBoxTextBlock>,
        faceRole: DrugBoxFaceRole
    ): DrugBoxParsedDraft {
        val lines = blocks
            .map { normalizeFullWidth(it.text).trim() }
            .filter { it.isNotEmpty() }
        val joined = lines.joinToString("\n")

        val (approvalRaw, approvalNorm) = extractApprovalOrNdc(joined)
        val releaseMechanism = detectReleaseMechanism(joined)
        val (strengthVal, strengthUnit) = extractStrengthCandidates(lines).firstOrNull()
            ?: (null to null)
        val (packQty, qtyUnit) = extractPackQuantity(joined)
        val lotNumber = extractLotNumber(lines, joined)
        val (expiryDay, expiryRaw) = extractExpiry(lines, joined, allowStandaloneFallback = faceRole == DrugBoxFaceRole.EXPIRY_LOT_FACE)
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
            .replace(IMPORT_REG_PREFIX_REGEX, "")
            .replace(NDC_DIN_PREFIX_REGEX, "")
            .replace(APPROVAL_SEPARATOR_REGEX, "")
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
        CA_DIN_REGEX.find(text)?.let { match ->
            val raw = "DIN ${match.groupValues[1].trim()}"
            return raw to normalizeApprovalOrNdc(raw)
        }
        return null to null
    }

    private fun detectReleaseMechanism(text: String): ReleaseMechanism? {
        val upper = text.uppercase()
        return when {
            text.contains("控释") || RELEASE_CR_REGEX.containsMatchIn(upper) -> ReleaseMechanism.CR
            text.contains("缓释") || RELEASE_ER_REGEX.containsMatchIn(upper) -> ReleaseMechanism.ER
            text.contains("肠溶") || RELEASE_EC_REGEX.containsMatchIn(upper) -> ReleaseMechanism.EC
            text.contains("口崩") || text.contains("口腔崩解") || RELEASE_ODT_REGEX.containsMatchIn(upper) -> ReleaseMechanism.ODT
            text.contains("长效注射") || text.contains("微球注射") || RELEASE_DEPOT_REGEX.containsMatchIn(upper) -> ReleaseMechanism.DEPOT
            text.contains("片") || text.contains("胶囊") || RELEASE_IR_REGEX.containsMatchIn(upper) -> ReleaseMechanism.IR
            else -> null
        }
    }

    fun normalizeStrengthUnit(raw: String): String {
        return when (raw.trim().lowercase()) {
            "mg", "毫克" -> "mg"
            "g", "克" -> "g"
            "mcg", "μg", "ug", "微克" -> "mcg"
            "ml", "毫升" -> "mL"
            "iu" -> "IU"
            else -> raw.trim()
        }
    }

    fun toMgEquivalent(value: Double, unit: String): Double? {
        if (!value.isFinite() || value <= 0.0) return null
        return when (normalizeStrengthUnit(unit)) {
            "g" -> value * 1000.0
            "mg" -> value
            "mcg" -> value / 1000.0
            else -> null
        }
    }

    /**
     * 从 OCR 行列表中提取所有有效单片含量规格候选（按可信度降序并按等价剂量去重）：
     * 1. 显式单片规格行或紧跟装量乘号/每片标注的命中（排除紧邻“每盒/总含量/净含量”前缀）；
     * 2. 不含整盒/总重前缀的常规规格命中；
     * 3. 仅当前两类均为空时才纳入整盒/总重前缀命中的兜底候选。
     */
    fun extractStrengthCandidates(lines: List<String>): List<Pair<Double, String>> {
        if (lines.isEmpty()) return emptyList()
        val highPriority = ArrayList<Pair<Double, String>>()
        val regularPriority = ArrayList<Pair<Double, String>>()
        val totalPackFallback = ArrayList<Pair<Double, String>>()

        for (rawLine in lines) {
            val line = normalizeFullWidth(rawLine).trim()
            if (line.isEmpty()) continue
            val isSpecLine = SPEC_LINE_REGEX.containsMatchIn(line)
            for (match in STRENGTH_REGEX.findAll(line)) {
                val value = match.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
                    ?: continue
                val rawUnit = match.groupValues[2].ifEmpty { match.groupValues[3] }
                if (rawUnit.isBlank()) continue
                val unit = normalizeStrengthUnit(rawUnit)
                val prefix = line.substring(0, match.range.first)
                val suffix = line.substring(match.range.last + 1)
                val isTotalPackContext = TOTAL_PACK_PREFIX_REGEX.containsMatchIn(prefix)
                val hasPerUnitAfter = PER_UNIT_AFTER_REGEX.containsMatchIn(suffix)
                val candidate = value to unit
                when {
                    !isTotalPackContext && (isSpecLine || hasPerUnitAfter) -> highPriority += candidate
                    !isTotalPackContext -> regularPriority += candidate
                    else -> totalPackFallback += candidate
                }
            }
        }

        val orderedRaw = if (highPriority.isNotEmpty() || regularPriority.isNotEmpty()) {
            highPriority + regularPriority
        } else {
            totalPackFallback
        }
        val deduplicated = ArrayList<Pair<Double, String>>()
        for (item in orderedRaw) {
            val alreadyExists = deduplicated.any { existing ->
                val mgA = toMgEquivalent(existing.first, existing.second)
                val mgB = toMgEquivalent(item.first, item.second)
                if (mgA != null && mgB != null) {
                    kotlin.math.abs(mgA - mgB) <= maxOf(1e-6, maxOf(mgA, mgB) * 1e-3)
                } else {
                    existing.second.equals(item.second, ignoreCase = true) &&
                        kotlin.math.abs(existing.first - item.first) <= maxOf(1e-6, maxOf(existing.first, item.first) * 1e-3)
                }
            }
            if (!alreadyExists) {
                deduplicated += item
            }
        }
        return deduplicated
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

    private fun extractLotNumber(lines: List<String>, joined: String): String? {
        LOT_REGEX.find(joined)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return it
        }
        // 支持跨行批号：上一行“产品批号/LOT”，下一行紧跟批号串
        for (i in lines.indices) {
            if (LOT_LABEL_ONLY_REGEX.containsMatchIn(lines[i])) {
                val next = lines.getOrNull(i + 1)?.trim() ?: continue
                if (LOT_VALUE_ONLY_REGEX.matches(next)) {
                    return next
                }
            }
        }
        return null
    }

    private fun extractExpiry(
        lines: List<String>,
        joined: String,
        allowStandaloneFallback: Boolean
    ): Pair<Long?, String?> {
        // 1. 美加 MM/DD/YYYY
        EXPIRY_MDY_REGEX.find(joined)?.let { m ->
            val month = m.groupValues[1].toIntOrNull()
            val day = m.groupValues[2].toIntOrNull()
            val year = m.groupValues[3].toIntOrNull()
            safeLocalDate(year, month, day)?.let { return it.toEpochDay() to m.value.trim() }
        }
        // 2. 带关键字的 YYYY.MM / YYYY-MM-DD / YYYY年MM月 / YYYY 05
        EXPIRY_YMD_REGEX.find(joined)?.let { m ->
            val year = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull()
            val day = m.groupValues[3].toIntOrNull()
            val date = if (day != null) safeLocalDate(year, month, day) else safeEndOfMonth(year, month)
            if (date != null) return date.toEpochDay() to m.value.trim()
        }
        // 3. 国产无分隔符 6/8 位数字（如 有效期至202705 / 有效期至20270531）
        EXPIRY_COMPACT_REGEX.find(joined)?.let { m ->
            val year = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull()
            val day = m.groupValues[3].toIntOrNull()
            val date = if (day != null) safeLocalDate(year, month, day) else safeEndOfMonth(year, month)
            if (date != null) return date.toEpochDay() to m.value.trim()
        }
        // 4. 带关键字的 MM/YYYY 或 MM/YY
        EXPIRY_MY_REGEX.find(joined)?.let { m ->
            val month = m.groupValues[1].toIntOrNull()
            val yearRaw = m.groupValues[2].toIntOrNull()
            val year = if (yearRaw != null && yearRaw in 20..99) 2000 + yearRaw else yearRaw
            safeEndOfMonth(year, month)?.let { return it.toEpochDay() to m.value.trim() }
        }

        // 5. 跨行效期：当某一行包含“有效期/EXP/Discard After”，检查同行或随后 2 行内的独立日期（含英文月份与纯数字）
        for (i in lines.indices) {
            if (!EXPIRY_KEYWORD_REGEX.containsMatchIn(lines[i])) continue
            val window = (i..minOf(i + 2, lines.lastIndex))
                .map { lines[it] }
                .filterNot { idxLine -> idxLine != lines[i] && MFG_KEYWORD_REGEX.containsMatchIn(idxLine) }
            for (candidateLine in window) {
                parseAnyDateFromLine(candidateLine)?.let { return it }
            }
        }

        // 6. 非生产日期行上的英文月份效期（如 EXP MAY 2027 / 2027-MAY）
        for (line in lines) {
            if (MFG_KEYWORD_REGEX.containsMatchIn(line) && !EXPIRY_KEYWORD_REGEX.containsMatchIn(line)) continue
            EXPIRY_EN_MONTH_REGEX.find(line)?.let { m ->
                parseEnglishMonthMatch(m)?.let { return it }
            }
        }

        // 7. 效期面兜底：排除 MFG 及其紧随跨行日期，提取其余合法日期取最晚者作为有效期
        if (allowStandaloneFallback) {
            val allDates = ArrayList<Pair<LocalDate, String>>()
            var previousLineWasMfgOnly = false
            for (line in lines) {
                val hasMfg = MFG_KEYWORD_REGEX.containsMatchIn(line)
                val hasExp = EXPIRY_KEYWORD_REGEX.containsMatchIn(line)
                val lineDates = collectStandaloneDates(line)
                if (hasMfg && !hasExp) {
                    if (lineDates.size >= 2) {
                        allDates += lineDates
                    }
                    previousLineWasMfgOnly = lineDates.isEmpty()
                    continue
                }
                if (previousLineWasMfgOnly && !hasExp && lineDates.size <= 1) {
                    previousLineWasMfgOnly = false
                    continue
                }
                previousLineWasMfgOnly = false
                allDates += lineDates
            }
            val latest = allDates.maxByOrNull { it.first }
            if (latest != null) {
                return latest.first.toEpochDay() to latest.second
            }
        }
        return null to null
    }

    private fun parseAnyDateFromLine(line: String): Pair<Long, String>? {
        EXPIRY_EN_MONTH_REGEX.find(line)?.let { m ->
            parseEnglishMonthMatch(m)?.let { return it }
        }
        STANDALONE_YMD_REGEX.find(line)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val mo = m.groupValues[2].toIntOrNull()
            val d = m.groupValues[3].toIntOrNull()
            val date = if (d != null) safeLocalDate(y, mo, d) else safeEndOfMonth(y, mo)
            if (date != null) return date.toEpochDay() to m.value.trim()
        }
        STANDALONE_COMPACT_REGEX.find(line)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val mo = m.groupValues[2].toIntOrNull()
            val d = m.groupValues[3].toIntOrNull()
            val date = if (d != null) safeLocalDate(y, mo, d) else safeEndOfMonth(y, mo)
            if (date != null) return date.toEpochDay() to m.value.trim()
        }
        STANDALONE_MY_REGEX.find(line)?.let { m ->
            val mo = m.groupValues[1].toIntOrNull()
            val y = m.groupValues[2].toIntOrNull()
            safeEndOfMonth(y, mo)?.let { return it.toEpochDay() to m.value.trim() }
        }
        return null
    }

    private fun collectStandaloneDates(line: String): List<Pair<LocalDate, String>> {
        val out = ArrayList<Pair<LocalDate, String>>()
        STANDALONE_YMD_REGEX.findAll(line).forEach { m ->
            val y = m.groupValues[1].toIntOrNull()
            val mo = m.groupValues[2].toIntOrNull()
            val d = m.groupValues[3].toIntOrNull()
            val date = if (d != null) safeLocalDate(y, mo, d) else safeEndOfMonth(y, mo)
            if (date != null && date.year in VALID_EXPIRY_YEAR_RANGE) out += date to m.value.trim()
        }
        STANDALONE_COMPACT_REGEX.findAll(line).forEach { m ->
            val y = m.groupValues[1].toIntOrNull()
            val mo = m.groupValues[2].toIntOrNull()
            val d = m.groupValues[3].toIntOrNull()
            val date = if (d != null) safeLocalDate(y, mo, d) else safeEndOfMonth(y, mo)
            if (date != null && date.year in VALID_EXPIRY_YEAR_RANGE) out += date to m.value.trim()
        }
        STANDALONE_MY_REGEX.findAll(line).forEach { m ->
            val mo = m.groupValues[1].toIntOrNull()
            val y = m.groupValues[2].toIntOrNull()
            safeEndOfMonth(y, mo)?.takeIf { it.year in VALID_EXPIRY_YEAR_RANGE }?.let { out += it to m.value.trim() }
        }
        EXPIRY_EN_MONTH_REGEX.findAll(line).forEach { m ->
            parseEnglishMonthMatch(m)?.let { (epochDay, raw) ->
                val date = LocalDate.ofEpochDay(epochDay)
                if (date.year in VALID_EXPIRY_YEAR_RANGE) out += date to raw
            }
        }
        return out
    }

    private fun parseEnglishMonthMatch(m: MatchResult): Pair<Long, String>? {
        val y1 = m.groupValues[1].toIntOrNull()
        val mon1 = parseEnglishMonth(m.groupValues[2])
        val d1 = m.groupValues[3].toIntOrNull()
        if (y1 != null && mon1 != null) {
            val date = if (d1 != null) safeLocalDate(y1, mon1, d1) else safeEndOfMonth(y1, mon1)
            if (date != null) return date.toEpochDay() to m.value.trim()
        }
        val mon2 = parseEnglishMonth(m.groupValues[4])
        val y2 = m.groupValues[5].toIntOrNull()
        if (y2 != null && mon2 != null) {
            safeEndOfMonth(y2, mon2)?.let { return it.toEpochDay() to m.value.trim() }
        }
        return null
    }

    private fun parseEnglishMonth(raw: String): Int? = when (raw.uppercase()) {
        "JAN" -> 1
        "FEB" -> 2
        "MAR" -> 3
        "APR" -> 4
        "MAY" -> 5
        "JUN" -> 6
        "JUL" -> 7
        "AUG" -> 8
        "SEP", "SEPT" -> 9
        "OCT" -> 10
        "NOV" -> 11
        "DEC" -> 12
        else -> null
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
        // 1. 显式“通用名/药品名称”标签
        CN_GENERIC_LABEL_REGEX.find(joined)?.let { m ->
            val v = cleanDrugTitleCandidate(m.groupValues[1])
            if (isPlausibleDrugName(v)) return v
        }

        // 2. 带中文剂型后缀的行（如 盐酸哌甲酯缓释片、布洛芬缓释胶囊）
        for (line in lines) {
            if (shouldSkipLineAsDrugName(line, approvalRaw, manufacturer)) continue
            CN_DOSAGE_SUFFIX_REGEX.find(line)?.let { m ->
                val v = cleanDrugTitleCandidate(m.groupValues[1])
                if (isPlausibleDrugName(v)) return v
            }
        }

        // 3. 英文药瓶/药盒：包含剂型或规格的标题行，但严格要求剥离规格后仍保留有效药名（绝不把 "18mg" 当药名）
        for (line in lines) {
            if (shouldSkipLineAsDrugName(line, approvalRaw, manufacturer)) continue
            if (STRENGTH_REGEX.containsMatchIn(line) ||
                EN_DRUG_HINT_REGEX.containsMatchIn(line)
            ) {
                val stripped = cleanDrugTitleCandidate(line.replace(STRENGTH_REGEX, ""))
                if (isPlausibleDrugName(stripped)) {
                    return stripped
                }
            }
        }

        // 4. 温和回退：跳过纯剂量/纯数字/标语后，优先选含 2+ 中文或 3+ 连续英文字母的首条短行
        for (line in lines) {
            if (shouldSkipLineAsDrugName(line, approvalRaw, manufacturer)) continue
            val cleaned = cleanDrugTitleCandidate(line)
            if (isPlausibleDrugName(cleaned)) {
                return cleaned
            }
        }
        return null
    }

    private fun shouldSkipLineAsDrugName(
        line: String,
        approvalRaw: String?,
        manufacturer: String?
    ): Boolean {
        val trimmed = line.trim()
        if (trimmed.length < 2 || trimmed.length > 96) return true
        if (approvalRaw != null && trimmed.contains(approvalRaw)) return true
        if (manufacturer != null && trimmed.contains(manufacturer)) return true
        if (EXPIRY_KEYWORD_REGEX.containsMatchIn(trimmed) || MFG_KEYWORD_REGEX.containsMatchIn(trimmed)) return true
        val upper = trimmed.uppercase()
        if (upper == "OTC" || upper == "RX" || upper.startsWith("RX ") || upper.startsWith("QTY")) return true
        if (upper.startsWith("LOT") || upper.startsWith("NDC") || upper.startsWith("DIN")) return true
        if (NOISE_LINE_KEYWORDS.any { upper.contains(it) }) return true
        return false
    }

    private fun cleanDrugTitleCandidate(raw: String): String {
        return raw
            .replace(STRENGTH_REGEX, " ")
            .replace(CN_PACK_QTY_REGEX, " ")
            .replace(PACK_MUL_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .trim('-', ',', '，', '、', ':', '：', '/', '(', ')', '（', '）', '[', ']')
    }

    /**
     * 校验是否为可信药名：必须包含至少 2 个汉字，或至少 3 个连续英文字母；严禁把纯剂量/纯数字/单位误判为药名。
     */
    fun isPlausibleDrugName(candidate: String): Boolean {
        val text = candidate.trim()
        if (text.length !in 2..80) return false
        val withoutUnits = text
            .replace(STRENGTH_REGEX, "")
            .replace(UNIT_TOKEN_REGEX, "")
            .replace(PUNCT_DIGIT_STRIP_REGEX, "")
        val cjkCount = withoutUnits.count { it in '\u4E00'..'\u9FFF' }
        if (cjkCount >= 2) return true
        val hasAlphaWord = ALPHA_WORD_REGEX.containsMatchIn(withoutUnits)
        return hasAlphaWord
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

    private val APPROVAL_REGULATORY_PREFIX_REGEX =
        Regex("^(?:国药准字|进口药品注册证号|医药产品注册证号|注册证号)")

    fun normalizeApprovalNumber(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .uppercase(Locale.ROOT)
            .replace('（', '(')
            .replace('）', ')')
            .replace(Regex("[\\s\\-_()/]+"), "")
            .replace(APPROVAL_REGULATORY_PREFIX_REGEX, "")
        return cleaned.ifEmpty { null }
    }

    fun approvalNumberQueryCandidates(raw: String?): List<String> {
        val canonical = normalizeApprovalNumber(raw) ?: return emptyList()
        // 同时匹配无前缀规范格式（data_version >= 5）与历史带“国药准字”前缀格式（兼容旧导入包）
        return linkedSetOf(canonical, "国药准字$canonical").toList()
    }

    fun guessOriginType(approvalText: String?): ProductOriginType {
        val raw = approvalText?.trim() ?: return ProductOriginType.UNKNOWN
        return when {
            raw.contains("国药准字") -> ProductOriginType.DOMESTIC
            raw.contains("进口") || raw.contains("注册证号") -> ProductOriginType.IMPORTED
            else -> ProductOriginType.UNKNOWN
        }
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
