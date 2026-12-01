package com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap

import com.isaakhanimann.journal.data.room.v2.AnonymousContributionOutbox
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class DrugMapContributionType(val wireValue: String) {
    PHARMACY_STOCK_SIGHTING("PHARMACY_STOCK_SIGHTING"),
    DRUG_SPEC_CORRECTION("DRUG_SPEC_CORRECTION")
}

enum class AvailabilitySightingTag(val wireValue: String) {
    IN_STOCK("IN_STOCK"),
    PRESCRIPTION_REQUIRED("PRESCRIPTION_REQUIRED"),
    CONTROLLED_PSYCH_II("CONTROLLED_PSYCH_II"),
    OUT_OF_STOCK("OUT_OF_STOCK")
}

data class DrugMapContributionFormInput(
    val contributionType: DrugMapContributionType,
    val regionCode: String,
    val pharmacyId: String? = null,
    val pharmacyNameZh: String? = null,
    val conceptId: String? = null,
    val genericNameZh: String? = null,
    val variantId: String? = null,
    val approvalNumber: String? = null,
    val specLabelZh: String? = null,
    val availabilityTag: AvailabilitySightingTag = AvailabilitySightingTag.IN_STOCK,
    val noteZh: String? = null,
    val saveAsDraftOnly: Boolean = false
)

/**
 * 脱敏众包上报载荷构造器与隐私边界校验器。
 *
 * 硬性约束：
 * 1. 生成标准 UUID（clientDraftUuid）。
 * 2. 时间戳按天粗化（createdAtEpochDay = LocalDate.now().toEpochDay()）。
 * 3. payloadJson 中严禁包含 profileId、个人服药外键或精确毫秒时间戳。
 */
object DrugMapContributionSanitizer {

    private val compactJson = Json { prettyPrint = false }

    val FORBIDDEN_PRIVACY_KEYS: Set<String> = setOf(
        "profileId",
        "profile_id",
        "experienceId",
        "experience_id",
        "ingestionId",
        "ingestion_id",
        "userName",
        "user_name",
        "deviceId",
        "device_id",
        "exactTimestampMillis",
        "exact_timestamp_millis",
        "updatedAt",
        "updated_at"
    )

    fun resolveOutboxStatus(
        isPureOfflineEnabled: Boolean,
        saveAsDraftOnly: Boolean
    ): String {
        return when {
            saveAsDraftOnly -> "DRAFT"
            isPureOfflineEnabled -> "BLOCKED_OFFLINE"
            else -> "QUEUED"
        }
    }

    fun buildSanitizedOutboxDraft(
        input: DrugMapContributionFormInput,
        isPureOfflineEnabled: Boolean,
        draftUuid: String = UUID.randomUUID().toString(),
        currentDate: LocalDate = LocalDate.now()
    ): AnonymousContributionOutbox {
        val cleanRegion = input.regionCode.trim().ifEmpty { "cn-shanghai" }
        val cleanPharmacyId = input.pharmacyId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPharmacyName = input.pharmacyNameZh?.trim()?.takeIf { it.isNotEmpty() }
        val cleanConceptId = input.conceptId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanGenericName = input.genericNameZh?.trim()?.takeIf { it.isNotEmpty() }
        val cleanVariantId = input.variantId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanApprovalNumber = input.approvalNumber?.trim()?.takeIf { it.isNotEmpty() }
        val cleanSpecLabel = input.specLabelZh?.trim()?.takeIf { it.isNotEmpty() }
        val cleanNote = input.noteZh?.trim()?.takeIf { it.isNotEmpty() }
        val epochDay = currentDate.toEpochDay()
        val status = resolveOutboxStatus(
            isPureOfflineEnabled = isPureOfflineEnabled,
            saveAsDraftOnly = input.saveAsDraftOnly
        )

        val jsonObject = buildJsonObject {
            put("schema_version", JsonPrimitive(1))
            put("client_draft_uuid", JsonPrimitive(draftUuid))
            put("contribution_type", JsonPrimitive(input.contributionType.wireValue))
            put("region_code", JsonPrimitive(cleanRegion))
            put("created_at_epoch_day", JsonPrimitive(epochDay))
            put("zero_pii_declaration", JsonPrimitive(true))
            cleanPharmacyId?.let { put("pharmacy_id", JsonPrimitive(it)) }
            cleanPharmacyName?.let { put("pharmacy_name_zh", JsonPrimitive(it)) }
            cleanConceptId?.let { put("concept_id", JsonPrimitive(it)) }
            cleanGenericName?.let { put("generic_name_zh", JsonPrimitive(it)) }
            cleanVariantId?.let { put("variant_id", JsonPrimitive(it)) }
            cleanApprovalNumber?.let { put("approval_number", JsonPrimitive(it)) }
            cleanSpecLabel?.let { put("spec_label_zh", JsonPrimitive(it)) }
            if (input.contributionType == DrugMapContributionType.PHARMACY_STOCK_SIGHTING) {
                put("availability_tag", JsonPrimitive(input.availabilityTag.wireValue))
            }
            cleanNote?.let { put("note_zh", JsonPrimitive(it)) }
        }

        return AnonymousContributionOutbox(
            clientDraftUuid = draftUuid,
            contributionType = input.contributionType.wireValue,
            regionCode = cleanRegion,
            pharmacyId = cleanPharmacyId,
            conceptId = cleanConceptId,
            variantId = cleanVariantId,
            payloadJson = compactJson.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), jsonObject),
            status = status,
            createdAtEpochDay = epochDay,
            updatedAt = Instant.ofEpochSecond(epochDay * 86_400L)
        )
    }

    fun containsForbiddenPrivacyField(payloadJson: String): Boolean {
        val lower = payloadJson.lowercase()
        return FORBIDDEN_PRIVACY_KEYS.any { key ->
            lower.contains("\"${key.lowercase()}\"")
        }
    }
}
