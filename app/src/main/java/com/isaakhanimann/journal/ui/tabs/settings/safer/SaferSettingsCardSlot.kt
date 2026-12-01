package com.isaakhanimann.journal.ui.tabs.settings.safer

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.CardWithTitle
import com.isaakhanimann.journal.ui.tabs.settings.SettingsButton

/**
 * 分支 F 专属槽位：设置页内的「安全指南」入口卡片。
 * Stage 0 冻结函数签名，Stage 1 仅在函数体内部完善样式与说明。
 */
@Composable
fun SaferSettingsCardSlot(
    onNavigateToSaferUse: () -> Unit,
    modifier: Modifier = Modifier
) {
    CardWithTitle(
        title = stringResource(R.string.settings_safer_card_title),
        innerPaddingHorizontal = 0.dp
    ) {
        SettingsButton(
            imageVector = Icons.Outlined.HealthAndSafety,
            text = stringResource(R.string.settings_safer_card_subtitle)
        ) {
            onNavigateToSaferUse()
        }
    }
}
