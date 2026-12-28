/*
 * Copyright (c) 2023. Isaak Hanimann.
 * This file is part of PsychonautWiki Journal.
 *
 * PsychonautWiki Journal is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * PsychonautWiki Journal is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with PsychonautWiki Journal.  If not, see https://www.gnu.org/licenses/gpl-3.0.en.html.
 */

package com.isaakhanimann.journal.ui.tabs.journal.experience.models

import com.isaakhanimann.journal.data.room.experiences.entities.ShulginRating
import com.isaakhanimann.journal.data.room.experiences.entities.TimedNote
import com.isaakhanimann.journal.data.substances.EnzymaticDdiFinding
import com.isaakhanimann.journal.ui.tabs.journal.addingestion.interactions.Interaction
import com.isaakhanimann.journal.ui.tabs.journal.experience.components.DataForOneEffectLine
import com.isaakhanimann.journal.ui.tabs.search.substance.ExperienceLivePkSimulation
import java.time.Instant

data class ExperiencePkViewportState(
    val viewportStartEpochSecond: Long = 0L,
    val viewportEndEpochSecond: Long = 0L,
    val defaultStartEpochSecond: Long = 0L,
    val defaultEndEpochSecond: Long = 0L,
    val scrubEpochSecond: Long = 0L,
    val nowEpochSecond: Long = 0L,
    val isViewportAtDefault: Boolean = true,
    val isScrubPinned: Boolean = false,
) {
    val hasValidRange: Boolean
        get() = viewportEndEpochSecond > viewportStartEpochSecond
}

data class OneExperienceScreenModel(
    val isFavorite: Boolean,
    val title: String,
    val firstIngestionTime: Instant,
    val notes: String,
    val locationName: String,
    val isCurrentExperience: Boolean,
    val ingestionElements: List<IngestionElement>,
    val cumulativeDoses: List<CumulativeDose>,
    val interactions: List<Interaction>,
    val interactionExplanations: List<InteractionExplanation>,
    val ratings: List<ShulginRating>,
    val timedNotesSorted: List<TimedNote>,
    val consumersWithIngestions: List<ConsumerWithIngestions>,
    val dataForEffectLines: List<DataForOneEffectLine>,
    val livePkSimulation: ExperienceLivePkSimulation? = null,
    val pkViewportState: ExperiencePkViewportState = ExperiencePkViewportState(),
    val includePkCarryover: Boolean = true,
    val enzymaticDdiFindings: List<EnzymaticDdiFinding> = emptyList(),
)