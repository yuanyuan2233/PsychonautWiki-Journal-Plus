package com.isaakhanimann.journal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class BackupExclusionRulesTest {

    private val expectedDomains = setOf("root", "file", "database", "sharedpref", "external")

    private fun resolveAppFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app", relativePath)
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("无法定位文件: $relativePath (当前目录=${File("").absolutePath})")
    }

    private fun parseXml(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun assertAllDomainsExcluded(container: Element, label: String) {
        val includes = container.getElementsByTagName("include")
        assertEquals("$label 不允许存在任何 <include> 规则", 0, includes.length)

        val excludes = container.getElementsByTagName("exclude")
        val excludedDomains = mutableSetOf<String>()
        for (i in 0 until excludes.length) {
            val node = excludes.item(i) as Element
            val domain = node.getAttribute("domain")
            val path = node.getAttribute("path")
            assertEquals("$label 中域 $domain 必须全域排除 path=\".\"", ".", path)
            excludedDomains.add(domain)
        }
        assertEquals("$label 必须完整覆盖全部 5 个存储域", expectedDomains, excludedDomains)
    }

    @Test
    fun backupRulesXmlExcludesAllFiveDomainsWithZeroIncludes() {
        val root = parseXml(resolveAppFile("src/main/res/xml/backup_rules.xml"))
        assertEquals("full-backup-content", root.tagName)
        assertAllDomainsExcluded(root, "backup_rules.xml")
    }

    @Test
    fun dataExtractionRulesXmlExcludesAllFiveDomainsInBothSections() {
        val root = parseXml(resolveAppFile("src/main/res/xml/data_extraction_rules.xml"))
        assertEquals("data-extraction-rules", root.tagName)

        val cloudBackupNodes = root.getElementsByTagName("cloud-backup")
        assertEquals("data_extraction_rules.xml 必须包含唯一 <cloud-backup>", 1, cloudBackupNodes.length)
        assertAllDomainsExcluded(cloudBackupNodes.item(0) as Element, "cloud-backup")

        val deviceTransferNodes = root.getElementsByTagName("device-transfer")
        assertEquals("data_extraction_rules.xml 必须包含唯一 <device-transfer>", 1, deviceTransferNodes.length)
        assertAllDomainsExcluded(deviceTransferNodes.item(0) as Element, "device-transfer")
    }

    @Test
    fun androidManifestKeepsAllowBackupFalseAndBindsExclusionXml() {
        val manifest = parseXml(resolveAppFile("src/main/AndroidManifest.xml"))
        val appNodes = manifest.getElementsByTagName("application")
        assertTrue("AndroidManifest.xml 必须存在 <application>", appNodes.length == 1)
        val appEl = appNodes.item(0) as Element
        val androidNs = "http://schemas.android.com/apk/res/android"

        assertEquals("false", appEl.getAttributeNS(androidNs, "allowBackup"))
        assertEquals("@xml/backup_rules", appEl.getAttributeNS(androidNs, "fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", appEl.getAttributeNS(androidNs, "dataExtractionRules"))
    }
}
