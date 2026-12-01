package com.isaakhanimann.journal.ui.rescue

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.theme.horizontalPadding

/**
 * 分支 E 专属入口：数据库打开故障独立救援页。
 * Stage 0 冻结函数签名，Stage 1 仅在函数体内部填充真实恢复与导出交互。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RescueEntry(
    reason: String,
    bakFilePath: String? = null,
    onRetryOpen: () -> Unit = {}
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.rescue_title)) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = horizontalPadding, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = reason,
                style = MaterialTheme.typography.bodyMedium
            )
            if (!bakFilePath.isNullOrBlank()) {
                Text(
                    text = bakFilePath,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(onClick = onRetryOpen) {
                Text(text = stringResource(R.string.rescue_retry_action))
            }
        }
    }
}
