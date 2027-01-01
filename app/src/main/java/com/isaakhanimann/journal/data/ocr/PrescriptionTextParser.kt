package com.isaakhanimann.journal.data.ocr

import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * 纯 Kotlin 中英双语印刷处方 / 发药单 OCR 解析器（零 Android 依赖）：
 * - 支持多页 OCR 文本块按坐标聚类成逻辑行；
 * - 提取医院/机构名、开方日期、多条药品明细；
 * - 自动执行 `每盒数量 × 盒数` 最小服用单位换算（缺每盒数量时标黄待核对）；
 * - 解析中英常见用法用量（qd/bid/tid/qid/qn/qod/prn、每日N次、每次X片或Xmg）并计算每日消耗量与建议时段。
 */
object PrescriptionTextParser {

    private val HOSPITAL_REGEX = Regex(
        """([\u4e00-\u9fa5A-Za-z0-9（）()·\-\s]{2,48}?(?:医院|门诊部|卫生服务中心|医疗中心|卫生中心|卫生院|诊所|药房|医学中心|Hospital|Medical\s+Center|Clinic|Pharmacy))""",
        RegexOption.IGNORE_CASE
    )
    private val DATE_KEYWORD_REGEX = Regex(
        """(?:开方日期|开具日期|处方日期|就诊日期|日期|Date|Issued|Rx\s*Date)\s*[:：]?\s*(\d{4})\s*[./\-年]\s*(\d{1,2})\s*[./\-月]\s*(\d{1,2})\s*日?""",
        RegexOption.IGNORE_CASE
    )
    private val DATE_MDY_KEYWORD_REGEX = Regex(
        """(?:Date|Issued|Rx\s*Date)\s*[:：]?\s*(\d{1,2})[/\-](\d{1,2})[/\-](\d{4})""",
        RegexOption.IGNORE_CASE
    )
    private val STANDALONE_YMD_REGEX = Regex(
        """(?<!\d)(20\d{2})\s*[./\-年]\s*(0?[1-9]|1[0-2])\s*[./\-月]\s*(0?[1-9]|[12]\d|3[01])\s*日?(?!\d)"""
    )
    private val BIRTH_DATE_LINE_REGEX = Regex("""(?:出生|生日|DOB|Birth)""", RegexOption.IGNORE_CASE)

    private val RP_ANCHOR_REGEX = Regex(
        """^\s*(?:R\s*[:：]|(?:Rp|Rx|Medicines?)(?![A-Za-z])|(?:处方内容|药品名称))""",
        RegexOption.IGNORE_CASE
    )
    private val FOOTER_STOP_REGEX = Regex(
        """(?:审核药师|调配药师|发药药师|核对药师|医师签名|处方医师|药费合计|总金额|合计金额|Total\s*(?:Amount|Fee)|Pharmacist|Prescriber\s*Signature)""",
        RegexOption.IGNORE_CASE
    )
    private val HEADER_NOISE_REGEX = Regex(
        """^(?:(?:门诊处方|普通处方|电子处方|急诊处方|互联网医院处方|发药单|姓名|性别|年龄|科别|科室|临床诊断|诊断|费别|医保|卡号|病历号|地址|电话)|(?:Patient|Age|Gender|DOB|Diagnosis|Address|Phone|Clinic\s*No)(?![A-Za-z]))""",
        RegexOption.IGNORE_CASE
    )

    private val ITEM_INDEX_PREFIX_REGEX = Regex("""^\s*(?:(\d{1,2})\s*[.、)）]|[(（](\d{1,2})[)）]|([①②③④⑤⑥⑦⑧⑨⑩])|#(\d{1,2})\s+)""")

