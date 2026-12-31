package com.surge.dm

import com.surge.dm.data.DownloadItem
import com.surge.dm.data.Kind
import com.surge.dm.data.Status
import com.surge.dm.util.CrashLog
import com.surge.dm.util.Reports
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URLDecoder

/** What Surge fills into the form on GitHub: enough to find the fault, and nothing about the user. */
@RunWith(FreshSurge::class)
class ReportsTest {
    private fun read(url: String) = url.substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
    private fun item(url: String, error: String, name: String = "My private film.mp4", kind: Kind = Kind.STREAM) = DownloadItem(id = 1, kind = kind, url = url, fileName = name, dir = "C:\\Users\\Anna Berg\\Downloads", threads = 8, createdAt = 0, status = Status.FAILED, error = error)

    @Test fun nothingPersonal() {
        for ((from, want) in listOf(
            "Can't write to C:\\Users\\Anna Berg\\Downloads\\Surge\\Tax 2026.pdf (Access is denied)" to "Can't write to (file).pdf (Access is denied)",
            "C:\\Users\\Anna\\AppData\\Local\\Programs\\Surge\\native\\torrent4j.dll" to "Surge\\native\\torrent4j.dll",
            "D:/Films/x" to "(folder)", "\\\\NAS\\anna\\film.mkv is gone" to "(file)", "open /home/anna/secret/list.txt" to "open (file).txt",
            "See https://www.example.com/a/b?token=123 now" to "See (link to example.com) now", "http://192.168.1.7:8080/film.mkv" to "(link)",
            "magnet:?xt=urn:btih:abc&dn=Film gone" to "(magnet link) gone", "from anna.berg@example.com" to "from (address)", "Connection to 10.0.0.5 refused" to "Connection to (address) refused",
            "at com.surge.dm.ui.FrameKt.Side(Frame.kt:243)" to "at com.surge.dm.ui.FrameKt.Side(Frame.kt:243)", "Surge 1.0.6 for Windows\nWindows 11 10.0, Java 21.0.5" to "Surge 1.0.6 for Windows\nWindows 11 10.0, Java 21.0.5",
        )) { val got = Reports.clean(from); if (from.startsWith("\\\\")) assertTrue(got, "anna" !in got && "film" !in got) else assertEquals(want, got) }
    }

    @Test fun failedDownload() {
        val f = read(Reports.failed(item("https://www.facebook.com/share/r/1AAzY/", "Couldn't save My private film.mp4: HTTP 400 for https://www.facebook.com/share/r/1AAzY/")))
        assertEquals("problem.yml", f["template"]); assertTrue(f["title"]!!.startsWith("facebook.com: ")); assertTrue(f["details"]!!, "yt-dlp" in f["details"]!!)
        val all = f.values.joinToString("\n")
        for (secret in listOf("1AAzY", "private", "Anna", "Berg")) assertFalse(all, secret in all)
        val t = read(Reports.failed(item("magnet:?xt=urn:btih:abc", "No space for Some.Film.2026", "Some.Film.2026", Kind.TORRENT))).values.joinToString("\n")
        assertFalse(t, "Film" in t || "btih" in t); assertTrue("Torrent" in t)
        assertFalse("192.168" in Reports.failed(item("http://192.168.1.7/x", "Refused", kind = Kind.HTTP)))
    }

    /** GitHub doesn't take long addresses, and Java's own report is full of the user's folders. */
    @Test fun crashes() {
        val long = "Surge 1.0.6 for Windows\n\njava.lang.IllegalStateException: x\n" + (1..900).joinToString("\n") { "\tat com.surge.dm.engine.Something\$inner.invoke(Something.kt:$it)" }
        val url = Reports.crash(CrashLog.Report(1, "Surge crashed", long))
        assertTrue("${url.length}", url.length in 3000..7000); assertTrue("Something.kt:1)" in read(url)["details"]!!)
        val native = """Surge 1.0.6 for Windows

#
# A fatal error has been detected by the Java Runtime Environment:
#
#  EXCEPTION_ACCESS_VIOLATION (0xc0000005) at pc=0x00007ffb, pid=1, tid=2
#
# Problematic frame:
# C  [torrent4j.dll+0x1234]
#
# If you would like to submit a bug report, please visit:
#   https://bugreport.java.com/bugreport/crash.jsp

---------------  S U M M A R Y ------------

Command Line: -Dsurge.data=C:\Users\Anna\x

Stack: [0x1,0x2]
Native frames: (J=compiled)
C  [torrent4j.dll+0x1234]
C  [KERNEL32.DLL+0x17614]

siginfo: EXCEPTION_ACCESS_VIOLATION
Environment Variables:
USERNAME=Anna
PATH=C:\Users\Anna\bin
"""
        val s = Reports.short(native)
        assertTrue(s, "EXCEPTION_ACCESS_VIOLATION (0xc0000005)" in s && s.split("torrent4j.dll+0x1234").size == 3 && "KERNEL32" in s && "Surge 1.0.6" in s)
        assertFalse(s, "Anna" in s || "PATH" in s || "bugreport" in s)
    }
}
