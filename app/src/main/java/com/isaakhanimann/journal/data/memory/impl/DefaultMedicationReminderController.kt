package com.isaakhanimann.journal.data.memory.impl

import android.content.Context
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.i18n.UiText
import com.isaakhanimann.journal.data.memory.MedicationReminderController
import com.isaakhanimann.journal.data.room.experiences.RoutineDao
import com.isaakhanimann.journal.ui.tabs.settings.combinations.UserPreferences
import com.isaakhanimann.journal.ui.utils.asString
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 格式化后的系统通知文案（支持锁屏隐身模式隐藏药名与剂量）。
 */
data class FormattedReminderNotification(
    val title: String,
    val body: String,
    val isDiscreet: Boolean,
    val titleUiText: UiText = UiText.Literal(title),
    val bodyUiText: UiText = UiText.Literal(body)
)

/**
 * 三级静音（单次 / 计划限时 / 成员全局限时）与锁屏隐身通知控制器真实实现。
 *
 * - 单次 occurrence 静音：直接调用 [RoutineDao.setOccurrenceReminderMuted] 原地 UPDATE，零 CASCADE 风险；
 * - 计划级 / 成员全局限时静音：经由 [MemoryMutePreferencesStore] 持久化，不修改 Room 冻结表结构；
 * - 隐身通知偏好：委托给 [UserPreferences]；
 * - 所有静音与隐身操作严格与服药记忆 8 态正交，永不篡改记忆状态。
 */
