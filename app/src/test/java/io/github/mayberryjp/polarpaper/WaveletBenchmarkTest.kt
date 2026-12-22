package io.github.mayberryjp.polarpaper

import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assume.assumeTrue
import org.junit.Test

internal data class IntervalSummary(
    val available: Int,
    val total: Int,
    val referenceMeanMs: Double,
    val measuredMeanMs: Double?,
    val withinTolerance: Int,
) {
    fun passesRecordCheck(toleranceMs: Double): Boolean =
        available * 5 >= total * 4 &&
            measuredMeanMs != null && abs(measuredMeanMs - referenceMeanMs) <= toleranceMs
}

internal fun summarizeIntervals(
    references: List<Int>,
    estimates: List<Int?>,
    toleranceMs: Double,
): IntervalSummary {
    require(references.isNotEmpty() && references.size == estimates.size)
    val available = estimates.filterNotNull()
    return IntervalSummary(
        available = available.size,
        total = references.size,
        referenceMeanMs = references.average() * 1000 / 130,
        measuredMeanMs = available.takeIf { it.isNotEmpty() }?.average()?.times(1000.0 / 130),
        withinTolerance = references.indices.count { i ->
            estimates[i]?.let { abs(it - references[i]) * 1000.0 / 130 <= toleranceMs } == true
        },
    )
}

/** An experimental screening rule, not evidence that an individual boundary is correct. */
internal fun passesScaleAgreement(fine: WaveletLandmarks?, coarse: WaveletLandmarks?): Boolean {
    val fineEnd = fine?.tEnd ?: return false
    val coarseEnd = coarse?.tEnd ?: return false
    return (coarseEnd - fineEnd) * 1000.0 / 130.0 in 15.0..35.0
}

