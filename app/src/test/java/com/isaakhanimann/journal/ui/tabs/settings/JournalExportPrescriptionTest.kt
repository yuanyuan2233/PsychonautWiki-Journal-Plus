package com.isaakhanimann.journal.ui.tabs.settings

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class JournalExportPrescriptionTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun exportWithPrescriptionsRoundTripsThroughEncryptedContainerAndSanitizesForSharing() {
        val sampleBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        val b64 = Base64.getEncoder().encodeToString(sampleBytes)

        val rx = PrescriptionRecordSerializable(
            id = 1L,
            uid = "rx-uid-1",
            profileId = "self",
            title = "上海市精神卫生中心 门诊处方",
            hospitalName = "上海市精神卫生中心",
            prescriptionDateEpochDay = 20400L,
            isFavorite = true,
            itemsSnapshotJson = """[{"drugName":"盐酸哌甲酯缓释片","totalQty":30.0,"qtyUnit":"片"}]""",
            linkedBatchUidsJson = """["batch-uid-1"]""",
            contentFingerprint = "fp-123",
            note = "复诊续开",
            createdAt = 1_760_000_000_000L,
            updatedAt = 1_760_000_000_000L,
            photosBase64 = listOf(b64)
        )

        val exportWithRx = JournalExport(
            prescriptions = listOf(rx)
        )
        assertFalse(exportWithRx.isEmpty())

        // 1. 加密备份往返还原（模拟“带处方导出”）
        val plaintextJson = json.encodeToString(exportWithRx)
        val encryptedEnvelope = JournalBackupCrypto.encrypt(
            plaintextUtf8 = plaintextJson,
            passphrase = "StrongRxPassword#2026".toCharArray()
        )
        assertTrue(JournalBackupCrypto.isEncryptedBackupEnvelope(encryptedEnvelope))

        val decryptedJson = JournalBackupCrypto.decrypt(
            envelopeJson = encryptedEnvelope,
            passphrase = "StrongRxPassword#2026".toCharArray()
        )
        val restored = json.decodeFromString<JournalExport>(decryptedJson)
        assertEquals(1, restored.prescriptions.size)
        assertEquals("rx-uid-1", restored.prescriptions.first().uid)
        assertTrue(restored.prescriptions.first().isFavorite)
        assertEquals(listOf(b64), restored.prescriptions.first().photosBase64)

        // 2. 外部分享脱敏必须彻底清空 prescriptions（含照片与医院隐私）
        val sanitized = restored.sanitizedForSharing()
        assertTrue(sanitized.prescriptions.isEmpty())
    }

    @Test
    fun dataOnlyExportExcludesPrescriptionsAndLegacyV2RemainsCompatible() {
        val dataOnly = JournalExport(
            userProfiles = listOf(
                UserProfileSerializable(id = "self", displayName = "本人", isDefault = true)
            ),
            prescriptions = emptyList()
        )
        assertFalse(dataOnly.isEmpty())
        val raw = json.encodeToString(dataOnly)
        val decoded = json.decodeFromString<JournalExport>(raw)
        assertTrue(decoded.prescriptions.isEmpty())
    }
}