@Singleton
class DefaultMedicationReminderController private constructor(
    private val routineDao: RoutineDao,
    private val muteStore: MemoryMutePreferencesStore,
    private val discreetStore: DiscreetPreferenceBackend,
    private val appContext: Context? = null
) : MedicationReminderController {

    @Inject
    constructor(
        @ApplicationContext appContext: Context,
        routineDao: RoutineDao,
        muteStore: MemoryMutePreferencesStore,
        userPreferences: UserPreferences
    ) : this(
        routineDao = routineDao,
        muteStore = muteStore,
        discreetStore = UserPreferencesDiscreetBackend(userPreferences),
        appContext = appContext
    )

    /**
     * 供纯 JVM 单元测试使用的构造函数（不依赖 Android DataStore/UserPreferences）。
     */
    constructor(
        routineDao: RoutineDao,
        muteStore: MemoryMutePreferencesStore = MemoryMutePreferencesStore.inMemory(),
        initialDiscreetEnabled: Boolean = false
    ) : this(
        routineDao = routineDao,
        muteStore = muteStore,
        discreetStore = InMemoryDiscreetBackend(initialDiscreetEnabled),
        appContext = null
    )

    private val _stateVersion = MutableStateFlow(0L)
    val stateVersion: StateFlow<Long> = _stateVersion.asStateFlow()

    override val isDiscreetNotificationEnabledFlow: Flow<Boolean>
        get() = discreetStore.flow

    override suspend fun setDiscreetNotificationEnabled(enabled: Boolean) {
        discreetStore.set(enabled)
        notifyChanged()
    }

    override suspend fun muteOccurrence(occurrenceId: Int, muted: Boolean) {
        routineDao.setOccurrenceReminderMuted(id = occurrenceId, muted = muted)
        notifyChanged()
    }

    override suspend fun muteScheduleUntil(scheduleId: Int, mutedUntilEpochMillis: Long?) {
        muteStore.setScheduleMutedUntil(scheduleId, mutedUntilEpochMillis)
        notifyChanged()
    }

    override suspend fun muteProfileGloballyUntil(profileId: String, mutedUntilEpochMillis: Long?) {
        muteStore.setProfileMutedUntil(profileId, mutedUntilEpochMillis)
        notifyChanged()
    }

    override suspend fun isReminderMuted(
        occurrenceId: Int,
        scheduleId: Int,
        profileId: String,
        nowEpochMillis: Long
    ): Boolean {
        val occurrence = routineDao.getOccurrenceByIdAndSchedule(
            id = occurrenceId,
            scheduleId = scheduleId
        )
        if (occurrence?.reminderMuted == true) {
            return true
        }

        val scheduleMutedUntil = muteStore.getScheduleMutedUntil(scheduleId)
        if (scheduleMutedUntil != null && scheduleMutedUntil > nowEpochMillis) {
            return true
        }

        val profileMutedUntil = muteStore.getProfileMutedUntil(profileId)
        if (profileMutedUntil != null && profileMutedUntil > nowEpochMillis) {
            return true
        }

        return false
    }

    suspend fun getScheduleMutedUntil(scheduleId: Int): Long? =
        muteStore.getScheduleMutedUntil(scheduleId)

    suspend fun getProfileMutedUntil(profileId: String): Long? =
        muteStore.getProfileMutedUntil(profileId)

    fun observeScheduleMutedUntil(scheduleId: Int): Flow<Long?> =
        muteStore.observeScheduleMutedUntil(scheduleId)

    fun observeProfileMutedUntil(profileId: String): Flow<Long?> =
        muteStore.observeProfileMutedUntil(profileId)

    fun observeAllMutedSchedules(): Flow<Map<Int, Long>> =
        muteStore.observeAllMutedSchedules()

    fun observeAllMutedProfiles(): Flow<Map<String, Long>> =
        muteStore.observeAllMutedProfiles()

    /**
     * 按当前隐身偏好格式化系统提醒通知文案。
     */
    suspend fun formatNotificationTextForCurrentMode(
        substanceName: String,
        doseSummary: String? = null,
        isZh: Boolean = false
    ): FormattedReminderNotification {
        val discreet = isDiscreetNotificationEnabledFlow.first()
        return formatNotificationText(
            substanceName = substanceName,
            doseSummary = doseSummary,
            discreetEnabled = discreet,
            isZh = isZh
        )
    }

    /**
     * 格式化系统提醒通知文案：开启隐身模式时严格隐藏药名与剂量信息。
     */
    fun formatNotificationText(
        substanceName: String,
        doseSummary: String? = null,
        discreetEnabled: Boolean,
        isZh: Boolean = false
    ): FormattedReminderNotification {
        val ctx = appContext
        if (discreetEnabled) {
            val titleUi = UiText.Resource(R.string.routine_discreet_title)
            val bodyUi = UiText.Resource(R.string.routine_discreet_body)
            return FormattedReminderNotification(
                title = ctx?.let { titleUi.asString(it) } ?: "Schedule Reminder",
                body = ctx?.let { bodyUi.asString(it) }
                    ?: "You have a pending personal schedule check. Open the app to view details.",
                isDiscreet = true,
                titleUiText = titleUi,
                bodyUiText = bodyUi
            )
        }

        val cleanName = substanceName.trim()
        val itemNameArg: Any = if (cleanName.isNotEmpty()) {
            cleanName
        } else {
            UiText.Resource(R.string.memory_notif_default_item)
        }
        val cleanDose = doseSummary?.trim()?.takeIf { it.isNotEmpty() }
        val titleUi = UiText.Resource(R.string.memory_notif_title, listOf(itemNameArg))
        val bodyUi = if (cleanDose != null) {
            UiText.Resource(R.string.memory_notif_body_with_dose, listOf(cleanDose))
        } else {
            UiText.Resource(R.string.memory_notif_body_no_dose)
        }
        val fallbackName = cleanName.ifEmpty { "Scheduled Item" }
        val fallbackBody = if (cleanDose != null) {
            "Scheduled check time reached ($cleanDose). Open the app to update your log."
        } else {
            "Scheduled check time reached. Open the app to update your log."
        }
        return FormattedReminderNotification(
            title = ctx?.let { titleUi.asString(it) } ?: "Dose Memory Check: $fallbackName",
            body = ctx?.let { bodyUi.asString(it) } ?: fallbackBody,
            isDiscreet = false,
            titleUiText = titleUi,
            bodyUiText = bodyUi
        )
    }

    fun notifyChanged() {
        _stateVersion.update { it + 1L }
    }

    private interface DiscreetPreferenceBackend {
        val flow: Flow<Boolean>
        suspend fun set(enabled: Boolean)
    }

    private class UserPreferencesDiscreetBackend(
        private val userPreferences: UserPreferences
    ) : DiscreetPreferenceBackend {
        override val flow: Flow<Boolean>
            get() = userPreferences.isDiscreetNotificationsEnabledFlow

        override suspend fun set(enabled: Boolean) {
            userPreferences.saveDiscreetNotificationsEnabled(enabled)
        }
    }

    private class InMemoryDiscreetBackend(initialEnabled: Boolean) : DiscreetPreferenceBackend {
        private val state = MutableStateFlow(initialEnabled)
        override val flow: Flow<Boolean> = state.asStateFlow()
        override suspend fun set(enabled: Boolean) {
            state.value = enabled
        }
    }
}
