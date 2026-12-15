package io.github.mayberryjp.polarpaper

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class SessionSummary(
    val id: Long, val startedMs: Long, val durationMs: Long, val device: String,
    val sampleRate: Int, val status: String, val ecgSamples: Long, val metrics: Metrics,
    val analysisVersion: Int = 0, val detectedBeats: Int = 0, val eventCount: Int = 0,
)

data class EcgRange(val firstNs: Long, val lastNs: Long)
data class SessionReview(
    val range: EcgRange? = null, val samples: List<EcgPoint> = emptyList(),
    val positionNs: Long = 0, val spanNs: Long = 30_000_000_000L,
    val events: List<ReviewEvent> = emptyList(), val loading: Boolean = true,
    val analysisComplete: Boolean = false, val analyzing: Boolean = false,
)

class SessionStore(context: Context, databaseName: String = "sessions.db") : SQLiteOpenHelper(context, databaseName, null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE sessions (
            id INTEGER PRIMARY KEY, started_ms INTEGER NOT NULL, duration_ms INTEGER NOT NULL DEFAULT 0,
            device TEXT NOT NULL, sample_rate INTEGER NOT NULL, status TEXT NOT NULL DEFAULT 'Recording',
            analysis_version INTEGER NOT NULL DEFAULT 0, detected_beats INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE ecg (
            session_id INTEGER NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
            sensor_ns INTEGER NOT NULL, microvolts INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE rr (
            session_id INTEGER NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
            elapsed_ms INTEGER NOT NULL, rr_ms INTEGER NOT NULL, contact INTEGER NOT NULL, break_before INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE hr (
            session_id INTEGER NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
            elapsed_ms INTEGER NOT NULL, bpm INTEGER NOT NULL, contact INTEGER NOT NULL)""")
        listOf("ecg", "rr", "hr").forEach { db.execSQL("CREATE INDEX ${it}_session ON $it(session_id)") }
        createReviewSchema(db)
    }

    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion == 1 && newVersion == 2) { "No migration from database $oldVersion to $newVersion" }
        db.execSQL("ALTER TABLE sessions ADD COLUMN analysis_version INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE sessions ADD COLUMN detected_beats INTEGER NOT NULL DEFAULT 0")
        createReviewSchema(db)
    }

    private fun createReviewSchema(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE events (
            id INTEGER PRIMARY KEY, session_id INTEGER NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
            sensor_ns INTEGER NOT NULL, duration_ns INTEGER NOT NULL, kind TEXT NOT NULL,
            detail TEXT NOT NULL, occurrences INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX events_session_time ON events(session_id, sensor_ns)")
        db.execSQL("CREATE INDEX ecg_session_time ON ecg(session_id, sensor_ns)")
    }

    suspend fun recover() = withContext(Dispatchers.IO) {
        writableDatabase.execSQL("UPDATE sessions SET status = 'Interrupted: app process stopped' WHERE status = 'Recording'")
    }

    suspend fun begin(device: String, sampleRate: Int): Long = withContext(Dispatchers.IO) {
        writableDatabase.insertOrThrow("sessions", null, ContentValues().apply {
            put("started_ms", System.currentTimeMillis())
            put("device", device)
            put("sample_rate", sampleRate)
        })
    }

    suspend fun saveEcg(id: Long, elapsed: Long, samples: List<EcgPoint>) = withContext(Dispatchers.IO) {
        transaction {
            compileStatement("INSERT INTO ecg VALUES (?, ?, ?)").use { statement ->
                samples.forEach {
                    statement.bindLong(1, id)
                    statement.bindLong(2, it.sensorNs)
                    statement.bindLong(3, it.microVolts.toLong())
                    statement.executeInsert()
                }
            }
            updateDuration(id, elapsed)
        }
    }

    suspend fun saveHr(id: Long, elapsed: Long, hr: List<HrPoint>, rr: List<RrPoint>) = withContext(Dispatchers.IO) {
        transaction {
            compileStatement("INSERT INTO hr VALUES (?, ?, ?, ?)").use { statement ->
                hr.forEach {
                    statement.bindLong(1, id)
                    statement.bindLong(2, it.elapsedMs)
                    statement.bindLong(3, it.bpm.toLong())
                    statement.bindLong(4, if (it.contact) 1 else 0)
                    statement.executeInsert()
                }
            }
            compileStatement("INSERT INTO rr VALUES (?, ?, ?, ?, ?)").use { statement ->
                rr.forEach {
                    statement.bindLong(1, id)
                    statement.bindLong(2, it.elapsedMs)
                    statement.bindLong(3, it.rrMs.toLong())
                    statement.bindLong(4, if (it.contact) 1 else 0)
                    statement.bindLong(5, if (it.breakBefore) 1 else 0)
                    statement.executeInsert()
                }
            }
            updateDuration(id, elapsed)
        }
    }

    suspend fun finish(id: Long, duration: Long, status: String) = withContext(Dispatchers.IO) {
        writableDatabase.update("sessions", ContentValues().apply {
            put("duration_ms", duration)
            put("status", status)
        }, "id = ?", arrayOf(id.toString()))
    }

    suspend fun listSessions(): List<SessionSummary> = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery("SELECT * FROM sessions WHERE status != 'Recording' ORDER BY started_ms DESC", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    add(SessionSummary(
                        id, cursor.getLong(1), cursor.getLong(2), cursor.getString(3),
                        cursor.getInt(4), cursor.getString(5), countEcg(id), metrics(id),
                        cursor.getInt(6), cursor.getInt(7), countEvents(id),
                    ))
                }
            }
        }
    }

    suspend fun delete(id: Long) = withContext(Dispatchers.IO) {
        check(writableDatabase.delete("sessions", "id = ? AND status != 'Recording'", arrayOf(id.toString())) == 1) {
            "Session could not be deleted"
        }
    }

    suspend fun ecgRange(id: Long): EcgRange? = withContext(Dispatchers.IO) { readRange(id) }

    suspend fun readEcg(id: Long, fromNs: Long, toNs: Long): List<EcgPoint> = withContext(Dispatchers.IO) {
        require(toNs >= fromNs) { "ECG window end precedes its start" }
        readWindow(id, fromNs, toNs)
    }

    suspend fun events(id: Long): List<ReviewEvent> = withContext(Dispatchers.IO) { readEvents(id) }

    suspend fun addMarker(id: Long) = withContext(Dispatchers.IO) {
        transaction {
            rawQuery("SELECT status FROM sessions WHERE id = ?", arrayOf(id.toString())).use {
                check(it.moveToFirst() && it.getString(0) == "Recording") { "Start a session before adding a marker" }
            }
            val latest = rawQuery("SELECT sensor_ns FROM ecg WHERE session_id = ? ORDER BY rowid DESC LIMIT 1",
                arrayOf(id.toString())).use {
                check(it.moveToFirst()) { "No recorded ECG is available to mark yet" }
                it.getLong(0)
            }
            insertEvent(id, ReviewEvent(EventKind.MARKER, latest,
                detail = "User marker at the latest saved ECG sample; button timing may differ by a Bluetooth packet."))
        }
    }

    suspend fun analyze(id: Long, sampleRate: Int): RhythmAnalysis? = withContext(Dispatchers.Default) {
        val version = readableDatabase.rawQuery("SELECT analysis_version, status FROM sessions WHERE id = ?", arrayOf(id.toString())).use {
            check(it.moveToFirst()) { "Session no longer exists" }
            check(it.getString(1) != "Recording") { "Finish the session before analyzing it" }
            it.getInt(0)
        }
        if (version >= RHYTHM_ANALYSIS_VERSION) return@withContext null
        val analyzer = RhythmAnalyzer(sampleRate)
        readableDatabase.rawQuery("SELECT sensor_ns,microvolts FROM ecg WHERE session_id = ? ORDER BY rowid",
            arrayOf(id.toString())).use { cursor ->
            var count = 0
            while (cursor.moveToNext()) {
                if (count++ % 4096 == 0) coroutineContext.ensureActive()
                analyzer.add(EcgPoint(cursor.getLong(0), cursor.getInt(1)))
            }
        }
        val result = analyzer.finish()
        coroutineContext.ensureActive()
        transaction {
            delete("events", "session_id = ? AND kind != ?", arrayOf(id.toString(), EventKind.MARKER.name))
            result.events.forEach { insertEvent(id, it) }
            check(update("sessions", ContentValues().apply {
                put("analysis_version", RHYTHM_ANALYSIS_VERSION)
                put("detected_beats", result.beats.size)
            }, "id = ? AND status != 'Recording'", arrayOf(id.toString())) == 1) { "Session changed during analysis" }
        }
        result
    }

    suspend fun export(summary: SessionSummary, directory: File, format: ReportFormat): File = withContext(Dispatchers.IO) {
        check(directory.exists() || directory.mkdirs()) { "Unable to create report folder" }
        val file = File(directory, "polar-session-${summary.id}.${format.extension}")
        val temporary = File(directory, "${file.name}.part")
        try {
            val range = readRange(summary.id)
            val events = readEvents(summary.id)
            when (format) {
                ReportFormat.PDF -> writeSessionPdf(temporary, summary, range, events) { from, to ->
                    readWindow(summary.id, from, to)
                }
                ReportFormat.ECG_CSV -> temporary.bufferedWriter().use { writer ->
                    writer.write("sensor_timestamp_ns_since_2000,relative_seconds,microvolts\n")
                    readableDatabase.rawQuery("SELECT sensor_ns,microvolts FROM ecg WHERE session_id = ? ORDER BY rowid",
                        arrayOf(summary.id.toString())).use { cursor ->
                        while (cursor.moveToNext()) {
                            val ns = cursor.getLong(0)
                            val first = checkNotNull(range).firstNs
                            writer.write("$ns,${String.format(Locale.US, "%.9f", (ns - first) / 1e9)},${cursor.getInt(1)}\n")
                        }
                    }
                }
                ReportFormat.RR_CSV -> temporary.bufferedWriter().use { writer ->
                    writer.write("elapsed_ms,rr_ms,contact,break_before,accepted\n")
                    readableDatabase.rawQuery("SELECT elapsed_ms,rr_ms,contact,break_before FROM rr WHERE session_id = ? ORDER BY rowid",
                        arrayOf(summary.id.toString())).use { cursor ->
                        while (cursor.moveToNext()) {
                            val rr = cursor.getInt(1)
                            val contact = cursor.getInt(2)
                            writer.write("${cursor.getLong(0)},$rr,$contact,${cursor.getInt(3)},${if (contact == 1 && rr in 250..2000) 1 else 0}\n")
                        }
                    }
                }
                ReportFormat.HR_CSV -> temporary.bufferedWriter().use { writer ->
                    writer.write("elapsed_ms,bpm,contact\n")
                    readableDatabase.rawQuery("SELECT elapsed_ms,bpm,contact FROM hr WHERE session_id = ? ORDER BY rowid",
                        arrayOf(summary.id.toString())).use { cursor ->
                        while (cursor.moveToNext()) writer.write("${cursor.getLong(0)},${cursor.getInt(1)},${cursor.getInt(2)}\n")
                    }
                }
                ReportFormat.EDF -> {
                    checkNotNull(range) { "This session has no ECG to export as EDF+" }
                    readableDatabase.rawQuery("SELECT MIN(microvolts),MAX(microvolts) FROM ecg WHERE session_id = ?",
                        arrayOf(summary.id.toString())).use { limits ->
                        check(limits.moveToFirst() && !limits.isNull(0)) { "ECG is no longer available" }
                        readableDatabase.rawQuery("SELECT sensor_ns,microvolts FROM ecg WHERE session_id = ? ORDER BY rowid",
                            arrayOf(summary.id.toString())).use { cursor ->
                            val samples = sequence {
                                while (cursor.moveToNext()) {
                                    coroutineContext.ensureActive()
                                    yield(EcgPoint(cursor.getLong(0), cursor.getInt(1)))
                                }
                            }
                            writeSessionEdf(temporary, summary, range, events, limits.getInt(0), limits.getInt(1), samples)
                        }
                    }
                }
            }
            check(temporary.renameTo(file)) { "Unable to finalize report export" }
            file
        } finally {
            if (temporary.exists()) check(temporary.delete()) { "Unable to clean up incomplete export" }
        }
    }

    private fun readRange(id: Long): EcgRange? =
        readableDatabase.rawQuery("SELECT MIN(sensor_ns),MAX(sensor_ns) FROM ecg WHERE session_id = ?", arrayOf(id.toString())).use {
            it.moveToFirst()
            if (it.isNull(0)) null else EcgRange(it.getLong(0), it.getLong(1))
        }

    private fun readWindow(id: Long, fromNs: Long, toNs: Long): List<EcgPoint> =
        readableDatabase.rawQuery("SELECT sensor_ns,microvolts FROM ecg WHERE session_id = ? AND sensor_ns BETWEEN ? AND ? ORDER BY sensor_ns",
            arrayOf(id.toString(), fromNs.toString(), toNs.toString())).use { cursor ->
            buildList { while (cursor.moveToNext()) add(EcgPoint(cursor.getLong(0), cursor.getInt(1))) }
        }

    private fun readEvents(id: Long): List<ReviewEvent> =
        readableDatabase.rawQuery("SELECT id,sensor_ns,duration_ns,kind,detail,occurrences FROM events WHERE session_id = ? ORDER BY sensor_ns,id",
            arrayOf(id.toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(ReviewEvent(
                    EventKind.valueOf(cursor.getString(3)), cursor.getLong(1), cursor.getLong(2),
                    cursor.getString(4), cursor.getInt(5), cursor.getLong(0)))
            }
        }

    private fun SQLiteDatabase.insertEvent(id: Long, event: ReviewEvent) {
        insertOrThrow("events", null, ContentValues().apply {
            put("session_id", id); put("sensor_ns", event.sensorNs); put("duration_ns", event.durationNs)
            put("kind", event.kind.name); put("detail", event.detail); put("occurrences", event.count)
        })
    }

    private fun countEvents(id: Long): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM events WHERE session_id = ?", arrayOf(id.toString())).use {
            it.moveToFirst(); it.getInt(0)
        }

    private fun countEcg(id: Long): Long = readableDatabase.rawQuery("SELECT COUNT(*) FROM ecg WHERE session_id = ?", arrayOf(id.toString())).use {
        it.moveToFirst()
        it.getLong(0)
    }

    private fun metrics(id: Long): Metrics {
        val accumulator = MetricAccumulator()
        readableDatabase.rawQuery("SELECT rr_ms,contact,break_before FROM rr WHERE session_id = ? ORDER BY rowid", arrayOf(id.toString())).use {
            while (it.moveToNext()) accumulator.addRr(it.getInt(0), it.getInt(1) == 1, it.getInt(2) == 1)
        }
        readableDatabase.rawQuery("SELECT bpm,contact FROM hr WHERE session_id = ? ORDER BY rowid", arrayOf(id.toString())).use {
            while (it.moveToNext()) accumulator.addHr(it.getInt(0), it.getInt(1) == 1)
        }
        return accumulator.snapshot()
    }

    private fun SQLiteDatabase.updateDuration(id: Long, elapsed: Long) {
        execSQL("UPDATE sessions SET duration_ms = MAX(duration_ms, ?) WHERE id = ?", arrayOf(elapsed, id))
    }

    private inline fun transaction(block: SQLiteDatabase.() -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.block()
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
}

fun Double?.display(digits: Int = 1): String = this?.let { String.format(Locale.US, "%.${digits}f", it) } ?: "--"
fun durationText(ms: Long): String = String.format(Locale.US, "%02d:%02d:%02d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60)
