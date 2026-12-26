package com.isaakhanimann.journal.data.coordinator

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 跨入口库存联动架构防回归门禁（L3 静态契约红测）：
 * 防止服药新增、编辑、删除及常规日程快捷确认绕过 [MedicationActionCoordinator]，
 * 从而导致“药物入库后记录药物，药物库存不减少”或“删除/改剂量不冲销库存”。
 */
class InventoryLinkageAuditGateTest {

    private fun resolveMainJavaDir(): File {
        val candidates = listOf(File("src/main/java"), File("app/src/main/java"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Cannot locate app/src/main/java from ${File(".").absolutePath}")
    }

    private fun readSource(relativePath: String): String {
        val file = File(resolveMainJavaDir(), relativePath)
        assertTrue("Source file missing: $relativePath", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun finishIngestionViewModel_routesManualRecordingThroughMedicationActionCoordinator() {
        val src = readSource(
            "com/isaakhanimann/journal/ui/tabs/journal/addingestion/time/FinishIngestionScreenViewModel.kt"
        )
        assertTrue(
            "BUG-INV-01: FinishIngestionScreenViewModel 必须注入并调用 MedicationActionCoordinator.recordManualIngestion，禁止绕过协调器直接写 ExperienceRepository 导致不扣库存",
            src.contains("MedicationActionCoordinator") && src.contains("recordManualIngestion(")
        )
    }

    @Test
    fun editIngestionViewModel_routesUpdateAndDeleteThroughMedicationActionCoordinator() {
        val src = readSource(
            "com/isaakhanimann/journal/ui/tabs/journal/experience/editingestion/EditIngestionViewModel.kt"
        )
        assertTrue(
            "BUG-INV-02: EditIngestionViewModel 修改与删除服药记录必须经 MedicationActionCoordinator 联动调整/冲销库存",
            src.contains("MedicationActionCoordinator") &&
                src.contains("updateIngestionWithInventory(") &&
                src.contains("deleteIngestionWithInventory(")
        )
    }

    @Test
    fun experienceViewModel_routesDeleteExperienceThroughMedicationActionCoordinator() {
        val src = readSource(
            "com/isaakhanimann/journal/ui/tabs/journal/experience/ExperienceViewModel.kt"
        )
        assertTrue(
            "BUG-INV-02: ExperienceViewModel.deleteExperience 必须经 MedicationActionCoordinator.deleteExperienceWithInventory 先冲销关联库存再删体验",
            src.contains("MedicationActionCoordinator") && src.contains("deleteExperienceWithInventory(")
        )
    }

    @Test
    fun routineSchedulerManager_delegatesConfirmUnconfirmAndSkipToCoordinator() {
        val src = readSource(
            "com/isaakhanimann/journal/data/routine/RoutineSchedulerManager.kt"
        )
        assertTrue(
            "BUG-INV-03: RoutineSchedulerManager 的确认/全部确认/取消确认/跳过删除必须委派给 MedicationActionCoordinator 联动库存与记忆状态机",
            src.contains("MedicationActionCoordinator") &&
                src.contains("confirmRoutineIngestionById(") &&
                src.contains("confirmAllUnconfirmedRoutineIngestions(") &&
                src.contains("unconfirmRoutineIngestionById(") &&
                src.contains("deleteIngestionWithInventory(")
        )
    }

    @Test
    fun coordinator_usesUnitConversionAndMultiTierBatchMatching() {
        val src = readSource(
            "com/isaakhanimann/journal/data/coordinator/DefaultMedicationActionCoordinator.kt"
        )
        assertTrue(
            "BUG-INV-04/05: DefaultMedicationActionCoordinator 必须使用 InventoryBatchMatcher 与 InventoryDeductionCalculator 进行多级匹配和剂量-库存单位换算",
            src.contains("InventoryBatchMatcher") && src.contains("InventoryDeductionCalculator")
        )
    }
}
