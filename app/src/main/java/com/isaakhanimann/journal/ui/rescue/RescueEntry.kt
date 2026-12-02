package com.isaakhanimann.journal.ui.rescue

import android.content.ActivityNotFoundException
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.isaakhanimann.journal.R

/**
 * 零 Room 依赖的数据库故障独立救援页（严禁注入 AppDatabase 或任何 DAO）：
 * - 支持直接 SAF 导出迁移前 .bak 原始快照文件（若存在伴随 WAL 则自动打包 .zip）；
 * - 支持绕开 Room 使用原生 SQLiteDatabase.OPEN_READONLY + JsonWriter 流式抢救核心业务表为可读 JSON；
 * - 导出协程托管于 RescueViewModel，旋转/离开组合不中断，异常态仅展示安全文案并使用 error 色。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RescueEntry(
    reason: String,
    bakFilePath: String?,
    onRetryOpen: () -> Unit,
    rescueViewModel: RescueViewModel = viewModel()
) {
    val uiState by rescueViewModel.uiState.collectAsStateWithLifecycle()
    val sourceFile = remember(bakFilePath) {
        rescueViewModel.resolveSafeSourceFile(bakFilePath)
    }
    val hasWal = remember(sourceFile) {
        rescueViewModel.hasCompanionWal(sourceFile)
    }

    LaunchedEffect(reason) {
        if (reason.isNotBlank()) {
            Log.e("RescueEntry", "Database entered rescue mode: $reason")
        }
    }

    val exportBakLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(
            if (hasWal) "application/zip" else "application/octet-stream"
        )
    ) { uri: Uri? ->
        if (uri != null && sourceFile != null) {
            rescueViewModel.exportRawSnapshot(uri, bakFilePath)
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null && sourceFile != null) {
            rescueViewModel.salvageTablesToJson(uri, bakFilePath)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.rescue_title)) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.rescue_desc),
                style = MaterialTheme.typography.bodyMedium
            )

            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.rescue_open_failed_safe_reason),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    if (sourceFile != null) {
                        Text(
                            text = "${sourceFile.name} (${sourceFile.length() / 1024L} KB)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Button(
                onClick = {
                    val fileName = if (hasWal) {
                        "journal_rescue_snapshot.zip"
                    } else {
                        "journal_rescue_snapshot.bak"
                    }
                    try {
                        exportBakLauncher.launch(fileName)
                    } catch (e: ActivityNotFoundException) {
                        Log.w("RescueEntry", "No document creator available", e)
                    }
                },
                enabled = sourceFile != null && !uiState.isExporting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.rescue_export_bak_btn))
            }

            FilledTonalButton(
                onClick = {
                    try {
                        exportJsonLauncher.launch("journal_salvage_dump.json")
                    } catch (e: ActivityNotFoundException) {
                        Log.w("RescueEntry", "No document creator available", e)
                    }
                },
                enabled = sourceFile != null && !uiState.isExporting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.rescue_salvage_json_btn))
            }

            OutlinedButton(
                onClick = onRetryOpen,
                enabled = !uiState.isExporting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.rescue_retry_btn))
            }

            uiState.statusFeedback?.let { feedback ->
                val message = if (feedback.formatArgs.isEmpty()) {
                    stringResource(feedback.messageRes)
                } else {
                    stringResource(feedback.messageRes, *feedback.formatArgs.toTypedArray())
                }
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (feedback.isError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            }
        }
    }
}
