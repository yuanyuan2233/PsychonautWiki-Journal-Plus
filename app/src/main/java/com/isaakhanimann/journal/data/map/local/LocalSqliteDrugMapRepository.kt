package com.isaakhanimann.journal.data.map.local

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.isaakhanimann.journal.data.datapack.DataPackManager
import com.isaakhanimann.journal.data.datapack.DataPackType
import com.isaakhanimann.journal.data.map.CoordinateCrs
import com.isaakhanimann.journal.data.map.DrugMapRepository
import com.isaakhanimann.journal.data.map.GeoCoordinate
import com.isaakhanimann.journal.data.map.MapCameraBounds
import com.isaakhanimann.journal.data.map.PharmacyCatalogHintDto
import com.isaakhanimann.journal.data.map.PharmacyPoiDto
import com.isaakhanimann.journal.data.map.PharmacyQueryFilter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 本地只读 SQLite 城市药房分片仓储实现（对应 region-pharmacy-schema-v1.sql）。
 *
 * - 对接 DataPackManager.getActivePackFilePath（及开发态兼容读取已落盘区域 .db）。
 * - 始终使用 SQLiteDatabase.OPEN_READONLY 只读打开，零写操作、零 -wal/-shm 依赖。
 * - 默认推荐城市锚定上海市（cn-shanghai）。
 */
