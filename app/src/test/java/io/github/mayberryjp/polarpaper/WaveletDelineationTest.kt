package io.github.mayberryjp.polarpaper

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class WaveletDelineationTest {
    @Test fun scalesRejectDcAndPreserveTimeAndPolarity() {
        val signal = DoubleArray(500) { i -> 300 * sin(i * 2 * PI / 40) }
        val original = ecgWaveletScales(signal, 4)
        val shifted = ecgWaveletScales(DoubleArray(500) { i -> 10_000 - signal[i] }, 4)
        original.zip(shifted).forEach { (a, b) ->
            for (i in 40 until 460) assertEquals(-a[i], b[i], 1e-8)
        }
        assertTrue(ecgWaveletScales(DoubleArray(500) { 25_000.0 }, 4)
            .all { level -> level.all { it == 0.0 } })
    }

    @Test fun cleanSyntheticBeatsHaveStableLandmarksWithInvertedPolarity() {
        val peaks = intArrayOf(130, 260, 390)
        val signal = DoubleArray(520) { index ->
            peaks.sumOf { peak ->
                1000 * gaussian(index - peak, 2.0) + 220 * gaussian(index - peak - 35, 7.0)
            }
        }
        val forward = delineateWavelet(signal, 130, peaks)
        val inverted = delineateWavelet(DoubleArray(signal.size) { 5000 - signal[it] }, 130, peaks)
        assertEquals(forward, inverted)
        for (i in 0..1) {
            val beat = requireNotNull(forward[i])
            assertTrue(beat.qrsOnset < peaks[i])
            assertTrue(beat.qrsOffset > peaks[i])
            assertTrue(requireNotNull(beat.tPeak) in peaks[i] + 30..peaks[i] + 40)
            assertTrue(requireNotNull(beat.tEnd) > beat.tPeak)
        }
        assertNull(requireNotNull(forward.last()).tEnd)
    }

    @Test fun flatSignalAndIncompleteWindowsDoNotProduceLandmarks() {
        val flat = DoubleArray(300) { 1200.0 }
        assertEquals(listOf(null, null, null), delineateWavelet(flat, 130, intArrayOf(5, 150, 295)))
        assertTrue(delineateWavelet(flat, 130, intArrayOf()).isEmpty())
    }

    @Test fun absentTWaveDoesNotProduceATerminalLandmark() {
        val peaks = intArrayOf(130, 260)
        val signal = DoubleArray(390) { i -> peaks.sumOf { 1000 * gaussian(i - it, 2.0) } }
        val first = requireNotNull(delineateWavelet(signal, 130, peaks).first())
        assertNull(first.tPeak)
        assertNull(first.tEnd)
    }

    @Test fun lateTWaveCanBeLocatedBeforeTheNextBeat() {
        val peaks = intArrayOf(130, 260)
        val signal = DoubleArray(390) { i ->
            peaks.sumOf { 1000 * gaussian(i - it, 2.0) } + 220 * gaussian(i - 204, 3.0)
        }
        val result = requireNotNull(delineateWavelet(signal, 130, peaks).first())
        assertTrue(requireNotNull(result.tPeak) in 200..208)
        assertTrue(requireNotNull(result.tEnd) > 204)
    }

    @Test fun laterBroadQrsSlopeIsNotShortenedByEarlierSharpSlope() {
        val signal = DoubleArray(390) { i ->
            -800 * gaussian(i - 130, 2.0) + 600 / (1 + exp(-(i - 142) / 3.0))
        }
        val result = requireNotNull(delineateWavelet(signal, 130, intArrayOf(130)).single())
        assertTrue(result.qrsOffset > 142)
    }

    @Test fun benchmarkCountsMissingMeasurementsAndUsesAllReferenceBeats() {
        val summary = summarizeIntervals(
            listOf(10, 10, 10, 10, 30),
            listOf(10, 10, 10, 10, null),
            20.0,
        )
        assertEquals(4, summary.available)
        assertEquals(4, summary.withinTolerance)
        assertEquals(14 * 1000.0 / 130, summary.referenceMeanMs, 1e-8)
        assertEquals(10 * 1000.0 / 130, requireNotNull(summary.measuredMeanMs), 1e-8)
        assertFalse(summary.passesRecordCheck(20.0))
        assertFalse(summarizeIntervals(listOf(10, 10), listOf(10, null), 20.0).passesRecordCheck(20.0))
    }

    @Test fun scaleAgreementRequiresBothEndsAndConsistentTiming() {
        val fine = WaveletLandmarks(100, 110, 135, 150)
        assertTrue(passesScaleAgreement(fine, fine.copy(tEnd = 153)))
        assertFalse(passesScaleAgreement(fine, fine.copy(tEnd = 150)))
        assertFalse(passesScaleAgreement(fine, fine.copy(tEnd = null)))
        assertFalse(passesScaleAgreement(null, fine))
    }

    @Test fun invalidInputsAreRejected() {
        val samples = DoubleArray(300)
        assertThrows(IllegalArgumentException::class.java) { delineateWavelet(samples, 250, intArrayOf(100)) }
        assertThrows(IllegalArgumentException::class.java) { delineateWavelet(samples, 130, intArrayOf(100, 100)) }
        samples[50] = Double.NaN
        assertThrows(IllegalArgumentException::class.java) { delineateWavelet(samples, 130, intArrayOf(100)) }
    }

    private fun gaussian(distance: Int, width: Double) = exp(-0.5 * (distance / width) * (distance / width))
}
