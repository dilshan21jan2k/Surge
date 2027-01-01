package com.surge.dm.engine

import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.engine.link.Link
import com.surge.dm.platform.Context
import com.surge.dm.platform.Win
import kotlin.concurrent.thread

/** While anything is downloading, waiting to try again, seeding, or on its way to or from another device, the computer doesn't go to sleep by itself. */
object DownloadService {
    private var running = false
    @Volatile var awake = false; private set

    private fun busy() = DownloadStore.items.value.any { it.status.isActive } || TorrentEngine.seeding.value.isNotEmpty() || Link.busy

    @Suppress("UNUSED_PARAMETER")
    @Synchronized fun ensureRunning(ctx: Context) {
        if (running) return
        running = true
        // One thread for all of it: Windows ties the wish to stay awake to the thread that had it.
        thread(name = "stay awake", isDaemon = true) {
            while (true) {
                val work = busy()
                val want = work && Prefs.keepAwake.value && (!DownloadEngine.waitingForNetwork || Link.busy)
                if (want != awake) { Win.stayAwake(want); awake = want }
                if (!work) synchronized(this) {
                    if (!busy()) { running = false; return@thread }
                }
                Thread.sleep(1000)
            }
        }
    }
}
