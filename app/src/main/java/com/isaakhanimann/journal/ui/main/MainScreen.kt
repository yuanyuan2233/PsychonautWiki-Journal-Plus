/*
 * Copyright (c) 2022-2023. Isaak Hanimann.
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

package com.isaakhanimann.journal.ui.main

import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.isaakhanimann.journal.RoutineDeepLinkRequest
import com.isaakhanimann.journal.ui.main.navigation.graphs.ExperienceRoute
import com.isaakhanimann.journal.ui.main.navigation.graphs.PkPanoramaRoute
import com.isaakhanimann.journal.ui.main.navigation.graphs.RoutineRecordsRoute
import com.isaakhanimann.journal.ui.main.navigation.graphs.journalGraph
import com.isaakhanimann.journal.ui.main.navigation.graphs.medicineBoxGraph
import com.isaakhanimann.journal.ui.main.navigation.graphs.saferGraph
import com.isaakhanimann.journal.ui.main.navigation.graphs.searchGraph
import com.isaakhanimann.journal.ui.main.navigation.graphs.settingsGraph
import com.isaakhanimann.journal.ui.main.navigation.graphs.statsGraph
import com.isaakhanimann.journal.ui.main.navigation.JournalTopLevelRoute
import com.isaakhanimann.journal.ui.main.navigation.composableWithTransitions
import com.isaakhanimann.journal.ui.main.navigation.topLevelRoutes
import com.isaakhanimann.journal.ui.tabs.stats.pk.PkPanoramaScreen

@Composable
fun MainScreen(
    routineDeepLink: RoutineDeepLinkRequest? = null,
    onConsumeRoutineDeepLink: () -> Unit = {},
    viewModel: MainScreenViewModel = hiltViewModel()
) {
    if (viewModel.isAcceptedFlow.collectAsState().value) {
        val navController = rememberNavController()
        val navBackStackEntry by navController.currentBackStackEntryAsState()
        LaunchedEffect(routineDeepLink) {
            val target = routineDeepLink ?: return@LaunchedEffect
            navController.navigate(JournalTopLevelRoute) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = false
                }
                launchSingleTop = true
            }
            when {
                target.openRoutineRecords -> navController.navigate(RoutineRecordsRoute) {
                    launchSingleTop = true
                }
                target.experienceId != null -> navController.navigate(ExperienceRoute(target.experienceId)) {
                    launchSingleTop = true
                }
            }
            onConsumeRoutineDeepLink()
        }
        NavigationSuiteScaffold(
            navigationSuiteItems = {
                val currentDestination = navBackStackEntry?.destination
                topLevelRoutes.forEach { topLevelRoute ->
                    val selected =
                        currentDestination?.hierarchy?.any { it.hasRoute(topLevelRoute.route::class) } == true
                    item(
                        icon = {
                            Icon(
                                if (selected) topLevelRoute.filledIcon else topLevelRoute.outlinedIcon,
                                contentDescription = stringResource(topLevelRoute.nameRes)
                            )
                        },
                        label = { Text(stringResource(topLevelRoute.nameRes)) },
                        selected = selected,
                        onClick = {
                            if (selected) {
                                val isAlreadyOnTopOfTab =
                                    currentDestination?.hasRoute(topLevelRoute.startRoute::class) == true
                                if (!isAlreadyOnTopOfTab) {
                                    val popped = navController.popBackStack(
                                        route = topLevelRoute.startRoute,
                                        inclusive = false
                                    )
                                    if (!popped) {
                                        navController.popBackStack()
                                    }
                                }
                            } else {
                                navController.navigate(topLevelRoute.route) {
                                    // Pop up to the start destination of the graph to
                                    // avoid building up a large stack of destinations
                                    // on the back stack as users select items
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    // Avoid multiple copies of the same destination when
                                    // reselecting the same item
                                    launchSingleTop = true
                                    // Restore state when reselecting a previously selected item
                                    restoreState = true
                                }
                            }
                        }
                    )
                }
            }
        ) {
            NavHost(
                navController,
                startDestination = JournalTopLevelRoute
            ) {
                journalGraph(navController)
                statsGraph(navController)
                searchGraph(navController)
                medicineBoxGraph(navController)
                saferGraph(navController)
                settingsGraph(navController)
                composableWithTransitions<PkPanoramaRoute> {
                    PkPanoramaScreen(navigateBack = navController::popBackStack)
                }
            }
        }
    } else {
        AcceptConditionsScreen(onTapAccept = viewModel::accept)
    }
}