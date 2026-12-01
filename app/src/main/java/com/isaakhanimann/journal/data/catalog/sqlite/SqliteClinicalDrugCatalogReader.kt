package com.isaakhanimann.journal.data.catalog.sqlite

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.isaakhanimann.journal.data.catalog.ActiveMetaboliteDto
import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.Locale

/**
 * 四层临床药理只读分片库原生 SQLite 读取器（严格使用 SQLiteDatabase.OPEN_READONLY，不经 Room）。
 * 所有查询显式枚举列名（严禁 SELECT *），保证未来向后兼容加列时零破坏。
 */
class SqliteClinicalDrugCatalogReader(
    private val dbFileProvider: () -> File?
) : ClinicalDrugCatalogReader, Closeable {

    private val lock = Any()
    private var cachedPath: String? = null
    private var cachedDb: SQLiteDatabase? = null

    private fun openReadOnly(): SQLiteDatabase? {
        val file = dbFileProvider() ?: return null
        if (!file.isFile || file.length() == 0L) return null
        synchronized(lock) {
            val path = file.absolutePath
            val existing = cachedDb
            if (existing != null && existing.isOpen && cachedPath == path) {
                return existing
            }
            runCatching { existing?.close() }
            val opened = runCatching {
                SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY)
            }.getOrNull() ?: return null
            cachedPath = path
            cachedDb = opened
            return opened
        }
    }

    override fun close() {
        synchronized(lock) {
            runCatching { cachedDb?.close() }
            cachedDb = null
            cachedPath = null
        }
    }

    override suspend fun isReady(): Boolean = withContext(Dispatchers.IO) {
        openReadOnly() != null
    }

    override suspend fun searchFormulations(query: String, limit: Int): List<ClinicalFormulationDto> =
        withContext(Dispatchers.IO) {
            val db = openReadOnly() ?: return@withContext emptyList()
            val trimmed = query.trim()
            val safeLimit = limit.coerceIn(1, 100)
            if (trimmed.isEmpty()) {
                return@withContext queryFormulations(
                    db,
                    "SELECT $FORMULATION_COLS FROM clinical_formulation WHERE deprecated_at IS NULL " +
                        "ORDER BY generic_name_zh ASC LIMIT ?",
                    arrayOf(safeLimit.toString())
                )
            }
            val like = "%$trimmed%"
            val normAlias = normalizeAlias(trimmed)
            val sql = """
                SELECT DISTINCT $FORMULATION_COLS_ALIASED
                FROM clinical_formulation f
                LEFT JOIN formulation_component fc ON fc.formulation_id = f.formulation_id
                LEFT JOIN active_moiety m ON m.moiety_id = fc.moiety_id
                LEFT JOIN manufactured_product_variant v ON v.formulation_id = f.formulation_id
                LEFT JOIN legacy_name_alias a ON (
                    (a.target_type = 'FORMULATION' AND a.target_id = f.formulation_id)
                    OR (a.target_type = 'MOIETY' AND a.target_id = fc.moiety_id)
                    OR (a.target_type = 'VARIANT' AND a.target_id = v.variant_id)
                )
                WHERE f.deprecated_at IS NULL AND (
                    f.generic_name_zh LIKE ? OR f.generic_name_en LIKE ?
                    OR m.canonical_name_zh LIKE ? OR m.canonical_name_en LIKE ?
                    OR v.brand_name_zh LIKE ? OR v.approval_number LIKE ?
                    OR a.alias_normalized LIKE ?
                )
                ORDER BY f.generic_name_zh ASC
                LIMIT ?
            """.trimIndent()
            queryFormulations(
                db,
                sql,
                arrayOf(like, like, like, like, like, like, "%$normAlias%", safeLimit.toString())
            )
        }

    override suspend fun getFormulationDetail(formulationId: String): ClinicalFormulationDetailDto? =
        withContext(Dispatchers.IO) {
            val db = openReadOnly() ?: return@withContext null
            val formulation = queryFormulations(
                db,
                "SELECT $FORMULATION_COLS FROM clinical_formulation WHERE formulation_id = ? LIMIT 1",
                arrayOf(formulationId)
            ).firstOrNull() ?: return@withContext null

            val components = queryComponents(db, formulationId)
            val moietyIds = components.map { it.moietyId }.distinct()
            val moieties = queryMoietiesByIds(db, moietyIds)
            val metabolites = queryMetabolitesByParentIds(db, moietyIds)
            val variants = queryVariants(
                db,
                "SELECT $VARIANT_COLS FROM manufactured_product_variant WHERE formulation_id = ? " +
                    "ORDER BY origin_type ASC, variant_id ASC",
                arrayOf(formulationId)
            )
            ClinicalFormulationDetailDto(
                formulation = formulation,
                components = components,
                moieties = moieties,
                activeMetabolites = metabolites,
                variants = variants
            )
        }

    override suspend fun getVariantById(variantId: String): ManufacturedProductVariantDto? =
        withContext(Dispatchers.IO) {
            val db = openReadOnly() ?: return@withContext null
            queryVariants(
                db,
                "SELECT $VARIANT_COLS FROM manufactured_product_variant WHERE variant_id = ? LIMIT 1",
                arrayOf(variantId)
            ).firstOrNull()
        }

    override suspend fun findVariantsByFormulationId(formulationId: String): List<ManufacturedProductVariantDto> =
        withContext(Dispatchers.IO) {
            val db = openReadOnly() ?: return@withContext emptyList()
            queryVariants(
                db,
                "SELECT $VARIANT_COLS FROM manufactured_product_variant WHERE formulation_id = ? " +
                    "ORDER BY origin_type ASC, variant_id ASC",
                arrayOf(formulationId)
            )
        }

    override suspend fun findVariantsByApprovalNumber(approvalNumber: String): List<ManufacturedProductVariantDto> =
        withContext(Dispatchers.IO) {
            val db = openReadOnly() ?: return@withContext emptyList()
            val norm = normalizeApprovalNumber(approvalNumber) ?: return@withContext emptyList()
            queryVariants(
                db,
                "SELECT $VARIANT_COLS FROM manufactured_product_variant " +
                    "WHERE approval_number_normalized = ? ORDER BY variant_id ASC",
                arrayOf(norm)
            )
        }

    override suspend fun findVariantsByBoxText(
        genericNameQuery: String,
        specQuery: String?,
        manufacturerQuery: String?,
        limit: Int
    ): List<ManufacturedProductVariantDto> = withContext(Dispatchers.IO) {
        val db = openReadOnly() ?: return@withContext emptyList()
        val name = genericNameQuery.trim()
        if (name.isEmpty()) return@withContext emptyList()
        val args = ArrayList<String>()
        val where = StringBuilder(
            "(f.generic_name_zh LIKE ? OR f.generic_name_en LIKE ? OR v.brand_name_zh LIKE ?)"
        )
        val likeName = "%$name%"
        args += likeName
        args += likeName
        args += likeName
        specQuery?.trim()?.takeIf { it.isNotEmpty() }?.let {
            where.append(" AND v.spec_label_zh LIKE ?")
            args += "%$it%"
        }
        manufacturerQuery?.trim()?.takeIf { it.isNotEmpty() }?.let {
            where.append(" AND v.manufacturer_zh LIKE ?")
            args += "%$it%"
        }
        args += limit.coerceIn(1, 50).toString()
        val sql = """
            SELECT $VARIANT_COLS_ALIASED
            FROM manufactured_product_variant v
            INNER JOIN clinical_formulation f ON f.formulation_id = v.formulation_id
            WHERE $where
            ORDER BY v.origin_type ASC, v.variant_id ASC
            LIMIT ?
        """.trimIndent()
        queryVariants(db, sql, args.toTypedArray())
    }

    override suspend fun resolvePackageCode(
        codeType: PackageCodeType,
        codePrefixOrGtin: String
    ): PackageCodeMappingDto? = withContext(Dispatchers.IO) {
        val db = openReadOnly() ?: return@withContext null
        val code = codePrefixOrGtin.trim()
        if (code.isEmpty()) return@withContext null
        db.rawQuery(
            "SELECT code_type, code_prefix_or_gtin, variant_id, pack_quantity " +
                "FROM package_code_mapping WHERE code_type = ? AND code_prefix_or_gtin = ? LIMIT 1",
            arrayOf(codeType.name, code)
        ).use { c ->
            if (!c.moveToFirst()) return@withContext null
            PackageCodeMappingDto(
                codeType = parseEnum(c.getString(0), PackageCodeType.EAN_13),
                codePrefixOrGtin = c.getString(1),
                variantId = c.getString(2),
                packQuantity = c.getDoubleOrNull(3)
            )
        }
    }

    override suspend fun resolveLegacySubstanceName(substanceName: String): ClinicalFormulationDto? =
        withContext(Dispatchers.IO) {
            val db = openReadOnly() ?: return@withContext null
            val norm = normalizeAlias(substanceName)
            if (norm.isEmpty()) return@withContext null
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
            for ((targetType, targetId) in targets) {
                when (targetType) {
                    "FORMULATION" -> {
                        queryFormulations(
                            db,
                            "SELECT $FORMULATION_COLS FROM clinical_formulation WHERE formulation_id = ? LIMIT 1",
                            arrayOf(targetId)
                        ).firstOrNull()?.let { return@withContext it }
                    }
                    "VARIANT" -> {
                        val variant = queryVariants(
                            db,
                            "SELECT $VARIANT_COLS FROM manufactured_product_variant WHERE variant_id = ? LIMIT 1",
                            arrayOf(targetId)
                        ).firstOrNull()
                        if (variant != null) {
                            queryFormulations(
                                db,
                                "SELECT $FORMULATION_COLS FROM clinical_formulation WHERE formulation_id = ? LIMIT 1",
                                arrayOf(variant.formulationId)
                            ).firstOrNull()?.let { return@withContext it }
                        }
                    }
                    "MOIETY" -> {
                        queryFormulations(
                            db,
                            """
                            SELECT $FORMULATION_COLS_ALIASED
                            FROM clinical_formulation f
                            INNER JOIN formulation_component fc ON fc.formulation_id = f.formulation_id
                            WHERE fc.moiety_id = ?
                            ORDER BY f.is_compound ASC, f.formulation_id ASC
                            LIMIT 1
                            """.trimIndent(),
                            arrayOf(targetId)
                        ).firstOrNull()?.let { return@withContext it }
                    }
                }
            }
            null
        }

    override suspend fun findInteractionRules(
        moietyIds: Set<String>,
        pharmaClassCodes: Set<String>,
        cypSubstrateEnzymes: Set<String>
    ): List<DrugInteractionRuleDto> = withContext(Dispatchers.IO) {
        val db = openReadOnly() ?: return@withContext emptyList()
        if (moietyIds.isEmpty() && pharmaClassCodes.isEmpty() && cypSubstrateEnzymes.isEmpty()) {
            return@withContext emptyList()
        }
        val sql = """
            SELECT rule_id, subject_type, subject_id, object_type, object_id,
                   mechanism_type, enzyme_code, half_life_multiplier, active_metabolite_multiplier,
                   is_prodrug_blocked, severity_level, summary_zh, detail_zh, source_ref
            FROM drug_interaction_rule
        """.trimIndent()
        val normMoieties = moietyIds.map { it.lowercase(Locale.ROOT) }.toSet()
        val normClasses = pharmaClassCodes.map { it.uppercase(Locale.ROOT) }.toSet()
        val normCyp = cypSubstrateEnzymes.map { it.uppercase(Locale.ROOT) }.toSet()

        fun matches(type: InteractionTargetType, id: String): Boolean = when (type) {
            InteractionTargetType.MOIETY -> id.lowercase(Locale.ROOT) in normMoieties
            InteractionTargetType.PHARMA_CLASS -> id.uppercase(Locale.ROOT) in normClasses
            InteractionTargetType.CYP_SUBSTRATE -> id.uppercase(Locale.ROOT) in normCyp
        }

        val results = ArrayList<DrugInteractionRuleDto>()
        db.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) {
                val subjType = parseEnum(c.getString(1), InteractionTargetType.MOIETY)
                val subjId = c.getString(2)
                val objType = parseEnum(c.getString(3), InteractionTargetType.MOIETY)
                val objId = c.getString(4)
                if (matches(subjType, subjId) && matches(objType, objId)) {
                    results += DrugInteractionRuleDto(
                        ruleId = c.getString(0),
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
                        sourceRef = c.getStringOrNull(13)
                    )
                }
            }
        }
        results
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
                    replacedById = c.getStringOrNull(28)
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
        val placeholders = moietyIds.joinToString(",") { "?" }
        val out = ArrayList<ActiveMoietyDto>(moietyIds.size)
        db.rawQuery(
            "SELECT moiety_id, canonical_name_zh, canonical_name_en, inn_name, atc_code, " +
                "pharma_class_codes_json, receptor_profile_json, cyp450_profile_json, " +
                "reference_half_life_hours, default_washout_hours, pregnancy_lactation_warning_zh, " +
                "hepatic_renal_warning_zh, contraindication_summary_zh, deprecated_at, replaced_by_id " +
                "FROM active_moiety WHERE moiety_id IN ($placeholders)",
            moietyIds.toTypedArray()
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
                    replacedById = c.getStringOrNull(14)
                )
            }
        }
        return out
    }

    private fun queryMetabolitesByParentIds(
        db: SQLiteDatabase,
        moietyIds: List<String>
    ): List<ActiveMetaboliteDto> {
        if (moietyIds.isEmpty()) return emptyList()
        val placeholders = moietyIds.joinToString(",") { "?" }
        val out = ArrayList<ActiveMetaboliteDto>()
        db.rawQuery(
            "SELECT metabolite_id, parent_moiety_id, name_zh, name_en, pathway_enzyme, " +
                "formation_fraction, half_life_hours, tmax_hours, exposure_ratio, " +
                "potency_weight, pharmacological_role " +
                "FROM active_metabolite WHERE parent_moiety_id IN ($placeholders) ORDER BY metabolite_id ASC",
            moietyIds.toTypedArray()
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
                    replacedById = c.getStringOrNull(14)
                )
            }
        }
        return out
    }

    private fun Cursor.getStringOrNull(idx: Int): String? = if (isNull(idx)) null else getString(idx)
    private fun Cursor.getDoubleOrNull(idx: Int): Double? = if (isNull(idx)) null else getDouble(idx)
    private fun Cursor.getLongOrNull(idx: Int): Long? = if (isNull(idx)) null else getLong(idx)

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return runCatching { enumValueOf<T>(raw.trim().uppercase(Locale.ROOT)) }.getOrDefault(fallback)
    }

    companion object {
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

        fun normalizeApprovalNumber(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val cleaned = raw.trim()
                .uppercase(Locale.ROOT)
                .replace('（', '(')
                .replace('）', ')')
                .replace(Regex("[\\s\\-_()/]+"), "")
            return cleaned.ifEmpty { null }
        }

        fun normalizeAlias(raw: String): String {
            return raw.trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("[\\s\\-_/（）()\\[\\]【】,，.。]+"), "")
        }
    }
}
