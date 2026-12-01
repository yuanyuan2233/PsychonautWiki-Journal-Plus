package com.isaakhanimann.journal.data.finder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HaversineDistanceTest {

    @Test
    fun identicalPointsHaveZeroDistance() {
        val d = HaversineDistance.distanceMeters(31.2304, 121.4737, 31.2304, 121.4737)
        assertEquals(0.0, d, 1e-6)
    }

    @Test
    fun shanghaiPeopleSquareToXujiahuiDistanceIsAccurate() {
        // 人民广场 (31.2304, 121.4737) -> 徐家汇 (31.1950, 121.4368) 约 5.2 km
        val d = HaversineDistance.distanceMeters(31.2304, 121.4737, 31.1950, 121.4368)
        assertTrue("预期约 5.2 km，实际=$d m", d in 5000.0..5500.0)
    }

    @Test
    fun nonFiniteInputReturnsNaN() {
        val d = HaversineDistance.distanceMeters(Double.NaN, 121.47, 31.23, 121.47)
        assertTrue(d.isNaN())
    }
}
