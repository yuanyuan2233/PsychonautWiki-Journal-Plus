package com.isaakhanimann.journal.data.catalog.sqlite

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalCatalogAliasDto
import com.isaakhanimann.journal.data.catalog.ClinicalCatalogSnapshot
import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDetailDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.FoodEffect
import com.isaakhanimann.journal.data.catalog.FormulationComponentDto
import com.isaakhanimann.journal.data.catalog.InteractionMechanismType
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.catalog.InteractionTargetType
import com.isaakhanimann.journal.data.catalog.ManufacturedProductVariantDto
import com.isaakhanimann.journal.data.catalog.MetaboliteRole
import com.isaakhanimann.journal.data.catalog.PackageCodeMappingDto
import com.isaakhanimann.journal.data.catalog.PackageCodeType
import com.isaakhanimann.journal.data.catalog.ProductOriginType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.ocr.DrugBoxTextParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 临床药理只读分片库原生 SQLite 读取器（严格使用 SQLiteDatabase.OPEN_READONLY，不经 Room）。
 *
 * 特性：
 * - 通过 [ReadOnlySqlitePool] 读写锁保护并发查询与安全关闭，杜绝 Use-After-Close 竞态；
 * - 支持多只读分片库按优先级叠读（如：`overlay 增量层 → 可选专题扩展包 → core 基线库`），
 *   高优先级覆盖低优先级并尊重 `deprecated_at` 墓碑屏蔽；
 * - L3（`manufactured_product_variant` / `package_code_mapping`）为可选兼容表，缺表时优雅跳过不报错；
 * - 所有 `LIKE` 查询均转义通配符 + `ESCAPE '\'`，动态 `IN (...)` 自动分批防止超 999 参数上限；
 * - 所有查询显式枚举列名（严禁 `SELECT *`），遇到脏枚举或 `SQLiteException` 经回调告警而非静默吞异常。
 */
fun interface LayeredDbFilesProvider {
    fun resolve(): List<File>
}

