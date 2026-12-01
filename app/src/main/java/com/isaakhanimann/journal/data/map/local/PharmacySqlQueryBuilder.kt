package com.isaakhanimann.journal.data.map.local

import com.isaakhanimann.journal.data.map.PharmacyQueryFilter

/**
 * region-pharmacy-schema-v1.sql 参数化 SQL 查询拼装器（供仓储与单测复用）。
 */
data class BuiltPharmacySqlQuery(
    val sql: String,
    val args: List<String>
)

object PharmacySqlQueryBuilder {

    fun escapeLikePattern(raw: String): String {
        return raw
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
    }

    fun buildQuery(filter: PharmacyQueryFilter): BuiltPharmacySqlQuery {
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()

        filter.regionCode?.trim()?.takeIf { it.isNotEmpty() }?.let { region ->
            clauses += "p.region_code = ?"
            args += region
        }

        filter.query?.trim()?.takeIf { it.isNotEmpty() }?.let { keyword ->
            val like = "%${escapeLikePattern(keyword)}%"
            clauses += "(p.name_zh LIKE ? ESCAPE '\\' OR p.address_zh LIKE ? ESCAPE '\\' OR IFNULL(p.district_zh, '') LIKE ? ESCAPE '\\')"
            args += like
            args += like
            args += like
        }

        filter.conceptId?.trim()?.takeIf { it.isNotEmpty() }?.let { conceptId ->
            clauses += "EXISTS (SELECT 1 FROM pharmacy_catalog_hint h WHERE h.pharmacy_id = p.pharmacy_id AND h.concept_id = ?)"
            args += conceptId
        }

        filter.bounds?.let { bounds ->
            val south = minOf(bounds.southLatitude, bounds.northLatitude)
            val north = maxOf(bounds.southLatitude, bounds.northLatitude)
            val west = minOf(bounds.westLongitude, bounds.eastLongitude)
            val east = maxOf(bounds.westLongitude, bounds.eastLongitude)
            clauses += "(p.latitude BETWEEN ? AND ? AND p.longitude BETWEEN ? AND ?)"
            args += south.toString()
            args += north.toString()
            args += west.toString()
            args += east.toString()
        }

        if (filter.medicalInsuranceOnly) {
            clauses += "p.is_medical_insurance = 1"
        }

        if (filter.open24hOnly) {
            clauses += "p.is_24h = 1"
        }

        val whereClause = if (clauses.isEmpty()) "" else " WHERE ${clauses.joinToString(" AND ")}"
        val clampedLimit = filter.limit.coerceIn(1, 500)
        args += clampedLimit.toString()

        val sql = buildString {
            append(
                "SELECT p.pharmacy_id, p.region_code, p.name_zh, p.address_zh, p.district_zh, " +
                    "p.latitude, p.longitude, p.coordinate_crs, p.is_medical_insurance, p.is_24h, " +
                    "p.phone, p.opening_hours_zh, p.snapshot_date " +
                    "FROM pharmacy_poi p"
            )
            append(whereClause)
            append(" ORDER BY p.is_medical_insurance DESC, p.is_24h DESC, p.name_zh ASC LIMIT ?")
        }
        return BuiltPharmacySqlQuery(sql = sql, args = args)
    }
}
