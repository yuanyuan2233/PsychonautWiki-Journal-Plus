package com.isaakhanimann.journal.ui.tabs.settings.datapack

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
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
            else -> Unit
        }
    }
}
