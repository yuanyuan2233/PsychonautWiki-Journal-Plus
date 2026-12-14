package com.isaakhanimann.journal

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 门禁单测：校验全部新增特性专属文案文件在 values / values-zh / values-zh-rCN 下 key 集合 100% 对齐。
 */
class StringResourcesParityTest {

    private val featureFiles = listOf(
        "strings_medicinebox.xml",
        "strings_memory.xml",
        "strings_prescription.xml",
        "strings_rescue_export.xml",
        "strings_datapack_settings.xml",
        "strings_pk_panorama.xml",
        "strings_i18n.xml"
    )

    private val localeDirs = listOf("values", "values-zh", "values-zh-rCN")

    private fun resolveResFile(localeDir: String, fileName: String): File {
        val relative = "src/main/res/$localeDir/$fileName"
        val candidates = listOf(File(relative), File("app", relative))
        return candidates.firstOrNull { it.isFile }
            ?: error("缺失资源文件: $relative")
    }

    private fun extractStringKeys(file: File): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val keys = LinkedHashSet<String>(nodes.length)
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            keys += el.getAttribute("name")
        }
        return keys
    }

    @Test
    fun allFiveFeatureStringXmlFilesHaveExactThreeWayKeyParity() {
        for (fileName in featureFiles) {
            val baselineKeys = extractStringKeys(resolveResFile("values", fileName))
            for (localeDir in localeDirs.drop(1)) {
                val targetKeys = extractStringKeys(resolveResFile(localeDir, fileName))
                assertEquals(
                    "$localeDir/$fileName 与 values/$fileName 的 string key 不一致",
                    baselineKeys,
                    targetKeys
                )
            }
        }
    }
}
