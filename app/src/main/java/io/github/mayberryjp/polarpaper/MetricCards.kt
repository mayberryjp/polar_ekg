package io.github.mayberryjp.polarpaper

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun MetricCards(
    metrics: Metrics, title: String, profile: UserProfile = UserProfile(),
    rhythm: RhythmCounts? = null, onRhythm: (() -> Unit)? = null, onSettings: (() -> Unit)? = null,
    detectedBeats: Int? = null,
) {
    val reference = referenceFor(profile)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (reference != null) Text(
                    "Ref: ${reference.gender.label}, ${reference.ageBand} | 5-min IQR",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else if (profile.age != null && profile.gender != null) Text(
                    "No published range for this age", style = MaterialTheme.typography.labelSmall)
            }
            if (reference == null && onSettings != null) TextButton(onClick = onSettings) { Text("Set profile") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricTile("RMSSD", "${metrics.rmssdMs.display()} ms", "rmssd", Modifier.weight(1f), reference?.rmssd, "ms")
            MetricTile("SDNN", "${metrics.sdnnMs.display()} ms", "sdnn", Modifier.weight(1f), reference?.sdnn, "ms")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricTile("pNN50", "${metrics.pnn50Percent.display()} %", "pnn50", Modifier.weight(1f), reference?.pnn50, "%")
            MetricTile("CV (RR)", "${metrics.cvRrPercent.display()} %", "cv-rr", Modifier.weight(1f), reference?.cvRr, "%")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricTile("HR min / mean / max", "${metrics.minHr ?: "--"} / ${metrics.meanHr.display(0)} / ${metrics.maxHr ?: "--"}",
                "heart-rate", Modifier.weight(1f), detail = "bpm")
            MetricTile("Arrhythmia flags", rhythm?.ectopicBeats?.let { "$it ectopic?" } ?: "--", "rhythm", Modifier.weight(1f),
                detail = rhythm?.otherEpisodes?.let { "$it other episode(s)" }
                    ?: if (rhythm == null) "No review yet" else "Need $ECTOPIC_CONTEXT_BEATS QRS peaks",
                onClick = onRhythm)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricTile("HRV log score", metrics.hrvLogScore.display(), "hrv-score", Modifier.weight(1f),
                detail = "15 x ln(RMSSD); approximate")
            MetricTile("pNN200", "${metrics.pnn200Percent.display()} %", "pnn200", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricTile("Detected QRS peaks", detectedBeats?.toString() ?: "--", "detected-beats", Modifier.weight(1f))
            MetricTile("Possible ectopic flags / peaks", "${possibleEctopicFlagPercent(rhythm, detectedBeats).display()} %",
                "ectopic-percent", Modifier.weight(1f), detail = "Experimental, not ectopic burden")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricTile("QRS duration", "--", "qrs-duration", Modifier.weight(1f),
                detail = "Unavailable: QRS boundaries unreliable")
            MetricTile("QT / QTc", "--", "qt-qtc", Modifier.weight(1f),
                detail = "Unavailable: QT boundaries unreliable")
        }
    }
}

@Composable
private fun MetricTile(
    title: String, value: String, tag: String, modifier: Modifier,
    reference: ReferenceBand? = null, unit: String = "", detail: String? = null, onClick: (() -> Unit)? = null,
) {
    val content: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 2)
            Text(value, style = if (tag == "heart-rate") MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (reference != null) Text("Ref: ${reference.lower.display()}-${reference.upper.display()} $unit",
                modifier = Modifier.testTag("metric-ref-$tag"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (onClick == null) Card(modifier.testTag("metric-$tag"), content = content)
    else Card(onClick = onClick, modifier = modifier.testTag("metric-$tag"), content = content)
}
