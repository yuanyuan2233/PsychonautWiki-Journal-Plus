/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.search.substance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Biotech
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.substances.classes.ActiveMetabolite
import com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics
import com.isaakhanimann.journal.data.substances.classes.ReceptorTarget
import com.isaakhanimann.journal.ui.tabs.search.SubstanceLocalizationHelper
import com.isaakhanimann.journal.ui.theme.horizontalPadding
import com.isaakhanimann.journal.ui.theme.verticalPaddingCards
import java.util.Locale
import kotlin.math.abs

/**
 * 临床药代动力学 (PK / ADME) 与药效学靶点谱 (PD) 专属展示组件：
 * 支持母体 + 活性代谢物串联链、单次/稳态双轨药代动力学曲线、
 * 临床洗脱期校准（覆盖不可逆酶抑制与长效代谢物）及受体靶点亲和力可视化。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PharmacokineticsView(
    pk: Pharmacokinetics,
    substanceName: String? = null,
) {
    val isZh = SubstanceLocalizationHelper.isChinese()

    Column {
        // 1. 原研商品名标牌 (若适用)
        if (pk.brandName != null) {
            ElevatedCard(
                modifier = Modifier
                    .padding(horizontal = horizontalPadding, vertical = verticalPaddingCards)
                    .fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.HealthAndSafety,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.pk_view_ref_brand, pk.brandName),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        // 2. 药代动力学 (PK / ADME) 核心看板
        val hasAdmeMetrics = pk.halfLife != null ||
            pk.halfLifeHours != null ||
            pk.tMax != null ||
            pk.tMaxHours != null ||
            pk.bioavailability != null ||
            pk.cypEnzymes.isNotEmpty() ||
            pk.activeMetabolites.isNotEmpty() ||
            pk.washoutHours != null ||
            pk.washoutNote != null

        if (hasAdmeMetrics) {
            SectionWithTitle(title = stringResource(R.string.pk_view_section_pk)) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = horizontalPadding, vertical = 6.dp)
                        .fillMaxWidth()
                ) {
                    if (pk.pkRole != null) {
                        PkRoleBadge(pkRole = pk.pkRole, isZh = isZh)
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    PkMetricGrid(pk = pk, isZh = isZh)
                    PkTextNotesBox(pk = pk, isZh = isZh)

                    // 活性代谢物转化链
                    if (pk.activeMetabolites.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        ActiveMetaboliteChainSection(
                            pk = pk,
                            substanceName = substanceName,
                            isZh = isZh
                        )
                    }

                    // 母体 + 活性代谢物双轨动力学演化曲线
                    if ((pk.halfLifeHours ?: 0.0) > 0.0 || (pk.resolvedEffectiveHalfLifeHours ?: 0.0) > 0.0) {
                        Spacer(modifier = Modifier.height(14.dp))
                        DualTrackPkChartSection(
                            pk = pk,
                            substanceName = substanceName,
                            isZh = isZh
                        )
                    }

                    // 体内代谢消除稳态时程预测 + 临床洗脱期
                    val effectiveHl = pk.resolvedEffectiveHalfLifeHours
                    if ((effectiveHl != null && effectiveHl > 0.0) || pk.washoutHours != null || pk.washoutNote != null) {
                        Spacer(modifier = Modifier.height(14.dp))
                        PkEliminationSection(pk = pk, effectiveHalfLifeHours = effectiveHl, isZh = isZh)
                    }

                    // CYP450 代谢酶谱芯片组
                    if (pk.cypEnzymes.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.pk_view_section_cyp),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            pk.cypEnzymes.forEach { enzyme ->
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 10.dp)
                                    ) {
                                        Text(
                                            text = enzyme,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 清除与排泄机制说明
                    if (pk.clearance != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.pk_view_clearance, pk.clearance),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }

        // 3. 药效学机制与受体靶点谱 (PD)
        if (pk.mechanismSummary != null || pk.receptorTargets.isNotEmpty()) {
            SectionWithTitle(title = stringResource(R.string.pk_view_section_pd)) {
                ReceptorTargetSection(pk = pk, isZh = isZh)
            }
        }

        // 4. 临床适应症
        if (pk.indications.isNotEmpty()) {
            SectionWithTitle(title = stringResource(R.string.pk_view_section_indications)) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = horizontalPadding, vertical = 6.dp)
                        .fillMaxWidth()
                ) {
                    pk.indications.forEach { ind ->
                        Row(
                            modifier = Modifier.padding(vertical = 3.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(top = 7.dp)
                                    .size(6.dp)
                            ) {}
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = ind,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }

        // 5. 禁忌症与用药安全警示卡片
        if (pk.contraindications.isNotEmpty()) {
            ElevatedCard(
                modifier = Modifier
                    .padding(horizontal = horizontalPadding, vertical = verticalPaddingCards)
                    .fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = horizontalPadding, vertical = 12.dp)
                        .fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.pk_view_section_contraindications),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    pk.contraindications.forEach { contra ->
                        Row(
                            modifier = Modifier.padding(vertical = 3.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .padding(top = 7.dp)
                                    .size(6.dp)
                            ) {}
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = contra,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class PkMetricSpec(
    val title: String,
    val value: String,
    val subtitle: String,
    val icon: ImageVector,
    val highlightTertiary: Boolean = false,
)

@Composable
private fun PkRoleBadge(pkRole: String, @Suppress("UNUSED_PARAMETER") isZh: Boolean) {
    val (label, containerColor, contentColor) = when (pkRole) {
        "ACTIVE_METABOLITE" -> Triple(
            stringResource(R.string.pk_view_role_active_metabolite),
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer
        )
        "PRODRUG" -> Triple(
            stringResource(R.string.pk_view_role_prodrug),
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer
        )
        "IRREVERSIBLE_PD" -> Triple(
            stringResource(R.string.pk_view_role_irreversible_pd),
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f),
            MaterialTheme.colorScheme.onErrorContainer
        )
        "DEPOT_FLIP_FLOP" -> Triple(
            stringResource(R.string.pk_view_role_depot),
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
        "EXTENDED_RELEASE" -> Triple(
            stringResource(R.string.pk_view_role_extended),
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
        "ZERO_ORDER" -> Triple(
            stringResource(R.string.pk_view_role_zero_order),
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
            MaterialTheme.colorScheme.onErrorContainer
        )
        else -> Triple(
            stringResource(R.string.pk_view_role_parent),
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
            MaterialTheme.colorScheme.onPrimaryContainer
        )
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Biotech,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = contentColor
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = contentColor
            )
        }
    }
}

@Composable
private fun PkMetricGrid(pk: Pharmacokinetics, @Suppress("UNUSED_PARAMETER") isZh: Boolean) {
    val parentHl = pk.halfLifeHours?.takeIf { it > 0.0 }
    val effHl = pk.resolvedEffectiveHalfLifeHours?.takeIf { it > 0.0 }
    val showDualHalfLife = parentHl != null && effHl != null && effHl > parentHl * 1.15

    val parentHlTitle = stringResource(if (showDualHalfLife) R.string.pk_view_metric_parent_hl else R.string.pk_view_metric_hl)
    val parentHlSub = stringResource(if (showDualHalfLife) R.string.pk_view_metric_parent_hl_sub else R.string.pk_view_metric_hl_sub)
    val parentHlValue = parentHl?.let { formatHours(it) } ?: compactMetricText(pk.halfLife.orEmpty())
    val effHlTitle = stringResource(R.string.pk_view_metric_effective_hl)
    val effHlSub = stringResource(R.string.pk_view_metric_effective_hl_sub)
    val effHlValue = effHl?.let { formatHours(it) } ?: ""
    val tmaxTitle = stringResource(R.string.pk_view_metric_tmax)
    val tmaxSub = stringResource(R.string.pk_view_metric_tmax_sub)
    val bioTitle = stringResource(R.string.pk_view_metric_bioavailability)
    val bioSub = stringResource(R.string.pk_view_metric_bioavailability_sub)

    val cards = buildList {
        if (pk.halfLife != null || parentHl != null) {
            add(
                PkMetricSpec(
                    title = parentHlTitle,
                    value = parentHlValue,
                    subtitle = parentHlSub,
                    icon = Icons.Default.Timer,
                )
            )
        }
        if (showDualHalfLife) {
            add(
                PkMetricSpec(
                    title = effHlTitle,
                    value = effHlValue,
                    subtitle = effHlSub,
                    icon = Icons.Default.Timer,
                    highlightTertiary = true,
                )
            )
        }
        if (pk.tMax != null || pk.tMaxHours != null) {
            add(
                PkMetricSpec(
                    title = tmaxTitle,
                    value = pk.tMaxHours?.let { "${formatShortNumber(it)}h" } ?: compactMetricText(pk.tMax.orEmpty()),
                    subtitle = tmaxSub,
                    icon = Icons.Default.Speed,
                )
            )
        }
        if (pk.bioavailability != null) {
            add(
                PkMetricSpec(
                    title = bioTitle,
                    value = compactMetricText(pk.bioavailability),
                    subtitle = bioSub,
                    icon = Icons.Default.Science,
                )
            )
        }
    }

    if (cards.isEmpty()) return

    val rows = if (cards.size <= 3) listOf(cards) else cards.chunked(2)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { rowCards ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                rowCards.forEach { spec ->
                    PkMetricCard(spec = spec, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun PkMetricCard(
    spec: PkMetricSpec,
    modifier: Modifier = Modifier,
) {
    val accent = if (spec.highlightTertiary) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    OutlinedCard(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        border = if (spec.highlightTertiary) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f))
        } else {
            CardDefaults.outlinedCardBorder()
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = spec.icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = accent
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = spec.value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = spec.title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = spec.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun PkTextNotesBox(pk: Pharmacokinetics, @Suppress("UNUSED_PARAMETER") isZh: Boolean) {
    val hlText = pk.halfLife?.trim().orEmpty()
    val formattedNumeric = pk.halfLifeHours?.let { formatHours(it) }
    val hlNote = if (hlText.isNotEmpty() && hlText != formattedNumeric) {
        stringResource(R.string.pk_view_note_hl, hlText)
    } else null

    val tMaxText = pk.tMax?.trim().orEmpty()
    val compactTMax = pk.tMaxHours?.let { "${formatShortNumber(it)}h" }
    val tMaxNote = if (tMaxText.isNotEmpty() && tMaxText != compactTMax) {
        stringResource(R.string.pk_view_note_tmax, tMaxText)
    } else null

    val bioText = pk.bioavailability?.trim().orEmpty()
    val bioNote = if (bioText.isNotEmpty() && bioText != compactMetricText(bioText)) {
        stringResource(R.string.pk_view_note_bioavailability, bioText)
    } else null

    val notes = listOfNotNull(hlNote, tMaxNote, bioNote)

    if (notes.isEmpty()) return

    Spacer(modifier = Modifier.height(8.dp))
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            notes.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ActiveMetaboliteChainSection(
    pk: Pharmacokinetics,
    substanceName: String?,
    isZh: Boolean,
) {
    Text(
        text = stringResource(R.string.pk_view_chain_title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold
    )
    Spacer(modifier = Modifier.height(8.dp))

    // 母体起点节点
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = substanceName ?: stringResource(R.string.pk_view_parent_fallback),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = when (pk.pkRole) {
                        "PRODRUG" -> stringResource(R.string.pk_view_chain_parent_prodrug)
                        "EXTENDED_RELEASE" -> stringResource(R.string.pk_view_chain_parent_er)
                        "ZERO_ORDER" -> stringResource(R.string.pk_view_chain_parent_zero)
                        else -> stringResource(R.string.pk_view_chain_parent_default)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            pk.halfLifeHours?.takeIf { it > 0 }?.let { hl ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primary
                ) {
                    Text(
                        text = "t½ ${formatHours(hl)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }

    pk.activeMetabolites.forEach { met ->
        MetaboliteStepCard(metabolite = met, isZh = isZh)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetaboliteStepCard(metabolite: ActiveMetabolite, isZh: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp)
    ) {
        Icon(
            imageVector = Icons.Default.ArrowDownward,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.tertiary
        )
        Spacer(modifier = Modifier.width(6.dp))
        val pathwayText = metabolite.pathway ?: stringResource(R.string.pk_view_met_pathway_fallback)
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
        ) {
            Text(
                text = pathwayText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.4f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = metabolite.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val hlBadge = metabolite.halfLifeHours?.takeIf { it > 0 }?.let { "t½ ${formatHours(it)}" }
                    ?: metabolite.halfLife
                if (hlBadge != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.tertiary
                    ) {
                        Text(
                            text = hlBadge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onTertiary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                val expBadge = metabolite.relativeExposure
                    ?: metabolite.exposureRatio?.let { r ->
                        stringResource(R.string.pk_view_met_exposure_ratio, formatShortNumber(r))
                    }
                if (expBadge != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = expBadge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            if (!metabolite.halfLife.isNullOrBlank() && metabolite.halfLifeHours != null) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = stringResource(R.string.pk_view_met_hl_label, metabolite.halfLife),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!metabolite.pharmacologicalRole.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = metabolite.pharmacologicalRole,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DualTrackPkChartSection(
    pk: Pharmacokinetics,
    substanceName: String?,
    isZh: Boolean,
) {
    var mode by remember(pk) {
        val defaultSteady = pk.pkRole == "ACTIVE_METABOLITE" || (pk.resolvedEffectiveHalfLifeHours ?: 0.0) >= 48.0
        mutableStateOf(if (defaultSteady) PkChartMode.STEADY_STATE else PkChartMode.SINGLE_DOSE)
    }

    val baseParentName = substanceName ?: stringResource(R.string.pk_view_chart_parent_short)
    val parentLabel = if (pk.pkRole == "PRODRUG") {
        stringResource(R.string.pk_view_chart_parent_prodrug, baseParentName)
    } else {
        stringResource(R.string.pk_view_chart_parent_default, baseParentName)
    }
    val totalLabel = stringResource(R.string.pk_view_chart_total_label)

    val sim = remember(pk, mode, parentLabel, totalLabel) {
        PkCurveCalculator.simulate(
            pk = pk,
            parentLabel = parentLabel,
            totalLabel = totalLabel,
            mode = mode
        )
    } ?: return

    Text(
        text = stringResource(R.string.pk_view_chart_title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold
    )
    Spacer(modifier = Modifier.height(6.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = mode == PkChartMode.SINGLE_DOSE,
            onClick = { mode = PkChartMode.SINGLE_DOSE },
            label = { Text(stringResource(R.string.pk_view_chart_single)) }
        )
        FilterChip(
            selected = mode == PkChartMode.STEADY_STATE,
            onClick = { mode = PkChartMode.STEADY_STATE },
            label = { Text(stringResource(R.string.pk_view_chart_steady)) }
        )
    }

    Spacer(modifier = Modifier.height(8.dp))

    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val metPalette = listOf(
        tertiaryColor,
        Color(0xFFE67E22),
        Color(0xFF00897B),
    )
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val steadyLineColor = MaterialTheme.colorScheme.error.copy(alpha = 0.6f)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(165.dp)
            ) {
                val padLeft = 6.dp.toPx()
                val padRight = 6.dp.toPx()
                val padTop = 10.dp.toPx()
                val padBottom = 8.dp.toPx()
                val plotW = (size.width - padLeft - padRight).coerceAtLeast(1f)
                val plotH = (size.height - padTop - padBottom).coerceAtLeast(1f)
                val horizon = sim.totalHorizonHours.coerceAtLeast(1.0)

                // 背景水平与垂直参考网格
                listOf(0f, 0.5f, 1f).forEach { frac ->
                    val y = padTop + plotH * (1f - frac)
                    drawLine(
                        color = gridColor,
                        start = Offset(padLeft, y),
                        end = Offset(padLeft + plotW, y),
                        strokeWidth = 1.dp.toPx()
                    )
                }
                listOf(0.25f, 0.5f, 0.75f).forEach { frac ->
                    val x = padLeft + plotW * frac
                    drawLine(
                        color = gridColor.copy(alpha = 0.35f),
                        start = Offset(x, padTop),
                        end = Offset(x, padTop + plotH),
                        strokeWidth = 1.dp.toPx()
                    )
                }

                // 稳态预计达成标线（保留内边距避免贴死右边框）
                sim.steadyStateHoursEstimate?.let { ssHours ->
                    if (ssHours > 0.0) {
                        val xFrac = (ssHours / horizon).toFloat().coerceIn(0.03f, 0.985f)
                        val sx = padLeft + plotW * xFrac
                        drawLine(
                            color = steadyLineColor,
                            start = Offset(sx, padTop),
                            end = Offset(sx, padTop + plotH),
                            strokeWidth = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
                        )
                    }
                }

                var metIndex = 0
                // 先绘制包络与母体，再绘制代谢物保证清晰可读
                sim.series.forEach { series ->
                    if (series.points.size < 2) return@forEach
                    val color = when {
                        series.isTotalActive -> primaryColor
                        series.isParent -> if (pk.activeMetabolites.isEmpty()) primaryColor else secondaryColor
                        else -> {
                            val c = metPalette[metIndex % metPalette.size]
                            metIndex++
                            c
                        }
                    }

                    val linePath = Path()
                    val fillPath = Path()
                    series.points.forEachIndexed { idx, (t, yNorm) ->
                        val px = padLeft + plotW * (t / horizon).toFloat().coerceIn(0f, 1f)
                        val py = padTop + plotH * (1f - yNorm.toFloat().coerceIn(0f, 1f))
                        if (idx == 0) {
                            linePath.moveTo(px, py)
                            fillPath.moveTo(px, padTop + plotH)
                            fillPath.lineTo(px, py)
                        } else {
                            linePath.lineTo(px, py)
                            fillPath.lineTo(px, py)
                        }
                        if (idx == series.points.lastIndex) {
                            fillPath.lineTo(px, padTop + plotH)
                            fillPath.close()
                        }
                    }

                    if (series.isTotalActive || (series.isParent && pk.activeMetabolites.isEmpty())) {
                        drawPath(
                            path = fillPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(color.copy(alpha = 0.22f), color.copy(alpha = 0.02f)),
                                startY = padTop,
                                endY = padTop + plotH
                            )
                        )
                    }

                    val pathEffect = when {
                        series.isParent && pk.pkRole == "PRODRUG" -> PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                        series.isTotalActive -> null
                        else -> null
                    }
                    val strokeW = when {
                        series.isTotalActive -> 2.8.dp.toPx()
                        series.isMetabolite -> 2.4.dp.toPx()
                        else -> 2.0.dp.toPx()
                    }
                    drawPath(
                        path = linePath,
                        color = color,
                        style = Stroke(
                            width = strokeW,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                            pathEffect = pathEffect
                        )
                    )
                }
            }

            // 时间横轴刻度
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "0",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = formatHours(sim.totalHorizonHours * 0.5),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = formatHours(sim.totalHorizonHours),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 曲线图例
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                var legendMetIdx = 0
                sim.series.forEach { series ->
                    val color = when {
                        series.isTotalActive -> primaryColor
                        series.isParent -> if (pk.activeMetabolites.isEmpty()) primaryColor else secondaryColor
                        else -> {
                            val c = metPalette[legendMetIdx % metPalette.size]
                            legendMetIdx++
                            c
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(width = 12.dp, height = 4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(color)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = series.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // 动力学说明脚注
            val caption = when (mode) {
                PkChartMode.SINGLE_DOSE -> when (pk.pkRole) {
                    "ZERO_ORDER" -> stringResource(R.string.pk_view_chart_caption_zero_order)
                    "EXTENDED_RELEASE" -> stringResource(R.string.pk_view_chart_caption_er)
                    else -> stringResource(R.string.pk_view_chart_caption_single)
                }
                PkChartMode.STEADY_STATE -> {
                    val tauStr = sim.dosingIntervalHours?.let { formatHours(it) } ?: "24h"
                    val ssStr = sim.steadyStateHoursEstimate?.let { formatHours(it) } ?: ""
                    stringResource(R.string.pk_view_chart_caption_steady, tauStr, ssStr)
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            PkModelMethodologyNotice(
                methodologies = setOf(sim.modelMethodology),
                isZh = isZh
            )
        }
    }
}

@Composable
private fun PkEliminationSection(
    pk: Pharmacokinetics,
    effectiveHalfLifeHours: Double?,
    @Suppress("UNUSED_PARAMETER") isZh: Boolean,
) {
    Text(
        text = stringResource(R.string.pk_view_elim_title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold
    )
    Spacer(modifier = Modifier.height(6.dp))

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            if (effectiveHalfLifeHours != null && effectiveHalfLifeHours > 0.0) {
                val parentHl = pk.halfLifeHours
                val drivenByMetabolite = parentHl != null && effectiveHalfLifeHours > parentHl * 1.15
                if (drivenByMetabolite) {
                    Text(
                        text = stringResource(R.string.pk_view_elim_driven_by_met, formatHours(effectiveHalfLifeHours)),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(
                            if (pk.pkRole == "ZERO_ORDER") R.string.pk_view_elim_stage_zero
                            else R.string.pk_view_elim_stage_first
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.pk_view_elim_remaining_col),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))

                EliminationStepRow(step = "1× t½ (${formatHours(effectiveHalfLifeHours * 1)})", percent = 50f, remaining = "50%")
                EliminationStepRow(step = "2× t½ (${formatHours(effectiveHalfLifeHours * 2)})", percent = 25f, remaining = "25%")
                EliminationStepRow(step = "3× t½ (${formatHours(effectiveHalfLifeHours * 3)})", percent = 12.5f, remaining = "12.5%")
                EliminationStepRow(
                    step = "5× t½ (${formatHours(effectiveHalfLifeHours * 5)})",
                    percent = 3.1f,
                    remaining = stringResource(R.string.pk_view_elim_cleared)
                )

                val totalClearHours = effectiveHalfLifeHours * 5.0
                Spacer(modifier = Modifier.height(6.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.pk_view_elim_full_clear, formatHoursLong(totalClearHours)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            if (pk.washoutHours != null || !pk.washoutNote.isNullOrBlank()) {
                if (effectiveHalfLifeHours != null && effectiveHalfLifeHours > 0.0) {
                    Spacer(modifier = Modifier.height(8.dp))
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            val washoutPos = pk.washoutHours?.takeIf { it > 0.0 }
                            val titleText = if (washoutPos != null) {
                                stringResource(R.string.pk_view_elim_washout_with_time, formatHoursLong(washoutPos))
                            } else {
                                stringResource(R.string.pk_view_elim_washout_title)
                            }
                            Text(
                                text = titleText,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (!pk.washoutNote.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = pk.washoutNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EliminationStepRow(step: String, percent: Float, remaining: String) {
    Column(modifier = Modifier.padding(vertical = 3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = step, style = MaterialTheme.typography.bodySmall)
            Text(text = remaining, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
        }
        Spacer(modifier = Modifier.height(2.dp))
        LinearProgressIndicator(
            progress = { percent / 100f },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.outlineVariant
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReceptorTargetSection(pk: Pharmacokinetics, isZh: Boolean) {
    Column(
        modifier = Modifier
            .padding(horizontal = horizontalPadding, vertical = 6.dp)
            .fillMaxWidth()
    ) {
        if (!pk.mechanismSummary.isNullOrBlank()) {
            Text(
                text = pk.mechanismSummary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (pk.receptorTargets.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
            }
        }

        pk.receptorTargets.forEachIndexed { idx, target ->
            ReceptorTargetRow(target = target, isZh = isZh)
            if (idx < pk.receptorTargets.lastIndex) {
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReceptorTargetRow(target: ReceptorTarget, isZh: Boolean) {
    val isMetaboliteDriven = target.dominantActor?.let {
        it.contains("代谢物") || it.contains("metabolite", ignoreCase = true) ||
            it.contains("DDCAR", ignoreCase = true) || it.contains("O-DSMT", ignoreCase = true) ||
            it.contains("去甲") || it.contains("坎利酮") || it.contains("MHD")
    } == true

    val actionLower = target.action.lowercase(Locale.ROOT)
    val (actionBg, actionFg) = when {
        actionLower.contains("不可逆") || actionLower.contains("irreversible") ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        actionLower.contains("拮抗") || actionLower.contains("antagonist") ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        actionLower.contains("部分激动") || actionLower.contains("partial") ->
            MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        else ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = target.target,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Surface(shape = RoundedCornerShape(10.dp), color = actionBg) {
                    Text(
                        text = target.action,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = actionFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
                if (!target.dominantActor.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isMetaboliteDriven) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                    ) {
                        Text(
                            text = target.dominantActor,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isMetaboliteDriven) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LinearProgressIndicator(
                    progress = { target.affinityWeight.coerceIn(0.1f, 1.0f) },
                    modifier = Modifier
                        .weight(1f)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = if (isMetaboliteDriven) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.outlineVariant
                )
                if (!target.affinityTier.isNullOrBlank()) {
                    val localizedTier = when (target.affinityTier.trim().lowercase(Locale.ROOT)) {
                        "very high" -> stringResource(R.string.pk_view_affinity_very_high)
                        "high" -> stringResource(R.string.pk_view_affinity_high)
                        "moderate", "medium" -> stringResource(R.string.pk_view_affinity_moderate)
                        "low" -> stringResource(R.string.pk_view_affinity_low)
                        "weak" -> stringResource(R.string.pk_view_affinity_weak)
                        else -> target.affinityTier
                    }
                    Text(
                        text = localizedTier,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = stringResource(R.string.pk_view_affinity_relative, (target.affinityWeight * 100).toInt()),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun compactMetricText(raw: String): String {
    val trimmed = raw.trim()
    val parenIdx = trimmed.indexOfAny(charArrayOf('(', '（', ';', '；', ','))
    val base = if (parenIdx > 0) trimmed.substring(0, parenIdx).trim() else trimmed
    return if (base.length > 14) base.take(13) + "…" else base
}

private fun formatShortNumber(value: Double): String {
    return if (abs(value - value.toLong()) < 0.05) {
        value.toLong().toString()
    } else {
        String.format(Locale.ROOT, "%.1f", value)
    }
}

@Composable
private fun formatHours(hours: Double): String {
    return if (hours >= 48.0) {
        val days = String.format(Locale.ROOT, "%.1f", hours / 24.0)
        stringResource(R.string.pk_time_days_short, days)
    } else {
        String.format(Locale.ROOT, "%.1fh", hours)
    }
}

@Composable
private fun formatHoursLong(hours: Double): String {
    return if (hours >= 48.0) {
        stringResource(
            R.string.pk_view_hours_long_days,
            String.format(Locale.ROOT, "%.1f", hours / 24.0),
            String.format(Locale.ROOT, "%.0f", hours)
        )
    } else {
        stringResource(
            R.string.pk_view_hours_long_hours,
            String.format(Locale.ROOT, "%.1f", hours)
        )
    }
}
