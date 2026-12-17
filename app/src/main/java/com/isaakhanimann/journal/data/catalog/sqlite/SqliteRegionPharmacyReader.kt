package com.isaakhanimann.journal.data.catalog.sqlite

import android.database.Cursor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class PharmacyPoiDto(
    val pharmacyId: String,
    val cityCode: String,
    val name: String,
    val address: String,
    val district: String? = null,
    val lat: Double,
    val lng: Double,
    val coordCrs: String = "WGS84",
    val isMedInsurance: Boolean = false,
    val is24h: Boolean = false,
    val phone: String? = null,
    val openHours: String? = null,
    val snapshotDate: String
)

@Serializable
data class PharmacyProductSnapshotDto(
    val pharmacyId: String,
    val formulationId: String,
    val variantId: String? = null,
    val refPriceCents: Int? = null,
    val stockStatus: String = "UNKNOWN",
    val snapshotDate: String
)

/**
 * 城市药房只读分片库原生 SQLite 读取器（对应 region-pharmacy-schema-v2.sql，严格 OPEN_READONLY）。
 * 与 [SqliteClinicalDrugCatalogReader] 统一采用 [ReadOnlySqlitePool] 读写锁连接池，
 * 避免频繁 open/close I/O 开销并根治并发 Use-After-Close 竞态。
 */
class SqliteRegionPharmacyReader(
    private val regionDbProvider: (cityCode: String) -> File?,
    private val onDiagnosticWarning: (String) -> Unit = {}
) : Closeable {

    private val pool = ReadOnlySqlitePool(onDiagnosticWarning)
    private val activeCityFiles = ConcurrentHashMap<String, File>()

    override fun close() {
        activeCityFiles.clear()
        pool.close()
    }

    private fun resolveActiveCityDb(cityCode: String): File? {
        val key = cityCode.trim().lowercase(Locale.ROOT)
        val dbFile = regionDbProvider(cityCode)?.takeIf { it.isFile && it.length() > 0L }
        if (dbFile != null) {
            activeCityFiles[key] = dbFile
        } else {
            activeCityFiles.remove(key)
        }
        pool.retainActiveFiles(activeCityFiles.values.distinct())
        return dbFile
    }

    suspend fun listPharmacies(
        cityCode: String,
        formulationId: String? = null,
        medInsuranceOnly: Boolean = false,
        open24hOnly: Boolean = false,
        query: String? = null,
        limit: Int = 100
    ): List<PharmacyPoiDto> = withContext(Dispatchers.IO) {
        val dbFile = resolveActiveCityDb(cityCode) ?: return@withContext emptyList()

        val args = ArrayList<String>()
        val where = StringBuilder("p.city_code = ?")
        args += cityCode
        if (medInsuranceOnly) where.append(" AND p.is_med_insurance = 1")
        if (open24hOnly) where.append(" AND p.is_24h = 1")
        query?.trim()?.takeIf { it.isNotEmpty() }?.let { q ->
            where.append(
                " AND (p.name LIKE ? ESCAPE '\\' OR p.address LIKE ? ESCAPE '\\' OR p.district LIKE ? ESCAPE '\\')"
            )
            val like = "%${SqliteReadOnlyUtils.escapeLikePattern(q)}%"
            args += like
            args += like
            args += like
        }

        val joinClause = if (!formulationId.isNullOrBlank()) {
            where.append(" AND s.formulation_id = ? AND s.stock_status != 'OUT_OF_STOCK'")
            args += formulationId
            "INNER JOIN pharmacy_product_snapshot s ON s.pharmacy_id = p.pharmacy_id"
        } else {
            ""
        }
        args += limit.coerceIn(1, 500).toString()

        val sql = """
            SELECT DISTINCT p.pharmacy_id, p.city_code, p.name, p.address, p.district,
                   p.lat, p.lng, p.coord_crs, p.is_med_insurance, p.is_24h,
                   p.phone, p.open_hours, p.snapshot_date
            FROM pharmacy_poi p
            $joinClause
            WHERE $where
            ORDER BY p.is_med_insurance DESC, p.pharmacy_id ASC
            LIMIT ?
        """.trimIndent()

        pool.withDatabase(dbFile) { db ->
            val out = ArrayList<PharmacyPoiDto>()
            db.rawQuery(sql, args.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    if (c.isNull(5) || c.isNull(6)) {
                        onDiagnosticWarning("Skipping pharmacy record with missing coordinates: ${c.getString(0)}")
                        continue
                    }
                    val lat = c.getDouble(5)
                    val lng = c.getDouble(6)
                    if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0) {
                        onDiagnosticWarning("Skipping pharmacy record with invalid coordinates: ${c.getString(0)} ($lat, $lng)")
                        continue
                    }
                    out += PharmacyPoiDto(
                        pharmacyId = c.getString(0),
                        cityCode = c.getString(1),
                        name = c.getString(2),
                        address = c.getString(3),
                        district = c.getStringOrNull(4),
                        lat = lat,
                        lng = lng,
                        coordCrs = c.getString(7),
                        isMedInsurance = c.getInt(8) == 1,
                        is24h = c.getInt(9) == 1,
                        phone = c.getStringOrNull(10),
                        openHours = c.getStringOrNull(11),
                        snapshotDate = c.getString(12)
                    )
                }
            }
            out
        }.orEmpty()
    }

    suspend fun getSnapshotsForPharmacy(
        cityCode: String,
        pharmacyId: String
    ): List<PharmacyProductSnapshotDto> = withContext(Dispatchers.IO) {
        val dbFile = resolveActiveCityDb(cityCode) ?: return@withContext emptyList()

        pool.withDatabase(dbFile) { db ->
            val out = ArrayList<PharmacyProductSnapshotDto>()
            db.rawQuery(
                "SELECT pharmacy_id, formulation_id, variant_id, ref_price_cents, stock_status, snapshot_date " +
                    "FROM pharmacy_product_snapshot WHERE pharmacy_id = ? ORDER BY formulation_id ASC",
                arrayOf(pharmacyId)
            ).use { c ->
                while (c.moveToNext()) {
                    out += PharmacyProductSnapshotDto(
                        pharmacyId = c.getString(0),
                        formulationId = c.getString(1),
                        variantId = c.getStringOrNull(2),
                        refPriceCents = if (c.isNull(3)) null else c.getInt(3),
                        stockStatus = c.getString(4),
                        snapshotDate = c.getString(5)
                    )
                }
            }
            out
        }.orEmpty()
    }

    private fun Cursor.getStringOrNull(idx: Int): String? = if (isNull(idx)) null else getString(idx)
}
