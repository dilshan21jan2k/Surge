package com.surge.dm

import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.Scheduler
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.Updates
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.platform.Context
import com.surge.dm.util.CrashLog
import com.surge.dm.util.Storage

/** Everything that runs without a window. */
object App {
    lateinit var ctx: Context
        private set

    fun start(at: Context) {
        ctx = at
        CrashLog.install(at)
        Prefs.init(at, Storage.defaultDir)
        // Downloads that were running continue by themselves, unless Surge crashed (which might happen again
        // straight away): then they wait, paused, for the user.
        DownloadStore.init(at, resume = Prefs.autoResume.value && CrashLog.lastExit(at) != CrashLog.LastExit.CRASH)
        YouTube.init(at)
        Sites.init(at)
        Thumbs.init(at)
        DownloadEngine.init(at)
        Updates.init(at)
        Link.init(at)
        // The scheduled start and stop; and a start missed while the computer was off is made up for.
        Scheduler.onAppStart(at)
    }
}