/** Optional research benchmark. Inputs are documented in the README. */
class WaveletBenchmarkTest {
    @Test fun benchmark() {
        val directory = System.getenv("QTDB_BENCH")
        val records = System.getenv("QTDB_RECORDS")
        assumeTrue("Set QTDB_BENCH and QTDB_RECORDS to run the research benchmark", directory != null || records != null)
        val root = File(requireNotNull(directory))
        val report = StringBuilder()
        val qrsSummaries = mutableListOf<IntervalSummary>()
        val qtSummaries = mutableListOf<IntervalSummary>()
        var screenedTotal = 0
        var screenedAccepted = 0
        var screenedQtAccurate = 0
        var screenedBothAccurate = 0
        var screenedBoundariesAccurate = 0
        var screenedQtBoundariesAccurate = 0
        for (name in requireNotNull(records).split(',')) {
            val signal = File(root, "$name.signal").readLines().map(String::toDouble).toDoubleArray()
            val truth = File(root, "$name.truth").readLines().map { row -> row.split(',').map(String::toInt) }
            val results = delineateWavelet(signal, 130, truth.map { it[1] }.toIntArray())
            report.append("$name n=${truth.size}")
            for ((label, getter, column) in listOf(
                Triple("onset", { r: WaveletLandmarks -> r.qrsOnset }, 0),
                Triple("offset", { r: WaveletLandmarks -> r.qrsOffset }, 2),
                Triple("tEnd", { r: WaveletLandmarks -> r.tEnd }, 4),
            )) {
                val errors = results.mapIndexedNotNull { i, result ->
                    result?.let(getter)?.let { (it - truth[i][column]) * 1000.0 / 130.0 }
                }
                val sorted = errors.map(::abs).sorted()
                report.append(" $label=${errors.size}/${truth.size}")
                if (sorted.isNotEmpty()) report.append(" mae=${"%.1f".format(sorted.average())} median=${"%.1f".format(sorted[sorted.size / 2])} <=40ms=${sorted.count { it <= 40.0 }}")
            }
            report.append('\n')
            val analyzer = RhythmAnalyzer(130)
            signal.forEachIndexed { i, value -> analyzer.add(EcgPoint(i * 1_000_000_000L / 130, value.toInt())) }
            val detected = analyzer.finish().beats.map { (it.sensorNs * 130.0 / 1e9).roundToInt() }.toIntArray()
            val detectedResults = delineateWavelet(signal, 130, detected)
            val coarseResults = delineateWavelet(signal, 130, detected, tWaveScaleIndex = 2)
            val matches = truth.map { row -> detected.indices.minByOrNull { abs(detected[it] - row[1]) }?.takeIf { abs(detected[it] - row[1]) <= 13 } }
            if (System.getenv("QTDB_VERBOSE") == "1") {
                matches.take(5).forEachIndexed { i, match ->
                    report.append("  truth=${truth[i]} peak=${match?.let { detected[it] }} result=${match?.let { detectedResults[it] }}\n")
                }
            }
            if (System.getenv("QTDB_VERBOSE") == "all") {
                matches.forEachIndexed { i, match ->
                    val result = match?.let { detectedResults[it] }
                    val row = listOf(name, i) + truth[i] + listOf(
                        match?.let { detected[it] } ?: -1,
                        match?.let { detected.getOrNull(it + 1) } ?: -1,
                        result?.qrsOnset ?: -1, result?.qrsOffset ?: -1,
                        result?.tPeak ?: -1, result?.tEnd ?: -1,
                    )
                    report.append("DATA,${row.joinToString(",")}\n")
                }
            }
            report.append("  detector matches=${matches.count { it != null }}/${truth.size}")
            for ((label, getter, column) in listOf(
                Triple("onset", { r: WaveletLandmarks -> r.qrsOnset }, 0),
                Triple("offset", { r: WaveletLandmarks -> r.qrsOffset }, 2),
                Triple("tEnd", { r: WaveletLandmarks -> r.tEnd }, 4),
            )) {
                val errors = matches.mapIndexedNotNull { i, match ->
                    match?.let { detectedResults[it] }?.let(getter)?.let { abs(it - truth[i][column]) * 1000.0 / 130.0 }
                }
                report.append(" $label=${errors.size}/${truth.size}")
                if (errors.isNotEmpty()) report.append(" mae=${"%.1f".format(errors.average())} <=40ms=${errors.count { it <= 40.0 }}")
            }
            val intervalErrors = matches.mapIndexedNotNull { i, match ->
                val value = match?.let { detectedResults[it] } ?: return@mapIndexedNotNull null
                val end = value.tEnd ?: return@mapIndexedNotNull null
                abs((end - value.qrsOnset) - (truth[i][4] - truth[i][0])) * 1000.0 / 130.0
            }
            report.append(" QT=${intervalErrors.size}/${truth.size}")
            if (intervalErrors.isNotEmpty()) report.append(" mae=${"%.1f".format(intervalErrors.average())} <=40ms=${intervalErrors.count { it <= 40.0 }}")
            report.append('\n')
            val matchedResults = matches.map { match -> match?.let { detectedResults[it] } }
            val screened = matches.mapIndexedNotNull { i, match ->
                if (match != null && passesScaleAgreement(detectedResults[match], coarseResults[match])) {
                    i to requireNotNull(detectedResults[match])
                } else null
            }
            val accurateQt = screened.count { (i, result) ->
                abs((requireNotNull(result.tEnd) - result.qrsOnset) - (truth[i][4] - truth[i][0])) * 1000.0 / 130 <= 40
            }
            val accurateBoth = screened.count { (i, result) ->
                abs((requireNotNull(result.tEnd) - result.qrsOnset) - (truth[i][4] - truth[i][0])) * 1000.0 / 130 <= 40 &&
                    abs((result.qrsOffset - result.qrsOnset) - (truth[i][2] - truth[i][0])) * 1000.0 / 130 <= 20
            }
            val accurateBoundaries = screened.count { (i, result) ->
                abs(result.qrsOnset - truth[i][0]) * 1000.0 / 130 <= 20 &&
                    abs(result.qrsOffset - truth[i][2]) * 1000.0 / 130 <= 20 &&
                    abs(requireNotNull(result.tEnd) - truth[i][4]) * 1000.0 / 130 <= 40
            }
            val accurateQtBoundaries = screened.count { (i, result) ->
                abs(result.qrsOnset - truth[i][0]) * 1000.0 / 130 <= 20 &&
                    abs(requireNotNull(result.tEnd) - truth[i][4]) * 1000.0 / 130 <= 40
            }
            screenedTotal += truth.size
            screenedAccepted += screened.size
            screenedQtAccurate += accurateQt
            screenedBothAccurate += accurateBoth
            screenedBoundariesAccurate += accurateBoundaries
            screenedQtBoundariesAccurate += accurateQtBoundaries
            report.append("  scale-screen accepted=${screened.size}/${truth.size}")
            report.append(" QT-within-40ms=$accurateQt/${screened.size}")
            report.append(" QRS-within-20ms-and-QT-within-40ms=$accurateBoth/${screened.size}")
            report.append(" boundaries-within-tolerance=$accurateBoundaries/${screened.size}\n")
            val qrsSummary = summarizeIntervals(
                truth.map { it[2] - it[0] },
                matchedResults.map { it?.let { result -> result.qrsOffset - result.qrsOnset } },
                20.0,
            )
            val qtSummary = summarizeIntervals(
                truth.map { it[4] - it[0] },
                matchedResults.map { it?.let { result -> result.tEnd?.minus(result.qrsOnset) } },
                40.0,
            )
            qrsSummaries += qrsSummary
            qtSummaries += qtSummary
            for ((label, summary) in listOf("QRS" to qrsSummary, "QT" to qtSummary)) {
                val error = summary.measuredMeanMs?.minus(summary.referenceMeanMs)
                report.append("  $label record coverage=${summary.available}/${summary.total}")
                report.append(" referenceMeanMs=${"%.1f".format(summary.referenceMeanMs)}")
                report.append(" measuredMeanMs=${summary.measuredMeanMs?.let { "%.1f".format(it) } ?: "unavailable"}")
                report.append(" signedMeanErrorMs=${error?.let { "%.1f".format(it) } ?: "unavailable"}")
                report.append(" beatsWithinTolerance=${summary.withinTolerance}/${summary.total}\n")
            }
        }
        report.append("Record checks: QRS=${qrsSummaries.count { it.passesRecordCheck(20.0) }}/${qrsSummaries.size}")
        report.append(" QT=${qtSummaries.count { it.passesRecordCheck(40.0) }}/${qtSummaries.size}\n")
        for ((label, summaries, threshold) in listOf(
            Triple("QRS", qrsSummaries, 20),
            Triple("QT", qtSummaries, 40),
        )) {
            report.append("$label coverage=${summaries.sumOf { it.available }}/${summaries.sumOf { it.total }}")
            report.append(" beats within ${threshold}ms=${summaries.sumOf { it.withinTolerance }}/${summaries.sumOf { it.total }}\n")
        }
        check(screenedTotal > 0) { "No reference beats were loaded" }
        report.append("Scale screen: accepted=$screenedAccepted/$screenedTotal")
        report.append(" rejected=${screenedTotal - screenedAccepted}/$screenedTotal")
        report.append(" rejectedPercent=${"%.1f".format(100.0 * (screenedTotal - screenedAccepted) / screenedTotal)}%")
        report.append(" QT-within-40ms=$screenedQtAccurate/$screenedAccepted")
        report.append(" both-within-tolerance=$screenedBothAccurate/$screenedAccepted")
        report.append(" boundaries-within-tolerance=$screenedBoundariesAccurate/$screenedAccepted\n")
        report.append(" QT-boundaries-within-tolerance=$screenedQtBoundariesAccurate/$screenedAccepted\n")
        report.append(" accepted-with-QT-boundary-error=${screenedAccepted - screenedQtBoundariesAccurate}/$screenedAccepted\n")
        println(report)
    }
}
