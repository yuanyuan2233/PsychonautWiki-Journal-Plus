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
import kotlinx.serialization.Serializable

@Serializable
data class ImportSkipReportItem(
    val section: String,
    val index: Int,
    val reason: String
)

/**
 * 备份导入逐条容错跳过报告弹窗冻结槽位（Stage 1-E 扩展详尽分组展示，严禁修改签名）。
 */
@Composable
fun ImportSkipReportDialog(
    items: List<ImportSkipReportItem>,
    onDismiss: () -> Unit
) {
    if (items.isEmpty()) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.import_skip_report_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items.take(8).forEach { item ->
                    Text(
                        text = "[${item.section}#${item.index}] ${item.reason}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.import_skip_report_ok))
            }
        }
    )
}
