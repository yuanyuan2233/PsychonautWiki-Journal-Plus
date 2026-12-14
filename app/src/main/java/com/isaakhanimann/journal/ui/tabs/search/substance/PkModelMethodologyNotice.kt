/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.search.substance

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.pharma.engine.PkModelMethodology

/**
 * 药代动力学计算口径标注条（药典详情页与体验实时曲线共用）：
 * 默认以紧凑单行展示模型来源徽标，点击可展开查看「旧版等效模型（存量老物质）」与
 * 「临床房室模型（后续新增药物标准）」之间的核心算法差异与含义说明。
 */
@Composable
fun PkModelMethodologyNotice(
    methodologies: Set<PkModelMethodology>,
    isZh: Boolean,
    modifier: Modifier = Modifier,
) {
    if (methodologies.isEmpty()) return
    var expanded by remember(methodologies) { mutableStateOf(false) }

    val hasClinical = PkModelMethodology.CLINICAL_COMPARTMENT_V2 in methodologies
    val hasLegacy = PkModelMethodology.LEGACY_EQUIVALENT_V1 in methodologies ||
        PkModelMethodology.LEGACY_DURATION_FALLBACK in methodologies
    val isMixed = hasClinical && hasLegacy
    val primaryMethodology = when {
        hasClinical && !hasLegacy -> PkModelMethodology.CLINICAL_COMPARTMENT_V2
        PkModelMethodology.LEGACY_EQUIVALENT_V1 in methodologies -> PkModelMethodology.LEGACY_EQUIVALENT_V1
        else -> PkModelMethodology.LEGACY_DURATION_FALLBACK
    }
    val badgeText = when {
        isMixed -> stringResource(R.string.pk_method_mixed_badge)
        primaryMethodology == PkModelMethodology.CLINICAL_COMPARTMENT_V2 -> stringResource(R.string.pk_method_clinical_badge)
        primaryMethodology == PkModelMethodology.LEGACY_EQUIVALENT_V1 -> stringResource(R.string.pk_method_legacy_badge)
        else -> stringResource(R.string.pk_method_fallback_badge)
    }
    val containerColor = when {
        hasClinical && !hasLegacy -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        isMixed -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f)
    }
    val accentColor = when {
        hasClinical && !hasLegacy -> MaterialTheme.colorScheme.primary
        isMixed -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.secondary
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.28f)),
        modifier = modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = accentColor
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.pk_method_model_prefix, badgeText),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(if (expanded) R.string.pk_method_hide else R.string.pk_method_details),
                        style = MaterialTheme.typography.labelSmall,
                        color = accentColor
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = accentColor
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 6.dp)) {
                    if (isMixed) {
                        Text(
                            text = stringResource(R.string.pk_method_mixed_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                        Text(
                            text = stringResource(
                                R.string.pk_method_mixed_pair_format,
                                stringResource(R.string.pk_method_legacy_badge),
                                stringResource(R.string.pk_method_legacy_summary),
                                stringResource(R.string.pk_method_clinical_badge),
                                stringResource(R.string.pk_method_clinical_summary)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        val (summaryRes, detailRes) = when (primaryMethodology) {
                            PkModelMethodology.CLINICAL_COMPARTMENT_V2 ->
                                R.string.pk_method_clinical_summary to R.string.pk_method_clinical_detail
                            PkModelMethodology.LEGACY_EQUIVALENT_V1 ->
                                R.string.pk_method_legacy_summary to R.string.pk_method_legacy_detail
                            PkModelMethodology.LEGACY_DURATION_FALLBACK ->
                                R.string.pk_method_fallback_summary to R.string.pk_method_fallback_detail
                        }
                        Text(
                            text = stringResource(summaryRes),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(detailRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
