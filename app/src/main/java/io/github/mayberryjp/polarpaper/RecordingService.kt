package io.github.mayberryjp.polarpaper

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class RecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var observer: Job? = null
    private val engine get() = (application as PolarApplication).engine

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("recording", "ECG connection and recording", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try { startConnection(intent) }
        catch (e: Exception) {
            engine.showError("Background connection service failed: ${e.message}", e)
            engine.disconnect()
            stopSelf()
            START_NOT_STICKY
        }
    }

    private fun startConnection(intent: Intent?): Int {
        val recording = engine.state.value.recording
        ServiceCompat.startForeground(this, 1, notification(recording),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        if (observer == null) {
            wakeLock = getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "PolarPaper:Connected"
            ).apply { setReferenceCounted(false); acquire(10 * 60 * 1000L) }
            observer = scope.launch {
                try {
                    engine.state.map { Triple(it.deviceId, it.recording, it.busy) }.distinctUntilChanged().collect { state ->
                        if (state.first == null && !state.second && !state.third) stopSelf()
                        else getSystemService(NotificationManager::class.java).notify(1, notification(state.second))
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    engine.showError("Background notification failed: ${e.message}", e)
                    engine.disconnect()
                    stopSelf()
                }
            }
            scope.launch {
                while (true) {
                    delay(5 * 60 * 1000L)
                    wakeLock?.acquire(10 * 60 * 1000L)
                }
            }
        }
        when (intent?.action) {
            STOP_RECORDING -> engine.finishSession()
            DISCONNECT -> engine.disconnect()
            MARK -> engine.markEvent()
            START_RECORDING -> if (!recording) scope.launch {
                try { engine.beginSession() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    engine.showError("Recording service failed: ${e.message}", e)
                    engine.disconnect()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(recording: Boolean): android.app.Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RecordingService::class.java)
            .setAction(if (recording) STOP_RECORDING else DISCONNECT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val marker = PendingIntent.getService(this, 2, Intent(this, RecordingService::class.java).setAction(MARK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, "recording")
            .setSmallIcon(R.drawable.ic_heart)
            .setContentTitle(if (recording) "Polar Paper - recording" else "Polar Paper - sensor connected")
            .setContentText(if (recording) "Saving ECG and RR locally, including with the screen off."
                else "Live ECG continues in the background. Not saving a session.")
            .setContentIntent(open)
            .addAction(R.drawable.ic_heart, if (recording) "Stop & save" else "Disconnect", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        if (recording) builder.addAction(R.drawable.ic_heart, "Mark event", marker)
        return builder.build()
    }

    override fun onDestroy() {
        engine.backgroundServiceStopped()
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val KEEP_CONNECTED = "io.github.mayberryjp.polarpaper.KEEP_CONNECTED"
        const val START_RECORDING = "io.github.mayberryjp.polarpaper.START_RECORDING"
        const val STOP_RECORDING = "io.github.mayberryjp.polarpaper.STOP_RECORDING"
        const val DISCONNECT = "io.github.mayberryjp.polarpaper.DISCONNECT"
        const val MARK = "io.github.mayberryjp.polarpaper.MARK"
    }
}
