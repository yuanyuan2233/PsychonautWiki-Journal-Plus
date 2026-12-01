package com.isaakhanimann.journal.ui.main.navigation.graphs

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.navigation
import androidx.navigation.toRoute
import com.isaakhanimann.journal.ui.main.navigation.MedicineBoxTopLevelRoute
import com.isaakhanimann.journal.ui.main.navigation.composableWithTransitions
import com.isaakhanimann.journal.ui.tabs.medicinebox.MedicineBoxBatchDetailEntry
import com.isaakhanimann.journal.ui.tabs.medicinebox.MedicineBoxEntry
import com.isaakhanimann.journal.ui.tabs.medicinebox.MedicineBoxInboundEntry
import com.isaakhanimann.journal.ui.tabs.medicinebox.MedicineBoxPolicyEntry
import com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap.DrugMapContributionDraftEntry
import com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap.DrugMapEntry
import kotlinx.serialization.Serializable

fun NavGraphBuilder.medicineBoxGraph(navController: NavHostController) {
    navigation<MedicineBoxTopLevelRoute>(
        startDestination = MedicineBoxScreenRoute
    ) {
        composableWithTransitions<MedicineBoxScreenRoute> {
            MedicineBoxEntry(
                onNavigateToInbound = { rawCode ->
                    navController.navigate(MedicineBoxInboundRoute(initialRawCode = rawCode))
                },
                onNavigateToBatchDetail = { batchId ->
                    navController.navigate(MedicineBoxBatchDetailRoute(batchId = batchId))
                },
                onNavigateToPolicy = { targetKey ->
                    navController.navigate(MedicineBoxPolicyRoute(targetKey = targetKey))
                },
                onNavigateToDrugMap = { conceptId, query ->
                    navController.navigate(DrugMapRoute(conceptId = conceptId, query = query))
                }
            )
        }
        composableWithTransitions<MedicineBoxInboundRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<MedicineBoxInboundRoute>()
            MedicineBoxInboundEntry(
                initialRawCode = route.initialRawCode,
                onNavigateBack = navController::popBackStack
            )
        }
        composableWithTransitions<MedicineBoxBatchDetailRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<MedicineBoxBatchDetailRoute>()
            MedicineBoxBatchDetailEntry(
                batchId = route.batchId,
                onNavigateBack = navController::popBackStack
            )
        }
        composableWithTransitions<MedicineBoxPolicyRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<MedicineBoxPolicyRoute>()
            MedicineBoxPolicyEntry(
                targetKey = route.targetKey,
                onNavigateBack = navController::popBackStack
            )
        }
        composableWithTransitions<DrugMapRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<DrugMapRoute>()
            DrugMapEntry(
                initialConceptId = route.conceptId,
                initialQuery = route.query,
                onNavigateBack = navController::popBackStack,
                onNavigateToContributionDraft = { pharmacyId, conceptId ->
                    navController.navigate(
                        DrugMapContributionDraftRoute(
                            pharmacyId = pharmacyId,
                            conceptId = conceptId
                        )
                    )
                }
            )
        }
        composableWithTransitions<DrugMapContributionDraftRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<DrugMapContributionDraftRoute>()
            DrugMapContributionDraftEntry(
                pharmacyId = route.pharmacyId,
                conceptId = route.conceptId,
                onNavigateBack = navController::popBackStack
            )
        }
    }
}

@Serializable
object MedicineBoxScreenRoute

@Serializable
data class MedicineBoxInboundRoute(
    val initialRawCode: String? = null
)

@Serializable
data class MedicineBoxBatchDetailRoute(
    val batchId: Long
)

@Serializable
data class MedicineBoxPolicyRoute(
    val targetKey: String? = null
)

@Serializable
data class DrugMapRoute(
    val conceptId: String? = null,
    val query: String? = null
)

@Serializable
data class DrugMapContributionDraftRoute(
    val pharmacyId: String? = null,
    val conceptId: String? = null
)
