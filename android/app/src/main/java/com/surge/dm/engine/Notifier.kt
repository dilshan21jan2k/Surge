package com.surge.dm.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.surge.dm.MainActivity
import com.surge.dm.R
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.Status
import com.surge.dm.data.Prefs
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.Phase
import com.surge.dm.engine.link.Transfer
import com.surge.dm.util.Storage
import com.surge.dm.util.formatEta
import com.surge.dm.util.formatSpeed
import com.surge.dm.util.formatWhen

object Notifier {
    const val CH_ACTIVE = "active"
    const val CH_DONE = "done"
    const val PROGRESS_ID = 1
    private const val NOTICE_ID = 2
    private const val UPDATED_ID = 3
    private const val LINK_ID = 4

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_ACTIVE, "Active downloads", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun openApp(ctx: Context, id: Long? = null) = PendingIntent.getActivity(
        ctx, (id ?: 0L).toInt(),
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { id?.let { putExtra(MainActivity.EXTRA_OPEN_ID, it) } },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun progress(ctx: Context, items: List<DownloadItem>): android.app.Notification {
        val active = items.filter { it.status.isActive }
        val seeding = TorrentEngine.seeding.value
        if (active.isEmpty()) Link.transfers.value.firstOrNull { !it.phase.over }?.let { return transfer(ctx, it) }
        if (active.isEmpty() && seeding.isNotEmpty()) return seeding(ctx, seeding.size)
        val speed = active.sumOf { it.speed }
        val known = active.filter { it.totalBytes > 0 }
        val total = known.sumOf { it.totalBytes }
        val done = known.sumOf { it.downloadedBytes }
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        val title = when (active.size) {
            0 -> "Finishing up"
            1 -> active[0].fileName.ifBlank { "Connecting…" }
            else -> "${active.size} downloads"
        }
        val running = active.filter { it.status != Status.QUEUED }
        val nextTry = active.filter { it.retrying }.minOfOrNull { it.retryAt }
        val text = buildString {
            if (total > 0) append("$pct% · ")
            when {
                running.isNotEmpty() -> {
                    append(formatSpeed(speed))
                    formatEta(total - done, speed)?.let { append(" · ").append(it) }
                }
                DownloadEngine.waitingForNetwork -> append("Waiting for network")
                nextTry != null && nextTry > System.currentTimeMillis() ->
                    append("Trying again at ").append(java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(nextTry)))
                else -> append("Queued")
            }
        }
        val pauseAll = PendingIntent.getService(
            ctx, 1, Intent(ctx, DownloadService::class.java).setAction(DownloadService.ACTION_PAUSE_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(ctx, CH_ACTIVE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, pct, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp(ctx, active.singleOrNull()?.id))
            .addAction(0, "Pause all", pauseAll)
            .build()
    }

    private fun seeding(ctx: Context, count: Int): android.app.Notification {
        val stop = PendingIntent.getService(
            ctx, 2, Intent(ctx, DownloadService::class.java).setAction(DownloadService.ACTION_STOP_SEEDING),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(ctx, CH_ACTIVE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(if (count == 1) "Seeding 1 torrent" else "Seeding $count torrents")
            .setContentText("Sharing with others · ↑ ${formatSpeed(TorrentEngine.seedUpload.value)}")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp(ctx, null))
            .addAction(0, "Stop seeding", stop)
            .build()
    }

    fun completed(ctx: Context, item: DownloadItem) {
        if (!Prefs.notifyComplete.value) return
        val file = item.file
        val tap = if (file.isFile) {
            val uri = Storage.uriFor(ctx, file)
            PendingIntent.getActivity(
                ctx, item.id.toInt(),
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, Storage.mimeOf(file.name, item.mimeType))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE,
            )
        } else openApp(ctx, item.id)
        val n = NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(item.fileName)
            .setContentText("Download complete · tap to open")
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(item.id.toInt(), n) }
    }

    /** The scheduled stop came: downloads stopped and Surge shut down. */
    fun stoppedBySchedule(ctx: Context) {
        val next = Scheduler.nextStart()
        val text = if (next != null) "Downloads stopped as scheduled. They continue ${formatWhen(ctx, next)}."
        else "Downloads stopped as scheduled. Open Surge to continue them."
        notice(ctx, "Surge shut down", text)
    }

    /** "Shut down when finished": the last download is done. */
    fun allDone(ctx: Context) = notice(ctx, "All downloads finished", "Surge shut down, as set in Scheduling.")

    /** Surge has a new version, and is closed because of that. */
    fun updated(ctx: Context, version: String) = notice(ctx, "Surge is up to date", "Version $version is installed. Tap to open it.", UPDATED_ID)
    fun clearUpdated(ctx: Context) { runCatching { NotificationManagerCompat.from(ctx).cancel(UPDATED_ID) } }

    private fun notice(ctx: Context, title: String, text: String, id: Int = NOTICE_ID) {
        val n = NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(ctx, null))
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(id, n) }
    }

    /** Something from a linked device, while Surge isn't on the screen. */
    fun link(ctx: Context, n: Link.Notice) {
        val b = NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(n.title)
            .setContentText(n.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(n.text))
            .setContentIntent(openApp(ctx, n.itemId))
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(LINK_ID, b) }
    }

    /** A download is on its way to or from a linked device. */
    private fun transfer(ctx: Context, t: Transfer): android.app.Notification {
        val stop = PendingIntent.getService(
            ctx, 3, Intent(ctx, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL_TRANSFERS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val name = Link.nameOf(t.device)
        val moving = t.phase == Phase.MOVING || t.phase == Phase.CHECKING
        return NotificationCompat.Builder(ctx, CH_ACTIVE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(if (t.sending) "Sending to $name" else "Receiving from $name")
            .setContentText((if (t.phase == Phase.MOVING && t.speed > 0) "${formatSpeed(t.speed)} · " else "") + t.title)
            .setProgress(100, (t.progress * 100).toInt(), !moving || t.total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp(ctx, null))
            .addAction(0, "Cancel", stop)
            .build()
    }

    fun failed(ctx: Context, item: DownloadItem, reason: String) {
        val n = NotificationCompat.Builder(ctx, CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(item.fileName.ifBlank { "Download failed" })
            .setContentText("Failed: $reason")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Failed: $reason"))
            .setContentIntent(openApp(ctx, item.id))
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(item.id.toInt(), n) }
    }
}
