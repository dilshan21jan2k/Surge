package com.surge.dm.ui

import com.surge.dm.platform.Native
import com.surge.dm.platform.Win
import java.io.File
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.concurrent.thread

/** Windows's own window to choose a file or a folder. */
object Pick {
    /** Surge's window, which waits meanwhile. */
    @Volatile var window = 0L
    @Volatile private var open = false

    fun folder(from: String, title: String, then: (File) -> Unit) = ask(then) {
        if (Native.windows) Win.pickFolder(window, from, title)
        else JFileChooser(from).run { dialogTitle = title; fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; if (showOpenDialog(null) == 0) selectedFile.path else null }
    }
    fun file(title: String, kind: String, pattern: String, then: (File) -> Unit) = ask(then) {
        if (Native.windows) Win.pickFile(window, title, kind, pattern)
        else JFileChooser().run { dialogTitle = title; fileFilter = FileNameExtensionFilter(kind, pattern.substringAfterLast('.')); if (showOpenDialog(null) == 0) selectedFile.path else null }
    }

    /** On a thread of its own, so that the window behind it still paints itself. */
    private fun ask(then: (File) -> Unit, what: () -> String?) {
        if (open) return
        open = true
        thread(name = "choose", isDaemon = true) { try { what()?.let { p -> Ui.onScreen { then(File(p)) } } } finally { open = false } }
    }
}
