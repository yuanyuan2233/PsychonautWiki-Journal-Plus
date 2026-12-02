package com.isaakhanimann.journal.ui.tabs.journal.routine.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.room.v2.MemoryStateTransition
import com.isaakhanimann.journal.ui.tabs.medicinebox.memory.MemoryUiFormatters

/**
 * 日程记录页 8 态流转时间线与三级静音快捷面板槽位（Stage 1-C 填充，严禁修改函数签名）。
 */
@Composable
fun RoutineMemoryTimelineSlot(
    occurrenceId: Int,
    scheduleId: Int,
    profileId: String
) {
    val viewModel: RoutineMemoryTimelineViewModel = hiltViewModel()
    val stateFlow = remember(occurrenceId, scheduleId, profileId, viewModel) {
        viewModel.observeTimelineState(
            occurrenceId = occurrenceId,
            scheduleId = scheduleId,
            profileId = profileId
        )
    }
    val uiState by stateFlow.collectAsStateWithLifecycle(initialValue = RoutineMemoryTimelineUiState())
    val (stateBg, stateFg) = MemoryUiFormatters.memoryStateColors(uiState.currentState)
    var selectedFilter by remember { mutableStateOf(MemoryTimelineFilter.ALL) }
    val filteredTransitions = remember(uiState.transitions, selectedFilter) {
        uiState.filteredTransitions(selectedFilter)
    }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 顶部：标题 + 当前 8 态徽章
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.memory_timeline_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = stateBg
                ) {
                    Text(
                        text = stringResource(MemoryUiFormatters.memoryStateLabelRes(uiState.currentState)),
                        style = MaterialTheme.typography.labelSmall,
                        color = stateFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // 单行 4 枚 FilterChip（全部 / 待处理 / 存疑 / 已结束）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = selectedFilter == MemoryTimelineFilter.ALL,
                    onClick = { selectedFilter = MemoryTimelineFilter.ALL },
                    label = { Text(stringResource(R.string.memory_timeline_filter_all)) }
                )
                FilterChip(
                    selected = selectedFilter == MemoryTimelineFilter.PENDING,
                    onClick = { selectedFilter = MemoryTimelineFilter.PENDING },
                    label = { Text(stringResource(R.string.memory_timeline_filter_pending)) }
                )
                FilterChip(
                    selected = selectedFilter == MemoryTimelineFilter.UNCERTAIN,
                    onClick = { selectedFilter = MemoryTimelineFilter.UNCERTAIN },
                    label = { Text(stringResource(R.string.memory_timeline_filter_uncertain)) }
                )
                FilterChip(
                    selected = selectedFilter == MemoryTimelineFilter.FINISHED,
                    onClick = { selectedFilter = MemoryTimelineFilter.FINISHED },
                    label = { Text(stringResource(R.string.memory_timeline_filter_finished)) }
                )
            }

            // 非指令性延迟时间参考（如有）
            uiState.lateTakeHint?.let { hint ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        val hintText = if (hint.minutesUntilNextScheduled != null) {
                            stringResource(
                                R.string.memory_dialog_late_hint_with_next,
                                hint.minutesPastScheduled,
                                hint.minutesUntilNextScheduled
                            )
                        } else {
                            stringResource(
                                R.string.memory_dialog_late_hint_fallback,
                                hint.minutesPastScheduled
                            )
                        }
                        Text(
                            text = hintText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }

            // 垂直状态演化时间线
            if (filteredTransitions.isEmpty()) {
                Text(
                    text = stringResource(R.string.memory_timeline_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    filteredTransitions.forEachIndexed { index, transition ->
                        VerticalTransitionTimelineRow(
                            transition = transition,
                            isLast = index == filteredTransitions.lastIndex
                        )
                    }
                }
            }

            HorizontalDivider()

            // 三级静音与锁屏隐身快捷开关
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsOff,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.memory_mute_panel_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium
                    )
                }

                // 1. 单次 occurrence 静音开关
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.memory_mute_level_occurrence),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Switch(
                        checked = uiState.isOccurrenceMuted,
                        onCheckedChange = { checked ->
                            viewModel.toggleOccurrenceMute(occurrenceId, checked)
                        }
                    )
                }

                // 2. 计划级限时静音
                TimedMuteControlBlock(
                    label = stringResource(R.string.memory_mute_level_schedule),
                    isActive = uiState.isScheduleMuteActive,
                    mutedUntilEpochMillis = uiState.scheduleMutedUntilEpochMillis,
                    onMuteHours = { hours -> viewModel.muteScheduleForHours(scheduleId, hours) }
                )

                // 3. 成员全局限时静音
                TimedMuteControlBlock(
                    label = stringResource(R.string.memory_mute_level_profile),
                    isActive = uiState.isProfileMuteActive,
                    mutedUntilEpochMillis = uiState.profileMutedUntilEpochMillis,
                    onMuteHours = { hours -> viewModel.muteProfileGloballyForHours(profileId, hours) }
                )

                // 4. 锁屏隐身通知快捷开关
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.VisibilityOff,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.memory_discreet_notification_title),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(
                        checked = uiState.isDiscreetNotificationEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.setDiscreetNotificationEnabled(enabled)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun VerticalTransitionTimelineRow(
    transition: MemoryStateTransition,
    isLast: Boolean
) {
    val (dotColor, _) = MemoryUiFormatters.memoryStateColors(transition.toState)
    val toLabel = stringResource(MemoryUiFormatters.memoryStateLabelRes(transition.toState))
    val fromState = transition.fromState
    val summary = if (fromState != null) {
        val fromLabel = stringResource(MemoryUiFormatters.memoryStateLabelRes(fromState))
        stringResource(R.string.memory_timeline_transition_arrow, fromLabel, toLabel)
    } else {
        stringResource(R.string.memory_timeline_initial_state, toLabel)
    }
    val triggerLabel = stringResource(MemoryUiFormatters.triggerSourceLabelRes(transition.triggerSource))

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 左侧垂直时间轴节点与连线
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
            }
        }

        // 右侧状态演化详情
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 0.dp else 8.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = MemoryUiFormatters.formatEpochMillis(transition.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = stringResource(
                        R.string.memory_timeline_source_label,
                        triggerLabel,
                        transition.eventType
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TimedMuteControlBlock(
    label: String,
    isActive: Boolean,
    mutedUntilEpochMillis: Long?,
    onMuteHours: (Long?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = if (isActive && mutedUntilEpochMillis != null) {
                    stringResource(
                        R.string.memory_mute_status_active_until,
                        MemoryUiFormatters.formatEpochMillis(mutedUntilEpochMillis)
                    )
                } else {
                    stringResource(R.string.memory_mute_status_inactive)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = false,
                onClick = { onMuteHours(2L) },
                label = { Text(stringResource(R.string.memory_mute_duration_2h)) }
            )
            FilterChip(
                selected = false,
                onClick = { onMuteHours(8L) },
                label = { Text(stringResource(R.string.memory_mute_duration_8h)) }
            )
            FilterChip(
                selected = false,
                onClick = { onMuteHours(24L) },
                label = { Text(stringResource(R.string.memory_mute_duration_24h)) }
            )
            if (isActive) {
                FilterChip(
                    selected = true,
                    onClick = { onMuteHours(null) },
                    label = { Text(stringResource(R.string.memory_mute_clear)) }
                )
            }
        }
    }
}
