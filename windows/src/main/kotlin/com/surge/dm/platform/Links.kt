package com.surge.dm.platform

import com.surge.dm.data.Prefs
import kotlin.concurrent.thread

/** What Windows knows about Surge: that it opens magnet links and .torrent files, and whether it starts with Windows. Only for this user. */
object Links {
    private const val CLASSES = "HKCU\\Software\\Classes"
    private const val ABOUT = "Software\\Surge\\Capabilities"
    private const val RUN = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val MAGNET = "Surge.Magnet"
    private const val TORRENT = "Surge.Torrent"

    /** Where Surge was installed. Nothing is written while it only runs for a test. */
    private val exe: String? get() = System.getProperty("surge.exe")

    /** Puts everything the way the settings say. Repeating it does no harm. */
    fun apply() { thread(name = "links", isDaemon = true) { runCatching { exe?.let(::write) } } }

    @Synchronized private fun write(exe: String) {
        val open = "\"$exe\" \"%1\""
        kind(MAGNET, "Magnet link", exe, open, Prefs.magnetLinks.value, link = true)
        kind(TORRENT, "Torrent file", exe, open, Prefs.torrentFiles.value, link = false)

        // The names Windows shows where it asks which program to use.
        Win.setRegText("HKCU\\$ABOUT", "ApplicationName", "Surge")
        Win.setRegText("HKCU\\$ABOUT", "ApplicationDescription", "Fast downloads and torrents")
        Win.setRegText("HKCU\\$ABOUT", "ApplicationIcon", "$exe,0")
        Win.setRegText("HKCU\\Software\\RegisteredApplications", "Surge", ABOUT)

        val magnetOwner = Win.regText("$CLASSES\\magnet\\shell\\open\\command", "")
        if (Prefs.magnetLinks.value) {
            Win.setRegText("HKCU\\$ABOUT\\URLAssociations", "magnet", MAGNET)
            // Another program that opens them already stays: Windows then asks which one to use.
            if (magnetOwner.isNullOrBlank() || ours(magnetOwner, exe)) {
                Win.setRegText("$CLASSES\\magnet", "", "URL:Magnet link")
                Win.setRegEmpty("$CLASSES\\magnet", "URL Protocol")
                Win.setRegText("$CLASSES\\magnet\\shell\\open\\command", "", open)
            }
        } else {
            Win.deleteReg("HKCU\\$ABOUT\\URLAssociations", "magnet")
            if (magnetOwner != null && ours(magnetOwner, exe)) Win.deleteRegTree("$CLASSES\\magnet")
        }
        val torrentOwner = Win.regText("$CLASSES\\.torrent", "")
        if (Prefs.torrentFiles.value) {
            Win.setRegText("HKCU\\$ABOUT\\FileAssociations", ".torrent", TORRENT)
            Win.setRegEmpty("$CLASSES\\.torrent\\OpenWithProgids", TORRENT)
            if (torrentOwner.isNullOrBlank()) Win.setRegText("$CLASSES\\.torrent", "", TORRENT)
        } else {
            Win.deleteReg("HKCU\\$ABOUT\\FileAssociations", ".torrent")
            Win.deleteReg("$CLASSES\\.torrent\\OpenWithProgids", TORRENT)
            if (torrentOwner == TORRENT) Win.deleteReg("$CLASSES\\.torrent", "")
        }
        if (Prefs.startWithWindows.value) Win.setRegText(RUN, "Surge", "\"$exe\" --quiet") else Win.deleteReg(RUN, "Surge")
        Win.linksChanged()
    }

    /** Also a Surge that was installed in another folder before. */
    private fun ours(command: String, exe: String) = command.contains(exe, ignoreCase = true) || command.contains("\\Surge.exe\"", ignoreCase = true)

    private fun kind(id: String, name: String, exe: String, open: String, on: Boolean, link: Boolean) {
        if (!on) { Win.deleteRegTree("$CLASSES\\$id"); return }
        Win.setRegText("$CLASSES\\$id", "", name)
        if (link) Win.setRegEmpty("$CLASSES\\$id", "URL Protocol")
        Win.setRegText("$CLASSES\\$id\\DefaultIcon", "", "$exe,0")
        Win.setRegText("$CLASSES\\$id\\shell\\open\\command", "", open)
    }
}
