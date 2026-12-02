package com.isaakhanimann.journal.data.coordinator

import com.isaakhanimann.journal.data.room.v2.InventoryTransaction
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultMedicationActionCoordinatorNetRevertTest {

    @Test
    fun netRevertOffsetsAlreadyRevertedConsumablesAndPreventsDoubleRefund() {
        val txs = listOf(
            // 首次确认消耗 2.0
            InventoryTransaction(
                id = 1L,
                uid = "t1",
                batchId = 10L,
                ingestionId = 100,
                txType = InventoryTxType.CONSUME,
                deltaQty = -2.0,
                balanceAfter = 8.0
            ),
            // 首次撤回冲销 2.0
            InventoryTransaction(
                id = 2L,
                uid = "t2",
                batchId = 10L,
                ingestionId = 100,
                txType = InventoryTxType.REVERT,
                deltaQty = 2.0,
                balanceAfter = 10.0
            ),
            // 再次确认复用同一 ingestionId，跨盒消耗 batch 10: 1.5, batch 11: 0.5
            InventoryTransaction(
                id = 3L,
                uid = "t3",
                batchId = 10L,
                ingestionId = 100,
                txType = InventoryTxType.CONSUME,
                deltaQty = -1.5,
                balanceAfter = 8.5
            ),
            InventoryTransaction(
                id = 4L,
                uid = "t4",
                batchId = 11L,
                ingestionId = 100,
                txType = InventoryTxType.CONSUME,
                deltaQty = -0.5,
                balanceAfter = 4.5
            ),
            // 非有限 NaN 噪声应被安全忽略
            InventoryTransaction(
                id = 5L,
                uid = "t5",
                batchId = 10L,
                ingestionId = 100,
                txType = InventoryTxType.CONSUME,
                deltaQty = Double.NaN,
                balanceAfter = 8.5
            )
        )

        val net = DefaultMedicationActionCoordinator.computeNetRevertQtyByBatch(txs)
        assertEquals(1.5, net[10L] ?: 0.0, 1e-9)
        assertEquals(0.5, net[11L] ?: 0.0, 1e-9)

        // 若再补记一次全额冲销，净待回补量应归零
        val fullyReverted = txs + listOf(
            InventoryTransaction(
                id = 6L,
                uid = "t6",
                batchId = 10L,
                ingestionId = 100,
                txType = InventoryTxType.REVERT,
                deltaQty = 1.5,
                balanceAfter = 10.0
            ),
            InventoryTransaction(
                id = 7L,
                uid = "t7",
                batchId = 11L,
                ingestionId = 100,
                txType = InventoryTxType.REVERT,
                deltaQty = 0.5,
                balanceAfter = 5.0
            )
        )
        assertTrue(DefaultMedicationActionCoordinator.computeNetRevertQtyByBatch(fullyReverted).isEmpty())
    }
}
