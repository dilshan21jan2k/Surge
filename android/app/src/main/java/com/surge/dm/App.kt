package com.surge.dm

import com.surge.dm.engine.Updates
import android.app.Application
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.Scheduler
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.util.CrashLog
import com.surge.dm.util.Storage

open class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Prefs.init(this, Storage.defaultDir)
        // Downloads that were running continue by themselves, unless the app crashed (which might happen again
        // straight away) or the user force-stopped it: then they wait, paused, for the user.
        val exit = CrashLog.lastExit(this)
        DownloadStore.init(this, resume = Prefs.autoResume.value && exit != CrashLog.LastExit.CRASH && exit != CrashLog.LastExit.USER_STOPPED)
        // Channels first: the engine may start the foreground service, whose notification needs them.
        Notifier.createChannels(this)
        YouTube.init(this)
        Sites.init(this)
        Thumbs.init(this)
        Updates.init(this)
        DownloadEngine.init(this)
        Updates.goOn()
        Link.init(this)
        // Alarms for the scheduled start and stop; and a start missed while the phone was off is made up for.
        Scheduler.onAppStart(this)
        Updates.watch()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The phone needs memory: what only waits can go.
        if (level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL) YtDlp.dismiss()
    }
}
