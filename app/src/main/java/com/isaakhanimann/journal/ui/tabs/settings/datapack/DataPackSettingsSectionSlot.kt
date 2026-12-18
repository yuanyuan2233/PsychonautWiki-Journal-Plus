package com.isaakhanimann.journal.ui.tabs.settings.datapack

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.CardWithTitle
import com.isaakhanimann.journal.ui.tabs.settings.SettingsButton

/**
 * 设置页数据包与纯离线模式区块槽位。
 */
@Composable
fun DataPackSettingsSectionSlot(
    onNavigateToDataPackManage: () -> Unit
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
    }
}
