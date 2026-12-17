package io.github.mayberryjp.polarpaper

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfDocument
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

enum class ReportFormat(val extension: String, val mimeType: String, val label: String) {
    PDF("pdf", "application/pdf", "PDF"), EDF("edf", "application/octet-stream", "EDF+"),
    ECG_CSV("ecg.csv", "text/csv", "ECG CSV"), RR_CSV("rr.csv", "text/csv", "RR CSV"),
    HR_CSV("hr.csv", "text/csv", "HR CSV"),
}

internal fun writeSessionEdf(
    file: File, summary: SessionSummary, range: EcgRange, events: List<ReviewEvent>,
    minimum: Int, maximum: Int, samples: Sequence<EcgPoint>,
) {
    val physicalMin = minOf(minimum, -32768)
    val physicalMax = maxOf(maximum, 32767)
    val period = BigDecimal.ONE.divide(BigDecimal(summary.sampleRate), 7, RoundingMode.DOWN)
    val duration = period.stripTrailingZeros().toPlainString().removePrefix("0")
    require(period.signum() > 0) { "Sample rate cannot be represented in this EDF+ layout" }
    fun seconds(ns: Long) = BigDecimal.valueOf(ns, 9).stripTrailingZeros().toPlainString()
    val fractionalStartNs = (summary.startedMs % 1000) * 1_000_000L
    fun onset(ns: Long) = seconds(ns - range.firstNs + fractionalStartNs)
    fun timekeeping(ns: Long) = "+${onset(ns)}\u0014\u0014\u0000"
    fun annotation(event: ReviewEvent): String =
        "+${onset(event.sensorNs)}\u0015${seconds(event.durationNs)}\u0014" +
            "${event.kind.edfLabel} x${event.count}\u0014\u0000"
    val annotations = events.groupBy { it.sensorNs }.mapValues { (_, value) -> value.joinToString("") { annotation(it) } }
    val notice = "+${onset(range.firstNs)}\u0014UNVALIDATED\u0014\u0000"
    val timeBytes = "+${(range.lastNs - range.firstNs + fractionalStartNs) / 1_000_000_000L}.123456789\u0014\u0014\u0000".length
    val annotationBytes = (maxOf(timeBytes + notice.length + annotations[range.firstNs].orEmpty().length,
        timeBytes + (annotations.values.maxOfOrNull { it.length } ?: 0)) + 1) / 2 * 2
    val start = Instant.ofEpochMilli(summary.startedMs).atOffset(ZoneOffset.UTC)
    require(start.year in 1985..2084) { "EDF+ export requires a recording date between 1985 and 2084" }
    file.outputStream().buffered().use { out ->
        fun field(value: String, width: Int) {
            require(value.length <= width && value.all { it.code in 32..126 }) { "EDF+ header field does not fit: $value" }
            out.write(value.padEnd(width).toByteArray(Charsets.US_ASCII))
        }
        field("0", 8)
        field("X X X X", 80)
        field("Startdate ${start.format(DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US)).uppercase(Locale.US)} " +
            "X X H10_${summary.device} UTC UNVALIDATED ns=${range.firstNs}", 80)
        field(start.format(DateTimeFormatter.ofPattern("dd.MM.yy", Locale.US)), 8)
        field(start.format(DateTimeFormatter.ofPattern("HH.mm.ss", Locale.US)), 8)
        field("768", 8)
        field("EDF+D", 44)
        field(summary.ecgSamples.toString(), 8)
        field(duration, 8)
        field("2", 4)
        listOf("ECG", "EDF Annotations").forEach { field(it, 16) }
        listOf("Polar H10 single lead", "").forEach { field(it, 80) }
        listOf("uV", "").forEach { field(it, 8) }
        listOf(physicalMin.toString(), "-1").forEach { field(it, 8) }
        listOf(physicalMax.toString(), "1").forEach { field(it, 8) }
        repeat(2) { field("-32768", 8) }
        repeat(2) { field("32767", 8) }
        repeat(2) { field("", 80) }
        listOf("1", (annotationBytes / 2).toString()).forEach { field(it, 8) }
        repeat(2) { field("", 32) }
        var previous: Long? = null
        var count = 0L
        val recordNs = period.movePointRight(9).longValueExact()
        // Single-sample EDF+D records preserve every sample and packet gap without zero-padding the ECG.
        samples.forEach { sample ->
            val last = previous
            require(last == null || sample.sensorNs - last >= recordNs) { "ECG timestamps overlap in EDF+ export" }
            val digital = (((sample.microVolts.toDouble() - physicalMin) / (physicalMax.toDouble() - physicalMin)) * 65535 - 32768).roundToInt()
            require(digital in -32768..32767) { "ECG amplitude exceeds EDF+ scaling" }
            out.write(digital and 255)
            out.write((digital shr 8) and 255)
            val text = timekeeping(sample.sensorNs) + (if (count == 0L) notice else "") + annotations[sample.sensorNs].orEmpty()
            require(text.length <= annotationBytes) { "EDF+ annotation exceeds its record" }
            out.write(text.toByteArray(Charsets.US_ASCII))
            repeat(annotationBytes - text.length) { out.write(0) }
            previous = sample.sensorNs
            count++
        }
        check(count == summary.ecgSamples) { "ECG changed during export" }
    }
}

