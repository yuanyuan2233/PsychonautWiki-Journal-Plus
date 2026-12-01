package com.isaakhanimann.journal.ui.tabs.medicinebox.memory

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.memory.MedicationMemoryPendingItem

/**
 * 「记不清吃没吃」服药记忆核对弹窗槽位（Stage 1-C 填充，严禁修改函数签名）。
 */
@Composable
fun MemoryCheckDialogEntry(
    pendingItem: MedicationMemoryPendingItem,
    onDismiss: () -> Unit,
    onRequestBatchAdjust: (batchId: Long) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.memory_check_dialog_title)) },
        text = { Text(pendingItem.substanceName) },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.import_skip_report_ok))
            }
        }
    )
}