@Singleton
class LocalSqliteDrugMapRepository private constructor(
    private val dataPackManager: DataPackManager,
    private val devDbDirectoriesProvider: () -> List<File>
) : DrugMapRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        dataPackManager: DataPackManager
    ) : this(
        dataPackManager = dataPackManager,
        devDbDirectoriesProvider = {
            listOf(
                File(context.filesDir, "datapacks"),
                File(context.filesDir, "data_packs"),
                File(context.cacheDir, "datapacks")
            )
        }
    )

    constructor(
        dataPackManager: DataPackManager,
        devDbDirectories: List<File>
    ) : this(
        dataPackManager = dataPackManager,
        devDbDirectoriesProvider = { devDbDirectories }
    )

    override val availableRegionsFlow: Flow<List<String>> =
        dataPackManager.installedPacksFlow.map { packs ->
            val fromManager = packs
                .asSequence()
                .filter { it.packType == DataPackType.REGION_PHARMACY && !it.regionCode.isNullOrBlank() }
                .mapNotNull { it.regionCode }
                .toList()
            val fromDevFiles = scanDevRegionCodes()
            val merged = (listOf(ShanghaiExampleDataset.DEFAULT_REGION_CODE) + fromManager + fromDevFiles)
                .distinct()
            merged
        }

    override suspend fun queryPharmacies(filter: PharmacyQueryFilter): List<PharmacyPoiDto> =
        withContext(Dispatchers.IO) {
            val targetRegion = filter.regionCode?.trim()?.takeIf { it.isNotEmpty() }
                ?: ShanghaiExampleDataset.DEFAULT_REGION_CODE
            val dbFile = resolveRegionDatabaseFile(targetRegion) ?: return@withContext emptyList()
            val built = PharmacySqlQueryBuilder.buildQuery(filter.copy(regionCode = targetRegion))
            openReadOnly(dbFile)?.use { db ->
                db.rawQuery(built.sql, built.args.toTypedArray()).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(cursor.toPharmacyPoiDto())
                        }
                    }
                }
            } ?: emptyList()
        }

    override suspend fun getPharmacyById(pharmacyId: String): PharmacyPoiDto? =
        withContext(Dispatchers.IO) {
            if (pharmacyId.isBlank()) return@withContext null
            for (dbFile in listAllCandidateRegionFiles()) {
                val found = openReadOnly(dbFile)?.use { db ->
                    db.rawQuery(
                        "SELECT pharmacy_id, region_code, name_zh, address_zh, district_zh, " +
                            "latitude, longitude, coordinate_crs, is_medical_insurance, is_24h, " +
                            "phone, opening_hours_zh, snapshot_date " +
                            "FROM pharmacy_poi WHERE pharmacy_id = ? LIMIT 1",
                        arrayOf(pharmacyId)
                    ).use { cursor ->
                        if (cursor.moveToFirst()) cursor.toPharmacyPoiDto() else null
                    }
                }
                if (found != null) return@withContext found
            }
            null
        }

    override suspend fun getCatalogHintsForPharmacy(pharmacyId: String): List<PharmacyCatalogHintDto> =
        withContext(Dispatchers.IO) {
            if (pharmacyId.isBlank()) return@withContext emptyList()
            for (dbFile in listAllCandidateRegionFiles()) {
                val hints = openReadOnly(dbFile)?.use { db ->
                    db.rawQuery(
                        "SELECT pharmacy_id, concept_id, variant_id, availability_tag, " +
                            "last_verified_date, source_type " +
                            "FROM pharmacy_catalog_hint WHERE pharmacy_id = ? ORDER BY concept_id ASC",
                        arrayOf(pharmacyId)
                    ).use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) {
                                add(
                                    PharmacyCatalogHintDto(
                                        pharmacyId = cursor.getString(0),
                                        conceptId = cursor.getString(1),
                                        variantId = cursor.getStringOrNull(2),
                                        availabilityTag = cursor.getString(3),
                                        lastVerifiedDate = cursor.getStringOrNull(4),
                                        sourceType = cursor.getString(5)
                                    )
                                )
                            }
                        }
                    }
                }
                if (!hints.isNullOrEmpty()) return@withContext hints
            }
            emptyList()
        }

    override suspend fun getRegionDefaultBounds(regionCode: String): MapCameraBounds? =
        withContext(Dispatchers.IO) {
            val normalized = regionCode.trim().ifEmpty { ShanghaiExampleDataset.DEFAULT_REGION_CODE }
            val dbFile = resolveRegionDatabaseFile(normalized)
            if (dbFile != null) {
                val computed = openReadOnly(dbFile)?.use { db ->
                    db.rawQuery(
                        "SELECT MAX(latitude), MIN(latitude), MAX(longitude), MIN(longitude), coordinate_crs " +
                            "FROM pharmacy_poi WHERE region_code = ?",
                        arrayOf(normalized)
                    ).use { cursor ->
                        if (cursor.moveToFirst() && !cursor.isNull(0) && !cursor.isNull(1) && !cursor.isNull(2) && !cursor.isNull(3)) {
                            MapCameraBounds(
                                northLatitude = cursor.getDouble(0),
                                southLatitude = cursor.getDouble(1),
                                eastLongitude = cursor.getDouble(2),
                                westLongitude = cursor.getDouble(3),
                                crs = parseCoordinateCrs(cursor.getStringOrNull(4))
                            )
                        } else {
                            null
                        }
                    }
                }
                if (computed != null) return@withContext computed
            }
            if (normalized == ShanghaiExampleDataset.DEFAULT_REGION_CODE) {
                ShanghaiExampleDataset.SHANGHAI_DEFAULT_BOUNDS
            } else {
                null
            }
        }

    suspend fun hasInstalledRegionPack(regionCode: String = ShanghaiExampleDataset.DEFAULT_REGION_CODE): Boolean =
        withContext(Dispatchers.IO) {
            resolveRegionDatabaseFile(regionCode) != null
        }

    private suspend fun resolveRegionDatabaseFile(regionCode: String): File? {
        val packId = "region-$regionCode"
        val activePath = dataPackManager.getActivePackFilePath(packId)
        if (!activePath.isNullOrBlank()) {
            val f = File(activePath)
            if (f.isFile && f.canRead()) return f
        }

        val installedState = dataPackManager.installedPacksFlow.first().firstOrNull {
            it.packType == DataPackType.REGION_PHARMACY &&
                (it.regionCode == regionCode || it.packId == packId) &&
                !it.localFilePath.isNullOrBlank()
        }
        installedState?.localFilePath?.let { path ->
            val f = File(path)
            if (f.isFile && f.canRead()) return f
        }

        for (dir in devDbDirectoriesProvider()) {
            if (!dir.isDirectory) continue
            val directCandidates = listOf(
                File(dir, "$packId.db"),
                File(dir, "$packId-v1.db"),
                File(dir, "$regionCode.db")
            )
            directCandidates.firstOrNull { it.isFile && it.canRead() }?.let { return it }
            dir.listFiles()?.firstOrNull { file ->
                file.isFile && file.canRead() &&
                    file.name.endsWith(".db", ignoreCase = true) &&
                    file.name.contains(regionCode, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }

    private suspend fun listAllCandidateRegionFiles(): List<File> {
        val results = linkedSetOf<File>()
        val installed = dataPackManager.installedPacksFlow.first()
        installed
            .filter { it.packType == DataPackType.REGION_PHARMACY && !it.localFilePath.isNullOrBlank() }
            .mapNotNull { File(it.localFilePath!!).takeIf { f -> f.isFile && f.canRead() } }
            .forEach { results += it }

        dataPackManager.getActivePackFilePath(ShanghaiExampleDataset.DEFAULT_REGION_PACK_ID)?.let { path ->
            File(path).takeIf { it.isFile && it.canRead() }?.let { results += it }
        }

        for (dir in devDbDirectoriesProvider()) {
            if (!dir.isDirectory) continue
            dir.listFiles()?.filter {
                it.isFile && it.canRead() &&
                    it.name.endsWith(".db", ignoreCase = true) &&
                    it.name.startsWith("region", ignoreCase = true)
            }?.forEach { results += it }
        }
        return results.toList()
    }

    private fun scanDevRegionCodes(): List<String> {
        val codes = linkedSetOf<String>()
        for (dir in devDbDirectoriesProvider()) {
            if (!dir.isDirectory) continue
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith("region-") && file.name.endsWith(".db")) {
                    val stripped = file.name.removePrefix("region-").removeSuffix(".db")
                        .replace(Regex("-v\\d+$"), "")
                    if (stripped.isNotBlank()) codes += stripped
                }
            }
        }
        return codes.toList()
    }

    private fun openReadOnly(file: File): SQLiteDatabase? =
        runCatching {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        }.getOrNull()

    private fun Cursor.toPharmacyPoiDto(): PharmacyPoiDto {
        val crs = parseCoordinateCrs(getString(7))
        return PharmacyPoiDto(
            pharmacyId = getString(0),
            regionCode = getString(1),
            nameZh = getString(2),
            addressZh = getString(3),
            districtZh = getStringOrNull(4),
            coordinate = GeoCoordinate(
                latitude = getDouble(5),
                longitude = getDouble(6),
                crs = crs
            ),
            isMedicalInsurance = getInt(8) == 1,
            is24h = getInt(9) == 1,
            phone = getStringOrNull(10),
            openingHoursZh = getStringOrNull(11),
            snapshotDate = getString(12)
        )
    }

    private fun Cursor.getStringOrNull(index: Int): String? =
        if (isNull(index)) null else getString(index)

    private fun parseCoordinateCrs(raw: String?): CoordinateCrs {
        return when (raw?.trim()?.uppercase()) {
            "WGS84" -> CoordinateCrs.WGS84
            "GCJ02" -> CoordinateCrs.GCJ02
            else -> CoordinateCrs.UNKNOWN
        }
    }
}
