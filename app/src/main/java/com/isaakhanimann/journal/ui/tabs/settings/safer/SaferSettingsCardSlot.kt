package com.isaakhanimann.journal.ui.tabs.settings.safer

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.CardWithTitle
import com.isaakhanimann.journal.ui.tabs.settings.SettingsButton

/**
 * 原底部「安全」Tab 无损迁入设置页后的入口卡片槽位（Stage 1-F 完善文案与说明，严禁修改签名）。
 */
@Composable
fun SaferSettingsCardSlot(
    onNavigateToSaferUse: () -> Unit
) {
    CardWithTitle(
        title = stringResource(R.string.settings_safer_section_title),
        innerPaddingHorizontal = 0.dp
    ) {
        SettingsButton(
            imageVector = Icons.Outlined.HealthAndSafety,
            text = stringResource(R.string.settings_safer_card_title),
            onClick = onNavigateToSaferUse
        )
    }
}
