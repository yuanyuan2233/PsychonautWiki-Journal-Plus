package com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * 国家医保服务平台官方找药 / 浏览器安全跳转与剪贴板文案工具。
 */
object MedicalInsuranceQueryIntentHelper {

    const val NHSA_OFFICIAL_BASE_URL: String = "https://fuwu.nhsa.gov.cn/nationalHallSt/#/searchMedicine"
    const val NHSA_FALLBACK_HOME_URL: String = "https://fuwu.nhsa.gov.cn/"

    fun buildCopyText(
        genericNameZh: String,
        approvalNumber: String? = null
    ): String {
        val cleanName = genericNameZh.trim()
        val cleanApproval = approvalNumber?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            cleanName.isNotEmpty() && cleanApproval != null -> "$cleanName ($cleanApproval)"
            cleanName.isNotEmpty() -> cleanName
            cleanApproval != null -> cleanApproval
            else -> ""
        }
    }

    fun buildSafeNhsaLookupUrlString(query: String?): String {
        val trimmed = query?.trim()?.takeIf { it.isNotEmpty() } ?: return NHSA_FALLBACK_HOME_URL
        val encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        return "$NHSA_OFFICIAL_BASE_URL?drugName=$encoded"
    }

    fun isAllowedHttpsUrl(url: String): Boolean =
        url.startsWith("https://fuwu.nhsa.gov.cn/", ignoreCase = true)

    fun buildSafeBrowserLookupIntent(query: String?): Intent {
        val safeUrl = buildSafeNhsaLookupUrlString(query).takeIf { isAllowedHttpsUrl(it) }
            ?: NHSA_FALLBACK_HOME_URL
        return Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun openSafeBrowserLookup(context: Context, query: String?): Boolean {
        return runCatching {
            context.startActivity(buildSafeBrowserLookupIntent(query))
            true
        }.getOrDefault(false)
    }
}
