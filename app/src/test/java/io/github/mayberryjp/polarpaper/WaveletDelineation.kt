package io.github.mayberryjp.polarpaper

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class WaveletLandmarks(
    val qrsOnset: Int,
    val qrsOffset: Int,
    val tPeak: Int?,
    val tEnd: Int?,
)

/**
 * Undecimated derivative-of-spline wavelet scales. Increasing the dilation lowers the
 * frequency band without changing the sample positions.
 */
internal fun ecgWaveletScales(samples: DoubleArray, levels: Int): List<DoubleArray> {
    require(levels in 1..8)
    if (samples.isEmpty()) return List(levels) { DoubleArray(0) }
    val result = ArrayList<DoubleArray>(levels)
    var smooth = samples.copyOf()
    repeat(levels) { level ->
        val step = 1 shl level
        val next = DoubleArray(samples.size) { i ->
            (smooth[(i - 2 * step).coerceAtLeast(0)] +
                4 * smooth[(i - step).coerceAtLeast(0)] +
                6 * smooth[i] +
                4 * smooth[(i + step).coerceAtMost(samples.lastIndex)] +
                smooth[(i + 2 * step).coerceAtMost(samples.lastIndex)]) / 16.0
        }
        result += DoubleArray(samples.size) { i ->
            (next[(i + 1).coerceAtMost(samples.lastIndex)] -
                next[(i - 1).coerceAtLeast(0)]) / 2.0
        }
        smooth = next
    }
    return result
}

/**
 * Research-only single-lead landmark estimates, inspired by Martínez et al.,
 * IEEE TBME 51(4), 2004. This is not their validated implementation. Samples
 * must be a contiguous, uniformly sampled segment in microvolts. Positions are
 * indices in that segment. Some insufficient or ambiguous waves are returned as null;
 * a non-null result is not a guarantee of accuracy.
 */
internal fun delineateWavelet(
    samples: DoubleArray,
    sampleRate: Int,
    peaks: IntArray,
    tWaveScaleIndex: Int = 1,
): List<WaveletLandmarks?> {
    require(sampleRate == 130) { "The research prototype only supports 130 Hz" }
    require(tWaveScaleIndex in 1..2)
    require(samples.all(Double::isFinite))
    require(peaks.indices.all { peaks[it] in samples.indices && (it == 0 || peaks[it] > peaks[it - 1]) })
    if (peaks.isEmpty()) return emptyList()

    fun duration(seconds: Double) = (sampleRate * seconds).roundToInt().coerceAtLeast(1)
    val scales = ecgWaveletScales(samples, 3)
    val qrs = scales[0]
    val t = scales[tWaveScaleIndex]

    fun maxima(signal: DoubleArray, from: Int, to: Int): List<Int> =
        (from.coerceAtLeast(1)..to.coerceAtMost(signal.lastIndex - 1)).filter {
            abs(signal[it]) >= abs(signal[it - 1]) && abs(signal[it]) > abs(signal[it + 1])
        }

    fun edge(signal: DoubleArray, slope: Int, direction: Int, limit: Int, threshold: Double): Int {
        var i = slope
        while (i != limit) {
            val next = i + direction
            if (abs(signal[next]) <= threshold || abs(signal[next]) > abs(signal[i])) return next
            i = next
        }
        return i
    }

    return peaks.mapIndexed { index, peak ->
        val left = peak - duration(0.14)
        val right = peak + duration(0.20)
        if (left < duration(0.1) || right + duration(0.1) >= samples.size) return@mapIndexed null
        val qrsMaxima = maxima(qrs, left, right)
        val mainMaxima = qrsMaxima.filter { it <= peak + duration(0.14) }
        val maxQrs = mainMaxima.maxOfOrNull { abs(qrs[it]) } ?: return@mapIndexed null
        if (maxQrs < 6.0) return@mapIndexed null
        val main = mainMaxima.maxBy { abs(qrs[it]) }
        val first = qrsMaxima.firstOrNull { it <= main && abs(qrs[it]) >= maxQrs * 0.18 }
            ?: return@mapIndexed null
        val last = mainMaxima.lastOrNull { it >= main && abs(qrs[it]) >= maxQrs * 0.18 }
            ?: return@mapIndexed null
        val onset = edge(qrs, first, -1, left, abs(qrs[first]) * 0.2)
        val normalOffset = edge(qrs, last, 1, right, abs(qrs[last]) * 0.2)
        val noise = ((peak - duration(0.28)).coerceAtLeast(0)..left - duration(0.03))
            .map { abs(qrs[it]) }.sorted()
        val weakThreshold = maxOf(maxQrs * 0.03, noise[noise.size / 2] * 3)
        val weakLast = qrsMaxima.lastOrNull {
            it >= main && abs(qrs[it]) >= weakThreshold &&
                (it == main || abs(qrs[it]) >= abs(scales[1][it]) * 1.4)
        } ?: main
        val weakOffset = edge(qrs, weakLast, 1, right, abs(qrs[weakLast]) * 0.2)
        val offset = if (weakOffset >= normalOffset &&
            weakOffset - normalOffset <= duration(0.10) &&
            weakOffset - onset <= duration(0.24)) weakOffset else normalOffset
        if (offset - onset !in duration(0.04)..duration(0.24)) return@mapIndexed null

        val next = peaks.getOrNull(index + 1) ?: return@mapIndexed WaveletLandmarks(onset, offset, null, null)
        val start = offset + duration(0.05)
        val end = minOf(peak + duration(0.65), next - duration(0.16), samples.lastIndex - duration(0.1))
        if (start >= end) return@mapIndexed WaveletLandmarks(onset, offset, null, null)
        val rms = sqrt((start..end).sumOf { t[it] * t[it] } / (end - start + 1))
        val extrema = maxima(t, start, end)
        val maxT = extrema.maxOfOrNull { abs(t[it]) } ?: return@mapIndexed WaveletLandmarks(onset, offset, null, null)
        val significant = extrema.filter { abs(t[it]) >= maxOf(0.5, rms * 0.25, maxT * 0.125) }
        val pairs = significant.zipWithNext().filter { (a, b) ->
            t[a] * t[b] < 0 && b - a in duration(0.04)..duration(0.25)
        }
        val expected = peak + 0.22 * sqrt((next - peak).toDouble() / sampleRate) * sampleRate
        val pair = pairs.maxByOrNull { (a, b) ->
            val crossing = (a until b).minBy { abs(t[it]) }
            0.1 * minOf(abs(t[a]), abs(t[b])) / maxT - abs(crossing - expected) / sampleRate
        }
            ?: return@mapIndexed WaveletLandmarks(onset, offset, null, null)
        val firstCrossing = (pair.first until pair.second).minBy { abs(t[it]) }
        val following = pairs.firstOrNull { (a, b) ->
            if (a != pair.second || abs(t[b]) < abs(t[pair.first]) * 0.4 ||
                firstCrossing - peak >= duration(0.20)) false
            else {
                val nextCrossing = (a until b).minBy { abs(t[it]) }
                nextCrossing - firstCrossing <= duration(0.13) &&
                    nextCrossing - peak >= duration(0.22)
            }
        }
        val (before, after) = following ?: pair
        val crossing = (before until after).minBy { abs(t[it]) }
        if (crossing - peak > (next - peak) * 0.70) {
            return@mapIndexed WaveletLandmarks(onset, offset, null, null)
        }
        val tEnd = edge(t, after, 1, end, abs(t[after]) * 0.4)
        if (tEnd == end || tEnd <= crossing) WaveletLandmarks(onset, offset, null, null)
        else WaveletLandmarks(onset, offset, crossing, tEnd)
    }
}
