package com.surge.dm

import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Status
import com.surge.dm.util.CrashLog
import com.surge.dm.util.Reports
import com.surge.dm.util.Tombstone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.URLDecoder

/** What Surge fills into the form on GitHub: enough to find the fault, and nothing about the user. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReportsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun read(url: String) = url.substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    private fun item(url: String, error: String, name: String = "My private film.mp4", kind: Kind = Kind.STREAM) =
        DownloadItem(id = 1, kind = kind, url = url, fileName = name, dir = "/storage/emulated/0/Download/Anna", threads = 8, createdAt = 0, status = Status.FAILED, error = error)

    @Test fun nothingPersonal() {
        for ((from, want) in listOf(
            "/storage/emulated/0/Download/Surge/Tax 2026.pdf: open failed: EACCES (Permission denied)" to "(file).pdf: open failed: EACCES (Permission denied)",
            "Can't write to /sdcard/My things/new" to "Can't write to (folder)", "/data/user/0/com.surge.dm/files/downloads.json" to "(file).json",
            "#00 pc 000000000012  /data/app/~~Xy_z==/com.surge.dm-Q1==/lib/arm64/libtorrent4j.so (func+12)" to "#00 pc 000000000012  libtorrent4j.so (func+12)",
            "#01 pc 00000000000a  /apex/com.android.runtime/lib64/bionic/libc.so (abort+1)" to "#01 pc 00000000000a  /apex/com.android.runtime/lib64/bionic/libc.so (abort+1)",
            "content://com.android.providers.downloads.documents/document/primary%3AMy%20film.mp4 is gone" to "(file) is gone",
            "See https://www.example.com/a/b?token=123 now" to "See (link to example.com) now", "http://192.168.1.7:8080/film.mkv" to "(link)", "udp://tracker.example.org:80/announce" to "(link to tracker.example.org)",
            "magnet:?xt=urn:btih:abc&dn=Film gone" to "(magnet link) gone", "from anna.berg@example.com" to "from (address)", "Connection to 10.0.0.5 refused" to "Connection to (address) refused",
            "connect to 2001:db8:0:1::17 failed" to "connect to (address) failed",
            "at com.surge.dm.ui.SurgeAppKt.SurgeApp(SurgeApp.kt:43)" to "at com.surge.dm.ui.SurgeAppKt.SurgeApp(SurgeApp.kt:43)",
            "Surge 1.0.29\nAndroid 17 (API 37)\nDevice: Google Pixel 7 Pro\nTime: 2026-12-31 19:54:21" to "Surge 1.0.29\nAndroid 17 (API 37)\nDevice: Google Pixel 7 Pro\nTime: 2026-12-31 19:54:21",
        )) assertEquals(want, Reports.clean(from))
        assertEquals("Couldn't join (file) and (file)", Reports.clean("Couldn't join Holiday 1.mp4 and Holiday 1", listOf("Holiday 1.mp4", "a.b")))
    }

    /** Folders and files with brackets and other signs in their names. */
    @Test fun oddNames() {
        val dir = "/storage/emulated/0/Anna's films (old: 2020)"
        assertEquals("open (file).mkv failed", Reports.clean("open $dir/Beach day.mkv failed".replace(" failed", ": x"), emptyList(), listOf(dir)).replace(": x", " failed"))
        assertEquals("(file): No space", Reports.clean("$dir/Beach (day).mkv: No space", listOf("Beach (day).mkv"), listOf(dir)))
        assertEquals("(folder): No space", Reports.clean("$dir: No space", emptyList(), listOf(dir)))
    }

    @Test fun failedDownload() {
        val url = Reports.failed(app, item("https://www.facebook.com/share/r/1AAzY/", "Couldn't save My private film.mp4: HTTP 400 for https://www.facebook.com/share/r/1AAzY/"))
        assertTrue(url, url.startsWith("https://github.com/dilshan21jan2k/Surge/issues/new?template=problem.yml&title="))
        val f = read(url)
        assertTrue(f["title"]!!.startsWith("facebook.com: ")); assertTrue(f["details"]!!, "yt-dlp 20" in f["details"]!!)
        assertTrue(f["system"]!!, Regex("Surge \\d+\\.\\d+\\.\\d+ on Android 15 \\(.+\\)").matches(f["system"]!!))
        val all = f.values.joinToString("\n")
        for (secret in listOf("1AAzY", "private", "Anna")) assertFalse(all, secret in all)
        val t = read(Reports.failed(app, item("magnet:?xt=urn:btih:abc", "No space for Some.Film.2026", "Some.Film.2026", Kind.TORRENT))).values.joinToString("\n")
        assertFalse(t, "Film" in t || "btih" in t); assertTrue("Torrent" in t)
        assertFalse("192.168" in Reports.failed(app, item("http://192.168.1.7/x", "Refused", kind = Kind.HTTP)))
        assertEquals("problem.yml", read(Reports.problem(app))["template"]); assertEquals("idea.yml", read(Reports.idea(app))["template"])
    }

    /** GitHub doesn't take long addresses: what says the most stays, also of the causes further down. */
    @Test fun crashes() {
        fun frames(n: Int) = (1..n).joinToString("\n") { "\tat com.surge.dm.engine.Something\$inner.invoke(Something.kt:$it)" }
        DownloadStore.add(item("https://example.com/1", "x").copy(id = 77))
        try {
            val text = "Surge 1.0.29\nThread: main\n\njava.lang.IllegalStateException: My private film.mp4\n${frames(300)}\nCaused by: java.io.IOException: /storage/emulated/0/Download/Anna/My private film.mp4: no space\n${frames(300)}\n"
            val url = Reports.crash(app, CrashLog.Report(1, "Surge crashed", text)); val d = read(url)["details"]!!
            assertTrue("${url.length}", url.length in 2000..7000)
            assertTrue(d, "IllegalStateException: (file)" in d && "Caused by: java.io.IOException: (file): no space" in d && d.split("Something.kt:1)").size == 3 && "…" in d)
            assertFalse(d, "private" in d || "Anna" in d); assertEquals("Surge crashed", read(url)["title"])
            // A short one stays whole.
            val short = "Surge 1.0.29\n\njava.lang.IllegalStateException: x\n${frames(12)}"
            assertEquals(short, read(Reports.crash(app, CrashLog.Report(1, "Surge crashed", short)))["details"])
            // Without a single line that could go.
            assertTrue(Reports.crash(app, CrashLog.Report(1, "Surge crashed", "x y".repeat(9000))).length <= 7000)
        } finally { DownloadStore.remove(77) }
    }

    /** A real report of Android 14 about a crash in native code. */
    @Test fun nativeCrash() {
        val text = Tombstone.describe(javaClass.getResource("/crash/android14.pb")!!.readBytes())!!
        val url = Reports.crash(app, CrashLog.Report(1, "Surge crashed in native code", text)); val d = read(url)["details"]!!
        assertTrue(url.length <= 7000); assertTrue(d, "Signal:" in d && "#00 pc" in d); assertFalse(d, "/data/" in d)
    }
}
