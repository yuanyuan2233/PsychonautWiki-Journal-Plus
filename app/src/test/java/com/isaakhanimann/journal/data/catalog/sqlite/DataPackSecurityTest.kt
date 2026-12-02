package com.isaakhanimann.journal.data.catalog.sqlite

import com.isaakhanimann.journal.data.catalog.PackageCodeType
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
        assertTrue(res.errors.any { it.contains("非法探针表名或列名") })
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
}
