package io.github.mayberryjp.polarpaper

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal const val RHYTHM_ANALYSIS_VERSION = 2
internal const val ECTOPIC_CONTEXT_BEATS = 11
const val RHYTHM_NOTICE = "Experimental - not clinically validated."

enum class EventKind(val title: String, val edfLabel: String) {
    MARKER("Manual marker", "MARK"),
    PREMATURE("Possible ectopic RR pattern", "ECTOPY?"),
    LONG_INTERVAL("Long detected-beat interval", "LONG-RR?"),
    IRREGULAR("Sustained irregular RR pattern", "IRREG?"),
    FAST("Sustained rate above 120 bpm", "FAST?"),
    SLOW("Sustained rate below 45 bpm", "SLOW?"),
}

data class ReviewEvent(
    val kind: EventKind, val sensorNs: Long, val durationNs: Long = 0,
    val detail: String, val count: Int = 1, val id: Long = 0,
)

data class DetectedBeat(val sensorNs: Long, val segment: Int)
data class RhythmAnalysis(val beats: List<DetectedBeat>, val events: List<ReviewEvent>)
data class LiveRhythmSnapshot(val samples: List<EcgPoint>, val analysis: RhythmAnalysis)
data class RhythmCounts(val ectopicBeats: Int?, val otherEpisodes: Int?)

fun rhythmCounts(events: List<ReviewEvent>, detectedBeats: Int): RhythmCounts {
    val ectopic = events.filter { it.kind == EventKind.PREMATURE }.sumOf { it.count }
    val other = events.count { it.kind != EventKind.PREMATURE && it.kind != EventKind.MARKER }
    return RhythmCounts(ectopic.takeIf { detectedBeats >= ECTOPIC_CONTEXT_BEATS || it > 0 },
        other.takeIf { detectedBeats >= ECTOPIC_CONTEXT_BEATS || it > 0 })
}

internal fun possibleEctopicFlagPercent(counts: RhythmCounts?, detectedBeats: Int?): Double? {
    val count = counts?.ectopicBeats ?: return null
    val beats = detectedBeats?.takeIf { it > 0 } ?: return null
    require(count in 0..beats) { "Possible ectopic flag count exceeds detected QRS peaks" }
    return 100.0 * count / beats
}

internal fun analyzeLiveRhythm(samples: List<EcgPoint>, sampleRate: Int): LiveRhythmSnapshot {
    val analyzer = RhythmAnalyzer(sampleRate)
    samples.forEach(analyzer::add)
    return LiveRhythmSnapshot(samples.toList(), analyzer.finish())
}

/** Pan-Tompkins-inspired QRS front end, adapted to the actual sample rate; not a validated implementation. */
class RhythmAnalyzer(private val sampleRate: Int) {
    private data class Point(val ns: Long, val value: Double, val slope: Double)
    private data class Candidate(
        val ns: Long, val energy: Double, val amplitude: Double, val slope: Double, val segment: Int,
    )

    private val highPass = Biquad(sampleRate, 5.0, highPass = true)
    private val lowPass = Biquad(sampleRate, 18.0, highPass = false)
    private val integration = DoubleArray((sampleRate * 0.15).roundToInt().coerceAtLeast(1))
    private val history = ArrayDeque<Point>()
    private val candidates = mutableListOf<Candidate>()
    private var pending: Candidate? = null
    private var segment = 0
    private var lastNs: Long? = null
    private var previousFiltered = 0.0
    private var energyBefore = 0.0
    private var previousEnergy = 0.0
    private var sum = 0.0
    private var integrationIndex = 0
    private var integrationCount = 0
    private var offset: Double? = null

    init { require(sampleRate >= 50) { "Rhythm review requires an ECG sample rate of at least 50 Hz" } }

