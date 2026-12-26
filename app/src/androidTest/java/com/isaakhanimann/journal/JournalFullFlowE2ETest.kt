package com.isaakhanimann.journal

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * L4 真实 Android 模拟器端到端 UI 测试：
 * 1. 验证五大主导航 Tab（统计、日志、药典、药箱、设置）全部可正常切换与渲染零崩溃；
 * 2. 端到端走通真实用户路径：药箱手填入库（Sertraline, 10 片, 50 mg/片）
 *    → 日志新增服药记录（Sertraline Oral 50 mg）
 *    → 返回药箱页面断言余量实时从 10 减少为 9。
 */
@RunWith(AndroidJUnit4::class)
class JournalFullFlowE2ETest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun res(id: Int): String = composeRule.activity.getString(id)

    private fun scrollToIfPresent(matcher: SemanticsMatcher) {
        val scrollables = composeRule.onAllNodes(hasScrollAction()).fetchSemanticsNodes()
        if (scrollables.isNotEmpty()) {
            runCatching {
                composeRule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(matcher)
            }
            composeRule.waitForIdle()
        }
    }

    private fun acceptDisclaimerIfShown() {
        val logoCd = res(R.string.disclaimer_logo_cd)
        val continueLabel = res(R.string.btn_continue)
        composeRule.waitForIdle()
        if (composeRule.onAllNodesWithContentDescription(logoCd).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithContentDescription(logoCd).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(continueLabel).performClick()
            composeRule.waitForIdle()
        }
    }

    private fun clickBottomTab(tabNameRes: Int) {
        val label = res(tabNameRes)
        val matcher = hasClickAction() and hasText(label)
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(matcher).onLast().performClick()
        composeRule.waitForIdle()
    }

    private fun journalAddFabMatcher(): SemanticsMatcher =
        hasContentDescription(res(R.string.journal_action_add)) or hasText(res(R.string.journal_fab_ingestion))

    private fun actionButtonMatcher(labelRes: Int): SemanticsMatcher {
        val label = res(labelRes)
        return hasText(label) or hasContentDescription(label)
    }

    @Test
    fun l4_01_bottomNavigation_allFiveTabsSwitchWithoutCrash() {
        acceptDisclaimerIfShown()

        val tabs = listOf(
            R.string.nav_stats,
            R.string.nav_drugs,
            R.string.nav_medicine_box,
            R.string.nav_settings,
            R.string.nav_journal
        )
        for (tabRes in tabs) {
            clickBottomTab(tabRes)
        }
        val addFab = journalAddFabMatcher()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(addFab).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(addFab).onFirst().assertIsDisplayed()
    }

    @Test
    fun l4_02_inboundMedicineBox_thenLogManualIngestion_decreasesDisplayedStockFrom10To9() {
        acceptDisclaimerIfShown()

        // 1. 进入药箱 Tab
        clickBottomTab(R.string.nav_medicine_box)
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithContentDescription(res(R.string.prescription_fab_expand))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // 2. 展开 FAB 并进入入库大表单
        composeRule.onNodeWithContentDescription(res(R.string.prescription_fab_expand)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(res(R.string.medicine_box_fab_scan_box)).performClick()
        composeRule.waitForIdle()

        // 3. 切换「直接手填」模式
        composeRule.onNodeWithText(res(R.string.medicine_box_inbound_mode_manual)).performClick()
        composeRule.waitForIdle()

        // 4. 填入药名 Sertraline、数量 10、单片规格 50 mg
        val drugNameField = composeRule.onAllNodes(
            hasSetTextAction() and (
                hasText(res(R.string.medicine_box_field_drug_name_cn), substring = true) or
                    hasText(res(R.string.medicine_box_field_drug_name_global), substring = true)
                )
        ).onFirst()
        drugNameField.performTextInput("Sertraline")

        val qtyMatcher = hasSetTextAction() and hasText(res(R.string.medicine_box_field_quantity), substring = true)
        scrollToIfPresent(qtyMatcher)
        composeRule.onAllNodes(qtyMatcher).onFirst().performTextInput("10")

        val strengthMatcher = hasSetTextAction() and hasText(res(R.string.medicine_box_field_strength), substring = true)
        scrollToIfPresent(strengthMatcher)
        composeRule.onAllNodes(strengthMatcher).onFirst().performTextInput("50")

        // 5. 提交入库并等待返回药箱列表，验证库存显示 10
        val saveMatcher = hasText(res(R.string.medicine_box_action_save_inbound))
        scrollToIfPresent(saveMatcher)
        composeRule.onNodeWithText(res(R.string.medicine_box_action_save_inbound)).performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithContentDescription(res(R.string.prescription_fab_expand))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasText("10", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }

        // 6. 切换到日志 Tab，点击新增服药
        clickBottomTab(R.string.nav_journal)
        val addFab = journalAddFabMatcher()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(addFab).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(addFab).onFirst().performClick()
        composeRule.waitForIdle()

        // 7. 搜索 Sertraline 并点击进入
        composeRule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Sertraline")
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodes(hasText("Sertraline", substring = true)).fetchSemanticsNodes().size >= 2 ||
                composeRule.onAllNodes(hasText("舍曲林", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        val zhRows = composeRule.onAllNodes(hasText("舍曲林", substring = true)).fetchSemanticsNodes()
        if (zhRows.isNotEmpty()) {
            composeRule.onAllNodes(hasText("舍曲林", substring = true)).onFirst().performClick()
        } else {
            composeRule.onAllNodes(hasText("Sertraline", substring = true))[1].performClick()
        }
        composeRule.waitForIdle()

        // 8. 依次通过可能出现的安全用药页 / 交互检查页 / 给药途径页，到达剂量输入页
        val oralLabel = res(R.string.route_oral)
        val nextMatcher = actionButtonMatcher(R.string.journal_action_next)
        val doseLabel = res(R.string.journal_dose_pure)
        val doneMatcher = actionButtonMatcher(R.string.journal_action_done)

        var doseEntered = false
        for (step in 0 until 8) {
            composeRule.waitForIdle()
            if (composeRule.onAllNodes(doneMatcher).fetchSemanticsNodes().isNotEmpty()) {
                break
            }
            if (!doseEntered && composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() &&
                (
                    composeRule.onAllNodes(hasText(doseLabel, substring = true)).fetchSemanticsNodes().isNotEmpty() ||
                        composeRule.onAllNodesWithText(res(R.string.journal_log_unknown_dose)).fetchSemanticsNodes().isNotEmpty()
                    )
            ) {
                composeRule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("50")
                doseEntered = true
                composeRule.waitForIdle()
                composeRule.onAllNodes(nextMatcher).onFirst().performClick()
                continue
            }
            if (composeRule.onAllNodesWithText(oralLabel).fetchSemanticsNodes().isNotEmpty()) {
                composeRule.onAllNodesWithText(oralLabel).onFirst().performClick()
                continue
            }
            if (composeRule.onAllNodes(nextMatcher).fetchSemanticsNodes().isNotEmpty()) {
                composeRule.onAllNodes(nextMatcher).onFirst().performClick()
                continue
            }
            Thread.sleep(500)
        }

        // 9. 点击完成保存服药
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodes(doneMatcher).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(doneMatcher).onFirst().performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodes(addFab).fetchSemanticsNodes().isNotEmpty()
        }

        // 10. 返回药箱 Tab，验证库存已真实从 10 减少为 9！
        clickBottomTab(R.string.nav_medicine_box)
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodes(hasText("9", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(hasText("9", substring = true)).onFirst().assertIsDisplayed()
    }
}
