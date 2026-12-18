package com.isaakhanimann.journal

import com.isaakhanimann.journal.data.pharma.engine.LegacySubstancePkAdapter
import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.EnzymaticDdiModifier
import com.isaakhanimann.journal.data.substances.parse.SubstanceParser
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepository
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 全栈双语架构防回归门禁（G1–G4）：
 * - G1：离线药典 JSON 与 core-pharma-v2.db 双语字段完整度、零中文泄漏与 SHA-256 校验；
 * - G2：中英双语 PK/DDI 引擎解析结果 100% 算法等价；
 * - G3：全部 values / values-zh / values-zh-rCN 字符串资源三端键对齐、zh/zh-rCN 字节一致、占位符对齐、纯 LF；
 * - G4：app/src/main/java 源码去注释后零未授权硬编码中文（严格限定 15 文件白名单）。
 */
class BilingualArchitectureGateTest {

    private val cjkRegex = Regex("[\u4E00-\u9FFF]")
    private val formatSpecRegex = Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z]")

    private val allowedCjkMainFiles = setOf(
        "com/isaakhanimann/journal/ui/tabs/search/SubstanceLocalizationHelper.kt",
        "com/isaakhanimann/journal/ui/tabs/search/CategoryLocalization.kt",
        "com/isaakhanimann/journal/ui/tabs/search/ToleranceLocalizationHelper.kt",
        "com/isaakhanimann/journal/data/i18n/UnitAndProfileLocalization.kt",
        "com/isaakhanimann/journal/data/ocr/PrescriptionTextParser.kt",
        "com/isaakhanimann/journal/data/ocr/DrugBoxTextParser.kt",
        "com/isaakhanimann/journal/data/ocr/PrescriptionOcrContract.kt",
        "com/isaakhanimann/journal/ui/tabs/medicinebox/inventory/MedicineBoxSelfLearningMatcher.kt",
        "com/isaakhanimann/journal/ui/tabs/medicinebox/inventory/MedicineBoxCatalogStrengthReconciler.kt",
        "com/isaakhanimann/journal/ui/tabs/stats/tolerance/ToleranceTimeParser.kt",
        "com/isaakhanimann/journal/ui/tabs/journal/addingestion/interactions/InteractionChecker.kt",
        "com/isaakhanimann/journal/data/substances/EnzymaticDdiModifier.kt",
        "com/isaakhanimann/journal/data/pharma/engine/LegacySubstancePkAdapter.kt",
        "com/isaakhanimann/journal/ui/tabs/search/substance/PharmacokineticsView.kt",
        "com/isaakhanimann/journal/data/room/AppDatabase.kt"
    )

    private fun resolveAppMainDir(): File {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Cannot locate app/src/main from ${File(".").absolutePath}")
    }

    // =========================================================================
    // G1a: Substances.json vs Substances.original.json
    // =========================================================================

    @Test
    fun g1a_substancesAssets_areAlignedAndEnglishOriginalHasZeroCjkOutsideUrl() {
        val assetsDir = File(resolveAppMainDir(), "assets")
        val zhRoot = JSONObject(File(assetsDir, "Substances.json").readText(Charsets.UTF_8))
        val enRoot = JSONObject(File(assetsDir, "Substances.original.json").readText(Charsets.UTF_8))

        val zhSubs = zhRoot.getJSONArray("substances")
        val enSubs = enRoot.getJSONArray("substances")
        val zhCats = zhRoot.getJSONArray("categories")
        val enCats = enRoot.getJSONArray("categories")

        assertEquals("Substance count mismatch between Substances.json and Substances.original.json", zhSubs.length(), enSubs.length())
        assertTrue("Expected at least 480 substances, got ${zhSubs.length()}", zhSubs.length() >= 480)
        assertEquals("Category count mismatch between Substances.json and Substances.original.json", zhCats.length(), enCats.length())
        assertTrue("Expected at least 50 categories, got ${zhCats.length()}", zhCats.length() >= 50)

        val enSubByName = LinkedHashMap<String, JSONObject>(enSubs.length())
        for (i in 0 until enSubs.length()) {
            val s = enSubs.getJSONObject(i)
            enSubByName[s.getString("name")] = s
        }

        var pkCount = 0
        val numericMismatches = mutableListOf<String>()
        for (i in 0 until zhSubs.length()) {
            val zhSub = zhSubs.getJSONObject(i)
            val name = zhSub.getString("name")
            val enSub = enSubByName[name]
            assertNotNull("Missing substance '$name' in Substances.original.json", enSub)
            val zhPk = zhSub.optJSONObject("pharmacokinetics")
            val enPk = enSub!!.optJSONObject("pharmacokinetics")
            if (zhPk != null) {
                pkCount++
                if (enPk == null) {
                    numericMismatches += "$name: missing pharmacokinetics in Substances.original.json"
                    continue
                }
                for (numKey in listOf("halfLifeHours", "tMaxHours", "washoutHours")) {
                    val zVal = if (zhPk.isNull(numKey)) null else zhPk.optDouble(numKey, Double.NaN)
                    val eVal = if (enPk.isNull(numKey)) null else enPk.optDouble(numKey, Double.NaN)
                    if (zVal != eVal) {
                        numericMismatches += "$name.pk.$numKey: zh=$zVal vs en=$eVal"
                    }
                }
                val zMets = zhPk.optJSONArray("activeMetabolites")
                val eMets = enPk.optJSONArray("activeMetabolites")
                val zLen = zMets?.length() ?: 0
                val eLen = eMets?.length() ?: 0
                if (zLen != eLen) {
                    numericMismatches += "$name.pk.activeMetabolites.size: zh=$zLen vs en=$eLen"
                }
            }
        }
        assertTrue("Expected at least 240 PK substances, got $pkCount", pkCount >= 240)
        assertTrue(
            "Numeric PK mismatches between Substances.json and Substances.original.json:\n${numericMismatches.take(20).joinToString("\n")}",
            numericMismatches.isEmpty()
        )

        val cjkHits = mutableListOf<String>()
        collectCjkOutsideUrl(enRoot, "$", cjkHits)
        assertTrue(
            "Substances.original.json leaked CJK outside url fields (${cjkHits.size}):\n${cjkHits.take(20).joinToString("\n")}",
            cjkHits.isEmpty()
        )
    }

    private fun collectCjkOutsideUrl(node: Any?, path: String, out: MutableList<String>) {
        when (node) {
            is JSONObject -> {
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key == "url") continue
                    collectCjkOutsideUrl(node.opt(key), "$path.$key", out)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    collectCjkOutsideUrl(node.opt(i), "$path[$i]", out)
                }
            }
            is String -> {
                if (cjkRegex.containsMatchIn(node)) {
                    out += "$path = ${node.take(80)}"
                }
            }
        }
    }

    // =========================================================================
    // G1b: core-pharma-v2.db Bilingual Columns + Manifest SHA-256
    // =========================================================================

    @Test
    fun g1b_corePharmaSqliteDb_hasCompleteBilingualColumnsAndMatchesManifest() {
        val packDir = File(resolveAppMainDir(), "assets/pharma_packs")
        val dbFile = File(packDir, "core-pharma-v2.db")
        val manifestFile = File(packDir, "manifest.json")
        assertTrue("core-pharma-v2.db missing", dbFile.isFile)
        assertTrue("manifest.json missing", manifestFile.isFile)

        val dbBytes = dbFile.readBytes()
        val manifest = JSONObject(manifestFile.readText(Charsets.UTF_8))
        val payloadUtf8 = manifest.optString("payload_utf8", "")
        val payload = if (payloadUtf8.isNotBlank()) {
            JSONObject(payloadUtf8)
        } else {
            manifest.optJSONObject("payload") ?: manifest
        }
        val corePack = payload.optJSONArray("packs")?.let { packs ->
            (0 until packs.length())
                .map { packs.getJSONObject(it) }
                .firstOrNull { it.optString("pack_id") == "core-pharma" }
        }
        val dataVersion = corePack?.optInt("data_version", 0) ?: 0
        val actualSha256 = MessageDigest.getInstance("SHA-256")
            .digest(dbBytes)
            .joinToString("") { "%02x".format(it) }
        val manifestSha256 = corePack?.optJSONArray("artifacts")?.optJSONObject(0)?.optString("sha256", "")
            ?.takeIf { it.isNotBlank() }
            ?: payload.optString("sha256", "")
        assertTrue("core-pharma sha256 missing in manifest.json", manifestSha256.isNotBlank())
        assertEquals("core-pharma-v2.db SHA-256 mismatch with manifest.json", manifestSha256.lowercase(Locale.ROOT), actualSha256)

        val reader = MinimalReadOnlySqliteReader(dbBytes)
        assertEquals("core-pharma-v2.db user_version must remain 2", 2, reader.userVersion)

        val bilingualChecks = listOf(
            TableBilingualSpec(
                table = "active_moiety",
                minRows = 400,
                pairs = listOf(
                    "canonical_name_zh" to "canonical_name_en",
                    "pregnancy_lactation_warning_zh" to "pregnancy_lactation_warning_en",
                    "hepatic_renal_warning_zh" to "hepatic_renal_warning_en",
                    "contraindication_summary_zh" to "contraindication_summary_en"
                )
            ),
            TableBilingualSpec(
                table = "clinical_formulation",
                minRows = 300,
                pairs = listOf(
                    "generic_name_zh" to "generic_name_en",
                    "risk_banner_zh" to "risk_banner_en"
                )
            ),
            TableBilingualSpec(
                table = "active_metabolite",
                minRows = 60,
                pairs = listOf("name_zh" to "name_en")
            ),
            TableBilingualSpec(
                table = "drug_interaction_rule",
                minRows = 20,
                pairs = listOf(
                    "summary_zh" to "summary_en",
                    "detail_zh" to "detail_en"
                )
            ),
            TableBilingualSpec(
                table = "manufactured_product_variant",
                minRows = 1000,
                pairs = listOf(
                    "brand_name_zh" to "brand_name_en",
                    "manufacturer_zh" to "manufacturer_en",
                    "spec_label_zh" to "spec_label_en",
                    "quantity_unit_zh" to "quantity_unit_en"
                )
            )
        )

        val failures = mutableListOf<String>()
        for (spec in bilingualChecks) {
            val tableData = reader.readTable(spec.table)
            assertTrue(
                "Table ${spec.table} expected >= ${spec.minRows} rows, got ${tableData.rows.size}",
                tableData.rows.size >= spec.minRows
            )
            for ((zhCol, enCol) in spec.pairs) {
                val zhIdx = tableData.columns.indexOf(zhCol)
                val enIdx = tableData.columns.indexOf(enCol)
                assertTrue("Missing column $zhCol in ${spec.table}", zhIdx >= 0)
                assertTrue("Missing column $enCol in ${spec.table}", enIdx >= 0)

                var missingEn = 0
                var missingZh = 0
                var cjkInEn = 0
                for (row in tableData.rows) {
                    val zhVal = row.getOrNull(zhIdx)?.trim().orEmpty()
                    val enVal = row.getOrNull(enIdx)?.trim().orEmpty()
                    if (zhVal.isNotEmpty() && enVal.isEmpty()) {
                        missingEn++
                    }
                    if (enVal.isNotEmpty() && zhVal.isEmpty()) {
                        missingZh++
                    }
                    if (enVal.isNotEmpty() && cjkRegex.containsMatchIn(enVal)) {
                        cjkInEn++
                    }
                }
                if (missingEn > 0) {
                    failures += "${spec.table}.$enCol has $missingEn rows with non-empty $zhCol but blank $enCol"
                }
                if (dataVersion >= 7 && missingZh > 0) {
                    failures += "${spec.table}.$zhCol has $missingZh rows with non-empty $enCol but blank $zhCol"
                }
                if (cjkInEn > 0) {
                    failures += "${spec.table}.$enCol has $cjkInEn rows containing CJK characters"
                }
            }
        }

        if (dataVersion >= 7) {
            val asciiDosageRegex = Regex("^[A-Za-z0-9 /\\-]+$")
            val formTable = reader.readTable("clinical_formulation")
            val dosageFormIdx = formTable.columns.indexOf("dosage_form")
            if (dosageFormIdx >= 0) {
                val englishDosageCount = formTable.rows.count { row ->
                    val df = row.getOrNull(dosageFormIdx)?.trim().orEmpty()
                    df.isNotEmpty() && asciiDosageRegex.matches(df)
                }
                if (englishDosageCount > 0) {
                    failures += "clinical_formulation.dosage_form has $englishDosageCount unlocalized pure-ASCII English rows"
                }
            }
        }

        assertTrue(
            "core-pharma-v2.db bilingual gate failures:\n${failures.joinToString("\n")}",
            failures.isEmpty()
        )
    }

    // =========================================================================
    // G2: Bilingual PK & DDI Parser Equivalence
    // =========================================================================

    @Test
    fun g2_bilingualPkAndDdiParsers_areIdenticalAcrossZhAndEnViews() {
        val assetsDir = File(resolveAppMainDir(), "assets")
        val parser = SubstanceParser()
        val zhFile = parser.parseSubstanceFile(File(assetsDir, "Substances.json").readText(Charsets.UTF_8))
        val enOrig = parser.parseSubstanceFile(File(assetsDir, "Substances.original.json").readText(Charsets.UTF_8))
        val enFile = SubstanceRepository.mergeEnglishOverlay(baseFile = zhFile, englishOriginal = enOrig)

        val pkPairs = zhFile.substances.zip(enFile.substances).filter { (zh, _) -> zh.pharmacokinetics != null }
        assertTrue("Expected >= 243 PK substances, got ${pkPairs.size}", pkPairs.size >= 243)

        val diffs = mutableListOf<String>()
        val originalLocale = Locale.getDefault()
        try {
            for ((zhSub, enSub) in pkPairs) {
                Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
                val zhCyp = EnzymaticDdiModifier.extractStructuredCypProfile(zhSub)
                Locale.setDefault(Locale.US)
                val enCyp = EnzymaticDdiModifier.extractStructuredCypProfile(enSub)

                if (zhCyp.substrates.toSet() != enCyp.substrates.toSet() ||
                    zhCyp.strongInhibitors.toSet() != enCyp.strongInhibitors.toSet() ||
                    zhCyp.moderateInhibitors.toSet() != enCyp.moderateInhibitors.toSet() ||
                    zhCyp.strongInducers.toSet() != enCyp.strongInducers.toSet() ||
                    zhCyp.moderateInducers.toSet() != enCyp.moderateInducers.toSet()
                ) {
                    diffs += "${zhSub.name}: CYP mismatch zh=$zhCyp vs en=$enCyp"
                }

                val route = zhSub.roas.firstOrNull()?.route ?: AdministrationRoute.ORAL
                Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
                val zhBundle = LegacySubstancePkAdapter.adapt(zhSub, route)
                Locale.setDefault(Locale.US)
                val enBundle = LegacySubstancePkAdapter.adapt(enSub, route)
                if (zhBundle.formulation.pkRole != enBundle.formulation.pkRole ||
                    zhBundle.activeMetabolites.map { it.pharmacologicalRole } != enBundle.activeMetabolites.map { it.pharmacologicalRole }
                ) {
                    diffs += "${zhSub.name}: PK role mismatch"
                }
            }
        } finally {
            Locale.setDefault(originalLocale)
        }
        assertTrue("Bilingual PK/DDI mismatches:\n${diffs.take(20).joinToString("\n")}", diffs.isEmpty())
    }

    // =========================================================================
    // G3: All strings*.xml 3-Locale Parity, Byte-Equal zh/zh-rCN, Format Parity, LF Only
    // =========================================================================

    @Test
    fun g3_allStringResources_haveThreeWayParityByteEqualZhFormatParityAndLfOnly() {
        val resDir = File(resolveAppMainDir(), "res")
        val baseDir = File(resDir, "values")
        val zhDir = File(resDir, "values-zh")
        val zhCnDir = File(resDir, "values-zh-rCN")

        val baseFiles = baseDir.listFiles { f -> f.isFile && f.name.startsWith("strings") && f.name.endsWith(".xml") }
            ?.map { it.name }?.sorted().orEmpty()
        val zhFiles = zhDir.listFiles { f -> f.isFile && f.name.startsWith("strings") && f.name.endsWith(".xml") }
            ?.map { it.name }?.sorted().orEmpty()
        val zhCnFiles = zhCnDir.listFiles { f -> f.isFile && f.name.startsWith("strings") && f.name.endsWith(".xml") }
            ?.map { it.name }?.sorted().orEmpty()

        assertTrue("Expected at least 10 strings*.xml files", baseFiles.size >= 10)
        assertEquals("values and values-zh strings*.xml file list mismatch", baseFiles, zhFiles)
        assertEquals("values and values-zh-rCN strings*.xml file list mismatch", baseFiles, zhCnFiles)

        val xmlFactory = DocumentBuilderFactory.newInstance()
        val issues = mutableListOf<String>()

        for (fileName in baseFiles) {
            val baseFile = File(baseDir, fileName)
            val zhFile = File(zhDir, fileName)
            val zhCnFile = File(zhCnDir, fileName)

            val baseBytes = baseFile.readBytes()
            val zhBytes = zhFile.readBytes()
            val zhCnBytes = zhCnFile.readBytes()

            if (containsCrLf(baseBytes)) issues += "CRLF found in values/$fileName"
            if (containsCrLf(zhBytes)) issues += "CRLF found in values-zh/$fileName"
            if (containsCrLf(zhCnBytes)) issues += "CRLF found in values-zh-rCN/$fileName"
            assertArrayEquals("values-zh/$fileName and values-zh-rCN/$fileName must be byte-for-byte identical", zhBytes, zhCnBytes)

            val baseEntries = parseTranslatableResources(xmlFactory, baseFile)
            val zhEntries = parseTranslatableResources(xmlFactory, zhFile)

            val missingInZh = baseEntries.keys - zhEntries.keys
            val extraInZh = zhEntries.keys - baseEntries.keys
            if (missingInZh.isNotEmpty()) issues += "$fileName missing in values-zh: $missingInZh"
            if (extraInZh.isNotEmpty()) issues += "$fileName extra in values-zh: $extraInZh"

            for ((key, baseRes) in baseEntries) {
                val zhRes = zhEntries[key] ?: continue
                if (baseRes.tag != "string" || !baseRes.formatted || !zhRes.formatted) continue
                val baseSpecs = extractFormatSpecifiers(baseRes.text)
                val zhSpecs = extractFormatSpecifiers(zhRes.text)
                if (baseSpecs != zhSpecs) {
                    issues += "$fileName/$key format specifier mismatch: values=$baseSpecs vs values-zh=$zhSpecs"
                }
            }
        }

        assertTrue("String resource gate failures:\n${issues.take(30).joinToString("\n")}", issues.isEmpty())
    }

    private data class ParsedResEntry(val tag: String, val formatted: Boolean, val text: String)

    private fun parseTranslatableResources(factory: DocumentBuilderFactory, file: File): Map<String, ParsedResEntry> {
        val doc = factory.newDocumentBuilder().parse(file)
        val result = LinkedHashMap<String, ParsedResEntry>()
        val children = doc.documentElement.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            val tag = node.tagName
            if (tag != "string" && tag != "plurals" && tag != "string-array") continue
            if (node.getAttribute("translatable") == "false") continue
            val name = node.getAttribute("name")
            if (name.isBlank()) continue
            val formatted = node.getAttribute("formatted") != "false"
            result[name] = ParsedResEntry(tag = tag, formatted = formatted, text = node.textContent.orEmpty())
        }
        return result
    }

    private fun extractFormatSpecifiers(text: String): List<String> {
        val unescaped = text.replace("%%", "")
        return formatSpecRegex.findAll(unescaped).map { it.value }.sorted().toList()
    }

    private fun containsCrLf(bytes: ByteArray): Boolean {
        for (i in 0 until bytes.size - 1) {
            if (bytes[i] == '\r'.code.toByte() && bytes[i + 1] == '\n'.code.toByte()) return true
        }
        return false
    }

    // =========================================================================
    // G4: Kotlin Main Source CJK Literal Gate (Strict 15-File Whitelist)
    // =========================================================================

    @Test
    fun g4_kotlinMainSources_haveZeroHardcodedCjkOutsideWhitelist() {
        val javaRoot = File(resolveAppMainDir(), "java")
        assertTrue("Missing app/src/main/java", javaRoot.isDirectory)

        val violations = mutableListOf<String>()
        javaRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val relPath = file.relativeTo(javaRoot).path.replace('\\', '/')
                if (relPath in allowedCjkMainFiles) return@forEach

                val stripped = stripKotlinCommentsPreservingLines(file.readText(Charsets.UTF_8))
                val hitLines = mutableListOf<Int>()
                stripped.lineSequence().forEachIndexed { idx, line ->
                    if (cjkRegex.containsMatchIn(line)) {
                        hitLines += (idx + 1)
                    }
                }
                if (hitLines.isNotEmpty()) {
                    violations += "$relPath (lines ${hitLines.take(10).joinToString(", ")})"
                }
            }

        assertTrue(
            "Found unauthorized hardcoded CJK literals outside the 15-file whitelist (${violations.size} files):\n" +
                violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    private fun stripKotlinCommentsPreservingLines(src: String): String {
        val out = StringBuilder(src.length)
        val n = src.length
        var i = 0
        var blockDepth = 0
        var inLineComment = false
        var inString = false
        var inRawString = false
        var inChar = false

        while (i < n) {
            val ch = src[i]
            val next = if (i + 1 < n) src[i + 1] else '\u0000'
            when {
                inLineComment -> {
                    if (ch == '\n') {
                        inLineComment = false
                        out.append('\n')
                    }
                    i++
                }
                blockDepth > 0 -> {
                    if (ch == '/' && next == '*') {
                        blockDepth++
                        i += 2
                    } else if (ch == '*' && next == '/') {
                        blockDepth--
                        i += 2
                    } else {
                        if (ch == '\n') out.append('\n')
                        i++
                    }
                }
                inRawString -> {
                    if (ch == '"' && i + 2 < n && src[i + 1] == '"' && src[i + 2] == '"') {
                        out.append("\"\"\"")
                        i += 3
                        inRawString = false
                    } else {
                        out.append(ch)
                        i++
                    }
                }
                inString -> {
                    out.append(ch)
                    if (ch == '\\' && i + 1 < n) {
                        out.append(src[i + 1])
                        i += 2
                    } else {
                        if (ch == '"') inString = false
                        i++
                    }
                }
                inChar -> {
                    out.append(ch)
                    if (ch == '\\' && i + 1 < n) {
                        out.append(src[i + 1])
                        i += 2
                    } else {
                        if (ch == '\'') inChar = false
                        i++
                    }
                }
                ch == '/' && next == '/' -> {
                    inLineComment = true
                    i += 2
                }
                ch == '/' && next == '*' -> {
                    blockDepth = 1
                    i += 2
                }
                ch == '"' && i + 2 < n && src[i + 1] == '"' && src[i + 2] == '"' -> {
                    out.append("\"\"\"")
                    i += 3
                    inRawString = true
                }
                ch == '"' -> {
                    inString = true
                    out.append(ch)
                    i++
                }
                ch == '\'' -> {
                    inChar = true
                    out.append(ch)
                    i++
                }
                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        return out.toString()
    }

    // =========================================================================
    // Minimal Pure-Kotlin Read-Only SQLite 3 Table Scanner (No External Deps)
    // =========================================================================

    private data class TableBilingualSpec(
        val table: String,
        val minRows: Int,
        val pairs: List<Pair<String, String>>
    )

    private data class SqliteTableData(
        val columns: List<String>,
        val rows: List<List<String?>>
    )

    private class MinimalReadOnlySqliteReader(private val data: ByteArray) {
        val pageSize: Int
        val usableSize: Int
        val userVersion: Int

        init {
            require(data.size >= 100 && String(data, 0, 16, Charsets.US_ASCII) == "SQLite format 3\u0000") {
                "Invalid SQLite format 3 header"
            }
            val rawPageSize = readUInt16(16)
            pageSize = if (rawPageSize == 1) 65536 else rawPageSize
            val reserved = data[20].toInt() and 0xFF
            usableSize = pageSize - reserved
            userVersion = readInt32(60)
        }

        fun readTable(tableName: String): SqliteTableData {
            val masterRows = readBTreeRows(rootPage = 1)
            val match = masterRows.firstOrNull { row ->
                row.getOrNull(0) == "table" && row.getOrNull(1) == tableName
            } ?: error("Table '$tableName' not found in sqlite_master")
            val rootPage = match.getOrNull(3)?.toIntOrNull()
                ?: error("Invalid rootpage for table '$tableName'")
            val createSql = match.getOrNull(4)
                ?: error("Missing CREATE TABLE SQL for '$tableName'")
            val columns = parseCreateTableColumns(createSql)
            val rows = readBTreeRows(rootPage)
            return SqliteTableData(columns = columns, rows = rows)
        }

        private fun readBTreeRows(rootPage: Int): List<List<String?>> {
            val rows = ArrayList<List<String?>>()
            visitPage(rootPage, rows)
            return rows
        }

        private fun visitPage(pageNum: Int, out: MutableList<List<String?>>) {
            val pageStart = (pageNum - 1) * pageSize
            val headerStart = pageStart + if (pageNum == 1) 100 else 0
            val pageType = data[headerStart].toInt() and 0xFF
            val cellCount = readUInt16(headerStart + 3)

            when (pageType) {
                0x05 -> { // Interior table B-tree page
                    val rightChild = readInt32(headerStart + 8)
                    val ptrBase = headerStart + 12
                    for (i in 0 until cellCount) {
                        val cellOffset = pageStart + readUInt16(ptrBase + i * 2)
                        val leftChild = readInt32(cellOffset)
                        visitPage(leftChild, out)
                    }
                    visitPage(rightChild, out)
                }
                0x0D -> { // Leaf table B-tree page
                    val ptrBase = headerStart + 8
                    for (i in 0 until cellCount) {
                        val cellOffset = pageStart + readUInt16(ptrBase + i * 2)
                        out += parseLeafCell(cellOffset)
                    }
                }
                else -> error("Unsupported SQLite B-tree page type 0x${pageType.toString(16)} on page $pageNum")
            }
        }

        private fun parseLeafCell(offset: Int): List<String?> {
            var pos = offset
            val (payloadSizeLong, pLen) = readVarint(pos)
            pos += pLen
            val payloadSize = payloadSizeLong.toInt()
            val (_, rLen) = readVarint(pos)
            pos += rLen

            val maxLocal = usableSize - 35
            val payload = if (payloadSize <= maxLocal) {
                data.copyOfRange(pos, pos + payloadSize)
            } else {
                val minLocal = ((usableSize - 12) * 32) / 255 - 23
                val k = minLocal + ((payloadSize - minLocal) % (usableSize - 4))
                val inlineLen = if (k <= maxLocal) k else minLocal
                val baos = ByteArrayOutputStream(payloadSize)
                baos.write(data, pos, inlineLen)
                var remaining = payloadSize - inlineLen
                var overflowPage = readInt32(pos + inlineLen)
                while (remaining > 0 && overflowPage != 0) {
                    val ovStart = (overflowPage - 1) * pageSize
                    overflowPage = readInt32(ovStart)
                    val chunk = minOf(remaining, usableSize - 4)
                    baos.write(data, ovStart + 4, chunk)
                    remaining -= chunk
                }
                baos.toByteArray()
            }
            return parseRecord(payload)
        }

        private fun parseRecord(payload: ByteArray): List<String?> {
            val (hdrSizeLong, hdrLen) = readVarintFrom(payload, 0)
            val hdrSize = hdrSizeLong.toInt()
            var hPos = hdrLen
            val serialTypes = ArrayList<Long>()
            while (hPos < hdrSize) {
                val (st, len) = readVarintFrom(payload, hPos)
                serialTypes += st
                hPos += len
            }

            var vPos = hdrSize
            val values = ArrayList<String?>(serialTypes.size)
            for (st in serialTypes) {
                when {
                    st == 0L -> values += null
                    st == 1L -> {
                        values += payload[vPos].toInt().toString()
                        vPos += 1
                    }
                    st == 2L -> {
                        values += readSignedInt(payload, vPos, 2).toString()
                        vPos += 2
                    }
                    st == 3L -> {
                        values += readSignedInt(payload, vPos, 3).toString()
                        vPos += 3
                    }
                    st == 4L -> {
                        values += readSignedInt(payload, vPos, 4).toString()
                        vPos += 4
                    }
                    st == 5L -> {
                        values += readSignedInt(payload, vPos, 6).toString()
                        vPos += 6
                    }
                    st == 6L -> {
                        values += readSignedInt(payload, vPos, 8).toString()
                        vPos += 8
                    }
                    st == 7L -> {
                        val bits = readSignedInt(payload, vPos, 8)
                        values += java.lang.Double.longBitsToDouble(bits).toString()
                        vPos += 8
                    }
                    st == 8L -> values += "0"
                    st == 9L -> values += "1"
                    st >= 12L && st % 2L == 0L -> {
                        val len = ((st - 12L) / 2L).toInt()
                        values += "<blob:$len>"
                        vPos += len
                    }
                    st >= 13L && st % 2L == 1L -> {
                        val len = ((st - 13L) / 2L).toInt()
                        values += String(payload, vPos, len, Charsets.UTF_8)
                        vPos += len
                    }
                    else -> error("Unknown SQLite serial type $st")
                }
            }
            return values
        }

        private fun readUInt16(offset: Int): Int =
            ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

        private fun readInt32(offset: Int): Int =
            ((data[offset].toInt() and 0xFF) shl 24) or
                ((data[offset + 1].toInt() and 0xFF) shl 16) or
                ((data[offset + 2].toInt() and 0xFF) shl 8) or
                (data[offset + 3].toInt() and 0xFF)

        private fun readSignedInt(buf: ByteArray, offset: Int, byteCount: Int): Long {
            var value = buf[offset].toLong() // sign-extended first byte
            for (i in 1 until byteCount) {
                value = (value shl 8) or (buf[offset + i].toLong() and 0xFFL)
            }
            return value
        }

        private fun readVarint(offset: Int): Pair<Long, Int> = readVarintFrom(data, offset)

        private fun readVarintFrom(buf: ByteArray, offset: Int): Pair<Long, Int> {
            var value = 0L
            for (i in 0 until 8) {
                val b = buf[offset + i].toInt() and 0xFF
                value = (value shl 7) or (b and 0x7F).toLong()
                if ((b and 0x80) == 0) return value to (i + 1)
            }
            val b8 = buf[offset + 8].toInt() and 0xFF
            value = (value shl 8) or b8.toLong()
            return value to 9
        }

        private fun parseCreateTableColumns(sql: String): List<String> {
            val openIdx = sql.indexOf('(')
            val closeIdx = sql.lastIndexOf(')')
            require(openIdx >= 0 && closeIdx > openIdx) { "Invalid CREATE TABLE SQL: $sql" }
            val body = sql.substring(openIdx + 1, closeIdx)
            val defs = mutableListOf<String>()
            val current = StringBuilder()
            var depth = 0
            var inSingleQuote = false
            for (ch in body) {
                when {
                    ch == '\'' -> {
                        inSingleQuote = !inSingleQuote
                        current.append(ch)
                    }
                    inSingleQuote -> current.append(ch)
                    ch == '(' -> {
                        depth++
                        current.append(ch)
                    }
                    ch == ')' -> {
                        depth--
                        current.append(ch)
                    }
                    ch == ',' && depth == 0 -> {
                        defs += current.toString().trim()
                        current.clear()
                    }
                    else -> current.append(ch)
                }
            }
            if (current.isNotBlank()) defs += current.toString().trim()

            val tableConstraints = setOf("PRIMARY", "UNIQUE", "FOREIGN", "CHECK", "CONSTRAINT")
            return defs.mapNotNull { def ->
                val token = def.split(Regex("\\s+")).firstOrNull().orEmpty()
                val cleaned = token.trim('"', '`', '[', ']')
                if (cleaned.isEmpty() || cleaned.uppercase(Locale.ROOT) in tableConstraints) null else cleaned
            }
        }
    }
}
