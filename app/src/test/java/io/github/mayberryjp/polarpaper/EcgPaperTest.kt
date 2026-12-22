package io.github.mayberryjp.polarpaper

import org.junit.Assert.*
import org.junit.Test

class EcgPaperTest {
    @Test fun stripTimesRunLeftToRightThenTopToBottomAndTrackTheLiveEdge() {
        val strips = paperStrips(60_000_000_000L, 3_500_000_000L, 3)
        assertEquals(49_500_000_000L, strips.first().startNs)
        assertTrue(strips.zipWithNext().all { (first, next) -> first.endNs == next.startNs })
        assertTrue(strips.all { it.endNs - it.startNs == 3_500_000_000L })
        assertEquals(60_000_000_000L, strips.last().endNs)
        val advanced = paperStrips(60_100_000_000L, 3_500_000_000L, 3)
        assertTrue(strips.zip(advanced).all { (before, after) -> after.startNs - before.startNs == 100_000_000L })
    }

    @Test fun eventSnapshotCentersTheEventStartEvenForLongEpisodesAndRecordingBoundaries() {
        val event = ReviewEvent(EventKind.FAST, 1_000_000_000L, 30_000_000_000L, "Long episode")
        val window = eventSnapshotWindow(event)
        assertEquals(-3_000_000_000L, window.startNs)
        assertEquals(5_000_000_000L, window.endNs)
    }
}