    fun add(sample: EcgPoint) {
        val last = lastNs
        require(last == null || sample.sensorNs > last) { "ECG timestamps must increase for rhythm review" }
        if (last != null && sample.sensorNs - last > 30_000_000L) resetSegment()
        lastNs = sample.sensorNs
        val anchor = offset ?: sample.microVolts.toDouble().also { offset = it }
        val filtered = lowPass.add(highPass.add(sample.microVolts.toDouble() - anchor))
        if (abs(filtered) > 10_000) {
            resetSegment()
            return
        }
        val slope = abs(filtered - previousFiltered)
        previousFiltered = filtered
        sum += slope * slope - integration[integrationIndex]
        integration[integrationIndex] = slope * slope
        integrationIndex = (integrationIndex + 1) % integration.size
        integrationCount = (integrationCount + 1).coerceAtMost(integration.size)
        val energy = sum.coerceAtLeast(0.0) / integrationCount
        history.addLast(Point(sample.sensorNs, filtered, slope))
        while (history.isNotEmpty() && history.first().ns < sample.sensorNs - 200_000_000L) history.removeFirst()
        if (previousEnergy > 0 && previousEnergy >= energyBefore && previousEnergy > energy) {
            val peak = history.maxBy { abs(it.value) }
            val candidate = Candidate(peak.ns, previousEnergy, abs(peak.value), history.maxOf { it.slope }, segment)
            val old = pending
            if (old != null && candidate.ns - old.ns < 180_000_000L) {
                if (candidate.energy > old.energy) pending = candidate
            } else {
                old?.let(candidates::add)
                pending = candidate
            }
        }
        energyBefore = previousEnergy
        previousEnergy = energy
    }

    fun finish(): RhythmAnalysis {
        pending?.let(candidates::add)
        pending = null
        val beats = candidates.groupBy { it.segment }.values.flatMap(::selectBeats)
        return RhythmAnalysis(beats, classifyBeats(beats))
    }

    private fun resetSegment() {
        pending?.let(candidates::add)
        pending = null
        segment++
        highPass.reset()
        lowPass.reset()
        integration.fill(0.0)
        integrationIndex = 0
        integrationCount = 0
        sum = 0.0
        previousFiltered = 0.0
        energyBefore = 0.0
        previousEnergy = 0.0
        history.clear()
        offset = null
    }

    private fun selectBeats(input: List<Candidate>): List<DetectedBeat> {
        val learning = input.takeWhile { it.ns - input.first().ns < 2_000_000_000L }
        var signal = learning.maxOf { it.energy } / 3
        var noise = (learning.map { it.energy }.average() / 2).coerceAtMost(signal / 2)
        var last: Candidate? = null
        val rr = ArrayDeque<Double>()
        val rejected = mutableListOf<Candidate>()
        val beats = mutableListOf<DetectedBeat>()
        fun accept(candidate: Candidate) {
            last?.let {
                val interval = (candidate.ns - it.ns) / 1e6
                if (interval in 250.0..2000.0) {
                    rr.addLast(interval)
                    if (rr.size > 8) rr.removeFirst()
                }
            }
            beats += DetectedBeat(candidate.ns, candidate.segment)
            last = candidate
            signal = 0.125 * candidate.energy + 0.875 * signal
            rejected.clear()
        }
        input.forEach { candidate ->
            val threshold = noise + 0.25 * (signal - noise).coerceAtLeast(0.0)
            val previous = last
            if (previous != null && rr.size >= 3 && candidate.ns - previous.ns > 1.66 * median(rr.toList()) * 1e6) {
                rejected.filter {
                    it.ns - previous.ns >= 360_000_000L && candidate.ns - it.ns >= 200_000_000L &&
                        it.energy >= threshold / 2 && it.amplitude >= 50
                }.maxByOrNull { it.energy }?.let(::accept)
            }
            val current = last
            val separation = current?.let { candidate.ns - it.ns } ?: Long.MAX_VALUE
            val tWave = current != null && separation < 360_000_000L && candidate.slope < current.slope / 2
            if (candidate.energy >= threshold && candidate.amplitude >= 50 && separation >= 200_000_000L && !tWave) {
                accept(candidate)
            } else {
                noise = 0.125 * candidate.energy + 0.875 * noise
                rejected += candidate
            }
        }
        return beats
    }
}

