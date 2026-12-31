package com.surge.dm.engine

import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.platform.Context
import com.surge.dm.platform.Win
import kotlin.concurrent.thread

/** While anything is downloading, waiting to try again, or seeding, the computer doesn't go to sleep by itself. */
object DownloadService {
    private var running = false
    @Volatile var awake = false; private set

    @Suppress("UNUSED_PARAMETER")
    @Synchronized fun ensureRunning(ctx: Context) {
        if (running) return
        running = true
        // One thread for all of it: Windows ties the wish to stay awake to the thread that had it.
        thread(name = "stay awake", isDaemon = true) {
            while (true) {
                val work = DownloadStore.items.value.any { it.status.isActive } || TorrentEngine.seeding.value.isNotEmpty()
                val want = work && Prefs.keepAwake.value && !DownloadEngine.waitingForNetwork
                if (want != awake) { Win.stayAwake(want); awake = want }
                if (!work) synchronized(this) {
                    if (DownloadStore.items.value.none { it.status.isActive } && TorrentEngine.seeding.value.isEmpty()) { running = false; return@thread }
                }
                Thread.sleep(1000)
            }
        }
    }
}
