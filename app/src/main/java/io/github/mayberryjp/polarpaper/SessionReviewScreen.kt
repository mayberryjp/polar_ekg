package io.github.mayberryjp.polarpaper

import android.util.Log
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
import kotlinx.coroutines.CancellationException

internal const val EVENT_SNAPSHOT_SPAN_NS = 8_000_000_000L

internal fun eventSnapshotWindow(event: ReviewEvent): PaperStrip =
    PaperStrip(event.sensorNs - EVENT_SNAPSHOT_SPAN_NS / 2, event.sensorNs + EVENT_SNAPSHOT_SPAN_NS / 2)

@Composable
fun SessionReviewScreen(
    report: SessionSummary, review: SessionReview?, modifier: Modifier = Modifier,
    exporting: Boolean = false, onSeek: (Long, Long) -> Unit, onExport: () -> Unit,
    onDelete: () -> Unit, onRetry: () -> Unit, onBack: () -> Unit,
    loadEventSamples: suspend (Long, Long, Long) -> List<EcgPoint>,
    profile: UserProfile = UserProfile(), onSettings: (() -> Unit)? = null,
) {
    var tab by rememberSaveable(report.id) { mutableIntStateOf(0) }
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
                    ReviewPaper(review, Modifier.weight(1f), compact, onSeek = onSeek)
                }
            }
            1 -> {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (review?.analyzing == true) item { Text("Analyzing saved ECG...") }
                    else if (review != null && !review.analysisComplete) item {
                        OutlinedButton(onClick = onRetry) { Text("Retry rhythm review") }
                    }
                    if (review?.analysisComplete == true) item {
                        Text(qrsCountLabel(report.detectedBeats), style = MaterialTheme.typography.labelLarge)
                        if (review.events.isEmpty() && report.detectedBeats >= ECTOPIC_CONTEXT_BEATS) Text("No rhythm flags")
                    }
                    items(review?.events.orEmpty(), key = { it.id }) { event ->
                        EventSnapshotCard(report.id, event, review?.range?.firstNs ?: event.sensorNs, loadEventSamples)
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
                    MetricCards(report.metrics, "Entire session", profile = profile,
                        rhythm = if (review?.analysisComplete == true) rhythmCounts(review.events, report.detectedBeats) else null,
                        detectedBeats = if (review?.analysisComplete == true) report.detectedBeats else null,
                        onRhythm = { tab = 1 }, onSettings = onSettings)
                    Text("${qrsCountLabel(report.detectedBeats)} | ${report.sampleRate} Hz", style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = onBack) { Text("Back to sessions") }
                    TextButton(onClick = onDelete, enabled = !exporting && review?.analyzing != true) {
                        Text("Delete session", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        Text(RHYTHM_NOTICE,
            Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ReviewPaper(
    review: SessionReview, modifier: Modifier, compact: Boolean, onSeek: (Long, Long) -> Unit,
) {
    val range = checkNotNull(review.range)
    var span by remember { mutableLongStateOf(review.spanNs) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    val latestPosition by rememberUpdatedState(review.positionNs)
    val latestSpan by rememberUpdatedState(span)
    val seek by rememberUpdatedState(onSeek)
    LaunchedEffect(span, range.firstNs, range.lastNs) {
        onSeek(review.positionNs, span)
    }
    val maximum = (range.lastNs - range.firstNs - span).coerceAtLeast(0)
    Column(modifier.fillMaxWidth()) {
        EcgPaper(review.samples, Modifier.weight(1f).fillMaxWidth().testTag("recorded-ecg-paper")
            .pointerInput(range) {
                var distance = 0f
                detectHorizontalDragGestures(
                    onDragStart = { distance = 0f },
                    onHorizontalDrag = { change, amount -> change.consume(); distance += amount },
                    onDragEnd = { seek(latestPosition - (distance / size.width * latestSpan).toLong(), latestSpan) },
                )
            }, endNs = range.firstNs + review.positionNs + span, timeOriginNs = range.firstNs,
            onSpanChanged = { span = it })
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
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
            TextButton(onClick = { onSeek(review.positionNs + span, span) }, enabled = review.positionNs < maximum) { Text("Later") }
        }
    }
}

internal fun qrsCountLabel(count: Int): String =
    if (count < ECTOPIC_CONTEXT_BEATS) "$count/$ECTOPIC_CONTEXT_BEATS QRS peaks" else "$count QRS peaks"

private sealed interface EventSnapshot {
    data object Loading : EventSnapshot
    data class Loaded(val samples: List<EcgPoint>) : EventSnapshot
    data class Failed(val message: String) : EventSnapshot
}

@Composable
private fun EventSnapshotCard(
    sessionId: Long, event: ReviewEvent, originNs: Long,
    loadSamples: suspend (Long, Long, Long) -> List<EcgPoint>,
) {
    var retry by remember(sessionId, event.id) { mutableIntStateOf(0) }
    val currentLoader by rememberUpdatedState(loadSamples)
    val window = eventSnapshotWindow(event)
    val snapshot by produceState<EventSnapshot>(EventSnapshot.Loading, sessionId, event.id, window, retry) {
        value = EventSnapshot.Loading
        try {
            value = EventSnapshot.Loaded(currentLoader(sessionId, window.startNs, window.endNs))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("PolarEKG", "Unable to load event ECG", e)
            value = EventSnapshot.Failed(e.message ?: e.javaClass.simpleName)
        }
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(event.kind.title, style = MaterialTheme.typography.titleSmall)
            Text(durationText(((event.sensorNs - originNs) / 1_000_000).coerceAtLeast(0)) +
                if (event.count > 1) " | ${event.count} grouped flags" else "",
                style = MaterialTheme.typography.labelMedium)
            when (val result = snapshot) {
                EventSnapshot.Loading -> Text("Loading event ECG...")
                is EventSnapshot.Failed -> {
                    Text("Unable to load event ECG: ${result.message}", color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { retry++ }) { Text("Retry ECG") }
                }
                is EventSnapshot.Loaded -> if (result.samples.isEmpty()) {
                    Text("No ECG samples are available for this event.")
                } else {
                    EcgPaper(result.samples, Modifier.fillMaxWidth().height(150.dp).testTag("event-paper-${event.id}"),
                        endNs = window.endNs, highlight = event, timeOriginNs = originNs,
                        fixedStripSpanNs = EVENT_SNAPSHOT_SPAN_NS)
                }
            }
            if (event.durationNs > EVENT_SNAPSHOT_SPAN_NS / 2) {
                Text("Snapshot centered at event start; the episode continues beyond this view.",
                style = MaterialTheme.typography.labelSmall)
            }
            Text(event.detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun RhythmEventCard(event: ReviewEvent, originNs: Long, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(event.kind.title, style = MaterialTheme.typography.titleSmall)
                Text(durationText(((event.sensorNs - originNs) / 1_000_000).coerceAtLeast(0)),
                    style = MaterialTheme.typography.labelMedium)
            }
            Text(if (event.kind == EventKind.PREMATURE) "${event.count} beat(s) >" else "View >", color = MaterialTheme.colorScheme.primary)
        }
    }
}

private data class FrozenLiveEvent(val snapshot: LiveRhythmSnapshot, val event: ReviewEvent)

@Composable
fun LiveRhythmPanel(snapshot: LiveRhythmSnapshot?) {
    var frozen by remember { mutableStateOf<FrozenLiveEvent?>(null) }
    val selection = frozen
    if (selection == null) {
        val analysis = snapshot?.analysis
        Text(if (analysis == null) "Waiting for ECG" else "${qrsCountLabel(analysis.beats.size)} | Last 60 seconds",
            style = MaterialTheme.typography.labelLarge)
        if (analysis != null && analysis.events.isEmpty() && analysis.beats.size >= ECTOPIC_CONTEXT_BEATS) Text("No rhythm flags")
        snapshot?.analysis?.events?.forEach { event ->
            key(event.kind, event.sensorNs) {
                RhythmEventCard(event, snapshot.samples.first().sensorNs) { frozen = FrozenLiveEvent(snapshot, event) }
            }
        }
    } else {
        val samples = selection.snapshot.samples
        val first = samples.first().sensorNs
        val last = samples.last().sensorNs
        var span by remember(selection) { mutableLongStateOf(6_000_000_000L) }
        var position by remember(selection) {
            mutableLongStateOf((selection.event.sensorNs - first - span / 2).coerceIn(0, (last - first - span).coerceAtLeast(0)))
        }
        fun seek(ns: Long) { position = ns.coerceIn(0, (last - first - span).coerceAtLeast(0)) }
        LaunchedEffect(span) { seek(selection.event.sensorNs + selection.event.durationNs / 2 - first - span / 2) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Frozen snapshot", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { frozen = null }) { Text("Back to live flags") }
        }
        Text(selection.event.kind.title, style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = { seek(selection.event.sensorNs - first - span) }) { Text("Before") }
            TextButton(onClick = { seek(selection.event.sensorNs + selection.event.durationNs / 2 - first - span / 2) }) { Text("During") }
            TextButton(onClick = { seek(selection.event.sensorNs + selection.event.durationNs - first) }) { Text("After") }
        }
        EcgPaper(samples.filter { it.sensorNs in (first + position)..(first + position + span) },
            Modifier.fillMaxWidth().height(320.dp).testTag("live-event-paper"),
            endNs = first + position + span, highlight = selection.event, timeOriginNs = first,
            onSpanChanged = { span = it })
    }
    Text(RHYTHM_NOTICE, style = MaterialTheme.typography.labelSmall)
}

@Preview(name = "Dark saved-paper review", widthDp = 390, heightDp = 844)
@Composable
private fun SessionReviewPreview() {
    val samples = remember { demoEcg(30_000_000_000L) }
    PolarEkgTheme {
        Surface {
            SessionReviewScreen(
                SessionSummary(0, 0, 30_000, "SIMULATED", 130, "Sample - simulated", samples.size.toLong(), Metrics(), 1, 36),
                SessionReview(EcgRange(0, 30_000_000_000L), samples, loading = false, analysisComplete = true),
                Modifier.fillMaxSize(), onSeek = { _, _ -> }, onExport = {}, onDelete = {}, onRetry = {}, onBack = {},
                loadEventSamples = { _, from, to -> samples.filter { it.sensorNs in from..to } },
            )
        }
    }
}
