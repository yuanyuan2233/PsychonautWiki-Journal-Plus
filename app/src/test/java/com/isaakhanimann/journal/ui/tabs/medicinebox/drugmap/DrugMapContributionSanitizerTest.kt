package com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap

import com.isaakhanimann.journal.data.map.local.ShanghaiExampleDataset
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.UUID

class DrugMapContributionSanitizerTest {

    @Test
    fun statusMappingRespectsPureOfflineAndDraftFlag() {
        assertEquals("DRAFT", DrugMapContributionSanitizer.resolveOutboxStatus(isPureOfflineEnabled = true, saveAsDraftOnly = true))
        assertEquals("DRAFT", DrugMapContributionSanitizer.resolveOutboxStatus(isPureOfflineEnabled = false, saveAsDraftOnly = true))
        assertEquals("BLOCKED_OFFLINE", DrugMapContributionSanitizer.resolveOutboxStatus(isPureOfflineEnabled = true, saveAsDraftOnly = false))
        assertEquals("QUEUED", DrugMapContributionSanitizer.resolveOutboxStatus(isPureOfflineEnabled = false, saveAsDraftOnly = false))
    }

    @Test
    fun sanitizedPayloadHasUuidCoarseEpochDayAndZeroPiiOrMillis() {
        val fixedDate = LocalDate.of(2026, 12, 2)
        val input = DrugMapContributionFormInput(
            contributionType = DrugMapContributionType.PHARMACY_STOCK_SIGHTING,
            regionCode = ShanghaiExampleDataset.DEFAULT_REGION_CODE,
            pharmacyId = ShanghaiExampleDataset.UUID_BAOSHAN_TCM_WM,
            pharmacyNameZh = "上海市宝山区中西医结合医院",
            conceptId = ShanghaiExampleDataset.MIDAZOLAM_CONCEPT_ID,
            genericNameZh = ShanghaiExampleDataset.MIDAZOLAM_GENERIC_NAME_ZH,
            approvalNumber = ShanghaiExampleDataset.MIDAZOLAM_APPROVAL_NUMBER,
            availabilityTag = AvailabilitySightingTag.CONTROLLED_PSYCH_II,
            noteZh = "门诊可开具",
            saveAsDraftOnly = false
        )

        val outbox = DrugMapContributionSanitizer.buildSanitizedOutboxDraft(
            input = input,
            isPureOfflineEnabled = true,
            currentDate = fixedDate
        )

        // 验证 UUID 合法
        val parsedUuid = UUID.fromString(outbox.clientDraftUuid)
        assertEquals(outbox.clientDraftUuid, parsedUuid.toString())
        assertEquals("BLOCKED_OFFLINE", outbox.status)
        assertEquals(fixedDate.toEpochDay(), outbox.createdAtEpochDay)

        // 验证脱敏 JSON 不含 profileId / 个人外键 / 精确毫秒时间戳
        assertFalse(DrugMapContributionSanitizer.containsForbiddenPrivacyField(outbox.payloadJson))
        val json = JSONObject(outbox.payloadJson)
        assertFalse(json.has("profileId"))
        assertFalse(json.has("profile_id"))
        assertFalse(json.has("experienceId"))
        assertFalse(json.has("ingestionId"))
        assertFalse(json.has("exactTimestampMillis"))
        assertFalse(json.has("updatedAt"))
        assertEquals(fixedDate.toEpochDay(), json.getLong("created_at_epoch_day"))
        assertEquals(outbox.clientDraftUuid, json.getString("client_draft_uuid"))
        assertTrue(json.getBoolean("zero_pii_declaration"))

        // 断言 JSON 所有数值字段均非 13 位毫秒时间戳
        val keys = json.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = json.optLong(k, -1L)
            if (v > 0L) {
                assertTrue("字段 $k 不得为毫秒级时间戳: $v", v < 1_000_000_000_000L)
            }
        }
    }

    @Test
    fun specCorrectionDraftOmitsAvailabilityTagAndUsesQueuedWhenOnline() {
        val fixedDate = LocalDate.of(2026, 12, 2)
        val outbox = DrugMapContributionSanitizer.buildSanitizedOutboxDraft(
            input = DrugMapContributionFormInput(
                contributionType = DrugMapContributionType.DRUG_SPEC_CORRECTION,
                regionCode = "cn-shanghai",
                pharmacyId = ShanghaiExampleDataset.UUID_HONGKOU_JIANGWAN,
                pharmacyNameZh = "上海市虹口区江湾医院",
                conceptId = ShanghaiExampleDataset.MIDAZOLAM_CONCEPT_ID,
                genericNameZh = "马来酸咪达唑仑片",
                specLabelZh = "15mg×10片/盒",
                saveAsDraftOnly = false
            ),
            isPureOfflineEnabled = false,
            currentDate = fixedDate
        )

        assertEquals("QUEUED", outbox.status)
        assertEquals("DRUG_SPEC_CORRECTION", outbox.contributionType)
        val json = JSONObject(outbox.payloadJson)
        assertFalse(json.has("availability_tag"))
        assertEquals("15mg×10片/盒", json.getString("spec_label_zh"))
        assertFalse(DrugMapContributionSanitizer.containsForbiddenPrivacyField(outbox.payloadJson))
    }
}
