package com.isaakhanimann.journal.ui.tabs.journal.routine.memory

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 分支 C 专属槽位：单次打卡的 8 态流转时间线、补服非指令风险卡与静音控制。
 * Stage 0 冻结函数签名，Stage 1 仅在函数体内部填充真实实现，严禁修改参数列表。
 */
@Composable
fun RoutineMemoryTimelineSlot(
    occurrenceId: Int,
    scheduleId: Int,
    profileId: String,
    modifier: Modifier = Modifier,
    onOpenCheckDialog: ((occurrenceId: Int) -> Unit)? = null
) {
    Spacer(modifier = modifier)
}
