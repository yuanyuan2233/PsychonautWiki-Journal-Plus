package com.isaakhanimann.journal.ui.rescue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class RescueJsonSalvageTest {

    /**
     * 模拟 Android JsonWriter 的严格状态栈：若在 OBJECT 尚未关闭时调用 endArray()，立即抛 IllegalStateException。
     */
    private class StrictStateCheckingSink : RescueViewModel.Companion.SalvageJsonSink {
        private val stack = ArrayDeque<String>()
        val events = mutableListOf<String>()

        fun beginArray() {
            stack.addLast("ARRAY")
            events += "["
        }

        fun endArray() {
            check(stack.lastOrNull() == "ARRAY") {
                "Nesting problem: expected ARRAY on top of stack, got ${stack.lastOrNull()}"
            }
            stack.removeLast()
            events += "]"
        }

        override fun beginObject() {
            stack.addLast("OBJECT")
            events += "{"
        }

        override fun endObject() {
            check(stack.lastOrNull() == "OBJECT") {
                "Nesting problem: expected OBJECT on top of stack, got ${stack.lastOrNull()}"
            }
            stack.removeLast()
            events += "}"
        }

        override fun name(name: String) {
            check(stack.lastOrNull() == "OBJECT") { "name() requires OBJECT" }
            events += "$name:"
        }

        override fun nullValue() { events += "null" }
        override fun value(value: Long) { events += value.toString() }
        override fun value(value: Double) { events += value.toString() }
        override fun value(value: String) { events += "\"$value\"" }

        fun isBalanced(): Boolean = stack.isEmpty()
    }

    private class FaultySecondRowReader : RescueViewModel.Companion.SalvageRowReader {
        override val columnNames: Array<String> = arrayOf("id", "name")
        private var rowIndex = -1
        override fun moveToNext(): Boolean {
            rowIndex++
            return rowIndex < 2
        }

        override fun readColumnValue(index: Int, base64Encoder: Base64.Encoder): Any? {
            if (rowIndex == 1 && index == 1) {
                throw IllegalStateException("Simulated SQLiteDatabaseCorruptException mid-row")
            }
            return if (index == 0) (rowIndex + 1).toLong() else "ok_row_$rowIndex"
        }
    }

    @Test
    fun midRowReadFailure_leavesJsonWriterStackCleanForEndArrayAndSubsequentTables() {
        val sink = StrictStateCheckingSink()
        val tableErrors = LinkedHashMap<String, String>()

        sink.beginObject()
        sink.name("CorruptTable")
        sink.beginArray()
        var written = 0
        try {
            written = RescueViewModel.writeRowsSafely(FaultySecondRowReader(), sink)
        } catch (e: Exception) {
            tableErrors["CorruptTable"] = e::class.java.simpleName
        }
        // 关键断言：即使第 2 行读列中途抛异常，sink 栈顶仍是 ARRAY，不会因为半开 OBJECT 导致 endArray() 崩溃
        sink.endArray()

        sink.name("HealthyTable")
        sink.beginArray()
        sink.beginObject()
        sink.name("id")
        sink.value(99L)
        sink.endObject()
        sink.endArray()

        sink.name("_salvageErrors")
        sink.beginObject()
        for ((table, err) in tableErrors) {
            sink.name(table)
            sink.value(err)
        }
        sink.endObject()
        sink.endObject()

        assertEquals(0, written) // 第 2 行抛异常在函数返回前发生，但第 1 行已完整写出
        assertTrue(sink.isBalanced())
        assertEquals("IllegalStateException", tableErrors["CorruptTable"])
        assertTrue(sink.events.contains("\"ok_row_0\""))
        assertTrue(sink.events.contains("HealthyTable:"))
        assertTrue(sink.events.contains("\"IllegalStateException\""))
    }

    private class FaultyMiddleOfThreeRowsReader : RescueViewModel.Companion.SalvageRowReader {
        override val columnNames: Array<String> = arrayOf("id", "name")
        private var rowIndex = -1
        override fun moveToNext(): Boolean {
            rowIndex++
            return rowIndex < 3
        }

        override fun readColumnValue(index: Int, base64Encoder: Base64.Encoder): Any? {
            if (rowIndex == 1 && index == 1) {
                throw IllegalStateException("Simulated SQLiteBlobTooBigException on row 2")
            }
            return if (index == 0) (rowIndex + 1).toLong() else "row_$rowIndex"
        }
    }

    @Test
    fun writeRowsWithStats_skipsCorruptRowPreservesWrittenCountAndRescuesFollowingRows() {
        val sink = StrictStateCheckingSink()
        sink.beginObject()
        sink.name("PartialCorruptTable")
        sink.beginArray()
        val stats = RescueViewModel.writeRowsWithStats(FaultyMiddleOfThreeRowsReader(), sink)
        sink.endArray()
        sink.endObject()

        assertEquals(2, stats.writtenRows)
        assertEquals(1, stats.failedRows)
        assertEquals("IllegalStateException", stats.firstErrorName)
        assertTrue(sink.isBalanced())
        assertTrue(sink.events.contains("\"row_0\""))
        assertTrue(sink.events.contains("\"row_2\""))
    }
}
