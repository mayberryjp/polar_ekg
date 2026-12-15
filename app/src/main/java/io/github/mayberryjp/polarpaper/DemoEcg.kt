package io.github.mayberryjp.polarpaper

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun demoEcg(endNs: Long): List<EcgPoint> {
    val rate = 130
    val last = endNs * rate / 1_000_000_000L
    val first = ((endNs - ECG_PREVIEW_WINDOW_NS).coerceAtLeast(0) * rate / 1_000_000_000L)
    return (first..last).map { index ->
        val seconds = index.toDouble() / rate
        val phase = seconds * 72 / 60 % 1.0
        val microVolts = 120 * peak(phase, 0.18, 0.035) -
            180 * peak(phase, 0.36, 0.012) +
            1100 * peak(phase, 0.4, 0.012) -
            280 * peak(phase, 0.44, 0.016) +
            280 * peak(phase, 0.68, 0.06) +
            15 * sin(2 * PI * 0.2 * seconds)
        EcgPoint(index * 1_000_000_000L / rate, microVolts.roundToInt())
    }
}

private fun peak(phase: Double, center: Double, width: Double): Double {
    val distance = (phase - center) / width
    return exp(-0.5 * distance * distance)
}
