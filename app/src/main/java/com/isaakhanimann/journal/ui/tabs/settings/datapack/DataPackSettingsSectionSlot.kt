package com.isaakhanimann.journal.ui.tabs.settings.datapack

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Outbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.CardWithTitle
import com.isaakhanimann.journal.ui.tabs.settings.SettingsButton

/**
 * 设置页数据包、纯离线模式、区域预设与本地草稿箱区块槽位（Stage 1-F 填充，严禁修改签名）。
 */
@Composable
fun DataPackSettingsSectionSlot(
    onNavigateToDataPackManage: () -> Unit,
    onNavigateToAnonymousOutbox: () -> Unit
) {
    CardWithTitle(
        title = stringResource(R.string.settings_datapack_section_title),
        innerPaddingHorizontal = 0.dp
    ) {
        SettingsButton(
            imageVector = Icons.Outlined.CloudDownload,
            text = stringResource(R.string.settings_datapack_manage_title),
            onClick = onNavigateToDataPackManage
        )
        HorizontalDivider()
        SettingsButton(
            imageVector = Icons.Outlined.Outbox,
            text = stringResource(R.string.settings_datapack_outbox_title),
            onClick = onNavigateToAnonymousOutbox
        )
    }
}
