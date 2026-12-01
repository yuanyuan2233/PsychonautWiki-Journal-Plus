package com.isaakhanimann.journal.ui.tabs.medicinebox.memory

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 分支 C 专属槽位：药箱主页顶部的待核对服药与补药预警横幅。
 * Stage 0 冻结函数签名，Stage 1 仅在函数体内部填充真实实现，严禁修改参数列表。
 */
@Composable
fun MemoryPendingBannerSlot(
    profileId: String,
    onOpenCheckDialog: (occurrenceId: Int) -> Unit,
    onNavigateToDrugMap: (conceptId: String?, query: String?) -> Unit,
    modifier: Modifier = Modifier
) {
    Spacer(modifier = modifier)
}
