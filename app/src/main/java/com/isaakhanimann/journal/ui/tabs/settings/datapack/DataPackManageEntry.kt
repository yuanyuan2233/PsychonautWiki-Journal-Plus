package com.isaakhanimann.journal.ui.tabs.settings.datapack

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.isaakhanimann.journal.BuildConfig
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.datapack.DataPackType
import com.isaakhanimann.journal.data.datapack.InstalledDataPackState
import com.isaakhanimann.journal.data.datapack.RegionProfile
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataPackManageEntry(
    onNavigateBack: () -> Unit,
    viewModel: DataPackManageViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var pendingRemovePack by remember { mutableStateOf<InstalledDataPackState?>(null) }
    val safPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importPackFromUri(uri)
        }
    }

    pendingRemovePack?.let { targetPack ->
        AlertDialog(
            onDismissRequest = { pendingRemovePack = null },
            title = { Text(stringResource(R.string.settings_datapack_remove_confirm_title)) },
            text = {
                Text(stringResource(R.string.settings_datapack_remove_confirm_desc, targetPack.displayName))
            },
            confirmButton = {
                TextButton(
                    enabled = !uiState.isBusy,
                    onClick = {
                        pendingRemovePack = null
                        viewModel.removePack(targetPack.packId)
                    }
                ) {
                    Text(
                        text = stringResource(R.string.settings_datapack_remove_btn),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemovePack = null }) {
                    Text(stringResource(R.string.settings_outbox_cancel_btn))
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_datapack_manage_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. 隐私与纯离线控制卡
            item(key = "privacy_switches") {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = stringResource(R.string.settings_strict_offline_title),
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = stringResource(R.string.settings_strict_offline_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.isPureOfflineEnabled,
                                onCheckedChange = viewModel::setPureOfflineEnabled
                            )
                        }

                        HorizontalDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = stringResource(R.string.settings_discreet_notification_title),
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = stringResource(R.string.settings_discreet_notification_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.isDiscreetNotificationEnabled,
                                onCheckedChange = viewModel::setDiscreetNotificationEnabled
                            )
                        }
                    }
                }
            }

            // 2. 区域习惯预设（CN / GLOBAL / AUTO）
            item(key = "region_profile") {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_region_profile_title),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = stringResource(R.string.settings_region_profile_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val options = listOf(
                            RegionProfile.AUTO to stringResource(R.string.settings_region_profile_auto),
                            RegionProfile.CN to stringResource(R.string.settings_region_profile_cn),
                            RegionProfile.GLOBAL to stringResource(R.string.settings_region_profile_global)
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            options.forEachIndexed { idx, (profile, label) ->
                                SegmentedButton(
                                    selected = uiState.regionProfile == profile,
                                    onClick = { viewModel.setRegionProfile(profile) },
                                    shape = SegmentedButtonDefaults.itemShape(idx, options.size)
                                ) {
                                    Text(text = label, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // 3. 本地 SAF 导入数据包入口
            item(key = "saf_import") {
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_datapack_import_title),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = stringResource(R.string.settings_datapack_import_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (BuildConfig.DEBUG) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_datapack_allow_unsigned_debug),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                Switch(
                                    checked = uiState.allowUnsignedForDebug,
                                    enabled = !uiState.isBusy,
                                    onCheckedChange = viewModel::setAllowUnsignedForDebug
                                )
                            }
                        }
                        Button(
                            onClick = {
                                try {
                                    safPicker.launch(SUPPORTED_PACK_MIME_TYPES)
                                } catch (_: ActivityNotFoundException) {
                                    viewModel.reportNoPickerError()
                                }
                            },
                            enabled = !uiState.isBusy
                        ) {
                            if (uiState.isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.FolderOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.settings_datapack_import_action))
                        }
                        uiState.statusFeedback?.let { fb ->
                            val text = when {
                                fb.messageRes != null && fb.formatArg != null ->
                                    stringResource(fb.messageRes, fb.formatArg)
                                fb.messageRes != null ->
                                    stringResource(fb.messageRes)
                                else -> fb.rawFallbackText.orEmpty()
                            }
                            Text(
                                text = text,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (fb.isError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                    }
                }
            }

            // 4. 已激活只读数据包列表
            item(key = "installed_header") {
                val totalKb = uiState.installedPacks.sumOf { it.localSizeBytes } / 1024L
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.settings_datapack_installed_header),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "${totalKb} KB",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            items(uiState.installedPacks, key = { it.packId }) { pack ->
                InstalledPackRowCard(
                    pack = pack,
                    enabled = !uiState.isBusy,
                    onRequestRemove = { pendingRemovePack = pack }
                )
            }
        }
    }
}

@Composable
private fun InstalledPackRowCard(
    pack: InstalledDataPackState,
    enabled: Boolean,
    onRequestRemove: () -> Unit
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Storage,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val localizedPackName = when (pack.packType) {
                    DataPackType.CORE_PHARMA -> stringResource(R.string.datapack_name_core_pharma, pack.packId)
                    DataPackType.PHARMA_OVERLAY -> stringResource(R.string.datapack_name_pharma_overlay, pack.packId)
                    DataPackType.PHARMA_EXTENSION -> stringResource(R.string.datapack_name_pharma_extension, pack.packId)
                    DataPackType.REGION_PHARMACY -> stringResource(R.string.datapack_name_region_pharmacy, pack.cityCode ?: pack.packId)
                    DataPackType.OCR_MODEL -> stringResource(R.string.datapack_name_ocr_model, pack.packId)
                }
                Text(
                    text = localizedPackName,
                    style = MaterialTheme.typography.bodyMedium
                )
                val sizeText = if (pack.localSizeBytes >= 1024 * 1024) {
                    String.format(Locale.ROOT, "%.2f MB", pack.localSizeBytes / (1024.0 * 1024.0))
                } else {
                    "${(pack.localSizeBytes / 1024L).coerceAtLeast(1L)} KB"
                }
                val sourceTag = if (pack.isBuiltInFallback) {
                    stringResource(R.string.settings_datapack_tag_builtin)
                } else {
                    stringResource(R.string.settings_datapack_tag_imported)
                }
                Text(
                    text = "v${pack.installedVersion ?: 1} · $sizeText · $sourceTag",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!pack.isBuiltInFallback) {
                IconButton(
                    onClick = onRequestRemove,
                    enabled = enabled
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.settings_datapack_remove_action)
                    )
                }
            }
        }
    }
}

private val SUPPORTED_PACK_MIME_TYPES = arrayOf(
    "application/zip",
    "application/gzip",
    "application/x-gzip",
    "application/octet-stream",
    "application/vnd.sqlite3",
    "*/*"
)
