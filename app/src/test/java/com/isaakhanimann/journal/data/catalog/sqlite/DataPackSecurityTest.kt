package com.isaakhanimann.journal.data.catalog.sqlite

import com.isaakhanimann.journal.data.catalog.PackageCodeType
import com.isaakhanimann.journal.data.i18n.DomainMessageCode
import com.isaakhanimann.journal.data.inventory.DrugCodePreParser
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DataPackSecurityTest {

    @Test
    fun goldenValidatorRejectsDisallowedProbeTableAndColumn() {
        val dummyFile = File.createTempFile("golden_probe_test", ".db").apply {
            writeBytes(ByteArray(16) { 0x01 })
            deleteOnExit()
        }
        val res = SqliteGoldenPackValidator.validate(
            dbFile = dummyFile,
            expectedUserVersion = 2,
            probeTable = "sqlite_master",
            probeColumn = "name",
            goldenCheck = GoldenCheckSpecDto()
        )
        assertFalse("非法探针表 sqlite_master 必须被白名单拦截", res.isValid)
        assertTrue(DomainMessageCode.GOLDEN_PROBE_INVALID_IDENTIFIER in res.errorCodes)
        assertTrue(res.errors.any { it.contains("Invalid probe table or column") })
    }

    @Test
    fun drugCodePreParserNormalizesUpcNdcAndTraceCodesForContractAlignment() {
        val upc = DrugCodePreParser.parse("036000291452")
        assertEquals(BatchCodeType.EAN_13, upc.codeType)
        assertEquals("0036000291452", upc.lookupKey)
        assertEquals("00036000291452", upc.gtin)

        val ndc = DrugCodePreParser.parse("0069-0154-02")
        assertEquals(BatchCodeType.NDC, ndc.codeType)
        assertEquals("0069015402", ndc.lookupKey)
        assertTrue(PackageCodeType.entries.any { it.name == "NDC" })
        assertTrue(PackageCodeType.entries.any { it.name == "JAN" })

        val cn20 = DrugCodePreParser.parse("81234560000000000001")
        assertEquals(BatchCodeType.CN_TRACE_20, cn20.codeType)
        assertEquals("8123456", cn20.lookupKey)
    }

    @Test
    fun sqliteCatalogReaderSelectBuilderFallsBackToNullForLegacyV2SchemasWithoutEnColumns() {
        val legacyCols = setOf("formulation_id", "generic_name_zh", "risk_banner_zh")
        val legacyFormSql = SqliteClinicalDrugCatalogReader.buildFormulationSelectColumns(legacyCols, "f.")
        assertTrue(legacyFormSql.contains("NULL AS risk_banner_en"))
        assertFalse(legacyFormSql.contains("f.risk_banner_en"))

        val modernFormSql = SqliteClinicalDrugCatalogReader.buildFormulationSelectColumns(legacyCols + "risk_banner_en", "f.")
        assertTrue(modernFormSql.contains("f.risk_banner_en"))

        val legacyVarSql = SqliteClinicalDrugCatalogReader.buildVariantSelectColumns(emptySet(), "v.")
        assertTrue(legacyVarSql.contains("NULL AS brand_name_en"))
        assertTrue(legacyVarSql.contains("NULL AS manufacturer_en"))
        assertTrue(legacyVarSql.contains("NULL AS spec_label_en"))
        assertTrue(legacyVarSql.contains("NULL AS quantity_unit_en"))

        val modernVarCols = setOf("brand_name_en", "manufacturer_en", "spec_label_en", "quantity_unit_en")
        val modernVarSql = SqliteClinicalDrugCatalogReader.buildVariantSelectColumns(modernVarCols, "v.")
        assertTrue(modernVarSql.contains("v.brand_name_en"))
        assertTrue(modernVarSql.contains("v.quantity_unit_en"))

        val legacyMoietySql = SqliteClinicalDrugCatalogReader.buildMoietySelectColumns(emptySet())
        assertTrue(legacyMoietySql.contains("NULL AS pregnancy_lactation_warning_en"))
        assertTrue(legacyMoietySql.contains("NULL AS hepatic_renal_warning_en"))
        assertTrue(legacyMoietySql.contains("NULL AS contraindication_summary_en"))

        val legacyRuleSql = SqliteClinicalDrugCatalogReader.buildInteractionRuleSelectColumns(emptySet())
        assertTrue(legacyRuleSql.contains("NULL AS summary_en"))
        assertTrue(legacyRuleSql.contains("NULL AS detail_en"))
        assertTrue(legacyRuleSql.contains("NULL AS subject_route"))

        val modernRuleSql = SqliteClinicalDrugCatalogReader.buildInteractionRuleSelectColumns(
            setOf("summary_en", "detail_en", "subject_route")
        )
        assertTrue(modernRuleSql.contains(", summary_en, detail_en,"))
        assertFalse(modernRuleSql.contains("NULL AS summary_en"))
    }
}
