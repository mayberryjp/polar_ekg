package io.github.mayberryjp.polarpaper

import org.junit.Assert.*
import org.junit.Test

class DemoEcgTest {
    @Test fun movingDemoRetainsTimestampAlignedHistoryAndBothWavePolarities() {
        val earlier = demoEcg(30_000_000_000L)
        val later = demoEcg(30_100_000_000L)
        assertTrue(later.last().sensorNs > earlier.last().sensorNs)
        assertTrue(later.last().sensorNs - later.first().sensorNs >= 29_990_000_000L)
        assertTrue(later.zipWithNext().all { (a, b) -> b.sensorNs - a.sensorNs in 7_692_307L..7_692_308L })
        val shared = later.filter { it.sensorNs <= earlier.last().sensorNs }
        assertEquals(earlier.takeLast(shared.size), shared)
        assertTrue(later.any { it.microVolts > 900 })
        assertTrue(later.any { it.microVolts < -200 })
    }
}
