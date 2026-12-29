package com.isaakhanimann.journal.ui.tabs.settings.datapack

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

data class OutboxPrivacyAudit(
    val isClean: Boolean,
    val matchedSensitiveKeys: List<String>
)

/**
 * 匿名众包发件箱载荷隐私静态自检工具：
 * 递归扫描 JSON 键名，硬阻断包含个人档案、服药记录、日程或设备标识的载荷导出。
 */
object OutboxPrivacyHelper {

    private val jsonParser = Json {
        ignoreUnknownKeys = true
    }

    private val sensitiveFieldNamesLowercase: Set<String> = setOf(
        "profileid",
        "profile_id",
        "experienceid",
        "experience_id",
        "ingestionid",
        "ingestion_id",
        "scheduleid",
        "schedule_id",
        "occurrenceid",
        "occurrence_id",
        "consumername",
        "consumer_name",
        "username",
        "user_name",
        "deviceid",
        "device_id",
        "exacttimestampmillis",
        "exact_timestamp_millis"
    )

    private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val CN_MOBILE_REGEX = Regex("""(?<!\d)1[3-9]\d{9}(?!\d)""")
    private val CN_ID_CARD_REGEX = Regex("""(?<!\d)[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx](?!\d)""")

    fun auditItemPrivacy(targetKey: String?, payloadJson: String): OutboxPrivacyAudit {
        val matched = linkedSetOf<String>()
        val payloadAudit = auditPayloadPrivacy(payloadJson)
        matched.addAll(payloadAudit.matchedSensitiveKeys)
        val targetKeyAudit = auditTargetKeyPrivacy(targetKey)
        matched.addAll(targetKeyAudit.matchedSensitiveKeys)
        return OutboxPrivacyAudit(
            isClean = matched.isEmpty(),
            matchedSensitiveKeys = matched.toList()
        )
    }

    fun auditTargetKeyPrivacy(targetKey: String?): OutboxPrivacyAudit {
        val trimmed = targetKey?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return OutboxPrivacyAudit(isClean = true, matchedSensitiveKeys = emptyList())
        }
        val matched = linkedSetOf<String>()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val parsed = runCatching { jsonParser.parseToJsonElement(trimmed) }.getOrNull()
            if (parsed != null) {
                val jsonKeys = linkedSetOf<String>()
                collectSensitiveKeys(parsed, jsonKeys)
                jsonKeys.forEach { matched.add("targetKey:$it") }
            }
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        for (key in sensitiveFieldNamesLowercase) {
            if (lower.contains(key)) {
                matched.add("targetKey:$key")
            }
        }
        if (EMAIL_REGEX.containsMatchIn(trimmed)) {
            matched.add("targetKey:email")
        }
        if (CN_MOBILE_REGEX.containsMatchIn(trimmed)) {
            matched.add("targetKey:phone")
        }
        if (CN_ID_CARD_REGEX.containsMatchIn(trimmed)) {
            matched.add("targetKey:id_card")
        }
        return OutboxPrivacyAudit(
            isClean = matched.isEmpty(),
            matchedSensitiveKeys = matched.toList()
        )
    }

    fun auditPayloadPrivacy(rawJson: String): OutboxPrivacyAudit {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return OutboxPrivacyAudit(isClean = true, matchedSensitiveKeys = emptyList())
        }
        val matched = linkedSetOf<String>()
        val parsed = runCatching { jsonParser.parseToJsonElement(trimmed) }.getOrNull()
        if (parsed != null) {
            collectSensitiveKeys(parsed, matched)
        } else {
            val lower = trimmed.lowercase(Locale.ROOT)
            for (key in sensitiveFieldNamesLowercase) {
                if (lower.contains("\"$key\"")) {
                    matched.add(key)
                }
            }
            scanTextForPiiValues(trimmed, matched)
        }
        return OutboxPrivacyAudit(
            isClean = matched.isEmpty(),
            matchedSensitiveKeys = matched.toList()
        )
    }

    private fun collectSensitiveKeys(element: JsonElement, out: MutableSet<String>) {
        when (element) {
            is JsonObject -> {
                for ((key, value) in element) {
                    if (key.trim().lowercase(Locale.ROOT) in sensitiveFieldNamesLowercase) {
                        out.add(key)
                    }
                    collectSensitiveKeys(value, out)
                }
            }
            is JsonArray -> {
                for (item in element) {
                    collectSensitiveKeys(item, out)
                }
            }
            is JsonPrimitive -> {
                if (element.isString) {
                    scanTextForPiiValues(element.content, out)
                }
            }
        }
    }

    private fun scanTextForPiiValues(text: String, out: MutableSet<String>) {
        if (text.isBlank()) return
        if (EMAIL_REGEX.containsMatchIn(text)) {
            out.add("value:email")
        }
        if (CN_MOBILE_REGEX.containsMatchIn(text)) {
            out.add("value:phone")
        }
        if (CN_ID_CARD_REGEX.containsMatchIn(text)) {
            out.add("value:id_card")
        }
    }
}
