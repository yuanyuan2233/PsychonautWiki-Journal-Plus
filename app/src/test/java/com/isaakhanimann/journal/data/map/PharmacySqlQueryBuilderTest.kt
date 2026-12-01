package com.isaakhanimann.journal.data.map

import com.isaakhanimann.journal.data.map.local.PharmacySqlQueryBuilder
import com.isaakhanimann.journal.data.map.local.ShanghaiExampleDataset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class PharmacySqlQueryBuilderTest {

    @Test
    fun buildQueryAssemblesAllFiltersWithEscapedLikeAndClampedLimit() {
        val filter = PharmacyQueryFilter(
            regionCode = "cn-shanghai",
            query = "100%_医保",
            conceptId = "concept_midazolam_ir_tab",
            bounds = MapCameraBounds(
                northLatitude = 31.45,
                southLatitude = 31.05,
                eastLongitude = 121.65,
                westLongitude = 121.20
            ),
            medicalInsuranceOnly = true,
            open24hOnly = true,
            limit = 9999
        )

        val built = PharmacySqlQueryBuilder.buildQuery(filter)

        assertTrue(built.sql.contains("p.region_code = ?"))
        assertTrue(built.sql.contains("p.name_zh LIKE ? ESCAPE '\\'"))
        assertTrue(built.sql.contains("EXISTS (SELECT 1 FROM pharmacy_catalog_hint h WHERE h.pharmacy_id = p.pharmacy_id AND h.concept_id = ?)"))
        assertTrue(built.sql.contains("p.latitude BETWEEN ? AND ?"))
        assertTrue(built.sql.contains("p.is_medical_insurance = 1"))
        assertTrue(built.sql.contains("p.is_24h = 1"))

        assertEquals("cn-shanghai", built.args[0])
        assertEquals("%100\\%\\_医保%", built.args[1])
        assertEquals("%100\\%\\_医保%", built.args[2])
        assertEquals("%100\\%\\_医保%", built.args[3])
        assertEquals("concept_midazolam_ir_tab", built.args[4])
        assertEquals("31.05", built.args[5])
        assertEquals("31.45", built.args[6])
        assertEquals("121.2", built.args[7])
        assertEquals("121.65", built.args[8])
        assertEquals("500", built.args.last())
    }

    @Test
    fun shanghaiConfirmedHospitalsUseValidUuidsAndWgs84Bounds() {
        val hospitals = ShanghaiExampleDataset.CONFIRMED_HOSPITALS
        assertEquals(4, hospitals.size)

        val bounds = ShanghaiExampleDataset.SHANGHAI_DEFAULT_BOUNDS
        for (poi in hospitals) {
            val parsedUuid = UUID.fromString(poi.pharmacyId)
            assertEquals(poi.pharmacyId, parsedUuid.toString())
            assertEquals("cn-shanghai", poi.regionCode)
            assertEquals(CoordinateCrs.WGS84, poi.coordinate.crs)
            assertTrue(poi.coordinate.latitude in bounds.southLatitude..bounds.northLatitude)
            assertTrue(poi.coordinate.longitude in bounds.westLongitude..bounds.eastLongitude)
            assertTrue(poi.isMedicalInsurance)

            val hints = ShanghaiExampleDataset.CONFIRMED_CATALOG_HINTS[poi.pharmacyId].orEmpty()
            assertTrue(hints.any { it.conceptId == ShanghaiExampleDataset.MIDAZOLAM_CONCEPT_ID })
        }

        val filtered = ShanghaiExampleDataset.filterShowcasePois(
            PharmacyQueryFilter(
                regionCode = "cn-shanghai",
                query = "华东",
                medicalInsuranceOnly = true
            )
        )
        assertEquals(1, filtered.size)
        assertEquals("复旦大学附属华东医院", filtered.first().nameZh)
    }
}