internal fun writeSessionPdf(
    file: File, summary: SessionSummary, range: EcgRange?, events: List<ReviewEvent>,
    samples: (Long, Long) -> List<EcgPoint>,
) {
    val document = PdfDocument()
    try {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun text(canvas: Canvas, value: String, y: Float, size: Float = 11f, color: Int = Color.DKGRAY): Float {
            paint.color = color
            paint.style = Paint.Style.FILL
            paint.textSize = size
            var line = ""
            var cursor = y
            value.split(' ').forEach { word ->
                if (paint.measureText("$line $word") > 525 && line.isNotEmpty()) {
                    canvas.drawText(line, 35f, cursor, paint)
                    cursor += size + 5
                    line = word
                } else line = if (line.isEmpty()) word else "$line $word"
            }
            canvas.drawText(line, 35f, cursor, paint)
            return cursor + size + 7
        }
        val spanNs = (((560 - 35 - 10 * PDF_MM) / (25 * PDF_MM)) * 1e9).toLong()
        fun strip(canvas: Canvas, requested: Long, top: Float, label: String, event: ReviewEvent? = null) {
            val bounds = checkNotNull(range)
            val from = requested.coerceIn(bounds.firstNs, maxOf(bounds.firstNs, bounds.lastNs - spanNs))
            text(canvas, "$label  ${durationText((from - bounds.firstNs) / 1_000_000)}", top - 8, 10f)
            drawPdfStrip(canvas, samples(from, from + spanNs), from, top, 125f, event)
        }
        val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        var y = text(page.canvas, "POLAR EKG  |  SESSION SUMMARY", 45f, 18f)
        y = text(page.canvas, "${dateText(summary.startedMs)}  |  ${durationText(summary.durationMs)}  |  ${summary.status}", y)
        y = text(page.canvas, "Polar H10 ${summary.device}  |  ${summary.sampleRate} Hz  |  ${summary.ecgSamples} ECG samples", y)
        y += 12
        val counts = if (summary.analysisVersion > 0) rhythmCounts(events, summary.detectedBeats) else null
        listOf(
            "HR min / mean / max: ${summary.metrics.minHr ?: "--"} / ${summary.metrics.meanHr.display()} / ${summary.metrics.maxHr ?: "--"} bpm",
            "RMSSD: ${summary.metrics.rmssdMs.display()} ms   SDNN: ${summary.metrics.sdnnMs.display()} ms   pNN50: ${summary.metrics.pnn50Percent.display()} %",
            "CV (RR): ${summary.metrics.cvRrPercent.display()} %   Possible ectopic beats: ${counts?.ectopicBeats ?: "--"}   Other episodes: ${counts?.otherEpisodes ?: "--"}",
            "RR accepted / rejected: ${summary.metrics.rrCount} / ${summary.metrics.rejectedRr}   Review events: ${events.size}",
        ).forEach { y = text(page.canvas, it, y, 12f) }
        y += 10
        y = text(page.canvas, RHYTHM_NOTICE, y, 10f)
        y = text(page.canvas, if (summary.analysisVersion == 0) "Automatic review was not completed."
            else qrsCountLabel(summary.detectedBeats), y, 10f)
        if (range != null) {
            strip(page.canvas, range.firstNs, y + 28, "Beginning")
            strip(page.canvas, range.lastNs - spanNs, y + 190, "End")
        }
        text(page.canvas, "Summary and event snapshots only; export EDF+ for the complete timestamped waveform.", 718f, 10f)
        text(page.canvas, "HRV uses bounds-screened SDK RR, not ectopic-corrected NN. Entire-session metrics are not interchangeable with 5-minute reference studies.", 750f, 10f)
        text(page.canvas, "Single-lead wellness/research capture. Not a diagnostic ECG. Exports are not encrypted.", 800f, 9f)
        document.finishPage(page)
        events.forEachIndexed { index, event ->
            val eventPage = document.startPage(PdfDocument.PageInfo.Builder(595, 842, index + 2).create())
            text(eventPage.canvas, "${index + 1}. ${event.kind.title}", 45f, 16f)
            text(eventPage.canvas, "Session ${summary.id}  |  ${summary.status}  |  " +
                "${event.count} flag(s) grouped  |  ${durationText(event.durationNs / 1_000_000)} duration", 72f)
            text(eventPage.canvas, RHYTHM_NOTICE, 97f, 10f)
            if (range != null) {
                strip(eventPage.canvas, event.sensorNs - spanNs, 170f, "Before", event)
                strip(eventPage.canvas, event.sensorNs + event.durationNs / 2 - spanNs / 2, 350f, "During", event)
                strip(eventPage.canvas, event.sensorNs + event.durationNs, 530f, "After", event)
            }
            text(eventPage.canvas, event.detail, 703f, 10f)
            text(eventPage.canvas, "25 mm/s | 10 mm/mV | 1 mV calibration. Context is limited at the recording boundaries; gaps are not joined.", 790f, 9f)
            document.finishPage(eventPage)
        }
        file.outputStream().use(document::writeTo)
    } finally { document.close() }
}

