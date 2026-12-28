/*
 * Copyright (c) 2026. PsychonautWiki Journal Contributors.
 */

package com.isaakhanimann.journal.ui.tabs.journal.experience

import com.isaakhanimann.journal.ui.tabs.stats.pk.PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS
import com.isaakhanimann.journal.ui.tabs.stats.pk.PK_MAX_VIEWPORT_SPAN_SECONDS
import com.isaakhanimann.journal.ui.tabs.stats.pk.computeNiceTimeTicks
import com.isaakhanimann.journal.ui.tabs.stats.pk.computeSimulationBufferBounds
import com.isaakhanimann.journal.ui.tabs.stats.pk.computeZoomedViewport
import com.isaakhanimann.journal.ui.tabs.stats.pk.shouldRecenterSimulationBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.abs

class ExperiencePkTimelineViewportTest {

    @Test
    fun experienceZoomViewport_supportsDownToTwoHoursAndPreservesAnchor() {
        val start = 1_750_000_000L
        val span = 25L * 3600L
        val end = start + span
        val anchorFrac = 0.4f
        val expectedAnchor = start + (span * anchorFrac).toLong()

        val (zoomedStart, zoomedEnd) = computeZoomedViewport(
            currentStartEpochSecond = start,
            currentEndEpochSecond = end,
            scaleFactor = 5f,
            anchorFraction = anchorFrac,
            minSpanSeconds = PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS,
            maxSpanSeconds = PK_MAX_VIEWPORT_SPAN_SECONDS,
        )
        assertEquals(5L * 3600L, zoomedEnd - zoomedStart)
        val actualAnchor = zoomedStart + ((zoomedEnd - zoomedStart) * anchorFrac).toLong()
        assertTrue(abs(actualAnchor - expectedAnchor) <= 2L)

        // 极限放大受 2h 下限约束
        val (minStart, minEnd) = computeZoomedViewport(
            currentStartEpochSecond = start,
            currentEndEpochSecond = end,
            scaleFactor = 1000f,
            anchorFraction = 0.5f,
            minSpanSeconds = PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS,
            maxSpanSeconds = PK_MAX_VIEWPORT_SPAN_SECONDS,
        )
        assertEquals(PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS, minEnd - minStart)
    }

    @Test
    fun highZoomSimulationBuffer_doesNotThrashRecenteringAtTwoHourSpan() {
        val vpStart = 1_750_000_000L
        val vpEnd = vpStart + PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS
        val (bufStart, bufEnd) = computeSimulationBufferBounds(
            viewportStartEpochSecond = vpStart,
            viewportEndEpochSecond = vpEnd,
            minSidePadSeconds = ExperienceViewModel.EXPERIENCE_PK_BUFFER_MIN_SIDE_PAD_SECONDS,
        )
        // 2h 视口 + 左右各 3h 缓冲 = 8h (4× 视口)，不应立刻触发重算抖动
        assertEquals(8L * 3600L, bufEnd - bufStart)
        assertFalse(shouldRecenterSimulationBuffer(vpStart, vpEnd, bufStart, bufEnd))

        // 小幅平移 1h 仍在缓冲中央，不应重算
        assertFalse(shouldRecenterSimulationBuffer(vpStart + 3600L, vpEnd + 3600L, bufStart, bufEnd))
        assertFalse(shouldRecenterSimulationBuffer(vpStart - 3600L, vpEnd - 3600L, bufStart, bufEnd))

        // 滑近缓冲边缘时触发无缝扩展
        val nearEdgeStart = bufEnd - PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS - 600L
        assertTrue(
            shouldRecenterSimulationBuffer(
                viewportStartEpochSecond = nearEdgeStart,
                viewportEndEpochSecond = nearEdgeStart + PK_EXPERIENCE_MIN_VIEWPORT_SPAN_SECONDS,
                bufferStartEpochSecond = bufStart,
                bufferEndEpochSecond = bufEnd,
            )
        )
    }

    @Test
    fun niceTimeTicks_handlesTwoHourAndFiveHourZoomCleanly() {
        val start = Instant.parse("2026-12-09T10:17:00Z").epochSecond

        val ticks2h = computeNiceTimeTicks(start, start + 2L * 3600L, ZoneOffset.UTC)
        assertTrue("Expected 3..5 half-hour ticks for 2h window, got ${ticks2h.size}", ticks2h.size in 3..5)
        ticks2h.forEach { tick ->
            assertTrue(tick.epochSecond in start..(start + 2L * 3600L))
            assertTrue(tick.label.endsWith(":00") || tick.label.endsWith(":30") || tick.label.contains("/"))
            assertFalse(tick.label.contains(":17"))
        }

        val ticks5h = computeNiceTimeTicks(start, start + 5L * 3600L, ZoneOffset.UTC)
        assertTrue("Expected 4..6 hourly ticks for 5h window, got ${ticks5h.size}", ticks5h.size in 4..6)
        ticks5h.forEach { tick ->
            assertTrue(tick.epochSecond in start..(start + 5L * 3600L))
            assertTrue(tick.label.endsWith(":00") || tick.label.contains("/"))
            assertFalse(tick.label.contains(":17"))
        }
    }
}