class SqliteClinicalDrugCatalogReader private constructor(
    private val dbFilesProvider: LayeredDbFilesProvider,
    private val onDiagnosticWarning: (String) -> Unit
) : ClinicalDrugCatalogReader, Closeable {

    constructor(
        dbFileProvider: () -> File?,
        onDiagnosticWarning: (String) -> Unit = {}
    ) : this(
        dbFilesProvider = LayeredDbFilesProvider { listOfNotNull(dbFileProvider()) },
        onDiagnosticWarning = onDiagnosticWarning
    )

    private data class CachedTableColumns(
        val lastModifiedMillis: Long,
        val length: Long,
        val columns: Set<String>
    )

    private val pool = ReadOnlySqlitePool(onDiagnosticWarning)
    private val activeFilesLock = Any()
    private val tableColumnsCache = ConcurrentHashMap<String, CachedTableColumns>()

    private fun resolveActiveFiles(): List<File> {
        val (valid, handlesToClose) = synchronized(activeFilesLock) {
            val resolved = dbFilesProvider.resolve()
                .filter { it.isFile && it.length() > 0L }
                .distinctBy { it.absolutePath }
            val activePaths = resolved.mapTo(HashSet(resolved.size)) { it.absolutePath }
            val (_, evictedHandles) = pool.retainActiveFilesDeferredClose(resolved)
            pruneTableColumnsCache(activePaths)
            resolved to evictedHandles
        }
        handlesToClose.forEach { it.close() }
        return valid
    }

    internal fun pruneTableColumnsCache(activePaths: Set<String>) {
        for (key in tableColumnsCache.keys) {
            val path = key.substringBeforeLast('|')
            if (path !in activePaths) {
                tableColumnsCache.remove(key)
            }
        }
    }

    internal fun getOrComputeTableColumns(
        path: String,
        lastModifiedMillis: Long,
        length: Long,
        table: String,
        loader: () -> Set<String>
    ): Set<String> {
        val cacheKey = "$path|$table"
        val existing = tableColumnsCache[cacheKey]
        if (existing != null && existing.lastModifiedMillis == lastModifiedMillis && existing.length == length) {
            return existing.columns
        }
        val loaded = loader()
        val updated = CachedTableColumns(lastModifiedMillis, length, loaded)
        tableColumnsCache.compute(cacheKey) { _, current ->
            if (current != null && current.lastModifiedMillis == lastModifiedMillis && current.length == length) {
                current
            } else {
                updated
            }
        }
        return loaded
    }

    internal fun tableColumnsCacheSize(): Int = tableColumnsCache.size

    override fun close() {
        tableColumnsCache.clear()
        pool.close()
    }

    override suspend fun isReady(): Boolean = withContext(Dispatchers.IO) {
        val files = resolveActiveFiles()
        files.any { file ->
            pool.withDatabase(file) { db -> db.isOpen } == true
        }
    }

    override suspend fun loadCatalogSnapshot(): ClinicalCatalogSnapshot = withContext(Dispatchers.IO) {
        val files = resolveActiveFiles()
        if (files.isEmpty()) return@withContext ClinicalCatalogSnapshot.EMPTY

        val moietiesById = LinkedHashMap<String, ActiveMoietyDto>()
        val tombstonedMoietyIds = HashSet<String>()

        val metabolitesById = LinkedHashMap<String, ActiveMetaboliteDto>()

        val formulationsById = LinkedHashMap<String, ClinicalFormulationDto>()
        val tombstonedFormulationIds = HashSet<String>()

        val componentsByFormulationId = LinkedHashMap<String, MutableList<FormulationComponentDto>>()
        val rulesById = LinkedHashMap<String, DrugInteractionRuleDto>()
        val aliasesDedup = LinkedHashMap<Triple<String, String, String>, ClinicalCatalogAliasDto>()
        val brandsByFormulationId = LinkedHashMap<String, LinkedHashSet<String>>()
        val tombstonedVariantIds = HashSet<String>()
        val seenVariantIds = HashSet<String>()

        for (file in files) {
            pool.withDatabase(file) { db ->
                if (SqliteReadOnlyUtils.hasTable(db, "active_moiety")) {
                    val cols = buildMoietySelectColumns(getTableColumns(db, "active_moiety"))
                    db.rawQuery("SELECT $cols FROM active_moiety ORDER BY moiety_id ASC", null).use { c ->
                        while (c.moveToNext()) {
                            val item = readMoietyRow(c)
                            if (item.deprecatedAt != null) {
                                if (item.moietyId !in moietiesById) tombstonedMoietyIds += item.moietyId
                            } else if (item.moietyId !in tombstonedMoietyIds) {
                                moietiesById.putIfAbsent(item.moietyId, item)
                            }
                        }
                    }
                }

                if (SqliteReadOnlyUtils.hasTable(db, "active_metabolite")) {
                    db.rawQuery(
                        "SELECT metabolite_id, parent_moiety_id, name_zh, name_en, pathway_enzyme, " +
                            "formation_fraction, half_life_hours, tmax_hours, exposure_ratio, " +
                            "potency_weight, pharmacological_role " +
                            "FROM active_metabolite ORDER BY metabolite_id ASC",
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val met = ActiveMetaboliteDto(
                                metaboliteId = c.getString(0),
                                parentMoietyId = c.getString(1),
                                nameZh = c.getString(2),
                                nameEn = c.getStringOrNull(3),
                                pathwayEnzyme = c.getStringOrNull(4),
                                formationFraction = c.getDouble(5),
                                halfLifeHours = c.getDouble(6),
                                tmaxHours = c.getDoubleOrNull(7),
                                exposureRatio = c.getDouble(8),
                                potencyWeight = c.getDoubleOrNull(9),
                                pharmacologicalRole = parseEnum(c.getString(10), MetaboliteRole.ACTIVE_METABOLITE)
                            )
                            if (met.parentMoietyId !in tombstonedMoietyIds) {
                                metabolitesById.putIfAbsent(met.metaboliteId, met)
                            }
                        }
                    }
                }

                if (SqliteReadOnlyUtils.hasTable(db, "clinical_formulation")) {
                    val cols = buildFormulationSelectColumns(getTableColumns(db, "clinical_formulation"))
                    for (item in queryFormulations(db, "SELECT $cols FROM clinical_formulation ORDER BY formulation_id ASC", emptyArray())) {
                        if (item.deprecatedAt != null) {
                            if (item.formulationId !in formulationsById) tombstonedFormulationIds += item.formulationId
                        } else if (item.formulationId !in tombstonedFormulationIds) {
                            formulationsById.putIfAbsent(item.formulationId, item)
                        }
                    }
                }

                if (SqliteReadOnlyUtils.hasTable(db, "formulation_component")) {
                    val layerComponents = LinkedHashMap<String, MutableList<FormulationComponentDto>>()
                    db.rawQuery(
                        "SELECT formulation_id, moiety_id, strength_value, strength_unit, strength_mg_equivalent, sort_order " +
                            "FROM formulation_component ORDER BY formulation_id ASC, sort_order ASC",
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val fid = c.getString(0)
                            val mid = c.getString(1)
                            if (fid in tombstonedFormulationIds || mid in tombstonedMoietyIds) continue
                            layerComponents.getOrPut(fid) { ArrayList() }.add(
                                FormulationComponentDto(
                                    formulationId = fid,
                                    moietyId = mid,
                                    strengthValue = c.getDoubleOrNull(2),
                                    strengthUnit = c.getStringOrNull(3),
                                    strengthMgEquivalent = c.getDoubleOrNull(4),
                                    sortOrder = c.getInt(5)
                                )
                            )
                        }
                    }
                    for ((fid, list) in layerComponents) {
                        componentsByFormulationId.putIfAbsent(fid, list)
                    }
                }

                if (SqliteReadOnlyUtils.hasTable(db, "drug_interaction_rule")) {
                    val ruleCols = buildInteractionRuleSelectColumns(getTableColumns(db, "drug_interaction_rule"))
                    db.rawQuery("SELECT $ruleCols FROM drug_interaction_rule ORDER BY rule_id ASC", null).use { c ->
                        while (c.moveToNext()) {
                            val ruleId = c.getString(0)
                            if (ruleId in rulesById) continue
                            rulesById[ruleId] = DrugInteractionRuleDto(
                                ruleId = ruleId,
                                subjectType = parseEnum(c.getString(1), InteractionTargetType.MOIETY),
                                subjectId = c.getString(2),
                                objectType = parseEnum(c.getString(3), InteractionTargetType.MOIETY),
                                objectId = c.getString(4),
                                mechanismType = parseEnum(c.getString(5), InteractionMechanismType.OTHER),
                                enzymeCode = c.getStringOrNull(6),
                                halfLifeMultiplier = c.getDoubleOrNull(7),
                                activeMetaboliteMultiplier = c.getDoubleOrNull(8),
                                isProdrugBlocked = c.getInt(9) == 1,
                                severityLevel = parseEnum(c.getString(10), InteractionSeverityLevel.INFO),
                                summaryZh = c.getString(11),
                                detailZh = c.getStringOrNull(12),
                                summaryEn = c.getStringOrNull(13),
                                detailEn = c.getStringOrNull(14),
                                sourceRef = c.getStringOrNull(15),
                                subjectRoute = c.getStringOrNull(16)
                            )
                        }
                    }
                }

                if (SqliteReadOnlyUtils.hasTable(db, "legacy_name_alias")) {
                    db.rawQuery(
                        "SELECT target_type, target_id, display_alias, locale FROM legacy_name_alias",
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val targetType = c.getString(0)
                            val targetId = c.getString(1)
                            val displayAlias = c.getString(2)?.trim().orEmpty()
                            val locale = c.getStringOrNull(3) ?: "zh"
                            if (displayAlias.isEmpty()) continue
                            if (targetType == "MOIETY" && targetId in tombstonedMoietyIds) continue
                            if (targetType == "FORMULATION" && targetId in tombstonedFormulationIds) continue
                            val key = Triple(targetType, targetId, displayAlias.lowercase(Locale.ROOT))
                            aliasesDedup.putIfAbsent(
                                key,
                                ClinicalCatalogAliasDto(
                                    targetType = targetType,
                                    targetId = targetId,
                                    displayAlias = displayAlias,
                                    locale = locale
                                )
                            )
                        }
                    }
                }

                if (SqliteReadOnlyUtils.hasTable(db, "manufactured_product_variant")) {
                    val cols = getTableColumns(db, "manufactured_product_variant")
                    val brandEnExpr = optionalColExpr(cols, "brand_name_en")
                    db.rawQuery(
                        "SELECT variant_id, formulation_id, brand_name_zh, $brandEnExpr, deprecated_at " +
                            "FROM manufactured_product_variant",
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val vid = c.getString(0)
                            val fid = c.getString(1)
                            val dep = c.getLongOrNull(4)
                            if (dep != null) {
                                if (vid !in seenVariantIds) tombstonedVariantIds += vid
                                continue
                            }
                            if (vid in tombstonedVariantIds || !seenVariantIds.add(vid)) continue
                            if (fid in tombstonedFormulationIds) continue
                            val set = brandsByFormulationId.getOrPut(fid) { LinkedHashSet() }
                            c.getStringOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }?.let { set.add(it) }
                            c.getStringOrNull(3)?.trim()?.takeIf { it.isNotEmpty() }?.let { set.add(it) }
                        }
                    }
                }
            }
        }

        val activeFormulationIds = formulationsById.keys
        val activeMoietyIds = moietiesById.keys
        ClinicalCatalogSnapshot(
            moieties = moietiesById.values.toList(),
            metabolites = metabolitesById.values.filter { it.parentMoietyId in activeMoietyIds },
            formulations = formulationsById.values.toList(),
            components = componentsByFormulationId
                .filterKeys { it in activeFormulationIds }
                .values
                .flatten()
                .filter { it.moietyId in activeMoietyIds },
            interactionRules = rulesById.values.toList(),
            aliases = aliasesDedup.values.toList(),
            brandNamesByFormulationId = brandsByFormulationId
                .filterKeys { it in activeFormulationIds }
                .mapValues { (_, set) -> set.toList() }
        )
    }

    private fun readMoietyRow(c: Cursor): ActiveMoietyDto = ActiveMoietyDto(
        moietyId = c.getString(0),
        canonicalNameZh = c.getString(1),
        canonicalNameEn = c.getStringOrNull(2),
        innName = c.getStringOrNull(3),
        atcCode = c.getStringOrNull(4),
        pharmaClassCodesJson = c.getString(5),
        receptorProfileJson = c.getString(6),
        cyp450ProfileJson = c.getString(7),
        referenceHalfLifeHours = c.getDoubleOrNull(8),
        defaultWashoutHours = c.getDoubleOrNull(9),
        pregnancyLactationWarningZh = c.getStringOrNull(10),
        hepaticRenalWarningZh = c.getStringOrNull(11),
        contraindicationSummaryZh = c.getStringOrNull(12),
        deprecatedAt = c.getLongOrNull(13),
        replacedById = c.getStringOrNull(14),
        pregnancyLactationWarningEn = c.getStringOrNull(15),
        hepaticRenalWarningEn = c.getStringOrNull(16),
        contraindicationSummaryEn = c.getStringOrNull(17)
    )

    override suspend fun searchFormulations(query: String, limit: Int): List<ClinicalFormulationDto> =
        withContext(Dispatchers.IO) {
            val files = resolveActiveFiles()
            if (files.isEmpty()) return@withContext emptyList()
            val trimmed = query.trim()
            val safeLimit = limit.coerceIn(1, 100)
            val perDbLimit = if (files.size > 1) (safeLimit * 4).coerceIn(safeLimit, 500) else safeLimit

            val mergedById = LinkedHashMap<String, ClinicalFormulationDto>()
            val tombstonedIds = HashSet<String>()

            for (file in files) {
                pool.withDatabase(file) { db ->
                    if (!SqliteReadOnlyUtils.hasTable(db, "clinical_formulation")) return@withDatabase
                    // 记录当前层中已软删（deprecated_at IS NOT NULL）的墓碑，用于屏蔽低优先级基线层
                    db.rawQuery(
                        "SELECT formulation_id FROM clinical_formulation WHERE deprecated_at IS NOT NULL",
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val id = c.getString(0)
                            if (id !in mergedById) {
                                tombstonedIds += id
                            }
                        }
                    }

                    val hits = if (trimmed.isEmpty()) {
                        val cols = buildFormulationSelectColumns(getTableColumns(db, "clinical_formulation"))
                        queryFormulations(
                            db,
                            "SELECT $cols FROM clinical_formulation WHERE deprecated_at IS NULL " +
                                "ORDER BY generic_name_zh ASC LIMIT ?",
                            arrayOf(perDbLimit.toString())
                        )
                    } else {
                        searchFormulationsInSingleDb(db, trimmed, perDbLimit)
                    }
                    for (item in hits) {
                        if (item.formulationId !in tombstonedIds && item.formulationId !in mergedById) {
                            mergedById[item.formulationId] = item
                        }
                    }
                }
            }

            mergedById.values
                .sortedBy { it.genericNameZh }
                .take(safeLimit)
        }

    private fun searchFormulationsInSingleDb(
        db: SQLiteDatabase,
        trimmed: String,
        safeLimit: Int
    ): List<ClinicalFormulationDto> {
        val escaped = SqliteReadOnlyUtils.escapeLikePattern(trimmed)
        val like = "%$escaped%"
        val normAlias = normalizeAlias(trimmed)
        val escapedAlias = SqliteReadOnlyUtils.escapeLikePattern(normAlias)
        val hasComponent = SqliteReadOnlyUtils.hasTable(db, "formulation_component") &&
            SqliteReadOnlyUtils.hasTable(db, "active_moiety")
        val hasVariant = SqliteReadOnlyUtils.hasTable(db, "manufactured_product_variant")
        val hasAlias = SqliteReadOnlyUtils.hasTable(db, "legacy_name_alias")

        val joins = StringBuilder()
        val predicates = ArrayList<String>()
        val args = ArrayList<String>()

        predicates += "f.generic_name_zh LIKE ? ESCAPE '\\'"
        args += like
        predicates += "f.generic_name_en LIKE ? ESCAPE '\\'"
        args += like

        if (hasComponent) {
            joins.append("\nLEFT JOIN formulation_component fc ON fc.formulation_id = f.formulation_id")
            joins.append("\nLEFT JOIN active_moiety m ON m.moiety_id = fc.moiety_id AND m.deprecated_at IS NULL")
            predicates += "m.canonical_name_zh LIKE ? ESCAPE '\\'"
            args += like
            predicates += "m.canonical_name_en LIKE ? ESCAPE '\\'"
            args += like
        }
        if (hasVariant) {
            joins.append("\nLEFT JOIN manufactured_product_variant v ON v.formulation_id = f.formulation_id AND v.deprecated_at IS NULL")
            predicates += "v.brand_name_zh LIKE ? ESCAPE '\\'"
            args += like
            if ("brand_name_en" in getTableColumns(db, "manufactured_product_variant")) {
                predicates += "v.brand_name_en LIKE ? ESCAPE '\\'"
                args += like
            }
            predicates += "v.approval_number LIKE ? ESCAPE '\\'"
            args += like
        }
        if (hasAlias && normAlias.isNotEmpty()) {
            val aliasConds = ArrayList<String>()
            aliasConds += "(a.target_type = 'FORMULATION' AND a.target_id = f.formulation_id)"
            if (hasComponent) {
                aliasConds += "(a.target_type = 'MOIETY' AND a.target_id = fc.moiety_id)"
            }
            if (hasVariant) {
                aliasConds += "(a.target_type = 'VARIANT' AND a.target_id = v.variant_id)"
            }
            joins.append("\nLEFT JOIN legacy_name_alias a ON (${aliasConds.joinToString(" OR ")})")
            predicates += "a.alias_normalized LIKE ? ESCAPE '\\'"
            args += "%$escapedAlias%"
        }

        args += safeLimit.toString()
        val formColsAliased = buildFormulationSelectColumns(getTableColumns(db, "clinical_formulation"), "f.")
        val sql = """
            SELECT DISTINCT $formColsAliased
            FROM clinical_formulation f$joins
            WHERE f.deprecated_at IS NULL AND (${predicates.joinToString(" OR ")})
            ORDER BY f.generic_name_zh ASC
            LIMIT ?
        """.trimIndent()
        return queryFormulations(db, sql, args.toTypedArray())
    }

    override suspend fun getFormulationById(formulationId: String): ClinicalFormulationDto? =
        withContext(Dispatchers.IO) {
            val files = resolveActiveFiles()
            if (files.isEmpty()) return@withContext null

            var resolvedFormulation: ClinicalFormulationDto? = null
            var tombstoned = false
            for (file in files) {
                pool.withDatabase(file) { db ->
                    if (!SqliteReadOnlyUtils.hasTable(db, "clinical_formulation")) return@withDatabase
                    val cols = buildFormulationSelectColumns(getTableColumns(db, "clinical_formulation"))
                    val hit = queryFormulations(
                        db,
                        "SELECT $cols FROM clinical_formulation WHERE formulation_id = ? LIMIT 1",
                        arrayOf(formulationId)
                    ).firstOrNull()
                    if (hit != null) {
                        if (hit.deprecatedAt != null) {
                            tombstoned = true
                        } else {
                            resolvedFormulation = hit
                        }
                    }
                }
                if (tombstoned) return@withContext null
                if (resolvedFormulation != null) return@withContext resolvedFormulation
            }
            null
        }

    override suspend fun getFormulationDetail(formulationId: String): ClinicalFormulationDetailDto? =
        withContext(Dispatchers.IO) {
            val files = resolveActiveFiles()
            if (files.isEmpty()) return@withContext null

            var resolvedFormulation: ClinicalFormulationDto? = null
            var tombstonedFormulation = false
            var components: List<FormulationComponentDto> = emptyList()

            // Pass 1：按优先级确定有效制剂（遇高层墓碑立即终止并返回 null）与组分列表（高层缺组分则从低层补齐）
            for (file in files) {
                pool.withDatabase(file) { db ->
                    if (resolvedFormulation == null && SqliteReadOnlyUtils.hasTable(db, "clinical_formulation")) {
                        val cols = buildFormulationSelectColumns(getTableColumns(db, "clinical_formulation"))
                        val hit = queryFormulations(
                            db,
                            "SELECT $cols FROM clinical_formulation WHERE formulation_id = ? LIMIT 1",
                            arrayOf(formulationId)
                        ).firstOrNull()
                        if (hit != null) {
                            if (hit.deprecatedAt != null) {
                                tombstonedFormulation = true
                                return@withDatabase
                            }
                            resolvedFormulation = hit
                        }
                    }
                    if (components.isEmpty() && SqliteReadOnlyUtils.hasTable(db, "formulation_component")) {
                        val layerComps = queryComponents(db, formulationId)
                        if (layerComps.isNotEmpty()) {
                            components = layerComps
                        }
                    }
                }
                if (tombstonedFormulation) return@withContext null
                if (resolvedFormulation != null && components.isNotEmpty()) break
            }

            val formulation = resolvedFormulation ?: return@withContext null
            val moietyIds = components.map { it.moietyId }.distinct()

            val moietiesById = LinkedHashMap<String, ActiveMoietyDto>()
            val tombstonedMoietyIds = HashSet<String>()
            val metabolitesById = LinkedHashMap<String, ActiveMetaboliteDto>()
            val variantsById = LinkedHashMap<String, ManufacturedProductVariantDto>()
            val tombstonedVariantIds = HashSet<String>()

            // Pass 2：基于完整的 moietyIds 从最高优先级层到最低优先级层叠读活性成分、代谢物与包装变体（尊重高层墓碑）
            for (file in files) {
                pool.withDatabase(file) { db ->
                    if (moietyIds.isNotEmpty()) {
                        if (SqliteReadOnlyUtils.hasTable(db, "active_moiety")) {
                            for (m in queryMoietiesByIds(db, moietyIds)) {
                                if (m.deprecatedAt != null) {
                                    if (m.moietyId !in moietiesById) tombstonedMoietyIds += m.moietyId
                                } else if (m.moietyId !in tombstonedMoietyIds) {
                                    moietiesById.putIfAbsent(m.moietyId, m)
                                }
                            }
                        }
                        if (SqliteReadOnlyUtils.hasTable(db, "active_metabolite")) {
                            val activeMoietyIds = moietyIds.filter { it !in tombstonedMoietyIds }
                            for (met in queryMetabolitesByParentIds(db, activeMoietyIds)) {
                                metabolitesById.putIfAbsent(met.metaboliteId, met)
                            }
                        }
                    }
                    if (SqliteReadOnlyUtils.hasTable(db, "manufactured_product_variant")) {
                        val varCols = buildVariantSelectColumns(getTableColumns(db, "manufactured_product_variant"))
                        val vars = queryVariants(
                            db,
                            "SELECT $varCols FROM manufactured_product_variant WHERE formulation_id = ? " +
                                "ORDER BY origin_type ASC, variant_id ASC",
                            arrayOf(formulationId)
                        )
                        for (v in vars) {
                            if (v.deprecatedAt != null) {
                                if (v.variantId !in variantsById) tombstonedVariantIds += v.variantId
                            } else if (v.variantId !in tombstonedVariantIds) {
                                variantsById.putIfAbsent(v.variantId, v)
                            }
                        }
                    }
                }
            }

            ClinicalFormulationDetailDto(
                formulation = formulation,
                components = components.filter { it.moietyId !in tombstonedMoietyIds },
                moieties = moietiesById.values.toList(),
                activeMetabolites = metabolitesById.values.toList(),
                variants = variantsById.values.toList()
            )
        }

    override suspend fun findFormulationsByMoietyId(moietyId: String): List<ClinicalFormulationDto> =
        withContext(Dispatchers.IO) {
            val cleanId = moietyId.trim()
            if (cleanId.isEmpty()) return@withContext emptyList()
            val files = resolveActiveFiles()
            val merged = LinkedHashMap<String, ClinicalFormulationDto>()
            val tombstonedIds = HashSet<String>()
            for (file in files) {
                pool.withDatabase(file) { db ->
                    if (!SqliteReadOnlyUtils.hasTable(db, "clinical_formulation") ||
                        !SqliteReadOnlyUtils.hasTable(db, "formulation_component")
                    ) {
                        return@withDatabase
                    }
                    collectTombstones(db, "clinical_formulation", "formulation_id", tombstonedIds, emptySet())
                    val formColsAliased = buildFormulationSelectColumns(getTableColumns(db, "clinical_formulation"), "f.")
                    val items = queryFormulations(
                        db,
                        """
                        SELECT $formColsAliased
                        FROM clinical_formulation f
                        INNER JOIN formulation_component fc ON fc.formulation_id = f.formulation_id
                        WHERE fc.moiety_id = ? AND f.is_compound = 0 AND f.deprecated_at IS NULL
                        ORDER BY
                            CASE UPPER(COALESCE(f.release_mechanism, 'IR'))
                                WHEN 'IR' THEN 0
                                WHEN 'ODT' THEN 1
                                WHEN 'EC' THEN 2
                                WHEN 'OTHER' THEN 3
                                WHEN 'ER' THEN 4
                                WHEN 'CR' THEN 5
                                WHEN 'DEPOT' THEN 6
                                ELSE 7
                            END ASC,
                            CASE UPPER(COALESCE(f.route, ''))
                                WHEN 'ORAL' THEN 0
                                ELSE 1
                            END ASC,
                            f.formulation_id ASC
                        """.trimIndent(),
                        arrayOf(cleanId)
                    )
                    for (item in items) {
                        if (item.formulationId !in tombstonedIds) {
                            merged.putIfAbsent(item.formulationId, item)
                        }
                    }
                }
            }
            merged.values.toList()
        }

    override suspend fun getVariantById(variantId: String): ManufacturedProductVariantDto? =
        withContext(Dispatchers.IO) {
            val files = resolveActiveFiles()
            getAliveVariantById(files, variantId)
        }

    override suspend fun findVariantsByFormulationId(formulationId: String): List<ManufacturedProductVariantDto> =
        withContext(Dispatchers.IO) {
            val files = resolveActiveFiles()
            if (!isFormulationAlive(files, formulationId)) return@withContext emptyList()
            val merged = LinkedHashMap<String, ManufacturedProductVariantDto>()
            val tombstonedVariantIds = HashSet<String>()
            for (file in files) {
                pool.withDatabase(file) { db ->
                    if (!SqliteReadOnlyUtils.hasTable(db, "manufactured_product_variant")) return@withDatabase
                    val varCols = buildVariantSelectColumns(getTableColumns(db, "manufactured_product_variant"))
                    val vars = queryVariants(
                        db,
                        "SELECT $varCols FROM manufactured_product_variant WHERE formulation_id = ? " +
                            "ORDER BY origin_type ASC, variant_id ASC",
                        arrayOf(formulationId)
                    )
                    for (v in vars) {
                        if (v.deprecatedAt != null) {
                            if (v.variantId !in merged) tombstonedVariantIds += v.variantId
                        } else if (v.variantId !in tombstonedVariantIds) {
                            merged.putIfAbsent(v.variantId, v)
                        }
                    }
                }
            }
            merged.values.toList()
        }

    override suspend fun findVariantsByApprovalNumber(approvalNumber: String): List<ManufacturedProductVariantDto> =
        withContext(Dispatchers.IO) {
            val candidates = approvalNumberQueryCandidates(approvalNumber)
            if (candidates.isEmpty()) return@withContext emptyList()
            val placeholders = candidates.joinToString(", ") { "?" }
            val queryArgs = candidates.toTypedArray()
            val files = resolveActiveFiles()
            val merged = LinkedHashMap<String, ManufacturedProductVariantDto>()
            val tombstonedVariantIds = HashSet<String>()
            val formulationAliveCache = HashMap<String, Boolean>()
            for (file in files) {
                val layerVars = pool.withDatabase(file) { db ->
                    if (!SqliteReadOnlyUtils.hasTable(db, "manufactured_product_variant")) return@withDatabase emptyList()
                    val varCols = buildVariantSelectColumns(getTableColumns(db, "manufactured_product_variant"))
                    queryVariants(
                        db,
                        "SELECT $varCols FROM manufactured_product_variant " +
                            "WHERE approval_number_normalized IN ($placeholders) ORDER BY variant_id ASC",
                        queryArgs
                    )
                }.orEmpty()
                // 在释放当前文件读锁后再跨层查询制剂存活状态，避免读写锁嵌套重入死锁与跨句柄 AB-BA 死锁
                for (v in layerVars) {
                    if (v.deprecatedAt != null) {
                        if (v.variantId !in merged) tombstonedVariantIds += v.variantId
                        continue
                    }
                    if (v.variantId in tombstonedVariantIds || v.variantId in merged) continue
                    val formAlive = formulationAliveCache.getOrPut(v.formulationId) {
                        isFormulationAlive(files, v.formulationId)
                    }
                    if (formAlive) {
                        merged[v.variantId] = v
                    }
                }
            }
            merged.values.toList()
        }

    override suspend fun findVariantsByBoxText(
        genericNameQuery: String,
        specQuery: String?,
        manufacturerQuery: String?,
        limit: Int
    ): List<ManufacturedProductVariantDto> = withContext(Dispatchers.IO) {
        val name = genericNameQuery.trim()
        if (name.isEmpty()) return@withContext emptyList()
        val files = resolveActiveFiles()
        val safeLimit = limit.coerceIn(1, 50)
        val perDbLimit = if (files.size > 1) (safeLimit * 4).coerceIn(safeLimit, 200) else safeLimit
        val merged = LinkedHashMap<String, ManufacturedProductVariantDto>()
        val tombstonedVariantIds = HashSet<String>()
        val tombstonedFormulationIds = HashSet<String>()

        for (file in files) {
            pool.withDatabase(file) { db ->
                if (!SqliteReadOnlyUtils.hasTable(db, "manufactured_product_variant") ||
                    !SqliteReadOnlyUtils.hasTable(db, "clinical_formulation")
                ) {
                    return@withDatabase
                }
                collectTombstones(db, "manufactured_product_variant", "variant_id", tombstonedVariantIds, merged.keys)
                collectTombstones(db, "clinical_formulation", "formulation_id", tombstonedFormulationIds, emptySet())

                val varTableCols = getTableColumns(db, "manufactured_product_variant")
                val args = ArrayList<String>()
                val namePredicates = ArrayList<String>().apply {
                    add("f.generic_name_zh LIKE ? ESCAPE '\\'")
                    add("f.generic_name_en LIKE ? ESCAPE '\\'")
                    add("v.brand_name_zh LIKE ? ESCAPE '\\'")
                    if ("brand_name_en" in varTableCols) {
                        add("v.brand_name_en LIKE ? ESCAPE '\\'")
                    }
                }
                val where = StringBuilder(
                    "v.deprecated_at IS NULL AND f.deprecated_at IS NULL AND (${namePredicates.joinToString(" OR ")})"
                )
                val likeName = "%${SqliteReadOnlyUtils.escapeLikePattern(name)}%"
                repeat(namePredicates.size) { args += likeName }
                specQuery?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    val likeSpec = "%${SqliteReadOnlyUtils.escapeLikePattern(it)}%"
                    if ("spec_label_en" in varTableCols) {
                        where.append(" AND (v.spec_label_zh LIKE ? ESCAPE '\\' OR v.spec_label_en LIKE ? ESCAPE '\\')")
                        args += likeSpec
                        args += likeSpec
                    } else {
                        where.append(" AND v.spec_label_zh LIKE ? ESCAPE '\\'")
                        args += likeSpec
                    }
                }
                manufacturerQuery?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    val likeMfr = "%${SqliteReadOnlyUtils.escapeLikePattern(it)}%"
                    if ("manufacturer_en" in varTableCols) {
                        where.append(" AND (v.manufacturer_zh LIKE ? ESCAPE '\\' OR v.manufacturer_en LIKE ? ESCAPE '\\')")
                        args += likeMfr
                        args += likeMfr
                    } else {
                        where.append(" AND v.manufacturer_zh LIKE ? ESCAPE '\\'")
                        args += likeMfr
                    }
                }
                args += perDbLimit.toString()
                val varColsAliased = buildVariantSelectColumns(varTableCols, "v.")
                val sql = """
                    SELECT $varColsAliased
                    FROM manufactured_product_variant v
                    INNER JOIN clinical_formulation f ON f.formulation_id = v.formulation_id
                    WHERE $where
                    ORDER BY v.origin_type ASC, v.variant_id ASC
                    LIMIT ?
                """.trimIndent()
                for (v in queryVariants(db, sql, args.toTypedArray())) {
                    if (v.variantId !in tombstonedVariantIds && v.formulationId !in tombstonedFormulationIds) {
                        merged.putIfAbsent(v.variantId, v)
                    }
                }
            }
        }
        merged.values
            .sortedWith(compareBy<ManufacturedProductVariantDto> { it.originType }.thenBy { it.variantId })
            .take(safeLimit)
    }

    override suspend fun resolvePackageCode(
        codeType: PackageCodeType,
        codePrefixOrGtin: String
    ): PackageCodeMappingDto? = withContext(Dispatchers.IO) {
        val code = codePrefixOrGtin.trim()
        if (code.isEmpty()) return@withContext null
        val files = resolveActiveFiles()
        for (file in files) {
            val hit = pool.withDatabase(file) { db ->
                if (!SqliteReadOnlyUtils.hasTable(db, "package_code_mapping")) return@withDatabase null
                db.rawQuery(
                    "SELECT code_type, code_prefix_or_gtin, variant_id, pack_quantity " +
                        "FROM package_code_mapping WHERE code_type = ? AND code_prefix_or_gtin = ? LIMIT 1",
                    arrayOf(codeType.name, code)
                ).use { c ->
                    if (!c.moveToFirst()) return@withDatabase null
                    PackageCodeMappingDto(
                        codeType = parseEnum(c.getString(0), PackageCodeType.EAN_13),
                        codePrefixOrGtin = c.getString(1),
                        variantId = c.getString(2),
                        packQuantity = c.getDoubleOrNull(3)
                    )
                }
            }
            if (hit != null && getAliveVariantById(files, hit.variantId) != null) {
                return@withContext hit
            }
        }
        null
    }

    override suspend fun resolveLegacySubstanceName(substanceName: String): ClinicalFormulationDto? =
        withContext(Dispatchers.IO) {
            val norm = normalizeAlias(substanceName)
            if (norm.isEmpty()) return@withContext null
            val files = resolveActiveFiles()
            val tombstonedFormulationIds = HashSet<String>()
            val tombstonedVariantIds = HashSet<String>()
            for (file in files) {
                val hit = pool.withDatabase(file) { db ->
                    if (!SqliteReadOnlyUtils.hasTable(db, "legacy_name_alias") ||
                        !SqliteReadOnlyUtils.hasTable(db, "clinical_formulation")
                    ) {
                        return@withDatabase null
                    }
                    collectTombstones(db, "clinical_formulation", "formulation_id", tombstonedFormulationIds, emptySet())
                    if (SqliteReadOnlyUtils.hasTable(db, "manufactured_product_variant")) {
                        collectTombstones(db, "manufactured_product_variant", "variant_id", tombstonedVariantIds, emptySet())
                    }

                    val targets = db.rawQuery(
                        "SELECT target_type, target_id FROM legacy_name_alias WHERE alias_normalized = ? LIMIT 5",
                        arrayOf(norm)
                    ).use { c ->
                        val list = ArrayList<Pair<String, String>>()
                        while (c.moveToNext()) {
                            list += c.getString(0) to c.getString(1)
                        }
                        list
                    }
                    val hasVariant = SqliteReadOnlyUtils.hasTable(db, "manufactured_product_variant")
                    val hasComponent = SqliteReadOnlyUtils.hasTable(db, "formulation_component")

                    val formCols = buildFormulationSelectColumns(getTableColumns(db, "clinical_formulation"))
                    val formColsAliased = buildFormulationSelectColumns(getTableColumns(db, "clinical_formulation"), "f.")
                    for ((targetType, targetId) in targets) {
                        when (targetType) {
                            "FORMULATION" -> {
                                if (targetId in tombstonedFormulationIds) continue
                                queryFormulations(
                                    db,
                                    "SELECT $formCols FROM clinical_formulation " +
                                        "WHERE formulation_id = ? AND deprecated_at IS NULL LIMIT 1",
                                    arrayOf(targetId)
                                ).firstOrNull()?.let { return@withDatabase it }
                            }
                            "VARIANT" -> if (hasVariant) {
                                if (targetId in tombstonedVariantIds) continue
                                queryFormulations(
                                    db,
                                    """
                                    SELECT $formColsAliased
                                    FROM clinical_formulation f
                                    INNER JOIN manufactured_product_variant v ON v.formulation_id = f.formulation_id
                                    WHERE v.variant_id = ? AND v.deprecated_at IS NULL AND f.deprecated_at IS NULL
                                    LIMIT 1
                                    """.trimIndent(),
                                    arrayOf(targetId)
                                ).firstOrNull()?.takeIf { it.formulationId !in tombstonedFormulationIds }
                                    ?.let { return@withDatabase it }
                            }
                            "MOIETY" -> if (hasComponent) {
                                queryFormulations(
                                    db,
                                    """
                                    SELECT $formColsAliased
                                    FROM clinical_formulation f
                                    INNER JOIN formulation_component fc ON fc.formulation_id = f.formulation_id
                                    WHERE fc.moiety_id = ? AND f.deprecated_at IS NULL
                                    ORDER BY f.is_compound ASC,
                                        CASE UPPER(COALESCE(f.release_mechanism, 'IR'))
                                            WHEN 'IR' THEN 0
                                            WHEN 'ODT' THEN 1
                                            WHEN 'EC' THEN 2
                                            WHEN 'OTHER' THEN 3
                                            WHEN 'ER' THEN 4
                                            WHEN 'CR' THEN 5
                                            WHEN 'DEPOT' THEN 6
                                            ELSE 7
                                        END ASC,
                                        CASE UPPER(COALESCE(f.route, ''))
                                            WHEN 'ORAL' THEN 0
                                            ELSE 1
                                        END ASC,
                                        f.formulation_id ASC
                                    """.trimIndent(),
                                    arrayOf(targetId)
                                ).firstOrNull { it.formulationId !in tombstonedFormulationIds }
                                    ?.let { return@withDatabase it }
                            }
                        }
                    }
                    null
                }
                if (hit != null) return@withContext hit
            }
            null
        }

    private fun isFormulationAlive(files: List<File>, formulationId: String): Boolean {
        for (file in files) {
            val status = pool.withDatabase(file) { db ->
                if (!SqliteReadOnlyUtils.hasTable(db, "clinical_formulation")) return@withDatabase null
                db.rawQuery(
                    "SELECT deprecated_at FROM clinical_formulation WHERE formulation_id = ? LIMIT 1",
                    arrayOf(formulationId)
                ).use { c ->
                    if (!c.moveToFirst()) null else c.isNull(0)
                }
            }
            if (status != null) return status
        }
        return false
    }

    private fun getAliveVariantById(files: List<File>, variantId: String): ManufacturedProductVariantDto? {
        for (file in files) {
            var hitTombstone = false
            val hit = pool.withDatabase(file) { db ->
                if (!SqliteReadOnlyUtils.hasTable(db, "manufactured_product_variant")) return@withDatabase null
                val varCols = buildVariantSelectColumns(getTableColumns(db, "manufactured_product_variant"))
                val found = queryVariants(
                    db,
                    "SELECT $varCols FROM manufactured_product_variant WHERE variant_id = ? LIMIT 1",
                    arrayOf(variantId)
                ).firstOrNull() ?: return@withDatabase null
                if (found.deprecatedAt != null) {
                    hitTombstone = true
                    return@withDatabase null
                }
                found
            }
            if (hitTombstone) return null
            if (hit != null) {
                return if (isFormulationAlive(files, hit.formulationId)) hit else null
            }
        }
        return null
    }

    private fun collectTombstones(
        db: SQLiteDatabase,
        table: String,
        idColumn: String,
        tombstonedOut: MutableSet<String>,
        alreadyMergedAlive: Set<String>
    ) {
        if (!SqliteReadOnlyUtils.hasTable(db, table)) return
        db.rawQuery(
            "SELECT $idColumn FROM $table WHERE deprecated_at IS NOT NULL",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                if (id !in alreadyMergedAlive) {
                    tombstonedOut += id
                }
            }
        }
    }

    override suspend fun findInteractionRules(
        moietyIds: Set<String>,
        pharmaClassCodes: Set<String>,
        cypSubstrateEnzymes: Set<String>
    ): List<DrugInteractionRuleDto> = withContext(Dispatchers.IO) {
        if (moietyIds.isEmpty() && pharmaClassCodes.isEmpty() && cypSubstrateEnzymes.isEmpty()) {
            return@withContext emptyList()
        }
        val normMoieties = moietyIds.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()
        val normClasses = pharmaClassCodes.map { it.trim().uppercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()
        val normCyp = cypSubstrateEnzymes.map { it.trim().uppercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()

        if (normMoieties.isEmpty() && normClasses.isEmpty() && normCyp.isEmpty()) {
            return@withContext emptyList()
        }

        fun matches(type: InteractionTargetType, id: String): Boolean = when (type) {
            InteractionTargetType.MOIETY -> id.trim().lowercase(Locale.ROOT) in normMoieties
            InteractionTargetType.PHARMA_CLASS -> id.trim().uppercase(Locale.ROOT) in normClasses
            InteractionTargetType.CYP_SUBSTRATE -> id.trim().uppercase(Locale.ROOT) in normCyp
        }

        // 利用 idx_dir_subject 索引按类型与主键分批下推 WHERE 条件，避免全表扫描与超 999 绑定参数上限
        val subjectBatches = ArrayList<Pair<String, List<String>>>()
        if (normMoieties.isNotEmpty()) {
            val moietyCandidates = (moietyIds + normMoieties).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            moietyCandidates.chunked(SqliteReadOnlyUtils.IN_CLAUSE_BATCH_SIZE).forEach {
                subjectBatches += "MOIETY" to it
            }
        }
        if (normClasses.isNotEmpty()) {
            val classCandidates = (pharmaClassCodes + normClasses).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            classCandidates.chunked(SqliteReadOnlyUtils.IN_CLAUSE_BATCH_SIZE).forEach {
                subjectBatches += "PHARMA_CLASS" to it
            }
        }
        if (normCyp.isNotEmpty()) {
            val cypCandidates = (cypSubstrateEnzymes + normCyp).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            cypCandidates.chunked(SqliteReadOnlyUtils.IN_CLAUSE_BATCH_SIZE).forEach {
                subjectBatches += "CYP_SUBSTRATE" to it
            }
        }

        val mergedByRuleId = LinkedHashMap<String, DrugInteractionRuleDto>()
        for (file in resolveActiveFiles()) {
            pool.withDatabase(file) { db ->
                if (!SqliteReadOnlyUtils.hasTable(db, "drug_interaction_rule")) return@withDatabase
                val ruleCols = buildInteractionRuleSelectColumns(getTableColumns(db, "drug_interaction_rule"))
                for ((subjTypeName, batchIds) in subjectBatches) {
                    val placeholders = batchIds.joinToString(",") { "?" }
                    val sql = """
                        SELECT $ruleCols
                        FROM drug_interaction_rule
                        WHERE subject_type = ? AND subject_id IN ($placeholders)
                    """.trimIndent()
                    val args = Array(batchIds.size + 1) { idx ->
                        if (idx == 0) subjTypeName else batchIds[idx - 1]
                    }
                    db.rawQuery(sql, args).use { c ->
                        while (c.moveToNext()) {
                            val ruleId = c.getString(0)
                            if (ruleId in mergedByRuleId) continue
                            val subjType = parseEnum(c.getString(1), InteractionTargetType.MOIETY)
                            val subjId = c.getString(2)
                            val objType = parseEnum(c.getString(3), InteractionTargetType.MOIETY)
                            val objId = c.getString(4)
                            if (matches(subjType, subjId) && matches(objType, objId)) {
                                mergedByRuleId[ruleId] = DrugInteractionRuleDto(
                                    ruleId = ruleId,
                                    subjectType = subjType,
                                    subjectId = subjId,
                                    objectType = objType,
                                    objectId = objId,
                                    mechanismType = parseEnum(c.getString(5), InteractionMechanismType.OTHER),
                                    enzymeCode = c.getStringOrNull(6),
                                    halfLifeMultiplier = c.getDoubleOrNull(7),
                                    activeMetaboliteMultiplier = c.getDoubleOrNull(8),
                                    isProdrugBlocked = c.getInt(9) == 1,
                                    severityLevel = parseEnum(c.getString(10), InteractionSeverityLevel.INFO),
                                    summaryZh = c.getString(11),
                                    detailZh = c.getStringOrNull(12),
                                    summaryEn = c.getStringOrNull(13),
                                    detailEn = c.getStringOrNull(14),
                                    sourceRef = c.getStringOrNull(15),
                                    subjectRoute = c.getStringOrNull(16)
                                )
                            }
                        }
                    }
                }
            }
        }
        mergedByRuleId.values.toList()
    }

    private fun queryFormulations(
        db: SQLiteDatabase,
        sql: String,
        args: Array<String>
    ): List<ClinicalFormulationDto> {
        val out = ArrayList<ClinicalFormulationDto>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out += ClinicalFormulationDto(
                    formulationId = c.getString(0),
                    genericNameZh = c.getString(1),
                    genericNameEn = c.getStringOrNull(2),
                    dosageForm = c.getString(3),
                    releaseMechanism = parseEnum(c.getString(4), ReleaseMechanism.OTHER),
                    route = c.getString(5),
                    isCompound = c.getInt(6) == 1,
                    compartmentCount = c.getInt(7),
                    halfLifeHours = c.getDoubleOrNull(8),
                    tmaxHours = c.getDoubleOrNull(9),
                    kaHoursInv = c.getDoubleOrNull(10),
                    keHoursInv = c.getDoubleOrNull(11),
                    kcpHoursInv = c.getDoubleOrNull(12),
                    kpcHoursInv = c.getDoubleOrNull(13),
                    k13HoursInv = c.getDoubleOrNull(14),
                    k31HoursInv = c.getDoubleOrNull(15),
                    clearanceLPerH = c.getDoubleOrNull(16),
                    vdCentralL = c.getDoubleOrNull(17),
                    lagTimeHours = c.getDouble(18),
                    releaseDurationHours = c.getDouble(19),
                    bioavailabilityFraction = c.getDoubleOrNull(20),
                    foodEffect = parseEnum(c.getString(21), FoodEffect.UNKNOWN),
                    pkRole = parseEnum(c.getString(22), ClinicalPkRole.STANDARD),
                    maxSingleDoseMg = c.getDoubleOrNull(23),
                    maxDailyDoseMg = c.getDoubleOrNull(24),
                    minIntervalHours = c.getDoubleOrNull(25),
                    riskBannerZh = c.getStringOrNull(26),
                    deprecatedAt = c.getLongOrNull(27),
                    replacedById = c.getStringOrNull(28),
                    riskBannerEn = c.getStringOrNull(29)
                )
            }
        }
        return out
    }

    private fun queryComponents(db: SQLiteDatabase, formulationId: String): List<FormulationComponentDto> {
        val out = ArrayList<FormulationComponentDto>()
        db.rawQuery(
            "SELECT formulation_id, moiety_id, strength_value, strength_unit, strength_mg_equivalent, sort_order " +
                "FROM formulation_component WHERE formulation_id = ? ORDER BY sort_order ASC",
            arrayOf(formulationId)
        ).use { c ->
            while (c.moveToNext()) {
                out += FormulationComponentDto(
                    formulationId = c.getString(0),
                    moietyId = c.getString(1),
                    strengthValue = c.getDoubleOrNull(2),
                    strengthUnit = c.getStringOrNull(3),
                    strengthMgEquivalent = c.getDoubleOrNull(4),
                    sortOrder = c.getInt(5)
                )
            }
        }
        return out
    }

    private fun queryMoietiesByIds(db: SQLiteDatabase, moietyIds: List<String>): List<ActiveMoietyDto> {
        if (moietyIds.isEmpty()) return emptyList()
        val moietyCols = buildMoietySelectColumns(getTableColumns(db, "active_moiety"))
        val out = ArrayList<ActiveMoietyDto>(moietyIds.size)
        for (batch in moietyIds.distinct().chunked(SqliteReadOnlyUtils.IN_CLAUSE_BATCH_SIZE)) {
            val placeholders = batch.joinToString(",") { "?" }
            db.rawQuery(
                "SELECT $moietyCols FROM active_moiety WHERE moiety_id IN ($placeholders)",
                batch.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    out += ActiveMoietyDto(
                        moietyId = c.getString(0),
                        canonicalNameZh = c.getString(1),
                        canonicalNameEn = c.getStringOrNull(2),
                        innName = c.getStringOrNull(3),
                        atcCode = c.getStringOrNull(4),
                        pharmaClassCodesJson = c.getString(5),
                        receptorProfileJson = c.getString(6),
                        cyp450ProfileJson = c.getString(7),
                        referenceHalfLifeHours = c.getDoubleOrNull(8),
                        defaultWashoutHours = c.getDoubleOrNull(9),
                        pregnancyLactationWarningZh = c.getStringOrNull(10),
                        hepaticRenalWarningZh = c.getStringOrNull(11),
                        contraindicationSummaryZh = c.getStringOrNull(12),
                        deprecatedAt = c.getLongOrNull(13),
                        replacedById = c.getStringOrNull(14),
                        pregnancyLactationWarningEn = c.getStringOrNull(15),
                        hepaticRenalWarningEn = c.getStringOrNull(16),
                        contraindicationSummaryEn = c.getStringOrNull(17)
                    )
                }
            }
        }
        return out
    }

    private fun queryMetabolitesByParentIds(
        db: SQLiteDatabase,
        moietyIds: List<String>
    ): List<ActiveMetaboliteDto> {
        if (moietyIds.isEmpty()) return emptyList()
        val out = ArrayList<ActiveMetaboliteDto>()
        for (batch in moietyIds.distinct().chunked(SqliteReadOnlyUtils.IN_CLAUSE_BATCH_SIZE)) {
            val placeholders = batch.joinToString(",") { "?" }
            db.rawQuery(
                "SELECT metabolite_id, parent_moiety_id, name_zh, name_en, pathway_enzyme, " +
                    "formation_fraction, half_life_hours, tmax_hours, exposure_ratio, " +
                    "potency_weight, pharmacological_role " +
                    "FROM active_metabolite WHERE parent_moiety_id IN ($placeholders) ORDER BY metabolite_id ASC",
                batch.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    out += ActiveMetaboliteDto(
                        metaboliteId = c.getString(0),
                        parentMoietyId = c.getString(1),
                        nameZh = c.getString(2),
                        nameEn = c.getStringOrNull(3),
                        pathwayEnzyme = c.getStringOrNull(4),
                        formationFraction = c.getDouble(5),
                        halfLifeHours = c.getDouble(6),
                        tmaxHours = c.getDoubleOrNull(7),
                        exposureRatio = c.getDouble(8),
                        potencyWeight = c.getDoubleOrNull(9),
                        pharmacologicalRole = parseEnum(c.getString(10), MetaboliteRole.ACTIVE_METABOLITE)
                    )
                }
            }
        }
        return out
    }

    private fun queryVariants(
        db: SQLiteDatabase,
        sql: String,
        args: Array<String>
    ): List<ManufacturedProductVariantDto> {
        val out = ArrayList<ManufacturedProductVariantDto>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out += ManufacturedProductVariantDto(
                    variantId = c.getString(0),
                    formulationId = c.getString(1),
                    brandNameZh = c.getStringOrNull(2),
                    manufacturerZh = c.getStringOrNull(3),
                    originType = parseEnum(c.getString(4), ProductOriginType.UNKNOWN),
                    approvalNumber = c.getStringOrNull(5),
                    approvalNumberNormalized = c.getStringOrNull(6),
                    insuranceCodePrefix = c.getStringOrNull(7),
                    specLabelZh = c.getString(8),
                    quantityUnitZh = c.getString(9),
                    unitsPerPack = c.getDoubleOrNull(10),
                    strengthPerUnit = c.getDoubleOrNull(11),
                    strengthUnit = c.getStringOrNull(12),
                    deprecatedAt = c.getLongOrNull(13),
                    replacedById = c.getStringOrNull(14),
                    brandNameEn = c.getStringOrNull(15),
                    manufacturerEn = c.getStringOrNull(16),
                    specLabelEn = c.getStringOrNull(17),
                    quantityUnitEn = c.getStringOrNull(18)
                )
            }
        }
        return out
    }

    private fun getTableColumns(db: SQLiteDatabase, table: String): Set<String> {
        val path = db.path ?: return queryTableColumnsUncached(db, table)
        val file = File(path)
        return getOrComputeTableColumns(
            path = path,
            lastModifiedMillis = file.lastModified(),
            length = file.length(),
            table = table
        ) {
            queryTableColumnsUncached(db, table)
        }
    }

    private fun queryTableColumnsUncached(db: SQLiteDatabase, table: String): Set<String> {
        val cols = LinkedHashSet<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            while (c.moveToNext()) {
                cols += c.getString(1).lowercase(Locale.ROOT)
            }
        }
        return cols
    }

    private fun Cursor.getStringOrNull(idx: Int): String? = if (isNull(idx)) null else getString(idx)
    private fun Cursor.getDoubleOrNull(idx: Int): Double? = if (isNull(idx)) null else getDouble(idx)
    private fun Cursor.getLongOrNull(idx: Int): Long? = if (isNull(idx)) null else getLong(idx)

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        val normalized = raw.trim().uppercase(Locale.ROOT)
        return try {
            enumValueOf<T>(normalized)
        } catch (_: IllegalArgumentException) {
            onDiagnosticWarning("Read-only DB encountered unknown enum ${T::class.java.simpleName}='$raw'; falling back to ${fallback.name}")
            fallback
        }
    }

    companion object {
        /**
         * 创建支持多只读分片库按优先级叠读的实例（例如：`overlay 增量库 -> 可选专题扩展包 -> core 基线库`）。
         */
        fun forLayeredPacks(
            dbFilesProvider: () -> List<File>,
            onDiagnosticWarning: (String) -> Unit = {}
        ): SqliteClinicalDrugCatalogReader = SqliteClinicalDrugCatalogReader(
            dbFilesProvider = LayeredDbFilesProvider(dbFilesProvider),
            onDiagnosticWarning = onDiagnosticWarning
        )

        private const val FORMULATION_COLS =
            "formulation_id, generic_name_zh, generic_name_en, dosage_form, release_mechanism, route, is_compound, " +
                "compartment_count, half_life_hours, tmax_hours, ka_hours_inv, ke_hours_inv, " +
                "kcp_hours_inv, kpc_hours_inv, k13_hours_inv, k31_hours_inv, clearance_l_per_h, vd_central_l, " +
                "lag_time_hours, release_duration_hours, bioavailability_fraction, food_effect, pk_role, " +
                "max_single_dose_mg, max_daily_dose_mg, min_interval_hours, risk_banner_zh, deprecated_at, replaced_by_id"

        private const val FORMULATION_COLS_ALIASED =
            "f.formulation_id, f.generic_name_zh, f.generic_name_en, f.dosage_form, f.release_mechanism, f.route, f.is_compound, " +
                "f.compartment_count, f.half_life_hours, f.tmax_hours, f.ka_hours_inv, f.ke_hours_inv, " +
                "f.kcp_hours_inv, f.kpc_hours_inv, f.k13_hours_inv, f.k31_hours_inv, f.clearance_l_per_h, f.vd_central_l, " +
                "f.lag_time_hours, f.release_duration_hours, f.bioavailability_fraction, f.food_effect, f.pk_role, " +
                "f.max_single_dose_mg, f.max_daily_dose_mg, f.min_interval_hours, f.risk_banner_zh, f.deprecated_at, f.replaced_by_id"

        private const val VARIANT_COLS =
            "variant_id, formulation_id, brand_name_zh, manufacturer_zh, origin_type, " +
                "approval_number, approval_number_normalized, insurance_code_prefix, spec_label_zh, " +
                "quantity_unit_zh, units_per_pack, strength_per_unit, strength_unit, deprecated_at, replaced_by_id"

        private const val VARIANT_COLS_ALIASED =
            "v.variant_id, v.formulation_id, v.brand_name_zh, v.manufacturer_zh, v.origin_type, " +
                "v.approval_number, v.approval_number_normalized, v.insurance_code_prefix, v.spec_label_zh, " +
                "v.quantity_unit_zh, v.units_per_pack, v.strength_per_unit, v.strength_unit, v.deprecated_at, v.replaced_by_id"

        private fun optionalColExpr(existingCols: Set<String>, column: String, aliasPrefix: String = ""): String {
            return if (column in existingCols) "$aliasPrefix$column" else "NULL AS $column"
        }

        internal fun buildFormulationSelectColumns(existingCols: Set<String>, aliasPrefix: String = ""): String {
            val base = if (aliasPrefix == "f.") FORMULATION_COLS_ALIASED else FORMULATION_COLS
            return "$base, ${optionalColExpr(existingCols, "risk_banner_en", aliasPrefix)}"
        }

        internal fun buildVariantSelectColumns(existingCols: Set<String>, aliasPrefix: String = ""): String {
            val base = if (aliasPrefix == "v.") VARIANT_COLS_ALIASED else VARIANT_COLS
            val extras = listOf("brand_name_en", "manufacturer_en", "spec_label_en", "quantity_unit_en")
                .joinToString(", ") { optionalColExpr(existingCols, it, aliasPrefix) }
            return "$base, $extras"
        }

        internal fun buildMoietySelectColumns(existingCols: Set<String>): String {
            val base = "moiety_id, canonical_name_zh, canonical_name_en, inn_name, atc_code, " +
                "pharma_class_codes_json, receptor_profile_json, cyp450_profile_json, " +
                "reference_half_life_hours, default_washout_hours, pregnancy_lactation_warning_zh, " +
                "hepatic_renal_warning_zh, contraindication_summary_zh, deprecated_at, replaced_by_id"
            val extras = listOf(
                "pregnancy_lactation_warning_en",
                "hepatic_renal_warning_en",
                "contraindication_summary_en",
            ).joinToString(", ") { optionalColExpr(existingCols, it) }
            return "$base, $extras"
        }

        internal fun buildInteractionRuleSelectColumns(existingCols: Set<String>): String {
            val summaryEn = optionalColExpr(existingCols, "summary_en")
            val detailEn = optionalColExpr(existingCols, "detail_en")
            val subjectRoute = optionalColExpr(existingCols, "subject_route")
            return "rule_id, subject_type, subject_id, object_type, object_id, " +
                "mechanism_type, enzyme_code, half_life_multiplier, active_metabolite_multiplier, " +
                "is_prodrug_blocked, severity_level, summary_zh, detail_zh, $summaryEn, $detailEn, " +
                "source_ref, $subjectRoute"
        }

        fun normalizeApprovalNumber(raw: String?): String? =
            DrugBoxTextParser.normalizeApprovalNumber(raw)

        internal fun approvalNumberQueryCandidates(raw: String?): List<String> =
            DrugBoxTextParser.approvalNumberQueryCandidates(raw)

        fun normalizeAlias(raw: String): String {
            return raw.trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("[\\s\\-_/（）()\\[\\]【】,，.。]+"), "")
        }
    }
}
