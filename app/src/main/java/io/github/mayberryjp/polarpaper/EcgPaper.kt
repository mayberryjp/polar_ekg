package io.github.mayberryjp.polarpaper

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong

internal const val ECG_PREVIEW_WINDOW_NS = 30_000_000_000L

@Composable
fun EcgPaper(
    samples: List<EcgPoint>, modifier: Modifier = Modifier, endNs: Long? = null,
    highlight: ReviewEvent? = null, onSpanChanged: (Long) -> Unit = {},
) {
    val paperColor = Color(0xFF0F171D)
    BoxWithConstraints(modifier.clipToBounds().background(paperColor).semantics { contentDescription = "ECG paper" }) {
        val rows = (maxHeight.value / 160).toInt().coerceIn(1, 4)
        val spanNs = (((maxWidth.value - 40).coerceAtLeast(0f) / 100) * rows * 1e9).toLong().coerceAtLeast(1)
        LaunchedEffect(spanNs) { onSpanChanged(spanNs) }
        Canvas(Modifier.fillMaxSize()) {
            val mm = 4.dp.toPx()
            val minor = Color(0xFF1E2D36)
            val major = Color(0xFF344D59)
            var i = 0
            while (i * mm <= size.width) {
                drawLine(if (i % 5 == 0) major else minor, Offset(i * mm, 0f),
                    Offset(i * mm, size.height), if (i % 5 == 0) 1.2f else 0.6f)
                i++
            }
            i = 0
            while (i * mm <= size.height) {
                drawLine(if (i % 5 == 0) major else minor, Offset(0f, i * mm),
                    Offset(size.width, i * mm), if (i % 5 == 0) 1.2f else 0.6f)
                i++
            }
            val rowHeight = size.height / rows
            val xOrigin = 10 * mm
            val spanSeconds = ((size.width - xOrigin) / (25 * mm)).coerceAtLeast(0f).toDouble()
            repeat(rows) { row ->
                val top = row * rowHeight
                val bottom = top + rowHeight
                val baseline = top + rowHeight * 0.6f
                val latest = endNs ?: samples.lastOrNull()?.sensorNs
                val end = latest?.minus(((rows - row - 1) * spanSeconds * 1e9).roundToLong())
                if (highlight != null && end != null) {
                    fun x(ns: Long) = size.width - ((end - ns) / 1e9 * 25 * mm).toFloat()
                    clipRect(left = xOrigin, top = top, bottom = bottom) {
                        val from = x(highlight.sensorNs)
                        val to = maxOf(from + 2.dp.toPx(), x(highlight.sensorNs + highlight.durationNs))
                        drawRect(Color(0xFFF2BE66).copy(alpha = 0.15f), Offset(from, top),
                            androidx.compose.ui.geometry.Size(to - from, rowHeight))
                        drawLine(Color(0xFFF2BE66), Offset(from, top), Offset(from, bottom), 1.dp.toPx())
                    }
                }
                clipRect(top = top, bottom = bottom) {
                    val calibration = Path().apply {
                        moveTo(mm, baseline)
                        lineTo(2 * mm, baseline)
                        lineTo(2 * mm, baseline - 10 * mm)
                        lineTo(7 * mm, baseline - 10 * mm)
                        lineTo(7 * mm, baseline)
                        lineTo(8 * mm, baseline)
                    }
                    drawPath(calibration, Color(0xFFA8EBDD), style = Stroke(1.5.dp.toPx()))
                }
                if (end != null && samples.isNotEmpty() && spanSeconds > 0) {
                    val path = Path()
                    var previousNs: Long? = null
                    samples.forEach { sample ->
                        val ageSeconds = (end - sample.sensorNs) / 1e9
                        if (ageSeconds in 0.0..spanSeconds) {
                            val x = size.width - (ageSeconds * 25 * mm).toFloat()
                            val y = baseline - sample.microVolts / 1000f * 10 * mm
                            // Do not draw a line across missing packets or between strips.
                            if (previousNs == null || sample.sensorNs - previousNs > 30_000_000L) path.moveTo(x, y)
                            else path.lineTo(x, y)
                            previousNs = sample.sensorNs
                        }
                    }
                    clipRect(left = xOrigin, top = top, bottom = bottom) {
                        drawPath(path, Color(0xFF80E1D2), style = Stroke(1.4.dp.toPx()))
                    }
                }
                if (row > 0) drawLine(major, Offset(0f, top), Offset(size.width, top), 1.dp.toPx())
            }
        }
        Text("25 mm/s  |  10 mm/mV  |  schematic",
            modifier = Modifier.align(Alignment.TopEnd).background(paperColor).padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall, color = Color(0xFFA3BAC7))
    }
}
