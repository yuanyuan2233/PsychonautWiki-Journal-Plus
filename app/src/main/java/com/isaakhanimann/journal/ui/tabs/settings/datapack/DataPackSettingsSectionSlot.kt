package com.isaakhanimann.journal.ui.tabs.settings.datapack

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Outbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.CardWithTitle
import com.isaakhanimann.journal.ui.tabs.settings.SettingsButton

/**
 * 分支 F 专属槽位：设置页内的「纯离线开关 + 云端数据包管理 + 匿名草稿箱」区块。
 * Stage 0 冻结函数签名，Stage 1 仅在函数体内部填充完整交互。
 */
@Composable
fun DataPackSettingsSectionSlot(
    onNavigateToDataPackManage: () -> Unit,
    onNavigateToAnonymousOutbox: () -> Unit,
    modifier: Modifier = Modifier
) {
    CardWithTitle(
        title = stringResource(R.string.settings_datapack_section_title),
        innerPaddingHorizontal = 0.dp
    ) {
        SettingsButton(
            imageVector = Icons.Outlined.CloudDownload,
            text = stringResource(R.string.settings_datapack_manage_title)
        ) {
            onNavigateToDataPackManage()
        }
        HorizontalDivider()
        SettingsButton(
            imageVector = Icons.Outlined.Outbox,
            text = stringResource(R.string.settings_anonymous_outbox_title)
        ) {
            onNavigateToAnonymousOutbox()
        }
    }
}
