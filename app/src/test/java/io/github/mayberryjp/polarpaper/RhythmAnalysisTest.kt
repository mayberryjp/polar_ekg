package io.github.mayberryjp.polarpaper

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.exp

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

    @Test fun aCleanMinuteIsReviewableDespiteLargeBaselineOffsetsOrInvertedPolarity() {
        val minute = demoEcg(30_000_000_000L) + demoEcg(60_000_000_000L).filter { it.sensorNs > 30_000_000_000L }
        for (offset in listOf(-25_000, 25_000)) for (polarity in listOf(-1, 1)) {
            val result = analyzeLiveRhythm(minute.map { it.copy(microVolts = offset + polarity * it.microVolts) }, 130)
            assertTrue("Offset $offset polarity $polarity: ${result.analysis.beats.size} peaks", result.analysis.beats.size in 70..73)
            assertTrue(result.analysis.events.isEmpty())
            assertEquals(0, rhythmCounts(result.analysis.events, result.analysis.beats.size).ectopicBeats)
        }
    }

    @Test fun liveReviewFindsTheEctopicPatternAndFreezesItsSurroundingSamples() {
        val input = ectopicEcg().toMutableList()
        val snapshot = analyzeLiveRhythm(input, 130)
        val event = snapshot.analysis.events.single { it.kind == EventKind.PREMATURE }
        assertTrue(snapshot.samples.first().sensorNs < event.sensorNs - 5_000_000_000L)
        assertTrue(snapshot.samples.last().sensorNs > event.sensorNs + 5_000_000_000L)
        input.clear()
        assertTrue(snapshot.samples.isNotEmpty())
        assertEquals(1, rhythmCounts(snapshot.analysis.events, snapshot.analysis.beats.size).ectopicBeats)
    }

    @Test fun rhythmCountsExcludeMarkersAndDoNotConfuseGroupedEpisodesWithBeatCounts() {
        val events = listOf(
            ReviewEvent(EventKind.MARKER, 0, detail = ""),
            ReviewEvent(EventKind.PREMATURE, 1, detail = "", count = 3),
            ReviewEvent(EventKind.IRREGULAR, 2, detail = "", count = 6),
        )
        assertEquals(RhythmCounts(3, 1), rhythmCounts(events, 60))
        assertEquals(RhythmCounts(null, null), rhythmCounts(emptyList(), 0))
    }

    @Test fun possibleEctopicPercentUsesDetectedPeaksAndRequiresReviewableData() {
        assertNull(possibleEctopicFlagPercent(null, 60))
        assertNull(possibleEctopicFlagPercent(RhythmCounts(null, null), 10))
        assertNull(possibleEctopicFlagPercent(RhythmCounts(0, 0), 0))
        assertEquals(5.0, possibleEctopicFlagPercent(RhythmCounts(3, 1), 60)!!, 1e-9)
        assertEquals(0.0, possibleEctopicFlagPercent(RhythmCounts(0, 0), 60)!!, 0.0)
    }

    private fun ectopicEcg(): List<EcgPoint> {
        val intervals = MutableList(60) { 1.0 }.apply { this[25] = 0.6; this[26] = 1.4 }
        var time = 0.4
        val beatTimes = listOf(time) + intervals.map { time += it; time }
        return (0..60 * 130).map { index ->
            val second = index / 130.0
            val value = beatTimes.sumOf { beat -> 1100 * exp(-0.5 * ((second - beat) / 0.015).let { it * it }) }
            EcgPoint(index * 1_000_000_000L / 130, value.toInt())
        }
    }

    private fun beats(intervals: List<Double>): List<DetectedBeat> {
        var ns = 0L
        return listOf(DetectedBeat(ns, 0)) + intervals.map {
            ns += (it * 1e6).toLong()
            DetectedBeat(ns, 0)
        }
    }
}
