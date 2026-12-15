package io.github.mayberryjp.polarpaper

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

@Composable
fun SessionReviewScreen(
    report: SessionSummary, review: SessionReview?, modifier: Modifier = Modifier,
    exporting: Boolean = false, onSeek: (Long, Long) -> Unit, onExport: () -> Unit,
    onDelete: () -> Unit, onRetry: () -> Unit, onBack: () -> Unit,
) {
    var tab by rememberSaveable(report.id) { mutableIntStateOf(0) }
    var selectedId by rememberSaveable(report.id) { mutableStateOf<Long?>(null) }
    val selected = review?.events?.firstOrNull { it.id == selectedId }
    val compact = LocalConfiguration.current.screenHeightDp < 480
    Column(modifier.fillMaxWidth()) {
        if (!compact) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(dateText(report.startedMs), style = MaterialTheme.typography.titleMedium)
                Text("${durationText(report.durationMs)}  |  ${report.status}", style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onExport, enabled = !exporting && review != null && !review.analyzing && !review.loading) {
                Text(if (exporting) "Exporting..." else "Export")
            }
        }
        TabRow(selectedTabIndex = tab) {
            listOf("Paper", "Events (${review?.events?.size ?: report.eventCount})", "Details").forEachIndexed { index, title ->
                Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) })
            }
        }
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if (review?.loading == true || review?.analyzing == true || exporting) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        when (tab) {
            0 -> {
                val range = review?.range
                if (range == null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(if (review == null || review.loading) "Loading recording..." else "No ECG samples were saved.")
                    }
                } else {
                    ReviewPaper(review, selected, Modifier.weight(1f), compact, onSeek = onSeek, onClear = { selectedId = null })
                }
            }
            1 -> {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item { Text(RHYTHM_NOTICE, style = MaterialTheme.typography.bodySmall) }
                    if (review?.analyzing == true) item { Text("Analyzing saved ECG...") }
                    else if (review != null && !review.analysisComplete) item {
                        OutlinedButton(onClick = onRetry) { Text("Retry rhythm review") }
                    }
                    if (review?.analysisComplete == true && report.detectedBeats < 8) item {
                        Text("Too few detected QRS peaks for meaningful rhythm review.")
                    }
                    if (review?.analysisComplete == true && review.events.isEmpty()) item {
                        Text("No review flags were generated. This does not establish a normal rhythm.")
                    }
                    items(review?.events.orEmpty(), key = { it.id }) { event ->
                        OutlinedCard(onClick = { selectedId = event.id; tab = 0 }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(event.kind.title, style = MaterialTheme.typography.titleSmall)
                                Text("${durationText(((event.sensorNs - (review?.range?.firstNs ?: event.sensorNs)) / 1_000_000).coerceAtLeast(0))}  |  " +
                                    "${event.count} flag(s) grouped", style = MaterialTheme.typography.labelMedium)
                                Text(event.detail, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("View before / during / after", color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
            else -> {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (compact) {
                        Text("${dateText(report.startedMs)}  |  ${durationText(report.durationMs)}")
                        OutlinedButton(onClick = onExport, enabled = !exporting && review != null && !review.analyzing && !review.loading) {
                            Text(if (exporting) "Exporting..." else "Export")
                        }
                    }
                    MetricCards(report.metrics, "Entire session")
                    HrvReferenceButton()
                    Text("${report.sampleRate} Hz  |  ${report.ecgSamples} ECG samples  |  ${report.detectedBeats} detected QRS peaks",
                        style = MaterialTheme.typography.bodySmall)
                    Text("SDK RR metrics are bounds-screened, not ectopic-corrected NN. Event review uses a separate, " +
                        "experimental QRS detector and does not alter recorded ECG or HRV values.",
                        style = MaterialTheme.typography.bodySmall)
                    Text(RHYTHM_NOTICE, style = MaterialTheme.typography.bodySmall)
                    Text("Saved locally. Uninstalling removes recordings. PDF contains summaries and event snapshots; EDF+ contains the complete ECG.",
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onBack) { Text("Back to sessions") }
                    TextButton(onClick = onDelete, enabled = !exporting && review?.analyzing != true) {
                        Text("Delete session", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        Text("Research only - rhythm review not clinically validated.",
            Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ReviewPaper(
    review: SessionReview, selected: ReviewEvent?, modifier: Modifier, compact: Boolean,
    onSeek: (Long, Long) -> Unit, onClear: () -> Unit,
) {
    val range = checkNotNull(review.range)
    var span by remember { mutableLongStateOf(review.spanNs) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    val latestPosition by rememberUpdatedState(review.positionNs)
    val latestSpan by rememberUpdatedState(span)
    val seek by rememberUpdatedState(onSeek)
    LaunchedEffect(span, range.firstNs, range.lastNs, selected?.id) {
        onSeek(if (selected == null) review.positionNs
            else selected.sensorNs + selected.durationNs / 2 - range.firstNs - span / 2, span)
    }
    val maximum = (range.lastNs - range.firstNs - span).coerceAtLeast(0)
    Column(modifier.fillMaxWidth()) {
        if (selected != null) {
            if (!compact) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(selected.kind.title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = onClear) { Text("Clear") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = { onSeek(selected.sensorNs - range.firstNs - span, span) }) { Text("Before") }
                TextButton(onClick = { onSeek(selected.sensorNs + selected.durationNs / 2 - range.firstNs - span / 2, span) }) { Text("During") }
                TextButton(onClick = { onSeek(selected.sensorNs + selected.durationNs - range.firstNs, span) }) { Text("After") }
                if (compact) {
                    Text(durationText(review.positionNs / 1_000_000), style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.CenterVertically))
                    TextButton(onClick = onClear) { Text("Clear") }
                }
            }
        }
        EcgPaper(review.samples, Modifier.weight(1f).fillMaxWidth().testTag("recorded-ecg-paper")
            .pointerInput(range) {
                var distance = 0f
                detectHorizontalDragGestures(
                    onDragStart = { distance = 0f },
                    onHorizontalDrag = { change, amount -> change.consume(); distance += amount },
                    onDragEnd = { seek(latestPosition - (distance / size.width * latestSpan).toLong(), latestSpan) },
                )
            }, endNs = range.firstNs + review.positionNs + span, highlight = selected,
            onSpanChanged = { span = it })
        if (!compact || selected == null) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(durationText(review.positionNs / 1_000_000), style = MaterialTheme.typography.labelSmall)
            Slider(value = dragging ?: if (maximum == 0L) 0f else review.positionNs.toFloat() / maximum,
                onValueChange = { dragging = it }, enabled = maximum > 0,
                onValueChangeFinished = { dragging?.let { onSeek((it * maximum).toLong(), span) }; dragging = null },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).testTag("session-timeline"))
            Text(durationText((range.lastNs - range.firstNs) / 1_000_000), style = MaterialTheme.typography.labelSmall)
        }
        if (!compact) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { onSeek(review.positionNs - span, span) }, enabled = review.positionNs > 0) { Text("Earlier") }
            Text(if (selected == null) "Swipe paper or use timeline" else "Context limited at recording boundaries",
                style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f), maxLines = 2)
            TextButton(onClick = { onSeek(review.positionNs + span, span) }, enabled = review.positionNs < maximum) { Text("Later") }
        }
    }
}

@Preview(name = "Dark saved-paper review", widthDp = 390, heightDp = 844)
@Composable
private fun SessionReviewPreview() {
    val samples = remember { demoEcg(30_000_000_000L) }
    PolarPaperTheme {
        Surface {
            SessionReviewScreen(
                SessionSummary(0, 0, 30_000, "SIMULATED", 130, "Sample - simulated", samples.size.toLong(), Metrics(), 1, 36),
                SessionReview(EcgRange(0, 30_000_000_000L), samples, loading = false, analysisComplete = true),
                Modifier.fillMaxSize(), onSeek = { _, _ -> }, onExport = {}, onDelete = {}, onRetry = {}, onBack = {},
            )
        }
    }
}
