package com.isaakhanimann.journal.ui.tabs.medicinebox.memory

import androidx.lifecycle.ViewModel
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertDto
import com.isaakhanimann.journal.data.memory.impl.DefaultMedicationMemoryEngine
import com.isaakhanimann.journal.data.memory.impl.DefaultReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.room.v2.UserProfileDao
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import javax.inject.Inject

data class MemoryPendingBannerUiState(
    val activePendingItems: List<MedicationMemoryPendingItem> = emptyList(),
    val mutedPendingItems: List<MedicationMemoryPendingItem> = emptyList(),
    val replenishmentAlerts: List<ReplenishmentAlertDto> = emptyList()
) {
    val totalPendingCount: Int
        get() = activePendingItems.size + mutedPendingItems.size

    val hasAnyContent: Boolean
        get() = activePendingItems.isNotEmpty() ||
            mutedPendingItems.isNotEmpty() ||
            replenishmentAlerts.isNotEmpty()
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MemoryPendingBannerViewModel @Inject constructor(
    private val memoryEngine: DefaultMedicationMemoryEngine,
    private val replenishmentEngine: DefaultReplenishmentMemoryEngine,
    private val userProfileDao: UserProfileDao
) : ViewModel() {

    /**
     * 监听当前默认活跃成员档案的待确认服药与补药预警聚合流。
     */
    fun observeDefaultProfileBannerState(): Flow<MemoryPendingBannerUiState> {
        return userProfileDao.getActiveProfilesFlow()
            .map { profiles ->
                profiles.firstOrNull { it.isDefault }?.id
                    ?: profiles.firstOrNull()?.id
                    ?: UserProfile.DEFAULT_ID
            }
            .distinctUntilChanged()
            .flatMapLatest { profileId ->
                observeBannerState(profileId)
            }
    }

    /**
     * 监听指定 [profileId] 的待确认服药与活跃补药预警流。
     */
    fun observeBannerState(profileId: String = UserProfile.DEFAULT_ID): Flow<MemoryPendingBannerUiState> {
        return combine(
            memoryEngine.observePendingMemoryItems(profileId),
            replenishmentEngine.observeActiveAlerts(profileId)
        ) { pendingItems, alerts ->
            val (muted, active) = pendingItems.partition { it.reminderMuted }
            MemoryPendingBannerUiState(
                activePendingItems = active,
                mutedPendingItems = muted,
                replenishmentAlerts = alerts
            )
        }
    }
}
