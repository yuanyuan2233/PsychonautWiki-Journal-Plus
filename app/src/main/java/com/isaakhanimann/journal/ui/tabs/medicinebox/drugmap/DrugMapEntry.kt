package com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
 * 分支 D 专属入口：MapLibre 云端药物地图页。
 * Stage 0 冻结函数签名，Stage 1 仅在函数体内部填充真实实现。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DrugMapEntry(
    initialConceptId: String? = null,
    initialQuery: String? = null,
    onNavigateBack: () -> Unit,
    onNavigateToContributionDraft: (pharmacyId: String?, conceptId: String?) -> Unit = { _, _ -> }
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.drugmap_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = horizontalPadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.drugmap_stub_placeholder),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = { onNavigateToContributionDraft(null, initialConceptId) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = stringResource(R.string.drugmap_contribution_title))
            }
        }
    }
}

/**
 * 分支 D 专属入口：药房供给脱敏上报草稿页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DrugMapContributionDraftEntry(
    pharmacyId: String? = null,
    conceptId: String? = null,
    onNavigateBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.drugmap_contribution_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = horizontalPadding, vertical = 12.dp)
        ) {
            Text(
                text = stringResource(R.string.drugmap_stub_placeholder),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
