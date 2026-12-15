package io.github.mayberryjp.polarpaper

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class RhythmAnalysisTest {
    @Test fun regularSyntheticEcgHasOneDetectionPerBeatAndNoReviewFlags() {
        val analyzer = RhythmAnalyzer(130)
        demoEcg(30_000_000_000L).forEach(analyzer::add)
        val result = analyzer.finish()
        assertTrue("Detected ${result.beats.size} beats", result.beats.size in 35..37)
        assertTrue(result.beats.zipWithNext().all { (a, b) -> abs((b.sensorNs - a.sensorNs) / 1e6 - 833.33) < 30 })
        assertTrue(result.events.isEmpty())
    }

    @Test fun packetGapsAndLowAmplitudeNoiseDoNotBecomeRhythmEvents() {
        val analyzer = RhythmAnalyzer(130)
        demoEcg(30_000_000_000L).filterNot { it.sensorNs in 10_000_000_000L..14_000_000_000L }.forEach(analyzer::add)
        assertTrue(analyzer.finish().events.isEmpty())
        val noise = RhythmAnalyzer(130)
        repeat(3900) { noise.add(EcgPoint(it * 1_000_000_000L / 130, (8 * sin(it.toDouble())).toInt())) }
        assertTrue(noise.finish().beats.isEmpty())
    }

    @Test fun shortLongPairsAreReviewFlagsWithoutClaimingAClinicalDiagnosis() {
        val intervals = MutableList(45) { 1000.0 }
        intervals[15] = 600.0
        intervals[16] = 1400.0
        val events = classifyBeats(beats(intervals))
        assertEquals(1, events.count { it.kind == EventKind.PREMATURE })
        assertEquals(15_600_000_000L, events.first { it.kind == EventKind.PREMATURE }.sensorNs)
        assertTrue(classifyBeats(beats(intervals).mapIndexed { i, b -> b.copy(segment = if (i <= 15) 0 else 1) })
            .none { it.kind == EventKind.PREMATURE })
    }

    @Test fun sustainedIrregularityIsGroupedButModestSinusVariationIsNotFlagged() {
        val irregular = List(100) { listOf(610.0, 1320.0, 830.0, 1520.0, 560.0, 1110.0)[it % 6] }
        val events = classifyBeats(beats(irregular))
        assertEquals(1, events.count { it.kind == EventKind.IRREGULAR })
        assertTrue(events.first { it.kind == EventKind.IRREGULAR }.durationNs >= 60_000_000_000L)
        assertTrue(classifyBeats(beats(List(80) { 1000.0 + 100 * sin(it * 0.5) })).isEmpty())
    }

    @Test fun rateReviewRequiresThirtySecondsAndDoesNotBridgeSignalGaps() {
        assertTrue(classifyBeats(beats(List(70) { 500.0 })).none { it.kind == EventKind.FAST })
        assertEquals(1, classifyBeats(beats(List(80) { 450.0 })).count { it.kind == EventKind.FAST })
        assertEquals(1, classifyBeats(beats(List(25) { 1500.0 })).count { it.kind == EventKind.SLOW })
        val interrupted = beats(List(80) { 450.0 }).mapIndexed { index, beat ->
            beat.copy(segment = if (index < 41) 0 else 1)
        }
        assertTrue(classifyBeats(interrupted).none { it.kind == EventKind.FAST })
    }

    private fun beats(intervals: List<Double>): List<DetectedBeat> {
        var ns = 0L
        return listOf(DetectedBeat(ns, 0)) + intervals.map {
            ns += (it * 1e6).toLong()
            DetectedBeat(ns, 0)
        }
    }
}
