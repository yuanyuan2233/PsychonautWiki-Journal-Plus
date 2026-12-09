/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.stats.pk

import androidx.annotation.StringRes
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.data.substances.EnzymaticDdiFinding
import com.isaakhanimann.journal.ui.tabs.search.substance.ExperienceLivePkSimulation
import com.isaakhanimann.journal.ui.tabs.search.substance.UnmodeledPkSubstance
import java.time.Instant

enum class PkPanoramaRange(
    @StringRes val labelRes: Int,
    val pastHours: Long,
    val futureHours: Long,
    val gridSteps: Int,
) {
    EXPERIENCE_WINDOW(R.string.pk_panorama_range_experience, 0L, 0L, 180),
    HOURS_24(R.string.pk_panorama_range_24h, 24L, 12L, 160),
    DAYS_3(R.string.pk_panorama_range_3d, 72L, 24L, 240),
    DAYS_7(R.string.pk_panorama_range_7d, 168L, 36L, 320),
    DAYS_14(R.string.pk_panorama_range_14d, 336L, 48L, 400),
    DAYS_30(R.string.pk_panorama_range_30d, 720L, 72L, 480);

    fun computeWindowBounds(nowEpochSecond: Long): Pair<Long, Long> {
        val safePast = pastHours.coerceAtLeast(1L)
        val safeFuture = futureHours.coerceAtLeast(1L)
        return (nowEpochSecond - safePast * 3600L) to (nowEpochSecond + safeFuture * 3600L)
    }

    companion object {
        fun availableRanges(hasAnchoredExperience: Boolean): List<PkPanoramaRange> {
            return if (hasAnchoredExperience) {
                entries
            } else {
                entries.filter { it != EXPERIENCE_WINDOW }
            }
        }
    }
}

enum class PkPanoramaChartLayout(@StringRes val labelRes: Int) {
    OVERLAY(R.string.pk_panorama_layout_overlay),
    MULTI_TRACK(R.string.pk_panorama_layout_tracks),
}

data class PkPanoramaUiState(
    val isLoading: Boolean = true,
    val anchoredExperienceId: Int? = null,
    val anchoredExperienceTitle: String? = null,
    val consumerName: String? = null,
    val availableConsumers: List<String> = emptyList(),
    val selectedRange: PkPanoramaRange = PkPanoramaRange.DAYS_3,
    val availableRanges: List<PkPanoramaRange> = PkPanoramaRange.availableRanges(false),
    val chartLayout: PkPanoramaChartLayout = PkPanoramaChartLayout.OVERLAY,
    val includeCarryover: Boolean = true,
    val includeUnconfirmedRoutineDoses: Boolean = false,
    val showUnadjustedDdiBaseline: Boolean = true,
    val simulation: ExperienceLivePkSimulation? = null,
    val activeDdiFindings: List<EnzymaticDdiFinding> = emptyList(),
    val unmodeledSubstances: List<UnmodeledPkSubstance> = emptyList(),
    val hiddenSubstanceKeys: Set<String> = emptySet(),
    val expandedSubstanceKeys: Set<String> = emptySet(),
    val scrubEpochSecond: Long? = null,
    val zoomFactor: Float = 1f,
    val nowEpochSecond: Long = Instant.now().epochSecond,
    val firstAnchorTime: Instant = Instant.now(),
)
