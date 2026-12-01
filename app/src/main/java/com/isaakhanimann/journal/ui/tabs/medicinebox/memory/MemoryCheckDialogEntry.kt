package com.isaakhanimann.journal.ui.tabs.medicinebox.memory

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.isaakhanimann.journal.R

/**
 * 分支 C 专属槽位：「记不清吃没吃」核对弹窗。
 * Stage 0 冻结函数签名，Stage 1 仅在函数体内部填充真实实现，严禁修改参数列表。
 */
@Composable
fun MemoryCheckDialogEntry(
    occurrenceId: Int,
    onDismiss: () -> Unit,
    onRequestBatchAdjust: (batchId: Long?) -> Unit = {},
    onResolved: () -> Unit = {}
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.memory_check_dialog_title)) },
        text = { Text(text = stringResource(R.string.memory_check_dialog_placeholder)) },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.memory_action_close))
            }
        }
    )
}
