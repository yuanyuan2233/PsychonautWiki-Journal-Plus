/*
 * Copyright (c) 2026. PsychonautWiki Journal Chinese Maintenance Branch.
 */

package com.isaakhanimann.journal.ui.tabs.stats.tolerance

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 用户主观耐受自适应设置的轻量持久化存储。
 * 采用独立 SharedPreferences 隔离存储，零侵入现有 Room 数据库，避免多分支合并产生数据迁移冲突。
 */
@Singleton
class ToleranceCustomizationStore @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs: SharedPreferences = context.getSharedPreferences("tolerance_customization_prefs", Context.MODE_PRIVATE)
    private val _customizationsFlow = MutableStateFlow<Map<String, SubstanceToleranceCustomization>>(emptyMap())
    val customizationsFlow: StateFlow<Map<String, SubstanceToleranceCustomization>> = _customizationsFlow.asStateFlow()

    init {
        _customizationsFlow.value = getAllCustomizations()
    }

    /**
     * 获取指定物质的用户自定义耐受配置
     */
    fun getCustomization(substanceName: String): SubstanceToleranceCustomization? {
        val raw = prefs.getString(getKey(substanceName), null) ?: return null
        return try {
            val json = JSONObject(raw)
            val fullDays = if (json.has("fullDays") && !json.isNull("fullDays")) {
                json.getDouble("fullDays").takeIf { it.isFinite() && it >= 0.0 }
            } else null
            val zeroDays = if (json.has("zeroDays") && !json.isNull("zeroDays")) {
                json.getDouble("zeroDays").takeIf { it.isFinite() && it >= 0.0 }
            } else null
            val resetEpoch = if (json.has("manualResetEpoch") && !json.isNull("manualResetEpoch")) {
                json.getLong("manualResetEpoch")
            } else null
            val resetInstant = resetEpoch?.let { Instant.ofEpochMilli(it) }

            SubstanceToleranceCustomization(
                substanceName = substanceName,
                customFullDays = fullDays,
                customZeroDays = zeroDays,
                manualResetInstant = resetInstant
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 保存指定物质的用户自定义耐受配置
     */
    fun saveCustomization(customization: SubstanceToleranceCustomization) {
        prefs.edit().putString(getKey(customization.substanceName), serializeCustomization(customization)).apply()
        refreshFlow()
    }

    /**
     * 清除指定物质的个性化覆盖，恢复系统默认药代理论模型
     */
    fun resetToDefault(substanceName: String) {
        prefs.edit().remove(getKey(substanceName)).apply()
        refreshFlow()
    }

    /**
     * 自定义物质重命名时同步迁移耐受个性化配置键（支持大小写不敏感查找并广播流更新）
     */
    @Synchronized
    fun renameKey(oldName: String, newName: String) {
        val cleanOld = oldName.trim()
        val cleanNew = newName.trim()
        if (cleanOld.isEmpty() || cleanNew.isEmpty() || cleanOld == cleanNew) return
        val matchedOldName = prefs.all.keys
            .asSequence()
            .filter { it.startsWith(PREFIX) }
            .map { it.removePrefix(PREFIX) }
            .firstOrNull { it.trim().equals(cleanOld, ignoreCase = true) }
            ?: return
        val existing = getCustomization(matchedOldName) ?: return
        val hasTarget = prefs.all.keys
            .asSequence()
            .filter { it.startsWith(PREFIX) }
            .map { it.removePrefix(PREFIX) }
            .any { it.trim().equals(cleanNew, ignoreCase = true) && it != matchedOldName }
        val editor = prefs.edit()
        editor.remove(getKey(matchedOldName))
        if (!hasTarget) {
            editor.putString(
                getKey(cleanNew),
                serializeCustomization(existing.copy(substanceName = cleanNew))
            )
        }
        editor.apply()
        refreshFlow()
    }

    /**
     * 获取所有已个性化配置的物质映射
     */
    fun getAllCustomizations(): Map<String, SubstanceToleranceCustomization> {
        val result = mutableMapOf<String, SubstanceToleranceCustomization>()
        for ((key, value) in prefs.all) {
            if (key.startsWith(PREFIX) && value is String) {
                val substanceName = key.removePrefix(PREFIX)
                getCustomization(substanceName)?.let {
                    result[substanceName] = it
                }
            }
        }
        return result
    }

    /**
     * 导出全部自定义耐受配置列表（按物质名称排序）
     */
    fun getAllCustomizationsForExport(): List<SubstanceToleranceCustomization> {
        return getAllCustomizations()
            .values
            .sortedBy { it.substanceName }
    }

    /**
     * 同步原子替换全部自定义耐受配置（用于备份导入恢复）
     */
    @Synchronized
    fun replaceAllCustomizations(customizations: List<SubstanceToleranceCustomization>): Boolean {
        val editor = prefs.edit()
        editor.clear()
        customizations.forEach { customization ->
            if (customization.substanceName.isBlank()) return@forEach
            val validFullDays = customization.customFullDays?.takeIf { it.isFinite() && it >= 0.0 }
            val validZeroDays = customization.customZeroDays?.takeIf { it.isFinite() && it >= 0.0 }
            val resetInstant = customization.manualResetInstant
            if (validFullDays == null && validZeroDays == null && resetInstant == null) {
                return@forEach
            }
            val sanitized = SubstanceToleranceCustomization(
                substanceName = customization.substanceName,
                customFullDays = validFullDays,
                customZeroDays = validZeroDays,
                manualResetInstant = resetInstant
            )
            editor.putString(getKey(sanitized.substanceName), serializeCustomization(sanitized))
        }
        val ok = editor.commit()
        refreshFlow()
        return ok
    }

    /**
     * 同步清空全部自定义耐受配置（用于清空所有应用数据）
     */
    @Synchronized
    fun clearAllCustomizations(): Boolean {
        val ok = prefs.edit().clear().commit()
        refreshFlow()
        return ok
    }

    private fun refreshFlow() {
        _customizationsFlow.value = getAllCustomizations()
    }

    private fun serializeCustomization(customization: SubstanceToleranceCustomization): String {
        val json = JSONObject().apply {
            customization.customFullDays?.takeIf { it.isFinite() && it >= 0.0 }?.let { put("fullDays", it) }
            customization.customZeroDays?.takeIf { it.isFinite() && it >= 0.0 }?.let { put("zeroDays", it) }
            customization.manualResetInstant?.let { put("manualResetEpoch", it.toEpochMilli()) }
        }
        return json.toString()
    }

    private fun getKey(substanceName: String): String = "$PREFIX$substanceName"

    companion object {
        private const val PREFIX = "custom_tol_"
    }
}