    private val CN_DOSAGE_SUFFIX_REGEX = Regex(
        """([\u4e00-\u9fa5A-Za-z0-9\-（）()]{2,64}(?:缓释片|缓释胶囊|控释片|肠溶片|肠溶胶囊|口崩片|口腔崩解片|分散片|咀嚼片|泡腾片|口服溶液|口服液|注射液|混悬液|滴眼液|气雾剂|贴剂|颗粒|胶囊|片|丸|散|栓))"""
    )
    private val EN_DRUG_LINE_HINT_REGEX = Regex(
        """(?<![A-Za-z0-9])(?:tablets?|tabs?|capsules?|caps?|pills?|solution|injection|patch|ER|XR|SR|CR|DR|EC|ODT)(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE
    )

    private val STRENGTH_REGEX = Regex(
        """(\d+(?:\.\d+)?)\s*((?:mg|g|mcg|μg|ug|ml|mL|IU)(?!(?![xX]\s*\d)[A-Za-z])|毫克|微克|克|毫升)""",
        RegexOption.IGNORE_CASE
    )

    // 包装规格 * 盒数：18mg×15片/盒 × 2盒 / 15片/盒*2 / 15片*2盒 / 28 tabs/box x 2
    private val PACK_SPEC_AND_BOX_REGEX = Regex(
        """(\d+(?:\.\d+)?)\s*(片|粒|丸|袋|支|瓶|贴|枚|颗|tablets?|tabs?|capsules?|caps?|pills?|sachets?|vials?|patches?)\s*/\s*(?:盒|瓶|板|box(?:es)?|bottle|pack)\s*[×xX*共]?\s*(\d+(?:\.\d+)?)\s*(?:盒|瓶|boxes?|bottles?|packs?)?""",
        RegexOption.IGNORE_CASE
    )
    private val PACK_SPEC_PLUS_LATER_BOX_REGEX = Regex(
        """(\d+(?:\.\d+)?)\s*(片|粒|丸|袋|支|瓶|贴|枚|颗|tablets?|tabs?|capsules?|caps?|pills?)\s*/\s*(?:盒|瓶|box|bottle|pack)""",
        RegexOption.IGNORE_CASE
    )
    private val BOX_COUNT_REGEX = Regex(
        """(?:[×xX*共]\s*)?(\d+(?:\.\d+)?)\s*((?:boxes?|bottles?|packs?)(?![A-Za-z])|盒|瓶|板)""",
        RegexOption.IGNORE_CASE
    )
    private val DIRECT_BASE_QTY_REGEX = Regex(
        """(?:(?:QTY|Disp(?:ense)?|共|总量|数量)\s*[:：#×xX*]?\s*|[×xX*]\s*)(\d+(?:\.\d+)?)\s*((?:tablets?|tabs?|capsules?|caps?|pills?|sachets?|vials?|patches?)(?![A-Za-z])|片|粒|丸|袋|支|贴|枚|颗)""",
        RegexOption.IGNORE_CASE
    )
    private val QTY_LABEL_OPTIONAL_UNIT_REGEX = Regex(
        """(?<![A-Za-z0-9])(?:QTY|Disp(?:ense)?)\s*[:：#]?\s*(\d+(?:\.\d+)?)(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val BASE_UNIT_HINT_REGEX = Regex(
        """(?<![A-Za-z0-9])(tablets?|tabs?|capsules?|caps?|pills?|sachets?|vials?|patches?)(?![A-Za-z0-9])|(片|粒|丸|袋|支|贴|枚|颗)""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_BASE_QTY_REGEX = Regex(
        """(?<!/)(\d+(?:\.\d+)?)\s*(片|粒|丸|袋|支|贴|枚|颗|tablets?|tabs?|capsules?|caps?|pills?)\s*$""",
        RegexOption.IGNORE_CASE
    )

    // 用法用量锚点与解析
    private val SIG_PREFIX_REGEX = Regex(
        """(?:用法(?:用量)?|Sig|Usage|Directions?|Take|口服|外用|含服|皮下注射|肌注|每日|一日|1日|每晚|睡前|隔日|必要时)""",
        RegexOption.IGNORE_CASE
    )
    private val SIG_INLINE_SPLIT_REGEX = Regex(
        """(?=(?:用法(?:用量)?|Sig|Usage|Directions?)\s*[:：])""",
        RegexOption.IGNORE_CASE
    )
    private val CN_TIMES_PER_DAY_REGEX = Regex(
        """(?:每日|一日|1日|每天)\s*(\d+|[一二三四五六])\s*次"""
    )
    private val EN_TIMES_PER_DAY_REGEX = Regex(
        """(?<![A-Za-z0-9])(?:(\d+)\s*times?\s*(?:a|per)\s*day|(once|twice)\s*(?:a\s*)?daily|(qd|bid|tid|qid|qn|hs|qod|qw|prn))(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val Q_HOURS_REGEX = Regex("""(?<![A-Za-z0-9])q(\d{1,2})h(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)
    private val SIG_DOSE_COUNT_REGEX = Regex(
        """(?:每次|一次|单次|各|Take\s+)?(\d+(?:\.\d+)?)\s*((?:tablets?|tabs?|capsules?|caps?|pills?)(?![A-Za-z])|片|粒|丸|袋|支|滴|喷|枚|颗)""",
        RegexOption.IGNORE_CASE
    )
    private val SIG_DOSE_MASS_REGEX = Regex(
        """(?:每次|一次|单次|Take\s+)(\d+(?:\.\d+)?)\s*((?:mg|g|mcg|μg|ug)(?![A-Za-z])|毫克|微克|克)""",
        RegexOption.IGNORE_CASE
    )
    private val SIG_DOSE_MASS_FALLBACK_REGEX = Regex(
        """(\d+(?:\.\d+)?)\s*((?:mg|g|mcg|μg|ug)(?![A-Za-z])|毫克|微克|克)""",
        RegexOption.IGNORE_CASE
    )

    // 严禁使用 \b：Android ICU 引擎将汉字与拉丁字母同视为 \w，中英粘连（如 "思瑞康XR片"）会导致 \b 失效误判为 IR
    private val RELEASE_CR_REGEX = Regex("""(?<![A-Za-z0-9])CR(?![A-Za-z0-9])""")
    private val RELEASE_ER_REGEX = Regex("""(?<![A-Za-z0-9])(?:ER|XR|SR|XL|LA|OSMOTIC)(?![A-Za-z0-9])""")
    private val RELEASE_EC_REGEX = Regex("""(?<![A-Za-z0-9])(?:EC|DR)(?![A-Za-z0-9])""")
    private val RELEASE_ODT_REGEX = Regex("""(?<![A-Za-z0-9])ODT(?![A-Za-z0-9])""")
    private val RELEASE_DEPOT_REGEX = Regex("""(?<![A-Za-z0-9])DEPOT(?![A-Za-z0-9])""")
    private val RELEASE_IR_REGEX = Regex("""(?<![A-Za-z0-9])IR(?![A-Za-z0-9])""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun parse(blocks: List<DrugBoxTextBlock>): PrescriptionParsedDocument =
        parsePages(listOf(blocks))

    fun parsePages(pages: List<List<DrugBoxTextBlock>>): PrescriptionParsedDocument {
        val allLines = ArrayList<String>()
        for (pageBlocks in pages) {
            allLines += clusterBlocksIntoLines(pageBlocks)
        }
        val normalizedLines = allLines
            .map { normalizeFullWidth(it).replace(WHITESPACE_REGEX, " ").trim() }
            .filter { it.isNotEmpty() }

        val hospitalName = extractHospitalName(normalizedLines)
        val (dateEpochDay, dateRaw) = extractPrescriptionDate(normalizedLines)
        val segments = segmentMedicineLines(normalizedLines)
        val items = segments.mapNotNull { parseItemSegment(it) }

        val fingerprint = buildFingerprint(
            hospitalName = hospitalName,
            dateEpochDay = dateEpochDay,
            items = items
        )

        return PrescriptionParsedDocument(
            hospitalName = hospitalName,
            prescriptionDateEpochDay = dateEpochDay,
            prescriptionDateRaw = dateRaw,
            items = items,
            rawLines = normalizedLines,
            contentFingerprint = fingerprint
        )
    }

    internal fun clusterBlocksIntoLines(blocks: List<DrugBoxTextBlock>): List<String> {
        val nonBlank = blocks.filter { it.text.isNotBlank() }
        if (nonBlank.isEmpty()) return emptyList()

        val hasBoxes = nonBlank.any { it.bottom > it.top && (it.right > it.left) }
        if (!hasBoxes) {
            return nonBlank.map { it.text.trim() }
        }

        val sorted = nonBlank.sortedWith(
            compareBy<DrugBoxTextBlock> { (it.top + it.bottom) / 2f }.thenBy { it.left }
        )

        val rows = ArrayList<MutableList<DrugBoxTextBlock>>()
        for (block in sorted) {
            val blockCy = (block.top + block.bottom) / 2f
            val blockH = (block.bottom - block.top).coerceAtLeast(1f)
            val targetRow = rows.lastOrNull()?.let { currentRow ->
                val rowCy = currentRow.map { (it.top + it.bottom) / 2f }.average().toFloat()
                val rowH = currentRow.map { (it.bottom - it.top).coerceAtLeast(1f) }.average().toFloat()
                val threshold = max(rowH, blockH) * 0.55f
                if (abs(blockCy - rowCy) <= threshold) currentRow else null
            }
            if (targetRow != null) {
                targetRow += block
            } else {
                rows += mutableListOf(block)
            }
        }

        return rows.map { row ->
            row.sortedBy { it.left }.joinToString(" ") { it.text.trim() }
        }
    }

    private fun extractHospitalName(lines: List<String>): String? {
        for (line in lines.take(14)) {
            if (HEADER_NOISE_REGEX.containsMatchIn(line)) continue
            HOSPITAL_REGEX.find(line)?.let { match ->
                val candidate = match.groupValues[1].trim()
                    .removeSuffix("门诊处方")
                    .removeSuffix("电子处方")
                    .trim()
                if (candidate.length >= 3) return candidate
            }
        }
        return null
    }

    private fun extractPrescriptionDate(lines: List<String>): Pair<Long?, String?> {
        for (line in lines) {
            DATE_KEYWORD_REGEX.find(line)?.let { m ->
                val y = m.groupValues[1].toIntOrNull()
                val mo = m.groupValues[2].toIntOrNull()
                val d = m.groupValues[3].toIntOrNull()
                safeLocalDate(y, mo, d)?.let { return it.toEpochDay() to m.value.trim() }
            }
            DATE_MDY_KEYWORD_REGEX.find(line)?.let { m ->
                val mo = m.groupValues[1].toIntOrNull()
                val d = m.groupValues[2].toIntOrNull()
                val y = m.groupValues[3].toIntOrNull()
                safeLocalDate(y, mo, d)?.let { return it.toEpochDay() to m.value.trim() }
            }
        }
        for (line in lines) {
            if (BIRTH_DATE_LINE_REGEX.containsMatchIn(line)) continue
            STANDALONE_YMD_REGEX.find(line)?.let { m ->
                val y = m.groupValues[1].toIntOrNull()
                val mo = m.groupValues[2].toIntOrNull()
                val d = m.groupValues[3].toIntOrNull()
                safeLocalDate(y, mo, d)?.let { return it.toEpochDay() to m.value.trim() }
            }
        }
        return null to null
    }

    private fun segmentMedicineLines(lines: List<String>): List<List<String>> {
        val rpIndex = lines.indexOfFirst { RP_ANCHOR_REGEX.containsMatchIn(it) }
        val bodyLines = if (rpIndex >= 0) {
            val anchor = lines[rpIndex]
            val afterPrefix = anchor.replace(RP_ANCHOR_REGEX, "").trim(':', '：', ' ', '\t')
            val tail = lines.drop(rpIndex + 1)
            if (afterPrefix.isNotBlank()) listOf(afterPrefix) + tail else tail
        } else {
            lines
        }

        val segments = ArrayList<MutableList<String>>()
        var currentSegment: MutableList<String>? = null

        for (rawLine in bodyLines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (FOOTER_STOP_REGEX.containsMatchIn(line)) {
                if (currentSegment != null && currentSegment.isNotEmpty()) {
                    segments += currentSegment
                    currentSegment = null
                }
                continue
            }
            if (rpIndex < 0 && (HEADER_NOISE_REGEX.containsMatchIn(line) || HOSPITAL_REGEX.matches(line))) {
                continue
            }

            val hasExplicitIndex = ITEM_INDEX_PREFIX_REGEX.containsMatchIn(line)
            val isPureSigLine = isPureSigLine(line)
            val looksLikeNewDrug = !isPureSigLine && looksLikeDrugHeaderLine(line)

            if (hasExplicitIndex) {
                currentSegment?.takeIf { it.isNotEmpty() }?.let { segments += it }
                currentSegment = mutableListOf(line)
            } else if (looksLikeNewDrug && currentSegment != null && segmentHasPrimaryContent(currentSegment)) {
                segments += currentSegment
                currentSegment = mutableListOf(line)
            } else {
                if (currentSegment == null) {
                    if (looksLikeNewDrug || (!isPureSigLine && isLikelyContentLine(line))) {
                        currentSegment = mutableListOf(line)
                    }
                } else {
                    currentSegment += line
                }
            }
        }
        currentSegment?.takeIf { it.isNotEmpty() }?.let { segments += it }
        return segments
    }

    private fun isPureSigLine(line: String): Boolean {
        val trimmed = line.trim()
        if (SIG_PREFIX_REGEX.containsMatchIn(trimmed) && !ITEM_INDEX_PREFIX_REGEX.containsMatchIn(trimmed)) {
            val stripped = trimmed.replace(SIG_PREFIX_REGEX, "")
            val hasCnDosageDrug = CN_DOSAGE_SUFFIX_REGEX.containsMatchIn(stripped) &&
                !trimmed.startsWith("用法") &&
                !trimmed.startsWith("Sig", ignoreCase = true) &&
                !trimmed.startsWith("Take", ignoreCase = true) &&
                !trimmed.startsWith("每次") &&
                !trimmed.startsWith("每日") &&
                !trimmed.startsWith("口服")
            return !hasCnDosageDrug
        }
        return false
    }

    private fun looksLikeDrugHeaderLine(line: String): Boolean {
        if (HEADER_NOISE_REGEX.containsMatchIn(line)) return false
        if (CN_DOSAGE_SUFFIX_REGEX.containsMatchIn(line)) return true
        if (STRENGTH_REGEX.containsMatchIn(line) &&
            (EN_DRUG_LINE_HINT_REGEX.containsMatchIn(line) || DrugBoxTextParser.isPlausibleDrugName(line))
        ) {
            return true
        }
        return false
    }

    private fun isLikelyContentLine(line: String): Boolean {
        return STRENGTH_REGEX.containsMatchIn(line) ||
            BOX_COUNT_REGEX.containsMatchIn(line) ||
            DIRECT_BASE_QTY_REGEX.containsMatchIn(line) ||
            CN_DOSAGE_SUFFIX_REGEX.containsMatchIn(line)
    }

    private fun segmentHasPrimaryContent(segment: List<String>): Boolean {
        return segment.any { looksLikeDrugHeaderLine(it) }
    }

    private fun parseItemSegment(segmentLines: List<String>): PrescriptionParsedItem? {
        if (segmentLines.isEmpty()) return null

        // 把可能内联在第一行末尾的 "用法：..." 切出来参与 Sig 解析，同时不污染药名行
        val expandedLines = ArrayList<String>()
        for (line in segmentLines) {
            val parts = line.split(SIG_INLINE_SPLIT_REGEX)
            parts.map { it.trim() }.filter { it.isNotEmpty() }.forEach { expandedLines += it }
        }

        val drugLines = ArrayList<String>()
        val sigLines = ArrayList<String>()
        for ((idx, line) in expandedLines.withIndex()) {
            if (idx > 0 && isPureSigLine(line)) {
                sigLines += line
            } else if (idx == 0 && isPureSigLine(line) && expandedLines.size > 1) {
                sigLines += line
            } else {
                drugLines += line
            }
        }
        if (drugLines.isEmpty()) return null

        val headerRaw = drugLines.first().replace(ITEM_INDEX_PREFIX_REGEX, "").trim()
        val drugSectionJoined = drugLines.joinToString(" ")

        val (strengthVal, strengthUnit) = extractStrength(drugSectionJoined)
        val releaseMechanism = detectReleaseMechanism(drugSectionJoined)
        val qtyParse = parseQuantityAndPack(drugSectionJoined)
        val drugName = extractCleanDrugName(headerRaw)
            ?: drugLines.drop(1).firstNotNullOfOrNull { extractCleanDrugName(it) }
            ?: return null

        val sigText = sigLines.joinToString(" ").trim().takeIf { it.isNotEmpty() }
            ?: extractInlineSigFallback(drugSectionJoined)
        val parsedSig = sigText?.let {
            parseSig(
                sigText = it,
                strengthPerUnit = strengthVal,
                strengthUnit = strengthUnit,
                baseQtyUnit = qtyParse.quantityUnit
            )
        }

        return PrescriptionParsedItem(
            drugName = drugName,
            brandName = extractParenthesizedBrandIfDistinct(headerRaw, drugName),
            releaseMechanism = releaseMechanism,
            strengthPerUnit = strengthVal,
            strengthUnit = strengthUnit,
            packSizePerBox = qtyParse.packSizePerBox,
            packCount = qtyParse.packCount,
            totalQuantity = qtyParse.totalQuantity,
            quantityUnit = qtyParse.quantityUnit,
            needsPackSizeReview = qtyParse.needsPackSizeReview,
            sig = parsedSig,
            rawLines = expandedLines
        )
    }

    private data class QuantityParseResult(
        val packSizePerBox: Double?,
        val packCount: Double?,
        val totalQuantity: Double?,
        val quantityUnit: String,
        val needsPackSizeReview: Boolean
    )

    private fun parseQuantityAndPack(text: String): QuantityParseResult {
        // 1. 同一片段内命中 `15片/盒 × 2盒` 或 `15片/盒*2`
        PACK_SPEC_AND_BOX_REGEX.find(text)?.let { m ->
            val perBox = m.groupValues[1].toDoubleOrNull()
            val unit = normalizeBaseUnit(m.groupValues[2])
            val boxes = m.groupValues[3].toDoubleOrNull()
            if (perBox != null && perBox > 0.0 && boxes != null && boxes > 0.0) {
                return QuantityParseResult(
                    packSizePerBox = perBox,
                    packCount = boxes,
                    totalQuantity = perBox * boxes,
                    quantityUnit = unit,
                    needsPackSizeReview = false
                )
            }
        }

        // 2. 分离写了 `15片/盒` 和后面的 `2盒`（中间隔了空格或其他文字）
        val specOnlyMatch = PACK_SPEC_PLUS_LATER_BOX_REGEX.find(text)
        if (specOnlyMatch != null) {
            val perBox = specOnlyMatch.groupValues[1].toDoubleOrNull()
            val unit = normalizeBaseUnit(specOnlyMatch.groupValues[2])
            val afterSpec = text.substring(specOnlyMatch.range.last + 1)
            val boxMatch = BOX_COUNT_REGEX.find(afterSpec) ?: BOX_COUNT_REGEX.find(text)
            val boxes = boxMatch?.groupValues?.get(1)?.toDoubleOrNull()
            if (perBox != null && perBox > 0.0) {
                if (boxes != null && boxes > 0.0) {
                    return QuantityParseResult(
                        packSizePerBox = perBox,
                        packCount = boxes,
                        totalQuantity = perBox * boxes,
                        quantityUnit = unit,
                        needsPackSizeReview = false
                    )
                }
                // 有每盒片数但未标明几盒，先按 1 盒估算并提醒核对
                return QuantityParseResult(
                    packSizePerBox = perBox,
                    packCount = null,
                    totalQuantity = perBox,
                    quantityUnit = unit,
                    needsPackSizeReview = true
                )
            }
        }

        // 3. 明确写出最小服用单位总数量（如 `共30片`、`QTY: 60`、`Disp: #30 tablets`、`×30片`）
        DIRECT_BASE_QTY_REGEX.find(text)?.let { m ->
            val qty = m.groupValues[1].toDoubleOrNull()
            val unit = normalizeBaseUnit(m.groupValues[2])
            if (qty != null && qty > 0.0) {
                return QuantityParseResult(
                    packSizePerBox = null,
                    packCount = null,
                    totalQuantity = qty,
                    quantityUnit = unit,
                    needsPackSizeReview = false
                )
            }
        }
        QTY_LABEL_OPTIONAL_UNIT_REGEX.find(text)?.let { m ->
            val qty = m.groupValues[1].toDoubleOrNull()
            if (qty != null && qty > 0.0) {
                val unitHint = BASE_UNIT_HINT_REGEX.find(text)?.let { u ->
                    u.groupValues[1].ifBlank { u.groupValues[2] }
                }
                val unit = if (!unitHint.isNullOrBlank()) normalizeBaseUnit(unitHint) else "tablets"
                return QuantityParseResult(
                    packSizePerBox = null,
                    packCount = null,
                    totalQuantity = qty,
                    quantityUnit = unit,
                    needsPackSizeReview = false
                )
            }
        }

        // 4. 仅写出大包装盒数/瓶数（如 `× 2盒` / `2盒` / `2 bottles`）→ 标黄待确认每盒片数
        BOX_COUNT_REGEX.find(text)?.let { m ->
            val boxes = m.groupValues[1].toDoubleOrNull()
            val boxUnit = normalizeBoxUnit(m.groupValues[2])
            if (boxes != null && boxes > 0.0) {
                return QuantityParseResult(
                    packSizePerBox = null,
                    packCount = boxes,
                    totalQuantity = boxes,
                    quantityUnit = boxUnit,
                    needsPackSizeReview = true
                )
            }
        }

        // 5. 行尾直接写数量 `30片` / `30 tablets`
        TRAILING_BASE_QTY_REGEX.find(text)?.let { m ->
            val qty = m.groupValues[1].toDoubleOrNull()
            val unit = normalizeBaseUnit(m.groupValues[2])
            if (qty != null && qty > 0.0) {
                return QuantityParseResult(
                    packSizePerBox = null,
                    packCount = null,
                    totalQuantity = qty,
                    quantityUnit = unit,
                    needsPackSizeReview = false
                )
            }
        }

        return QuantityParseResult(
            packSizePerBox = null,
            packCount = null,
            totalQuantity = null,
            quantityUnit = "片",
            needsPackSizeReview = true
        )
    }

    internal fun parseSig(
        sigText: String,
        strengthPerUnit: Double?,
        strengthUnit: String?,
        baseQtyUnit: String
    ): PrescriptionSig {
        val normalized = normalizeFullWidth(sigText).trim()
        val lower = normalized.lowercase(Locale.ROOT)
        val isPrn = lower.contains("必要时") || Regex("""(?<![A-Za-z0-9])prn(?![A-Za-z0-9])|(?<![A-Za-z0-9])as\s+needed(?![A-Za-z0-9])""").containsMatchIn(lower)
        val isNight = lower.contains("睡前") || lower.contains("每晚") ||
            Regex("""(?<![A-Za-z0-9])(?:qn|hs)(?![A-Za-z0-9])|(?<![A-Za-z0-9])at\s+bedtime(?![A-Za-z0-9])""").containsMatchIn(lower)

        var timesPerDay: Double? = null
        CN_TIMES_PER_DAY_REGEX.find(normalized)?.let { m ->
            timesPerDay = parseCnNumber(m.groupValues[1])?.toDouble()
        }
        if (timesPerDay == null) {
            when {
                normalized.contains("早晚各一次") || normalized.contains("早晚各1次") -> timesPerDay = 2.0
                normalized.contains("早中晚各一次") || normalized.contains("早中晚各1次") -> timesPerDay = 3.0
                normalized.contains("隔日一次") || normalized.contains("隔日1次") -> timesPerDay = 0.5
                normalized.contains("每周一次") || normalized.contains("每周1次") -> timesPerDay = 1.0 / 7.0
                isNight -> timesPerDay = 1.0
            }
        }
        if (timesPerDay == null) {
            EN_TIMES_PER_DAY_REGEX.find(normalized)?.let { m ->
                val num = m.groupValues[1].toDoubleOrNull()
                val word = m.groupValues[2].lowercase(Locale.ROOT)
                val code = m.groupValues[3].lowercase(Locale.ROOT)
                timesPerDay = when {
                    num != null && num > 0 -> num
                    word == "once" -> 1.0
                    word == "twice" -> 2.0
                    code == "qd" || code == "qn" || code == "hs" -> 1.0
                    code == "bid" -> 2.0
                    code == "tid" -> 3.0
                    code == "qid" -> 4.0
                    code == "qod" -> 0.5
                    code == "qw" -> 1.0 / 7.0
                    else -> null
                }
            }
        }
        if (timesPerDay == null) {
            Q_HOURS_REGEX.find(normalized)?.let { m ->
                val hours = m.groupValues[1].toDoubleOrNull()
                if (hours != null && hours > 0.0) {
                    timesPerDay = 24.0 / hours
                }
            }
        }

        // 单次剂量提取：优先提取计数单位（片/粒/tablets），其次提取质量单位（mg/g/mcg）并按单粒含量折算
        var dosePerTake: Double? = null
        var doseUnit: String? = null
        var doseInBaseUnits: Double? = null

        SIG_DOSE_COUNT_REGEX.find(normalized)?.let { m ->
            val v = m.groupValues[1].toDoubleOrNull()
            val u = normalizeBaseUnit(m.groupValues[2])
            if (v != null && v > 0.0) {
                dosePerTake = v
                doseUnit = u
                doseInBaseUnits = v
            }
        }

        if (dosePerTake == null) {
            val massMatch = SIG_DOSE_MASS_REGEX.find(normalized)
                ?: SIG_DOSE_MASS_FALLBACK_REGEX.find(normalized)
            massMatch?.let { m ->
                val v = m.groupValues[1].toDoubleOrNull()
                val u = normalizeStrengthUnit(m.groupValues[2])
                if (v != null && v > 0.0) {
                    dosePerTake = v
                    doseUnit = u
                    if (strengthPerUnit != null && strengthPerUnit > 0.0 && strengthUnit != null) {
                        val takeMg = toMg(v, u)
                        val unitMg = toMg(strengthPerUnit, strengthUnit)
                        if (takeMg != null && unitMg != null && unitMg > 0.0) {
                            doseInBaseUnits = takeMg / unitMg
                        }
                    }
                }
            }
        }

        // 若写了明确频次（如 qd/bid）且已知基础单位为片/粒但未写“每次1片”，常见默认为 1 单位/次仅当明确出现“各1”或存在 doseInBaseUnits
        val dailyQty = if (!isPrn && doseInBaseUnits != null && timesPerDay != null && timesPerDay!! > 0.0) {
            doseInBaseUnits!! * timesPerDay!!
        } else {
            null
        }

        val suggestedSlots = if (isPrn) {
            emptyList()
        } else {
            buildSuggestedTimeSlots(timesPerDay, isNight)
        }

        return PrescriptionSig(
            rawSigText = normalized,
            dosePerTake = dosePerTake,
            doseUnit = doseUnit ?: baseQtyUnit,
            timesPerDay = timesPerDay,
            isPrn = isPrn,
            dailyQtyInBaseUnits = dailyQty,
            suggestedTimeSlots = suggestedSlots
        )
    }

    private fun buildSuggestedTimeSlots(timesPerDay: Double?, isNight: Boolean): List<PrescriptionTimeSlotHint> {
        val count = timesPerDay ?: return emptyList()
        return when {
            count >= 3.5 -> listOf(
                PrescriptionTimeSlotHint(8, 0),
                PrescriptionTimeSlotHint(12, 0),
                PrescriptionTimeSlotHint(16, 0),
                PrescriptionTimeSlotHint(20, 0)
            )
            count >= 2.5 -> listOf(
                PrescriptionTimeSlotHint(8, 0),
                PrescriptionTimeSlotHint(13, 0),
                PrescriptionTimeSlotHint(20, 0)
            )
            count >= 1.5 -> listOf(
                PrescriptionTimeSlotHint(8, 0),
                PrescriptionTimeSlotHint(20, 0)
            )
            count >= 0.9 -> if (isNight) {
                listOf(PrescriptionTimeSlotHint(22, 0))
            } else {
                listOf(PrescriptionTimeSlotHint(8, 0))
            }
            else -> emptyList()
        }
    }

    private fun extractInlineSigFallback(text: String): String? {
        val idx = SIG_PREFIX_REGEX.find(text)?.range?.first ?: return null
        val tail = text.substring(idx).trim()
        return tail.takeIf { it.length >= 2 }
    }

    private fun extractCleanDrugName(rawLine: String): String? {
        val withoutIndex = rawLine.replace(ITEM_INDEX_PREFIX_REGEX, "").trim()
        val beforeSpec = withoutIndex
            .replace(PACK_SPEC_AND_BOX_REGEX, " ")
            .replace(PACK_SPEC_PLUS_LATER_BOX_REGEX, " ")
            .replace(DIRECT_BASE_QTY_REGEX, " ")
            .replace(BOX_COUNT_REGEX, " ")
            .replace(STRENGTH_REGEX, " ")
            .replace(TRAILING_BASE_QTY_REGEX, " ")
            .replace(Regex("""\([^)]*\)|（[^）]*）"""), " ")
            .replace(Regex("""(?:[×*]|\s[xX](?=\s*\d)).*$"""), " ")
            .replace(Regex("""\s+(?:口服|外用|含服|皮下注射|肌注|静滴|静推)\s*$"""), "")
            .replace(WHITESPACE_REGEX, " ")
            .trim('-', ',', '，', '、', ':', '：', '/', ' ')

        if (DrugBoxTextParser.isPlausibleDrugName(beforeSpec)) {
            return beforeSpec
        }
        CN_DOSAGE_SUFFIX_REGEX.find(withoutIndex)?.let { m ->
            val candidate = m.groupValues[1].trim()
            if (DrugBoxTextParser.isPlausibleDrugName(candidate)) return candidate
        }
        return null
    }

    private fun extractParenthesizedBrandIfDistinct(rawLine: String, genericName: String): String? {
        val m = Regex("""[（(]([^()（）]{2,30})[)）]""").find(rawLine) ?: return null
        val inner = m.groupValues[1].trim()
        if (STRENGTH_REGEX.containsMatchIn(inner) || PACK_SPEC_PLUS_LATER_BOX_REGEX.containsMatchIn(inner)) {
            return null
        }
        if (inner.equals(genericName, ignoreCase = true)) return null
        return inner.takeIf { DrugBoxTextParser.isPlausibleDrugName(it) }
    }

    private fun extractStrength(text: String): Pair<Double?, String?> {
        val match = STRENGTH_REGEX.find(text) ?: return null to null
        val value = match.groupValues[1].toDoubleOrNull() ?: return null to null
        return value to normalizeStrengthUnit(match.groupValues[2])
    }

    private fun detectReleaseMechanism(text: String): ReleaseMechanism? {
        val upper = text.uppercase(Locale.ROOT)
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

    private fun normalizeStrengthUnit(raw: String): String = when (raw.lowercase(Locale.ROOT)) {
        "mg", "毫克" -> "mg"
        "g", "克" -> "g"
        "mcg", "μg", "ug", "微克" -> "mcg"
        "ml", "毫升" -> "mL"
        "iu" -> "IU"
        else -> raw
    }

    private fun normalizeBaseUnit(raw: String): String = when (raw.lowercase(Locale.ROOT)) {
        "tablet", "tablets", "tab", "tabs" -> "tablets"
        "capsule", "capsules", "cap", "caps" -> "capsules"
        "pill", "pills" -> "pills"
        "sachet", "sachets" -> "sachets"
        "vial", "vials" -> "vials"
        "patch", "patches" -> "patches"
        else -> raw
    }

    private fun normalizeBoxUnit(raw: String): String = when (raw.lowercase(Locale.ROOT)) {
        "box", "boxes" -> "boxes"
        "bottle", "bottles" -> "bottles"
        "pack", "packs" -> "packs"
        else -> raw
    }

    private fun toMg(value: Double, unit: String): Double? = when (unit.lowercase(Locale.ROOT)) {
        "mg", "毫克" -> value
        "g", "克" -> value * 1000.0
        "mcg", "μg", "ug", "微克" -> value / 1000.0
        else -> null
    }

    private fun parseCnNumber(token: String): Int? = token.toIntOrNull() ?: when (token) {
        "一" -> 1
        "二", "两" -> 2
        "三" -> 3
        "四" -> 4
        "五" -> 5
        "六" -> 6
        else -> null
    }

    private fun safeLocalDate(year: Int?, month: Int?, day: Int?): LocalDate? {
        if (year == null || month == null || day == null) return null
        if (year !in 2000..2100 || month !in 1..12 || day !in 1..31) return null
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    private fun buildFingerprint(
        hospitalName: String?,
        dateEpochDay: Long?,
        items: List<PrescriptionParsedItem>
    ): String {
        val itemKeys = items
            .map { item ->
                "${item.drugName.trim().lowercase(Locale.ROOT)}|${item.strengthPerUnit ?: ""}${item.strengthUnit ?: ""}|${item.totalQuantity ?: ""}${item.quantityUnit}"
            }
            .sorted()
            .joinToString(";")
        val canonical = "${hospitalName?.trim()?.lowercase(Locale.ROOT).orEmpty()}|${dateEpochDay ?: ""}|$itemKeys"
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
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
