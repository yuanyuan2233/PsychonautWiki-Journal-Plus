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

package com.isaakhanimann.journal.ui.main.navigation.graphs

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.navigation
import com.isaakhanimann.journal.ui.main.navigation.composableWithTransitions
import com.isaakhanimann.journal.ui.main.navigation.SettingsTopLevelRoute
import com.isaakhanimann.journal.ui.tabs.journal.routine.EditRoutineScheduleScreen
import com.isaakhanimann.journal.ui.tabs.journal.routine.RoutineSchedulesScreen
import com.isaakhanimann.journal.ui.tabs.settings.DonateScreen
import com.isaakhanimann.journal.ui.tabs.settings.FAQScreen
import com.isaakhanimann.journal.ui.tabs.settings.SettingsScreen
import com.isaakhanimann.journal.ui.tabs.settings.colors.SubstanceColorsScreen
import com.isaakhanimann.journal.ui.tabs.settings.combinations.CombinationSettingsScreen
import com.isaakhanimann.journal.ui.tabs.settings.customunits.CustomUnitsScreen
import com.isaakhanimann.journal.ui.tabs.settings.customunits.archive.CustomUnitArchiveScreen
import com.isaakhanimann.journal.ui.tabs.settings.customunits.edit.EditCustomUnitScreen
import com.isaakhanimann.journal.ui.tabs.settings.datapack.AnonymousOutboxEntry
import com.isaakhanimann.journal.ui.tabs.settings.datapack.DataPackManageEntry
import kotlinx.serialization.Serializable

fun NavGraphBuilder.settingsGraph(navController: NavHostController) {
    navigation<SettingsTopLevelRoute>(
        startDestination = SettingsScreenRoute,
    ) {
        composableWithTransitions<SettingsScreenRoute> {
            SettingsScreen(
                navigateToFAQ = {
                    navController.navigate(FAQRoute)
                },
                navigateToComboSettings = {
                    navController.navigate(CombinationSettingsRoute)
                },
                navigateToSubstanceColors = {
                    navController.navigate(SubstanceColorsRoute)
                },
                navigateToCustomUnits = {
                    navController.navigate(CustomUnitsRoute)
                },
                navigateToDonate = {
                    navController.navigate(DonateRoute)
                },
                navigateToRoutineSchedules = {
                    navController.navigate(RoutineSchedulesRoute)
                },
                navigateToSaferUse = {
                    navController.navigate(SaferUseScreenRoute)
                },
                navigateToDataPackManage = {
                    navController.navigate(DataPackManageRoute)
                },
                navigateToAnonymousOutbox = {
                    navController.navigate(AnonymousOutboxRoute)
                },
            )
        }
        composableWithTransitions<FAQRoute> { FAQScreen(navigateBack = navController::popBackStack) }
        composableWithTransitions<DonateRoute> { DonateScreen(navigateBack = navController::popBackStack) }
        composableWithTransitions<CombinationSettingsRoute> { CombinationSettingsScreen(navigateBack = navController::popBackStack) }
        composableWithTransitions<SubstanceColorsRoute> { SubstanceColorsScreen(navigateBack = navController::popBackStack) }
        composableWithTransitions<CustomUnitArchiveRoute> {
            CustomUnitArchiveScreen(
                navigateToEditCustomUnit = { customUnitId ->
                    navController.navigate(EditCustomUnitRoute(customUnitId))
                },
                navigateBack = navController::popBackStack
            )
        }
        addCustomUnitGraph(navController)
        composableWithTransitions<CustomUnitsRoute> {
            CustomUnitsScreen(
                navigateToAddCustomUnit = {
                    navController.navigate(AddCustomUnitsParentRoute)
                },
                navigateToEditCustomUnit = { customUnitId ->
                    navController.navigate(EditCustomUnitRoute(customUnitId))
                },
                navigateToCustomUnitArchive = {
                    navController.navigate(CustomUnitArchiveRoute)
                },
                navigateBack = navController::popBackStack
            )
        }
        composableWithTransitions<EditCustomUnitRoute> {
            EditCustomUnitScreen(
                navigateBack = navController::popBackStack,
                navigateToCreateRoutineSchedule = { substanceName, routeName, customUnitId ->
                    navController.navigate(
                        EditRoutineScheduleRoute(
                            scheduleId = null,
                            initialSubstanceName = substanceName,
                            initialRouteName = routeName,
                            initialCustomUnitId = customUnitId
                        )
                    )
                }
            )
        }
        composableWithTransitions<RoutineSchedulesRoute> {
            RoutineSchedulesScreen(
                navigateBack = navController::popBackStack,
                navigateToCreateSchedule = {
                    navController.navigate(EditRoutineScheduleRoute())
                },
                navigateToEditSchedule = { scheduleId ->
                    navController.navigate(EditRoutineScheduleRoute(scheduleId = scheduleId))
                }
            )
        }
        composableWithTransitions<EditRoutineScheduleRoute> {
            EditRoutineScheduleScreen(
                navigateBack = navController::popBackStack
            )
        }
        composableWithTransitions<DataPackManageRoute> {
            DataPackManageEntry(
                onNavigateBack = navController::popBackStack
            )
        }
        composableWithTransitions<AnonymousOutboxRoute> {
            AnonymousOutboxEntry(
                onNavigateBack = navController::popBackStack
            )
        }
    }
}

@Serializable
object SettingsScreenRoute

@Serializable
object FAQRoute

@Serializable
object DonateRoute

@Serializable
object CombinationSettingsRoute

@Serializable
object SubstanceColorsRoute

@Serializable
object CustomUnitArchiveRoute

@Serializable
object CustomUnitsRoute

@Serializable
data class EditCustomUnitRoute(val customUnitId: Int)

@Serializable
data object RoutineSchedulesRoute

@Serializable
data class EditRoutineScheduleRoute(
    val scheduleId: Int? = null,
    val initialSubstanceName: String? = null,
    val initialRouteName: String? = null,
    val initialCustomUnitId: Int? = null
)

@Serializable
data object DataPackManageRoute

@Serializable
data object AnonymousOutboxRoute
