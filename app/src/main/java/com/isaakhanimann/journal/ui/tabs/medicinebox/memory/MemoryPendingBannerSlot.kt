package com.isaakhanimann.journal.ui.tabs.medicinebox.memory

import androidx.compose.runtime.Composable
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem

/**
 * 药箱顶部动态待核对服药与补药预警槽位（Stage 1-C 填充，严禁修改函数签名）。
 */
@Composable
fun MemoryPendingBannerSlot(
    onOpenCheckDialog: (MedicationMemoryPendingItem) -> Unit,
    onNavigateToDrugFinder: (formulationId: String?, query: String?) -> Unit
) {
    // Stage 0 空壳槽位：等待 Stage 1-C 接入双引擎实时流
}
