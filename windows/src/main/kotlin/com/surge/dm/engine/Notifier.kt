package com.surge.dm.engine

import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.engine.link.Link
import com.surge.dm.platform.Context
import com.surge.dm.platform.Win
import com.surge.dm.util.formatBytes
import com.surge.dm.util.formatWhen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/** A small window in the corner of the screen. Newer ones of the same [head] take the place of older ones. */
class Notice(
    val head: String, val title: String, val text: String, val item: DownloadItem? = null, val link: CopiedLink? = null,
    val actions: List<Pair<String, NoticeAction>> = emptyList(), val click: NoticeAction = NoticeAction.OPEN_SURGE, val ms: Long = 14_000,
) { val id = ids.incrementAndGet(); private companion object { val ids = AtomicLong() } }

enum class NoticeAction { OPEN_SURGE, SHOW, OPEN_FILE, SHOW_IN_FOLDER, DOWNLOAD_COPIED, COPIED_OPTIONS, RETRY }

/** A link that was copied anywhere, and what is behind it. */
class CopiedLink(val url: String, val name: String, val kind: com.surge.dm.data.Category, val many: Boolean = false)

object Notifier {
    private val _notices = MutableStateFlow<List<Notice>>(emptyList())
    val notices: StateFlow<List<Notice>> = _notices
    /** Short words at the bottom of Surge's own window. */
    private val _message = MutableStateFlow<Pair<Long, String>?>(null)
    val message: StateFlow<Pair<Long, String>?> = _message

    fun say(text: String) { _message.value = System.nanoTime() to text }
    fun said(id: Long) { _message.update { if (it?.first == id) null else it } }

    fun show(n: Notice) {
        // Nobody wants a window over a film or a game.
        if (Win.fullScreen()) return
        _notices.update { old -> old.filter { it.head != n.head }.takeLast(2) + n }
    }
    fun close(id: Long) = _notices.update { l -> l.filter { it.id != id } }
    fun closeCopied() = _notices.update { l -> l.filter { it.link == null } }

    @Suppress("UNUSED_PARAMETER")
    fun completed(ctx: Context, item: DownloadItem) {
        if (!Prefs.notifyComplete.value) return
        show(Notice("Download finished", item.fileName, "${formatBytes(item.totalBytes)} · ${item.host}", item,
            actions = listOf("Open" to NoticeAction.OPEN_FILE, "Show in folder" to NoticeAction.SHOW_IN_FOLDER), click = NoticeAction.OPEN_FILE))
    }

    @Suppress("UNUSED_PARAMETER")
    fun failed(ctx: Context, item: DownloadItem, reason: String) =
        show(Notice("Download failed", item.fileName.ifBlank { item.host }, reason, item, actions = listOf("Retry" to NoticeAction.RETRY, "Details" to NoticeAction.SHOW), click = NoticeAction.SHOW, ms = 20_000))

    /** Something from a linked device, while Surge's window isn't to be seen. */
    @Suppress("UNUSED_PARAMETER")
    fun link(ctx: Context, n: Link.Notice) {
        val item = n.itemId?.let(DownloadStore::get)
        show(Notice("Connected devices", n.title, n.text, item, click = if (item != null) NoticeAction.SHOW else NoticeAction.OPEN_SURGE, ms = if (n.good) 14_000 else 20_000))
    }

    /** What to say when Surge has shut down by itself, the next time it opens. */
    fun stoppedBySchedule(ctx: Context) {
        val next = Scheduler.nextStart()
        note(ctx, "Downloads stopped as scheduled." + if (next != null) " They continue ${formatWhen(ctx, next)}." else "")
    }

    private fun note(ctx: Context, text: String) = ctx.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().putString("last", text).apply()
    fun lastNote(ctx: Context): String? = ctx.getSharedPreferences("notes", Context.MODE_PRIVATE).let { p -> p.getString("last", null)?.also { p.edit().remove("last").apply() } }
}
