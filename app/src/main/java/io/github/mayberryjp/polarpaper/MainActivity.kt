package io.github.mayberryjp.polarpaper

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val engine get() = (application as PolarApplication).engine
    private var pendingAction: (() -> Unit)? = null
    private var pendingExport: File? = null
    private var exporting by mutableStateOf(false)
    private val bluetoothEnable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (getSystemService(BluetoothManager::class.java).adapter?.isEnabled == true) {
            pendingAction?.invoke()
        } else engine.showError("Bluetooth must be enabled to connect to an H10.")
        pendingAction = null
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (requiredPermissions().all { permission -> ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED }) {
            checkBluetooth()
        } else {
            pendingAction = null
            engine.showError("Bluetooth permissions are required. Grant Nearby devices (or Location on Android 11 and earlier) in app settings.")
        }
    }
    private val saveExport = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val file = pendingExport
        pendingExport = null
        if (result.resultCode == RESULT_OK) {
            val uri = result.data?.data
            if (uri == null || file == null) {
                engine.showError("The export could not be resumed. Please export the session again.")
                return@registerForActivityResult
            }
            lifecycleScope.launch {
                exporting = true
                try {
                    withContext(Dispatchers.IO) {
                        val output = contentResolver.openOutputStream(uri) ?: error("Unable to open destination")
                        output.use { out -> file.inputStream().use { it.copyTo(out) } }
                    }
                    android.widget.Toast.makeText(this@MainActivity, "Report saved", android.widget.Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { engine.showError("Report save failed: ${e.message}", e) }
                finally { exporting = false }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingExport = savedInstanceState?.getString("pendingExport")?.let(::File)
        setContent {
            PolarPaperTheme {
                val state by engine.state.collectAsStateWithLifecycle()
                PolarScreen(state, engine,
                    onScan = { withBluetooth { engine.scanDevices() } },
                    onConnect = { id -> withBluetooth { engine.connect(id) } },
                    onRecord = { withBluetooth(engine::requestSession) },
                    onExport = ::export,
                    exporting = exporting,
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingExport?.let { outState.putString("pendingExport", it.absolutePath) }
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        engine.setForegroundVisible(true)
    }

    override fun onStop() {
        if (!isChangingConfigurations) engine.setForegroundVisible(false)
        super.onStop()
    }

    private fun requiredPermissions() = if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun withBluetooth(action: () -> Unit) {
        pendingAction = action
        val request = requiredPermissions().toMutableList()
        if (Build.VERSION.SDK_INT >= 33) request += Manifest.permission.POST_NOTIFICATIONS
        if (request.any { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }) {
            permissions.launch(request.toTypedArray())
        } else checkBluetooth()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun checkBluetooth() {
        val adapter = getSystemService(BluetoothManager::class.java).adapter
        when {
            adapter == null -> {
                pendingAction = null
                engine.showError("This phone does not support Bluetooth LE.")
            }
            !adapter.isEnabled -> bluetoothEnable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            Build.VERSION.SDK_INT <= 30 && !getSystemService(LocationManager::class.java).isProviderEnabled(LocationManager.GPS_PROVIDER) -> {
                pendingAction = null
                engine.showError("Enable Location services for BLE scanning on Android 11 or earlier. Location is not stored.")
            }
            else -> {
                val action = pendingAction
                pendingAction = null
                action?.invoke()
            }
        }
    }

    private fun export(summary: SessionSummary, format: ReportFormat, share: Boolean) {
        lifecycleScope.launch {
            exporting = true
            try {
                val file = engine.store.export(summary, File(cacheDir, "reports"), format)
                if (share) {
                    val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.reports", file)
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = format.mimeType
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = android.content.ClipData.newRawUri("Session report", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, "Share ECG session"))
                } else {
                    pendingExport = file
                    saveExport.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = format.mimeType
                        putExtra(Intent.EXTRA_TITLE, file.name)
                    })
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { engine.showError("Report export failed: ${e.message}", e) }
            finally { exporting = false }
        }
    }
}

@Composable
fun PolarPaperTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF80E1D2), onPrimary = Color(0xFF003731),
        primaryContainer = Color(0xFF21413F), onPrimaryContainer = Color(0xFFA8F2E3),
        secondary = Color(0xFFA8C9D8), onSecondary = Color(0xFF0F3544),
        secondaryContainer = Color(0xFF223640), onSecondaryContainer = Color(0xFFD4ECF6),
        tertiary = Color(0xFFE9BD75), tertiaryContainer = Color(0xFF4B371A), onTertiaryContainer = Color(0xFFFFDEB1),
        background = Color(0xFF0D1419), surfaceTint = Color(0xFF80E1D2),
        surface = Color(0xFF121D24), surfaceVariant = Color(0xFF20303A),
        onSurface = Color(0xFFE0EAF0), onSurfaceVariant = Color(0xFFAFBFC9),
        outline = Color(0xFF62757F),
    ), content = content)
}

private enum class LivePanel { Connection, Details }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PolarScreen(
    state: LiveState, engine: PolarEngine, onScan: () -> Unit, onConnect: (String) -> Unit,
    onRecord: () -> Unit, onExport: (SessionSummary, ReportFormat, Boolean) -> Unit, exporting: Boolean = false,
) {
    var deviceId by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showExport by remember { mutableStateOf(false) }
    var rawExports by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var panel by rememberSaveable { mutableStateOf<LivePanel?>(null) }
    var demo by rememberSaveable { mutableStateOf(false) }
    val demoActive = demo && state.deviceId == null && !state.recording && !state.busy
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("POLAR PAPER", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary)
                val viewingLive = tab == 0 && state.report == null
                TextButton(onClick = { tab = if (viewingLive) 1 else 0; engine.showReport(null) }) {
                    Text(if (viewingLive) "Sessions" else "Live ECG")
                }
            }
            if (panel == null) state.error?.let { ErrorNotice(it, engine::clearError) }
            val report = state.report
            if (report != null) {
                SessionReviewScreen(report, state.review, Modifier.weight(1f),
                    exporting = exporting, onSeek = engine::seekReport,
                    onExport = { showExport = true }, onDelete = { confirmDelete = true },
                    onRetry = { engine.showReport(report) },
                    onBack = { engine.showReport(null); tab = 1 })
            } else if (tab == 1) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item { Text("Sessions", style = MaterialTheme.typography.headlineSmall) }
                    item { Text("Saved on this phone. Export recordings you want to keep.", style = MaterialTheme.typography.bodySmall) }
                    if (state.sessions.isEmpty()) item { Text("No completed sessions yet.") }
                    items(state.sessions, key = { it.id }) { session ->
                            OutlinedCard(onClick = { engine.showReport(session) }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(dateText(session.startedMs), style = MaterialTheme.typography.titleMedium)
                                    Text("${durationText(session.durationMs)}  |  ${session.status}")
                                    Text("${session.metrics.meanHr.display()} bpm  |  ${session.eventCount} review event(s)",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                    }
                }
            } else {
                val samples = if (demoActive) rememberDemoSamples() else if (state.signalFresh) state.ecg else emptyList()
                LivePaper(state, samples, demoActive, Modifier.weight(1f),
                    onConnection = { panel = LivePanel.Connection },
                    onDetails = { panel = LivePanel.Details },
                    onDemo = { engine.stopScan(); demo = !demo },
                    onRecord = onRecord, onFinish = engine::finishSession, onMark = engine::markEvent)
            }
        }
    }
    if (panel != null) {
        ModalBottomSheet(onDismissRequest = { panel = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (panel == LivePanel.Connection) "Polar H10" else "Details",
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    TextButton(onClick = { panel = null }) { Text("Done") }
                }
                state.error?.let { ErrorNotice(it, engine::clearError) }
                if (panel == LivePanel.Connection) {
                    Text(state.status)
                    if (state.deviceId == null) {
                        Text("Wear the strap with wet electrodes and close other apps using the H10. Scanning lasts 15 seconds.",
                            style = MaterialTheme.typography.bodySmall)
                        Button(onClick = if (state.scanning) engine::stopScan else onScan) {
                            Text(if (state.scanning) "Stop scan" else "Scan")
                        }
                        state.devices.forEach { device ->
                            OutlinedButton(onClick = { demo = false; panel = null; onConnect(device.deviceId) },
                                modifier = Modifier.fillMaxWidth()) {
                                Text("${device.name}  |  ${device.rssi} dBm")
                            }
                        }
                        OutlinedTextField(deviceId, onValueChange = { deviceId = it.uppercase().trim() },
                            label = { Text("Or enter printed Polar device ID") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth())
                        OutlinedButton(onClick = { demo = false; panel = null; onConnect(deviceId) },
                            enabled = deviceId.matches(Regex("[0-9A-F]{6,8}"))) {
                            Text("Connect by ID")
                        }
                    } else {
                        Text("ID ${state.deviceId}  |  Battery ${state.battery?.let { "$it%" } ?: "--"}")
                        OutlinedButton(onClick = { panel = null; engine.disconnect() }, enabled = !state.busy) {
                            Text(if (state.recording) "Disconnect & end session" else "Disconnect")
                        }
                    }
                } else {
                    if (demoActive) {
                        Text("Demo - simulated")
                        Text("Synthetic 72 bpm ECG for trying the layout. No Bluetooth, recording, or saved health data.")
                    } else {
                        Text(state.status)
                        Text("ECG ${state.sampleRate} Hz  |  Battery ${state.battery?.let { "$it%" } ?: "--"}")
                        MetricCards(state.rolling, "Live trailing 60 seconds")
                        if (state.recording) MetricCards(state.total, "Session so far")
                    }
                    HrvReferenceButton()
                    Text("Paper wraps into consecutive strips, oldest at the top and newest at the bottom right. " +
                        "Schematic grid: 25 mm/s, 10 mm/mV, with a 1 mV calibration pulse per strip. Not a physical screen-size calibration.",
                        style = MaterialTheme.typography.bodySmall)
                    Text("RMSSD = HRV; SDNN = sample RR standard deviation; pNN50 = adjacent RR changes >50 ms. " +
                        "Bounds-screened RR estimates, not validated NN. Aim for 5 minutes at rest.",
                        style = MaterialTheme.typography.bodySmall)
                    Text("The connected sensor stays active with the screen off. Use the notification to stop recording or disconnect. " +
                        "Background streaming uses battery; Android force-stop cannot be overridden.", style = MaterialTheme.typography.bodySmall)
                    Text("Wellness / research only. Not a medical diagnostic device.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (showExport && state.report != null) {
        AlertDialog(onDismissRequest = { showExport = false }, title = { Text("Export session") },
            text = {
                Column(Modifier.heightIn(max = 470.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("PDF: summary and event snapshots. EDF+: complete ECG with timestamps and event annotations. " +
                        "Files contain health data and are not encrypted; share only with trusted recipients.")
                    val formats = if (rawExports) ReportFormat.entries else listOf(ReportFormat.PDF, ReportFormat.EDF)
                    formats.forEach { format ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { showExport = false; onExport(state.report, format, false) }, modifier = Modifier.weight(1f)) {
                                Text("Save ${format.label}")
                            }
                            OutlinedButton(onClick = { showExport = false; onExport(state.report, format, true) }, modifier = Modifier.weight(1f)) {
                                Text("Share ${format.label}")
                            }
                        }
                    }
                    TextButton(onClick = { rawExports = !rawExports }) { Text(if (rawExports) "Hide raw CSV formats" else "Raw ECG / RR / HR CSV") }
                }
            },
            confirmButton = { TextButton(onClick = { showExport = false }) { Text("Cancel") } })
    }
    if (confirmDelete && state.report != null) {
        AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Permanently delete this session?") },
            text = { Text("All saved ECG and metrics for this session will be removed from this phone.") },
            confirmButton = { TextButton(onClick = { engine.deleteSession(state.report.id); confirmDelete = false }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
    }
}

@Composable
private fun ErrorNotice(message: String, onDismiss: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

@Composable
private fun LivePaper(
    state: LiveState, samples: List<EcgPoint>, demo: Boolean, modifier: Modifier = Modifier,
    onConnection: () -> Unit, onDetails: () -> Unit, onDemo: () -> Unit,
    onRecord: () -> Unit, onFinish: () -> Unit, onMark: () -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${if (demo) 72 else state.hr ?: "--"}", style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("bpm", style = MaterialTheme.typography.labelSmall)
                val signal = when {
                    demo -> "Demo - simulated"
                    state.contact == false -> "Poor contact - wet strap"
                    state.deviceId == null -> "No sensor connected"
                    !state.signalFresh -> "Waiting for signal"
                    else -> "Live ECG"
                }
                Text(if (state.recording) {
                    "Recording ${durationText(state.elapsedMs)}" +
                        if (!state.signalFresh || state.contact == false) " - $signal" else ""
                } else signal, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onDetails) { Text("Details") }
        }
        EcgPaper(samples, Modifier.fillMaxWidth().weight(1f).testTag("ecg-paper"))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                demo -> OutlinedButton(onClick = onDemo, modifier = Modifier.weight(1f)) { Text("Exit demo") }
                state.deviceId == null -> {
                    Button(onClick = onConnection, modifier = Modifier.weight(1f)) { Text("Find H10") }
                    OutlinedButton(onClick = onDemo, modifier = Modifier.weight(1f), enabled = !state.busy) { Text("Try demo") }
                }
                else -> {
                    OutlinedButton(onClick = if (state.recording) onMark else onConnection, enabled = !state.busy) {
                        Text(if (state.recording) "Mark event" else "Sensor")
                    }
                    Button(onClick = if (state.recording) onFinish else onRecord,
                        enabled = !state.busy && (state.recording || state.ready && state.signalFresh && state.contact != false),
                        modifier = Modifier.weight(1f)) {
                        Text(if (state.busy) "Saving..." else if (state.recording) "Finish & save" else "Start session")
                    }
                }
            }
        }
        Text("Wellness / research only. Not for diagnosis.", modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp),
            style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun rememberDemoSamples(): List<EcgPoint> {
    val owner = LocalLifecycleOwner.current
    val initial = remember { demoEcg(ECG_PREVIEW_WINDOW_NS) }
    val samples by produceState(initial, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val start = SystemClock.elapsedRealtimeNanos()
            while (true) {
                value = demoEcg(ECG_PREVIEW_WINDOW_NS + SystemClock.elapsedRealtimeNanos() - start)
                delay(100)
            }
        }
    }
    return samples
}

@Composable
fun MetricCards(metrics: Metrics, title: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        val values = listOf(
            "HRV RMSSD" to "${metrics.rmssdMs.display()} ms",
            "SDNN" to "${metrics.sdnnMs.display()} ms",
            "pNN50" to "${metrics.pnn50Percent.display()} %",
            "Min HR" to "${metrics.minHr ?: "--"} bpm",
            "Max HR" to "${metrics.maxHr ?: "--"} bpm",
            "Mean HR" to "${metrics.meanHr.display()} bpm",
        )
        values.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { (label, value) ->
                    Card(Modifier.weight(1f)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(label, style = MaterialTheme.typography.labelLarge)
                            Text(value, style = MaterialTheme.typography.titleLarge)
                        }
                    }
                }
            }
        }
        Text("RR accepted: ${metrics.rrCount}  |  rejected: ${metrics.rejectedRr}  |  pairs: ${metrics.pairCount}",
            style = MaterialTheme.typography.bodySmall)
    }
}

fun dateText(ms: Long): String = DateTimeFormatter.ofPattern("MMM d, yyyy HH:mm:ss")
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms))
