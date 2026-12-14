package com.isaakhanimann.journal

import com.isaakhanimann.journal.ui.tabs.settings.datapack.OutboxPrivacyHelper
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AuditRemediationGateTest {

    private fun resolveAppDir(): File {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Cannot locate app/src/main from ${File(".").absolutePath}")
    }

    @Test
    fun offlineOcrAndEnglishOverlayAssets_arePresentAndNonEmpty() {
        val assetsDir = File(resolveAppDir(), "assets")
        val requiredAssets = listOf(
            "PP_OCRv5_mobile_det.ncnn.bin",
            "PP_OCRv5_mobile_det.ncnn.param",
            "PP_OCRv5_mobile_rec.ncnn.bin",
            "PP_OCRv5_mobile_rec.ncnn.param",
            "Substances.json",
            "Substances.original.json",
            "pharma_packs/core-pharma-v2.db",
            "pharma_packs/manifest.json"
        )
        for (rel in requiredAssets) {
            val f = File(assetsDir, rel)
            assertTrue("内置离线资产缺失或为空：$rel", f.isFile && f.length() > 0L)
        }
    }

    @Test
    fun threeLocaleStringResources_haveExactTranslatableKeyParity() {
        val resDir = File(resolveAppDir(), "res")
        val factory = DocumentBuilderFactory.newInstance()

        fun collectKeys(localeDirName: String): Set<String> {
            val dir = File(resDir, localeDirName)
            assertTrue("Missing res/$localeDirName", dir.isDirectory)
            val keys = LinkedHashSet<String>()
            val xmlFiles = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".xml") }.orEmpty()
            for (xml in xmlFiles) {
                val doc = factory.newDocumentBuilder().parse(xml)
                val children = doc.documentElement.childNodes
                for (i in 0 until children.length) {
                    val node = children.item(i)
                    val tag = node.nodeName
                    if (tag == "string" || tag == "plurals" || tag == "string-array") {
                        val attrs = node.attributes ?: continue
                        val translatable = attrs.getNamedItem("translatable")?.nodeValue
                        if (translatable == "false") continue
                        val name = attrs.getNamedItem("name")?.nodeValue ?: continue
                        keys += name
                    }
                }
            }
            return keys
        }

        val baseKeys = collectKeys("values")
        val zhKeys = collectKeys("values-zh")
        val zhCnKeys = collectKeys("values-zh-rCN")
        assertEquals("values 与 values-zh 字符串键集合不一致", baseKeys, zhKeys)
        assertEquals("values 与 values-zh-rCN 字符串键集合不一致", baseKeys, zhCnKeys)
    }

    @Test
    fun substancesJson_hasNoPollutedUserOrBrokenCommaSplitAliases() {
        val subFile = File(resolveAppDir(), "assets/Substances.json")
        val root = JSONObject(subFile.readText(Charsets.UTF_8))
        val substances = root.getJSONArray("substances")
        val badHits = mutableListOf<String>()
        for (i in 0 until substances.length()) {
            val sub = substances.getJSONObject(i)
            val name = sub.getString("name")
            val cns = sub.optJSONArray("commonNames") ?: continue
            for (j in 0 until cns.length()) {
                val alias = cns.getString(j).trim()
                val low = alias.lowercase()
                if (low == "user" || low == "nor" || low == "n" || low == "α" ||
                    alias.endsWith("-") || alias.contains("--") || low.contains("skeletal") ||
                    alias.endsWith("-N")
                ) {
                    badHits += "$name -> '$alias'"
                }
            }
        }
        assertTrue("Substances.json 发现残余脏别名：$badHits", badHits.isEmpty())
    }

    @Test
    fun outboxPrivacyHelper_blocksSensitivePersonalKeysRecursively() {
        val clean = OutboxPrivacyHelper.auditPayloadPrivacy(
            """{"cityCode":"cn-shanghai","pharmacyId":"ph_001","hasStock":true}"""
        )
        assertTrue(clean.isClean)
        assertTrue(clean.matchedSensitiveKeys.isEmpty())

        val dirty = OutboxPrivacyHelper.auditPayloadPrivacy(
            """{"cityCode":"cn-shanghai","meta":{"profileId":"self","consumerName":"Alice"}}"""
        )
        assertFalse(dirty.isClean)
        assertEquals(listOf("profileId", "consumerName"), dirty.matchedSensitiveKeys)
    }
}
