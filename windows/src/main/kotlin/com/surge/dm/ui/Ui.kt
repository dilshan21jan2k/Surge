package com.surge.dm.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.Kind
import com.surge.dm.util.CrashLog
import java.io.File
import javax.swing.SwingUtilities

enum class Type(val label: String) {
    ALL("All downloads"), VIDEO("Video"), MUSIC("Music"), DOCS("Documents"), APPS("Programs"), ARCHIVES("Archives"), TORRENTS("Torrents"), OTHER("Other");

    fun matches(item: DownloadItem): Boolean = when (this) {
        ALL -> true
        VIDEO -> item.category == Category.VIDEO
        MUSIC -> item.category == Category.MUSIC
        DOCS -> item.category == Category.DOCUMENT
        APPS -> item.category == Category.APP
        ARCHIVES -> item.category == Category.ARCHIVE
        TORRENTS -> item.kind == Kind.TORRENT
        OTHER -> item.category == Category.OTHER || item.category == Category.IMAGE
    }
}

enum class AddMode(val label: String) { LINK("Link"), TORRENT("Torrent"), BATCH("Multiple") }
class AddRequest(val url: String = "", val torrent: File? = null, val mode: AddMode? = null, val links: String = "")

/** What lies over the window. */
sealed interface Over {
    class Add(val request: AddRequest) : Over
    class Delete(val ids: Set<Long>) : Over
    class Again(val id: Long) : Over
    data object Privacy : Over
    data object Licenses : Over
    data object Creator : Over
    class Crash(val report: CrashLog.Report) : Over
    /** A new version is ready. */
    data object Update : Over
    /** This PC's code, for another device to scan or type. */
    class ShowCode(val preview: Boolean = false) : Over
    data object TypeCode : Over
    /** What of these downloads goes to another device. */
    class Send(val ids: List<Long>) : Over
    /** How downloads go to another device, or come from there. */
    class Transfers(val ids: List<String>) : Over
}

/** What Surge's window shows. There is one window, and it can be asked for from the taskbar, a link or a pop-up. */
object Ui {
    var open by mutableStateOf(false)
    /** The window is only a button in the taskbar at the moment. */
    var small by mutableStateOf(false)
    /** Counts up whenever the window should come to the front. */
    var front by mutableIntStateOf(0)
        private set
    /** The settings lie over the window. */
    var settings by mutableStateOf(false)
        private set
    var page by mutableStateOf(Page.LOOK)
    /** In a narrow window, settings show either the list or one page. */
    var inPage by mutableStateOf(false)
    /** There is room for both next to each other. */
    var bothSettings = true
    /** What is looked for in the settings. */
    var find by mutableStateOf("")
    var type by mutableStateOf(Type.ALL)
        private set
    var query by mutableStateOf("")
    var details by mutableStateOf<Long?>(null)
    var selected by mutableStateOf(emptySet<Long>())
    var over by mutableStateOf<Over?>(null)
    /** The question before Surge closes in the middle of a download. It comes in front of everything else. */
    var leaving by mutableStateOf(false)
    /** In a window without room for it, the side bar was opened by hand. */
    var sideOver by mutableStateOf(false)
    /** The picture that is held at the moment, and shown large. */
    var peek by mutableStateOf<Peek?>(null)

    fun show() { open = true; small = false; front++ }
    /** Only in the taskbar: Surge was started by Windows, and nobody asked to see it. */
    fun showSmall() { if (!open) { small = true; open = true } }
    fun list(t: Type) { type = t; settings = false; query = "" }
    fun openSettings() { settings = true; inPage = false; find = "" }
    fun openDevices() { openSettings(); page = Page.DEVICES; inPage = true }
    fun closeSettings() { settings = false }
    fun add(r: AddRequest = AddRequest()) { settings = false; over = Over.Add(r); show() }
    fun showDetails(id: Long) { list(Type.ALL); details = id; show() }

    /** The cross of the window, and "Shut down". Downloads stop when Surge closes, so it asks if there are any. */
    fun close() { if (shutdownNeedsAsking()) { leaving = true; show() } else shutDown(keep = true) }

    fun onScreen(what: () -> Unit) = if (SwingUtilities.isEventDispatchThread()) what() else SwingUtilities.invokeLater(what)
    internal fun resetForTests() {
        peek = null; open = false; small = false; settings = false; page = Page.LOOK; inPage = false; find = ""; type = Type.ALL; query = ""; details = null; selected = emptySet(); over = null; leaving = false; sideOver = false
    }
}
