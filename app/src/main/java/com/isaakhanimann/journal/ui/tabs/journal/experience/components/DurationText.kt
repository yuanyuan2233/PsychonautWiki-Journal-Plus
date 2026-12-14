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

package com.isaakhanimann.journal.ui.tabs.journal.experience.components

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import com.isaakhanimann.journal.R
import com.isaakhanimann.journal.ui.tabs.journal.components.roundToOneDecimal
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.absoluteValue

fun getDurationText(fromInstant: Instant, toInstant: Instant, context: Context): String {
    val duration = Duration.between(fromInstant, toInstant)
    return when {
        duration.toDays().absoluteValue > 500 -> {
            val years = roundToOneDecimal(duration.toDays().toDouble().absoluteValue / 365.0)
            context.getString(R.string.journal_duration_years, years)
        }

        duration.toDays().absoluteValue > 60 -> {
            val months = roundToOneDecimal(duration.toDays().toDouble().absoluteValue / 30.0)
            context.getString(R.string.journal_duration_months, months)
        }

        duration.toDays().absoluteValue > 20 -> {
            val weeks = roundToOneDecimal(duration.toDays().toDouble().absoluteValue / 7.0)
            context.getString(R.string.journal_duration_weeks, weeks)
        }

        duration.toDays().absoluteValue > 4 -> {
            val days = duration.toDays().absoluteValue
            context.getString(R.string.journal_duration_days, days.toString())
        }

        duration.toHours().absoluteValue > 40 -> {
            val days = roundToOneDecimal(duration.toHours().toDouble().absoluteValue / 24.0)
            context.getString(R.string.journal_duration_days, days)
        }

        duration.toHours().absoluteValue > 1 -> {
            val hours = roundToOneDecimal(duration.toMinutes().toDouble().absoluteValue / 60.0)
            context.getString(R.string.journal_duration_hours, hours)
        }

        duration.toMinutes().absoluteValue > 0 -> {
            val minutes = duration.toMinutes().absoluteValue
            context.getString(R.string.journal_duration_minutes, minutes.toString())
        }

        else -> {
            val seconds = (duration.toMillis().toDouble().absoluteValue / 1000.0).toInt()
            context.getString(R.string.journal_duration_seconds, seconds)
        }
    }
}

@Preview(showBackground = true)
@Composable
fun TimeRelativeToStartTextPreview() {
    val context = LocalContext.current
    Column {

        Text(
            text = getDurationText(
                fromInstant = Instant.now().minus(4, ChronoUnit.HOURS),
                toInstant = Instant.now(),
                context = context
            )
        )
        Text(
            text = getDurationText(
                fromInstant = Instant.now().minus(20, ChronoUnit.MINUTES),
                toInstant = Instant.now(),
                context = context
            )
        )
    }
}