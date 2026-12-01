package com.isaakhanimann.journal.ui.tabs.settings.export

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R

data class ImportSkipReportItem(
    val tableName: String,
    val skippedCount: Int,
    val reason: String
)

/**
 * 分支 E 专属槽位：导入 v2 降级跳过报告弹窗。
 * Stage 0 冻结函数签名，Stage 1 仅在函数体内部扩展展示细节。
 */
@Composable
fun ImportSkipReportDialog(
    items: List<ImportSkipReportItem>,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.import_skip_report_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items.forEach { item ->
                    Text(
                        text = "${item.tableName} (${item.skippedCount}): ${item.reason}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.import_skip_report_ok))
            }
        }
    )
}
