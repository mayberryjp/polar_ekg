package io.github.mayberryjp.polarpaper

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.dp
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AppTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun homeScreenStartsWithoutBluetoothPermissions() {
        compose.onNodeWithText("POLAR EKG").assertIsDisplayed()
        compose.onNodeWithText("Find H10").assertIsDisplayed()
        val paper = compose.onNodeWithTag("ecg-paper").getUnclippedBoundsInRoot()
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        assertTrue("Paper should occupy more than half of the screen",
            paper.bottom - paper.top > (screen.bottom - screen.top) * 0.5f)
        compose.onNodeWithText("Last 60 seconds").assertDoesNotExist()
        compose.onNodeWithText("Or enter printed Polar device ID").assertDoesNotExist()
    }

    @Test fun demoNeedsNoSensorAndDoesNotCreateSessions() = runBlocking {
        val engine = (compose.activity.application as PolarApplication).engine
        val sessions = engine.store.listSessions()
        compose.onNodeWithText("Try demo").performClick()
        compose.onNodeWithText("Demo - simulated").assertIsDisplayed()
        compose.onNodeWithTag("live-edge").assertIsDisplayed()
        compose.onNodeWithTag("ecg-paper").assertIsDisplayed()
        compose.onNodeWithText("Start session").assertDoesNotExist()
        compose.onNodeWithText("Exit demo").performClick()
        compose.onNodeWithText("Find H10").assertIsDisplayed()
        compose.runOnIdle {
            assertNull(engine.state.value.deviceId)
            assertFalse(engine.state.value.scanning)
            assertFalse(engine.state.value.recording)
        }
        assertEquals(sessions, engine.store.listSessions())
    }

    @Test fun paperNumbersStripsFromTheLiveEdgeUpward() {
        val height = mutableStateOf(480.dp)
        compose.activity.setContent {
            EcgPaper(listOf(EcgPoint(60_000_000_000L, 0)),
                Modifier.size(360.dp, height.value), live = true)
        }
        val top = compose.onNodeWithText("3/3", substring = true).getUnclippedBoundsInRoot()
        val middle = compose.onNodeWithText("2/3", substring = true).getUnclippedBoundsInRoot()
        val bottom = compose.onNodeWithText("1/3", substring = true).getUnclippedBoundsInRoot()
        val live = compose.onNodeWithTag("live-edge").getUnclippedBoundsInRoot()
        assertTrue(top.top < middle.top && middle.top < bottom.top)
        assertEquals(bottom.top, live.top)

        compose.runOnIdle { height.value = 160.dp }
        compose.onNodeWithText("1/1", substring = true).assertIsDisplayed()
    }

    @Test fun connectionAndMetricsAreAvailableOnDemand() {
        compose.onNodeWithText("Find H10").performClick()
        compose.onNodeWithText("Scan").assertIsDisplayed()
        compose.onNodeWithText("Or enter printed Polar device ID").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Details").performClick()
        compose.onNodeWithText("Last 60 seconds").assertIsDisplayed()
        compose.onNodeWithTag("metric-rhythm").assertIsDisplayed()
        compose.onNodeWithTag("metric-cv-rr").assertIsDisplayed()
        compose.onNodeWithTag("metric-hrv-score").assertExists()
        compose.onNodeWithTag("metric-pnn200").assertExists()
        compose.onNodeWithTag("metric-detected-beats").assertExists()
        compose.onNodeWithTag("metric-ectopic-percent").assertExists()
        compose.onNodeWithTag("metric-qrs-duration").assertExists()
        compose.onNodeWithTag("metric-qt-qtc").assertExists()
        compose.onNodeWithText("Unavailable: QRS boundaries unreliable").assertExists()
        compose.onNodeWithText("Unavailable: QT boundaries unreliable").assertExists()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Sessions").performClick()
        compose.onNodeWithText("Live ECG").performClick()
        compose.onNodeWithTag("ecg-paper").assertIsDisplayed()
    }

    @Test fun sessionRoundTripExportRecoveryAndDelete() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "test-session-${System.nanoTime()}.db"
        val store = SessionStore(context, database)
        val exported = mutableListOf<java.io.File>()
        try {
            store.recover()
            val id = store.begin("TEST-H10", 130)
            store.saveEcg(id, 2000, listOf(EcgPoint(1_000_000_000, 1000), EcgPoint(1_007_692_307, -500)))
            store.saveHr(id, 2000, listOf(HrPoint(1000, 60, true), HrPoint(2000, 80, true)),
                listOf(RrPoint(1000, 1000, true, true), RrPoint(2000, 1050, true, false)))
            store.addMarker(id)
            store.finish(id, 2500, "Completed")
            store.analyze(id, 130)
            store.analyze(id, 130)
            val summary = store.listSessions().single()
            assertEquals(2L, summary.ecgSamples)
            assertEquals(60, summary.metrics.minHr)
            assertEquals(80, summary.metrics.maxHr)
            assertEquals(50.0, summary.metrics.rmssdMs!!, 1e-9)
            assertEquals(0.0, summary.metrics.pnn50Percent!!, 1e-9)
            assertEquals(1, summary.eventCount)
            assertEquals(EventKind.MARKER, store.events(id).single().kind)
            assertEquals(listOf(EcgPoint(1_007_692_307L, -500)), store.readEcg(id, 1_005_000_000, 1_010_000_000))
            val directory = java.io.File(context.cacheDir, "test-reports")
            val pdf = store.export(summary, directory, ReportFormat.PDF).also(exported::add)
            PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                assertEquals(2, renderer.pageCount)
            }
            val edf = store.export(summary, directory, ReportFormat.EDF).also(exported::add).readBytes()
            val annotations = String(edf, Charsets.US_ASCII)
            assertTrue(annotations.contains("EDF+D"))
            assertTrue(annotations.contains("MARK"))
            assertTrue(annotations.contains("UNVALIDATED"))
            assertEquals(1000, ByteBuffer.wrap(edf, 768, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
            val ecgCsv = store.export(summary, directory, ReportFormat.ECG_CSV).also(exported::add).readLines()
            assertEquals("1000000000,0.000000000,1000", ecgCsv[1])
            val rrCsv = store.export(summary, directory, ReportFormat.RR_CSV).also(exported::add).readLines()
            assertEquals("1000,1000,1,1,1", rrCsv[1])
            val resetClock = store.begin("TEST-CLOCK", 130)
            store.saveEcg(resetClock, 1000, listOf(EcgPoint(2_000_000_000, 10), EcgPoint(1_000_000_000, 20)))
            store.addMarker(resetClock)
            assertEquals(1_000_000_000L, store.events(resetClock).single().sensorNs)
            store.finish(resetClock, 1000, "Completed")
            try {
                store.analyze(resetClock, 130)
                fail("A sensor clock reset must not be hidden by sorting samples")
            } catch (_: IllegalArgumentException) {
                assertEquals(0, store.listSessions().first { it.id == resetClock }.analysisVersion)
            }
            store.delete(resetClock)
            val interrupted = store.begin("TEST-H10", 130)
            store.saveEcg(interrupted, 1500, listOf(EcgPoint(3_000_000_000, 10)))
            store.recover()
            assertTrue(store.listSessions().first { it.id == interrupted }.status.startsWith("Interrupted"))
            store.delete(id)
            assertTrue(store.events(id).isEmpty())
            assertNull(store.ecgRange(id))
            assertEquals(1, store.listSessions().size)
        } finally {
            exported.forEach { it.delete() }
            store.close()
            context.deleteDatabase(database)
        }
    }

    @Test fun versionOneDatabaseKeepsItsRecordingWhenReviewSchemaIsAdded() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-migration-${System.nanoTime()}.db"
        val legacy = object : SQLiteOpenHelper(context, name, null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE sessions (id INTEGER PRIMARY KEY, started_ms INTEGER NOT NULL, duration_ms INTEGER NOT NULL DEFAULT 0, device TEXT NOT NULL, sample_rate INTEGER NOT NULL, status TEXT NOT NULL DEFAULT 'Recording')")
                db.execSQL("CREATE TABLE ecg (session_id INTEGER NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, sensor_ns INTEGER NOT NULL, microvolts INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE rr (session_id INTEGER NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, elapsed_ms INTEGER NOT NULL, rr_ms INTEGER NOT NULL, contact INTEGER NOT NULL, break_before INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE hr (session_id INTEGER NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, elapsed_ms INTEGER NOT NULL, bpm INTEGER NOT NULL, contact INTEGER NOT NULL)")
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected legacy upgrade")
        }
        try {
            legacy.writableDatabase.execSQL("INSERT INTO sessions VALUES (42, 1767225600000, 1000, 'TEST', 130, 'Completed')")
            legacy.writableDatabase.execSQL("INSERT INTO ecg VALUES (42, 1000000000, 1000)")
            legacy.close()
            SessionStore(context, name).use { upgraded ->
                assertEquals(1L, upgraded.listSessions().single().ecgSamples)
                assertEquals(1000, upgraded.readEcg(42, 0, 2_000_000_000).single().microVolts)
                upgraded.analyze(42, 130)
                assertEquals(RHYTHM_ANALYSIS_VERSION, upgraded.listSessions().single().analysisVersion)
                assertEquals(1L, upgraded.listSessions().single().ecgSamples)
            }
        } finally {
            legacy.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun recordedPaperCanBeScrubbedAndEventContextReviewedWithoutAReportTextDump() = runBlocking<Unit> {
        val engine = (compose.activity.application as PolarApplication).engine
        val id = engine.store.begin("UI-TEST", 130)
        try {
            engine.store.saveEcg(id, 30_000, demoEcg(30_000_000_000L))
            engine.store.addMarker(id)
            engine.store.saveEcg(id, 60_000, demoEcg(60_000_000_000L).filter { it.sensorNs > 30_000_000_000L })
            engine.store.finish(id, 60_000, "Completed")
            engine.store.writableDatabase.execSQL("UPDATE sessions SET analysis_version = 1, detected_beats = 0 WHERE id = ?", arrayOf(id))
            engine.showReport(engine.store.listSessions().first { it.id == id })
            compose.waitUntil(20_000) { engine.state.value.review?.analysisComplete == true && engine.state.value.review?.loading == false }
            assertTrue("A clean minute must replace the old cached zero-peak result",
                engine.state.value.report!!.detectedBeats in 70..73)
            compose.onNodeWithTag("recorded-ecg-paper").assertIsDisplayed()
            compose.onNodeWithText(RHYTHM_NOTICE).assertIsDisplayed()
            compose.onNodeWithText("POLAR EKG - SESSION REPORT", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Later").performClick()
            compose.waitUntil(10_000) { (engine.state.value.review?.positionNs ?: 0) > 0 }
            compose.onNodeWithText("Earlier").performClick()
            compose.waitUntil(10_000) { engine.state.value.review?.positionNs == 0L }
            compose.onNodeWithText("Events (1)").performClick()
            val marker = engine.state.value.review!!.events.single()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("event-paper-${marker.id}").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Manual marker").assertIsDisplayed()
            compose.onNodeWithTag("event-paper-${marker.id}").assertIsDisplayed()
            compose.onNodeWithText("1/1  26.0s", substring = true).assertIsDisplayed()
            compose.onNodeWithTag("strip-end-0").assertTextEquals("34.0s")
            compose.onNodeWithText("Details").performClick()
            compose.onNodeWithText("Entire session").assertIsDisplayed()
            compose.onNodeWithTag("metric-rhythm").assertIsDisplayed()
            compose.onNodeWithTag("metric-heart-rate").assertIsDisplayed()
            compose.onNodeWithTag("metric-hrv-score").assertExists()
            compose.onNodeWithTag("metric-pnn200").assertExists()
            compose.onNodeWithTag("metric-detected-beats").assertExists()
            compose.onNodeWithTag("metric-ectopic-percent").assertExists()
            compose.onNodeWithTag("metric-qrs-duration").assertExists()
            compose.onNodeWithTag("metric-qt-qtc").assertExists()
            compose.onNodeWithText("Unavailable: QRS boundaries unreliable").assertExists()
            compose.onNodeWithText("Unavailable: QT boundaries unreliable").assertExists()
            compose.onNodeWithText("Export").performClick()
            compose.onNodeWithText("Save PDF").assertIsDisplayed()
            compose.onNodeWithText("Share EDF+").assertIsDisplayed()
            compose.onNodeWithText("Save ZIP").assertDoesNotExist()
            compose.onNodeWithText("Cancel").performClick()
        } finally {
            engine.deleteSession(id)
            compose.waitUntil(10_000) { engine.state.value.sessions.none { it.id == id } }
        }
    }

    @Test fun eventSnapshotShowsErrorsAndRetriesAtRecordingBoundary() {
        val event = ReviewEvent(EventKind.FAST, 1_000_000_000L, 30_000_000_000L, "Synthetic event", id = 42)
        val report = SessionSummary(7, 0, 10_000, "TEST", 130, "Completed", 2, Metrics(), 1, 0, 1)
        val review = SessionReview(EcgRange(0, 10_000_000_000L),
            events = listOf(event), loading = false, analysisComplete = true)
        var attempts = 0
        val requests = mutableListOf<Triple<Long, Long, Long>>()
        compose.activity.setContent {
            PolarEkgTheme {
                SessionReviewScreen(report, review, Modifier,
                    onSeek = { _, _ -> }, onExport = {}, onDelete = {}, onRetry = {}, onBack = {},
                    loadEventSamples = { id, from, to ->
                        requests += Triple(id, from, to)
                        if (attempts++ == 0) error("Synthetic load failure")
                        listOf(EcgPoint(0, 0), EcgPoint(1_000_000_000L, 100))
                    })
            }
        }
        compose.onNodeWithText("Events (1)").performClick()
        compose.onNodeWithText("Unable to load event ECG: Synthetic load failure").assertIsDisplayed()
        compose.onNodeWithText("Retry ECG").performClick()
        compose.onNodeWithTag("event-paper-42").assertIsDisplayed()
        compose.onNodeWithText("Snapshot centered at event start; the episode continues beyond this view.").assertExists()
        compose.onNodeWithText("1/1  -3.0s", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("strip-end-0").assertTextEquals("5.0s")
        compose.runOnIdle {
            assertEquals(listOf(Triple(7L, -3_000_000_000L, 5_000_000_000L),
                Triple(7L, -3_000_000_000L, 5_000_000_000L)), requests)
        }
    }

    @Test fun settingsRequestsLinkOpensIssuesAndReportsFailure() {
        var opened: String? = null
        var fail = false
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                if (fail) throw IllegalArgumentException("No browser")
                opened = uri
            }
        }
        compose.activity.setContent {
            CompositionLocalProvider(LocalUriHandler provides handler) {
                ProfileSettingsDialog(UserProfile(), saving = false, onSave = {}, onDismiss = {})
            }
        }
        compose.onNodeWithText("Requests and issues").performClick()
        compose.runOnIdle {
            assertEquals("https://github.com/mayberryjp/polar_ekg/issues", opened)
            fail = true
        }
        compose.onNodeWithText("Requests and issues").performClick()
        compose.onNodeWithText("Unable to open the link on this device.").assertIsDisplayed()
    }

    @Test fun settingsPersistAndPutAgeGenderRangesInsideTheKpiCards() = runBlocking<Unit> {
        val engine = (compose.activity.application as PolarApplication).engine
        compose.waitUntil(10_000) { !engine.state.value.savingProfile }
        val original = engine.state.value.profile
        try {
            compose.onNodeWithText("Menu").performClick()
            compose.onNodeWithText("Settings").performClick()
            compose.onNodeWithText("Age").performTextReplacement("35")
            compose.onNodeWithText("Male").performClick()
            compose.onNodeWithText("Save").performClick()
            compose.waitUntil(10_000) { !engine.state.value.savingProfile && engine.state.value.profile == UserProfile(35, ReferenceGender.MALE) }
            assertEquals(UserProfile(35, ReferenceGender.MALE), ProfileSettings(compose.activity).load())
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("Details").performClick()
            compose.onNodeWithTag("metric-ref-pnn50").assertTextEquals("Ref: 1.9-18.8 %")
            compose.onNodeWithTag("metric-ref-rmssd").assertTextEquals("Ref: 20.9-39.0 ms")
            compose.onNodeWithTag("metric-ref-cv-rr").assertTextEquals("Ref: 4.0-6.0 %")
            compose.onNodeWithText("Min HR").assertDoesNotExist()
            compose.onNodeWithTag("metric-heart-rate").assertIsDisplayed()
            compose.onNodeWithText("Done").performClick()
            compose.onNodeWithText("Menu").performClick()
            compose.onNodeWithText("Settings").performClick()
            compose.onNodeWithText("35").assertIsDisplayed()
            compose.onNodeWithText("Male").assertIsSelected()
            compose.onNodeWithText("Cancel").performClick()
        } finally {
            engine.saveProfile(original) {}
            compose.waitUntil(10_000) { !engine.state.value.savingProfile && engine.state.value.profile == original }
        }
    }

    @Test fun liveEventSnapshotsCanBeReviewedWhileTheSessionKeepsRunning() {
        val engine = (compose.activity.application as PolarApplication).engine
        val samples = demoEcg(30_000_000_000L)
        val event = ReviewEvent(EventKind.PREMATURE, 15_000_000_000L, detail = "Synthetic event")
        val snapshot = LiveRhythmSnapshot(samples, RhythmAnalysis(List(36) { DetectedBeat(it * 833_333_333L, 0) }, listOf(event)))
        val state = mutableStateOf(LiveState(deviceId = "TEST", recording = true, signalFresh = true, hr = 72,
            liveRhythm = snapshot, ecg = samples))
        compose.activity.setContent {
            PolarEkgTheme { PolarScreen(state.value, engine, onScan = {}, onConnect = {}, onRecord = {}, onExport = { _, _, _ -> }) }
        }
        compose.onNodeWithText("Details").performClick()
        compose.onNodeWithTag("metric-rhythm").performClick()
        compose.onNodeWithText("Live rhythm").assertIsDisplayed()
        compose.onNodeWithText(EventKind.PREMATURE.title).performClick()
        compose.onNodeWithTag("live-event-paper").assertIsDisplayed()
        compose.onNodeWithText("Before").performClick()
        compose.runOnIdle { state.value = state.value.copy(liveRhythm = null) }
        compose.onNodeWithText("Frozen snapshot").assertIsDisplayed()
        compose.onNodeWithText("After").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Finish & save").assertIsDisplayed()
        compose.runOnIdle { assertTrue(state.value.recording) }
    }
}