internal fun classifyBeats(beats: List<DetectedBeat>): List<ReviewEvent> {
    val events = mutableListOf<ReviewEvent>()
    beats.groupBy { it.segment }.values.forEach { group ->
        val rr = group.zipWithNext { a, b -> (b.sensorNs - a.sensorNs) / 1e6 }
        rr.forEachIndexed { index, interval ->
            if (interval >= 2000) events += ReviewEvent(EventKind.LONG_INTERVAL, group[index].sensorNs,
                (interval * 1e6).toLong(), "Detected peaks are ${interval.roundToInt()} ms apart; missed peaks or artifact can cause this.")
            if (index >= 8 && index < rr.lastIndex) {
                val baseline = rr.subList((index - 20).coerceAtLeast(0), index).filter { it in 250.0..2000.0 }
                if (baseline.size >= 8) {
                    val center = median(baseline)
                    val spread = median(baseline.map { abs(it - center) })
                    val threshold = max(center * 0.20, 3.5 * spread)
                    val next = rr[index + 1]
                    if (interval in 250.0..2000.0 && interval < center - threshold && next > center + threshold &&
                        abs(interval + next - 2 * center) <= center * 0.20) {
                        events += ReviewEvent(EventKind.PREMATURE, group[index + 1].sensorNs,
                            detail = "Short/long RR pair ${interval.roundToInt()} / ${next.roundToInt()} ms; local median ${center.roundToInt()} ms. " +
                                "May be ectopy, artifact, or a detection error; PAC/PVC type cannot be determined.")
                    }
                }
            }
        }
        var start = 0
        while (start < rr.size) {
            var end = start
            while (end < rr.size && group[end + 1].sensorNs - group[start].sensorNs < 30_000_000_000L) end++
            if (end < rr.size) {
                val window = rr.subList(start, end + 1)
                val valid = window.filter { it in 250.0..2000.0 }
                if (valid.size >= 20 && valid.size == window.size) {
                    val mean = valid.average()
                    val differences = valid.zipWithNext { a, b -> b - a }
                    val relativeRmssd = sqrt(differences.sumOf { it * it } / differences.size) / mean
                    val varied = differences.count { abs(it) > 80 }.toDouble() / differences.size
                    val duration = group[end + 1].sensorNs - group[start].sensorNs
                    if (relativeRmssd > 0.20 && varied > 0.35) {
                        events += ReviewEvent(EventKind.IRREGULAR, group[start].sensorNs, duration,
                            "At least 30 seconds of variable detected RR intervals. This does not distinguish AF, ectopy, normal variation, or artifact.")
                    }
                    if (valid.count { 60_000 / it > 120 } >= valid.size * 0.9) {
                        events += ReviewEvent(EventKind.FAST, group[start].sensorNs, duration,
                            "Rate above 120 bpm for most of this window. Exercise can explain a high rate.")
                    }
                    if (valid.count { 60_000 / it < 45 } >= valid.size * 0.9) {
                        events += ReviewEvent(EventKind.SLOW, group[start].sensorNs, duration,
                            "Rate below 45 bpm for most of this window. Rest, fitness, or detection errors can explain a low rate.")
                    }
                }
            }
            start = (start + 5).coerceAtMost(rr.size)
        }
    }
    val grouped = mutableListOf<ReviewEvent>()
    val lastByKind = mutableMapOf<EventKind, Int>()
    events.sortedBy { it.sensorNs }.forEach { event ->
        val index = lastByKind[event.kind]
        val previous = index?.let { grouped[it] }
        if (previous != null && event.sensorNs - previous.sensorNs - previous.durationNs <= 5_000_000_000L) {
            grouped[index] = previous.copy(
                durationNs = max(previous.durationNs, event.sensorNs + event.durationNs - previous.sensorNs),
                count = previous.count + event.count,
            )
        } else {
            lastByKind[event.kind] = grouped.size
            grouped += event
        }
    }
    return grouped.sortedBy { it.sensorNs }
}

private fun median(values: List<Double>): Double {
    val sorted = values.sorted()
    return if (sorted.size % 2 == 0) (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2 else sorted[sorted.size / 2]
}

private class Biquad(rate: Int, cutoff: Double, highPass: Boolean) {
    private val omega = 2 * PI * cutoff / rate
    private val alpha = sin(omega) / sqrt(2.0)
    private val scale = 1 / (1 + alpha)
    private val b0 = (1 + if (highPass) cos(omega) else -cos(omega)) * scale / 2
    private val b1 = (if (highPass) -(1 + cos(omega)) else 1 - cos(omega)) * scale
    private val a1 = -2 * cos(omega) * scale
    private val a2 = (1 - alpha) * scale
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    fun add(x: Double): Double {
        val y = b0 * x + b1 * x1 + b0 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }

    fun reset() { x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0 }
}
