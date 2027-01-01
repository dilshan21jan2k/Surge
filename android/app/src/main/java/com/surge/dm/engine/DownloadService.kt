package com.surge.dm.engine

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.surge.dm.data.DownloadStore
import com.surge.dm.engine.link.Link
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the app alive, the CPU awake and Wi-Fi at full speed while anything is downloading, waiting to retry,
 * or seeding, also with the screen off all night.
 *
 * On Android 14 and later it runs as a "special use" foreground service: the "data sync" type is limited to
 * 6 hours a day on Android 15, after which Android stops it and kills the app if it keeps going (and refuses
 * to start it again until the next day), which is no good for a download that runs overnight.
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastStartId = 0
    private var wakeRenewedAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        Link.update()
        // Not reference counted, and taken for an hour at a time and renewed while work is left: a lock with
        // no time limit is never released if the process is killed, and one long fixed limit runs out mid-download.
        wakeLock = runCatching {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Surge:download")
                .apply { setReferenceCounted(false) }
        }.getOrNull()
        // Without it, Wi-Fi drops to power saving with the screen off and downloads slow to a crawl.
        @Suppress("DEPRECATION")
        wifiLock = runCatching {
            applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Surge:download")
                .apply { setReferenceCounted(false) }
        }.getOrNull()
        holdLocks()
    }

    private fun holdLocks() {
        runCatching { wakeLock?.acquire(60 * 60 * 1000L) }
        runCatching { wifiLock?.takeIf { !it.isHeld }?.acquire() }
        wakeRenewedAt = SystemClock.elapsedRealtime()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (!goForeground()) {
            // Android refused (for instance: started from the background without the battery exemption). Stop
            // cleanly instead of crashing; downloads keep going while the app is open and start the service again.
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_PAUSE_ALL -> DownloadEngine.pauseAll()
            ACTION_STOP_SEEDING -> TorrentEngine.stopAllSeeding()
            ACTION_CANCEL_TRANSFERS -> Link.cancelAll()
        }

        if (watcher?.isActive != true) {
            watcher = scope.launch {
                val nm = getSystemService(NotificationManager::class.java)
                while (true) {
                    val items = DownloadStore.items.value
                    if (items.none { it.status.isActive } && TorrentEngine.seeding.value.isEmpty() && !Link.busy) {
                        // Only stops if no new start came in meanwhile: stopping while one is pending makes
                        // Android kill the app ("did not then call startForeground").
                        if (stopSelfResult(lastStartId)) {
                            ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                            break
                        }
                    } else {
                        if (SystemClock.elapsedRealtime() - wakeRenewedAt > 20 * 60 * 1000L) holdLocks()
                        runCatching { nm.notify(Notifier.PROGRESS_ID, Notifier.progress(this@DownloadService, items)) }
                    }
                    delay(1000)
                }
            }
        }
        // If Android has to end the process, it starts the service again later and the queue continues.
        return START_STICKY
    }

    private fun goForeground(): Boolean = try {
        ServiceCompat.startForeground(
            this, Notifier.PROGRESS_ID, Notifier.progress(this, DownloadStore.items.value), foregroundType(),
        )
        true
    } catch (e: Exception) {
        Log.w("Surge", "Can't run in the foreground", e)
        false
    }

    /** Android 15 ran out the 6-hour allowance of a "data sync" service (only used before Android 14). */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w("Surge", "Foreground service time limit reached")
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        running = false
        Link.update()
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
        super.onDestroy()
    }

    companion object {
        const val ACTION_PAUSE_ALL = "com.surge.dm.PAUSE_ALL"
        const val ACTION_STOP_SEEDING = "com.surge.dm.STOP_SEEDING"
        const val ACTION_CANCEL_TRANSFERS = "com.surge.dm.CANCEL_TRANSFERS"

        @Volatile var running = false
            private set

        fun foregroundType(): Int =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

        fun ensureRunning(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java)) }
                .onFailure { Log.w("Surge", "Can't start the download service", it) }
        }
    }
}
