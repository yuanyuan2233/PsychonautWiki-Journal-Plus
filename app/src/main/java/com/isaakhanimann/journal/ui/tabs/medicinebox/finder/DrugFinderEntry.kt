package com.isaakhanimann.journal.ui.tabs.medicinebox.finder

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R

/**
 * 找药与距离比较主页冻结槽位（无 MapLibre 引擎，专注查物质 + Haversine 比距离 + 常去药房 + 外部导航 + 本地包导入）。
 * 严禁展示“有货/无货”标签与药物种类/处方/管制标注。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DrugFinderEntry(
    initialFormulationId: String?,
    initialQuery: String?,
    onNavigateBack: () -> Unit,
    onNavigateToContributionDraft: (pharmacyId: String?, formulationId: String?) -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.drug_finder_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(
                text = initialQuery ?: initialFormulationId ?: stringResource(R.string.drug_finder_placeholder_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DrugFinderContributionDraftEntry(
    pharmacyId: String?,
    formulationId: String?,
    onNavigateBack: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.drug_finder_draft_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(
                text = pharmacyId ?: formulationId ?: stringResource(R.string.drug_finder_placeholder_hint),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