private const val PDF_MM = 72f / 25.4f

private fun drawPdfStrip(canvas: Canvas, samples: List<EcgPoint>, fromNs: Long, top: Float, height: Float, event: ReviewEvent?) {
    val left = 35f
    val right = 560f
    val baseline = top + height * 0.65f
    val origin = left + 10 * PDF_MM
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    canvas.save()
    canvas.clipRect(left, top, right, top + height)
    var index = 0
    while (left + index * PDF_MM <= right) {
        paint.color = if (index % 5 == 0) 0xFFE5B3BA.toInt() else 0xFFF5E1E4.toInt()
        paint.strokeWidth = if (index % 5 == 0) 0.6f else 0.3f
        canvas.drawLine(left + index * PDF_MM, top, left + index * PDF_MM, top + height, paint)
        index++
    }
    index = 0
    while (index * PDF_MM <= height) {
        paint.color = if (index % 5 == 0) 0xFFE5B3BA.toInt() else 0xFFF5E1E4.toInt()
        canvas.drawLine(left, top + index * PDF_MM, right, top + index * PDF_MM, paint)
        index++
    }
    fun x(ns: Long) = origin + ((ns - fromNs) / 1e9 * 25 * PDF_MM).toFloat()
    if (event != null) {
        paint.style = Paint.Style.FILL
        paint.color = 0x30F5A623
        val marker = x(event.sensorNs)
        canvas.drawRect(marker, top, maxOf(marker + 2, x(event.sensorNs + event.durationNs)), top + height, paint)
    }
    val path = Path().apply {
        moveTo(left + PDF_MM, baseline)
        lineTo(left + 2 * PDF_MM, baseline)
        lineTo(left + 2 * PDF_MM, baseline - 10 * PDF_MM)
        lineTo(left + 7 * PDF_MM, baseline - 10 * PDF_MM)
        lineTo(left + 7 * PDF_MM, baseline)
        lineTo(left + 8 * PDF_MM, baseline)
    }
    var previous: Long? = null
    samples.forEach { sample ->
        val y = baseline - sample.microVolts / 1000f * 10 * PDF_MM
        val last = previous
        if (last == null || sample.sensorNs - last > 30_000_000L) path.moveTo(x(sample.sensorNs), y)
        else path.lineTo(x(sample.sensorNs), y)
        previous = sample.sensorNs
    }
    paint.color = 0xFF143D38.toInt()
    paint.strokeWidth = 0.85f
    paint.style = Paint.Style.STROKE
    canvas.drawPath(path, paint)
    canvas.restore()
}
