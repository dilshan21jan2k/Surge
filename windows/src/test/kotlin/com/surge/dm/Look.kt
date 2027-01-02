package com.surge.dm

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import com.surge.dm.data.*
import com.surge.dm.engine.Updates
import com.surge.dm.engine.*
import com.surge.dm.engine.grab.*
import com.surge.dm.engine.link.*
import com.surge.dm.platform.Context
import com.surge.dm.ui.*
import com.surge.dm.ui.theme.SurgeTheme
import com.surge.dm.ui.theme.SystemLook
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.ui.components.scheme
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** Pictures of the screens with made-up downloads, to look at. Not a test: run with the names of the pictures. */
object Look {
    private const val MB = 1048576L
    private const val GB = 1073741824L
    private fun wave(peak: Float, n: Int = 90) = List(n) { i -> (peak * (0.72f + 0.2f * kotlin.math.sin(i / 5f) + 0.08f * kotlin.math.sin(i * 1.7f))).coerceAtLeast(0f) }

    fun fill(dir: String) {
        val now = System.currentTimeMillis()
        fun item(id: Long, name: String, url: String, total: Long, done: Long, st: Status, speed: Long = 0, kind: Kind = Kind.HTTP, change: (DownloadItem) -> DownloadItem = { it }) = DownloadStore.add(change(DownloadItem(
            id = id, kind = kind, url = url, fileName = name, dir = dir, threads = 8, createdAt = now - 3_600_000 * id, status = st, totalBytes = total, downloadedBytes = done, speed = speed, resumable = true,
            startedAt = now - 600_000, completedAt = if (st == Status.COMPLETED) now - 86_400_000 * (id - 7) else 0, activeMs = 140_000, queueKey = id,
        )))
        item(1, "ubuntu-24.04.3-desktop-amd64.iso", "https://releases.ubuntu.com/24.04.3/ubuntu-24.04.3-desktop-amd64.iso", (5.9 * GB).toLong(), (3.6 * GB).toLong(), Status.DOWNLOADING, (18.4 * MB).toLong()) { it.copy(activeMs = 215_000, segments = List(8) { k -> val s = (5.9 * GB / 8).toLong(); Segment(k * s, (k + 1) * s - 1, (s * (0.35 + 0.08 * k)).toLong()) }) }
        LiveStore.update(1) { Live(wave(18.4f * MB), List(8) { k -> val s = (5.9 * GB / 8).toLong(); ConnLive(k * s, (k + 1) * s - 1, if (k == 2) s else (s * (0.35 + 0.08 * k)).toLong(), if (k == 2) 0 else (2.4 * MB).toLong(), k != 2) }, 7, (21.2 * MB).toLong()) }
        item(2, "Fedora-Workstation-Live-43-1.6.x86_64", "magnet:?xt=urn:btih:c9e15763f722f23e98a29decdfae341b98d53056&dn=Fedora", (2.7 * GB).toLong(), (0.9 * GB).toLong(), Status.DOWNLOADING, (6.1 * MB).toLong(), Kind.TORRENT) { it.copy(infoHash = "c9e15763f722f23e98a29decdfae341b98d53056", uploadedBytes = 41 * MB) }
        LiveStore.update(2) { Live(wave(6.1f * MB), torrent = TorrentLive("Downloading", 34, 18, 34, 210_000, 2764, 1048576, BooleanArray(2764) { i -> i % 3 == 0 || i < 300 }, (900..960).toSet(), listOf("Fedora/Fedora-Workstation-Live-43-1.6.x86_64.iso" to (2.7 * GB).toLong(), "Fedora/CHECKSUM" to 2048L), longArrayOf((0.9 * GB).toLong(), 2048L), List(5) { k -> PeerLive("185.21.${40 + k}.${17 * k + 3}", listOf("qBittorrent 5.1.2", "Transmission 4.0.6", "", "libtorrent 2.0.11", "Deluge 2.2")[k], (1.6 * MB / (k + 1)).toLong(), 30_000L * k, 1f - k * 0.17f) }, 17.94f)) }
        item(3, "", "https://www.youtube.com/watch?v=aqz-KE-bpKQ", 0, 0, Status.CONNECTING, kind = Kind.STREAM) { it.copy(fileName = "Big Buck Bunny.mp4", stream = StreamPick(false, "137", "140", "1080p", 0, 634.0, page = true, height = 1080)) }
        item(4, "blender-5.0.1-windows-x64.msi", "https://download.blender.org/release/Blender5.0/blender-5.0.1-windows-x64.msi", 356 * MB, 121 * MB, Status.PAUSED)
        item(5, "Holiday photos 2026.zip", "https://files.example.com/share/holiday.zip", 812 * MB, 640 * MB, Status.QUEUED) { it.copy(error = "The connection was lost", retryAt = now + 42_000, autoRetries = 2) }
        item(6, "report-draft-7.pdf", "https://intranet.example.com/report-draft-7.pdf", 12 * MB, 0, Status.FAILED) { it.copy(error = "The server says this file doesn't exist any more (404)") }
        item(7, "Sintel - Snow Fight.m4a", "https://open.spotify.com/track/x", (9.4 * MB).toLong(), (9.4 * MB).toLong(), Status.COMPLETED)
        item(8, "Python-3.14.2-documentation.pdf", "https://docs.python.org/3/archives/python-3.14-docs-pdf-a4.zip", 14 * MB, 14 * MB, Status.COMPLETED)
        item(9, "7z2501-x64.exe", "https://www.7-zip.org/a/7z2501-x64.exe", (1.6 * MB).toLong(), (1.6 * MB).toLong(), Status.COMPLETED)
        item(10, "Sprite_Fright-1080p.mp4", "https://studio.blender.org/films/sprite-fright.mp4", 512 * MB, 512 * MB, Status.COMPLETED)
    }

    /** Where the mouse is, and whether it is held there, clicks once, or turns its wheel, and what it does after that. */
    private class Mouse(val x: Float, val y: Float, val hold: Boolean = false, val click: Boolean = false, val wheel: Float = 0f, val next: Mouse? = null)

    private fun shot(name: String, out: File, w: Int, h: Int, frames: Int = 90, mouse: Mouse? = null, content: @androidx.compose.runtime.Composable () -> Unit) {
        val x = System.getProperty("surge.scale")?.toFloatOrNull() ?: 1f // 2 for pictures to show
        val scene = ImageComposeScene((w * x).toInt(), (h * x).toInt(), Density(x), content = content)
        var t = 0L
        repeat(frames) { scene.render(t).close(); t += 16_666_667; if (it % 10 == 0) Thread.sleep(12) }
        generateSequence(mouse) { it.next }.forEach { m ->
            val at = androidx.compose.ui.geometry.Offset(m.x * x, m.y * x)
            fun send(k: androidx.compose.ui.input.pointer.PointerEventType, down: Boolean) = scene.sendPointerEvent(k, at, buttons = androidx.compose.ui.input.pointer.PointerButtons(isPrimaryPressed = down), button = if (down) androidx.compose.ui.input.pointer.PointerButton.Primary else null, timeMillis = t / 1_000_000)
            send(androidx.compose.ui.input.pointer.PointerEventType.Move, false); repeat(20) { scene.render(t).close(); t += 16_666_667 }
            if (m.hold) { send(androidx.compose.ui.input.pointer.PointerEventType.Press, true); repeat(90) { scene.render(t).close(); t += 16_666_667; Thread.sleep(10) } }
            if (m.click) { send(androidx.compose.ui.input.pointer.PointerEventType.Press, true); scene.render(t).close(); t += 16_666_667; send(androidx.compose.ui.input.pointer.PointerEventType.Release, false) }
            if (m.wheel != 0f) scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Scroll, at, scrollDelta = androidx.compose.ui.geometry.Offset(0f, m.wheel), timeMillis = t / 1_000_000)
            if (m.click || m.wheel != 0f) {
                // The mouse goes away again, so that nothing stays lit.
                repeat(40) { scene.render(t).close(); t += 16_666_667; Thread.sleep(5) }
                scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Move, androidx.compose.ui.geometry.Offset(2f, 2f), timeMillis = t / 1_000_000)
                repeat(200) { scene.render(t).close(); t += 16_666_667 }
            }
        }
        val img = scene.render(t)
        File(out, "$name.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
        println("ok $name")
    }

    /** Three photos are ticked, then down to all of them. */
    private val PHOTOS = Mouse(432f, 438f, click = true, next = Mouse(762f, 438f, click = true, next = Mouse(927f, 438f, click = true, next = Mouse(680f, 420f, wheel = 6.1f))))

    @JvmStatic fun main(a: Array<String>) {
        val out = File(a[0]).apply { mkdirs() }
        val want = a.drop(1)
        val base = File(out, "home").apply { deleteRecursively() }
        val ctx = Context(File(base, "data"), File(base, "cache"))
        Prefs.init(ctx, File(base, "Downloads/Surge").apply { mkdirs() }.path)
        DownloadStore.init(ctx)
        App::class.java.getDeclaredField("ctx").apply { isAccessible = true }.set(null, ctx)
        com.surge.dm.engine.youtube.YouTube.init(ctx); com.surge.dm.engine.youtube.Sites.init(ctx); Thumbs.init(ctx); Updates.init(ctx)
        fill(Prefs.downloadDir.value)
        SystemLook.setForTests(false, 0xCA5010, 0x2E7D5B)
        fun window(name: String, w: Int = 1240, h: Int = 792, frames: Int = 90, mouse: Mouse? = null, before: () -> Unit = {}) {
            if (want.isNotEmpty() && want.none { name.startsWith(it) }) return
            Ui.resetForTests(); Prefs.theme.set(1); Prefs.colors.set("blue"); Prefs.sideOpen.set(true); Notifier.closeCopied()
            before()
            runCatching { shot(name, out, w, h, frames, mouse) { SurgeTheme { Surge(Frame()) } } }.onFailure { println("FAILED $name"); it.printStackTrace() }
        }
        window("a1-list"); window("a2-details") { Ui.details = 1 }; window("a3-torrent") { Ui.details = 2 }; window("a4-done", 1240, 1100) { Ui.details = 10 }
        window("a5-narrow", 760, 560); window("a5-small", 640, 480); window("a5-full", 1920, 1032); window("a5-fulldetails", 1920, 1032) { Ui.details = 1 }; window("a5-half", 960, 1032) { Ui.details = 1 }; window("a5-rail", 1240, 792) { Prefs.sideOpen.set(false) }; window("a5-over", 940, 700) { Ui.sideOver = true }
        window("a6-selected") { Ui.selected = setOf(4L, 5L) }; window("a7-dark") { Prefs.theme.set(2); Ui.details = 1 }; window("a8-accent") { Prefs.colors.set("windows"); Ui.details = 1 }
        com.surge.dm.ui.theme.Colors.entries.filter { it.grey }.forEach { c -> window("g-${c.id}") { Prefs.colors.set(c.id); Ui.details = 1 }; window("gd-${c.id}") { Prefs.colors.set(c.id); Prefs.theme.set(2); Ui.details = 1 } }
        window("gb-black") { Prefs.theme.set(2); Prefs.pureBlack.set(true); Ui.details = 1 }; Prefs.pureBlack.set(false)
        window("a9-empty") { Ui.list(Type.ARCHIVES); Ui.query = "zzz" }
        com.surge.dm.ui.Page.entries.forEach { p -> window("b-${p.name.lowercase()}") { Ui.openSettings(); Ui.page = p } }
        window("bf-about", 1920, 1032) { Prefs.colors.set("slate"); Ui.openSettings(); Ui.page = com.surge.dm.ui.Page.ABOUT }; window("bf-look", 1920, 1032) { Prefs.colors.set("slate"); Ui.openSettings() }
        window("bn-about", 760, 560) { Ui.openSettings(); Ui.page = com.surge.dm.ui.Page.ABOUT; Ui.inPage = true }; window("bf-rail", 1920, 1032) { Prefs.colors.set("slate"); Prefs.sideOpen.set(false); Ui.details = 1 }; window("bf-half", 1920, 1032) { Prefs.colors.set("slate"); Prefs.sideOpen.set(true); Ui.details = 1 }
        // Pictures made for this, in /thumbs of the folder in surge.pictures: 10 and 10.big for the film, 7 and 7.big for the song, 11 and 11.big for a tall film.
        System.getProperty("surge.pictures")?.let { from ->
            File(from).copyRecursively(File(ctx.filesDir, "thumbs"), overwrite = true)
            DownloadStore.add(DownloadStore.get(10)!!.copy(id = 11, fileName = "A walk along the pier at sunset.mp4", url = "https://www.tiktok.com/@x/video/1"))
            fun slate(id: Long) { Prefs.colors.set("slate"); Ui.details = id }
            window("h-film", 1920, 1032) { slate(10) }; window("h-song", 1920, 1032) { slate(7) }; window("h-tall", 1920, 1032) { slate(11) }; window("h-torrent", 1920, 1032) { slate(2) }
            window("p-film", 1920, 1032, mouse = Mouse(1500f, 300f)) { slate(10) }; window("p-filmheld", 1920, 1032, mouse = Mouse(1500f, 300f, true)) { slate(10) }; window("p-tallheld", mouse = Mouse(800f, 200f, true)) { slate(11) }; window("p-song", mouse = Mouse(800f, 200f, false)) { slate(7) }; window("p-tinyheld", 700, 560, mouse = Mouse(150f, 200f, true)) { slate(7) }
            window("hs-song") { slate(7) }; window("hs-narrow", 900, 700) { slate(7) }; window("hs-tiny", 700, 560) { slate(7) }; window("hs-film") { slate(10) }; window("hs-dark") { slate(7); Prefs.theme.set(2) }
            DownloadStore.add(DownloadStore.get(7)!!.copy(id = 12, fileName = "Anna Lind, Marco Bellini, Yusuf Karaca, Sofia Almeida, Tom Hartley - Moonrise - From \u201CNight Ferry 2\u201D.mp3"))
            listOf("7" to "12", "7.big" to "12.big").forEach { (f, t) -> File(ctx.filesDir, "thumbs").listFiles()!!.filter { it.nameWithoutExtension == f || it.name == f }.forEach { it.copyTo(File(it.parentFile, it.name.replaceFirst(f, t)), true) } }
            window("hl-song", 1920, 1032) { slate(12) }; window("hl-small") { slate(12) }; window("hl-narrow", 900, 700) { slate(12) }; window("hl-tiny", 700, 560) { slate(12) }
            DownloadStore.remove(12)
            DownloadStore.remove(11)
        }
        // For Surge's page: only free films and open programs, whatever the rest of the pictures show.
        if (want.any { it.startsWith("w-") }) {
            DownloadStore.items.value.forEach { i ->
                val (name, url) = when (i.id) {
                    3L -> "Big Buck Bunny.mp4" to "https://studio.blender.org/films/big-buck-bunny/"; 4L -> "gutenberg-books-2026.zip" to "https://www.gutenberg.org/a.zip"
                    6L -> "LibreOffice_26.2_Win_x86-64.msi" to "https://download.documentfoundation.org/a.msi"; 7L -> "Sintel - Snow Fight.m4a" to "https://studio.blender.org/films/sintel/"
                    else -> i.fileName to i.url
                }
                DownloadStore.update(i.id) { it.copy(fileName = name, url = url) }
                if (i.id == 5L) DownloadStore.update(5) { it.copy(fileName = "Apollo 11 mission photos.zip", url = "https://archive.org/a.zip") }
                if (i.id == 6L) DownloadStore.update(6) { it.copy(status = Status.QUEUED, error = null, retryAt = 0, totalBytes = 348 * MB, downloadedBytes = 0) }
            }
            fun page(f: () -> Unit = {}) { Prefs.colors.set("slate"); Updates.setForTests(Updates.State.None); f() }
            window("w-top", 1920, 1080) { page { Ui.details = 1 } }; window("w-list", 1360, 800) { page() }
            // For the banner: a narrow window, so that its texts can be read.
            window("w-banner", 860, 1000) { page { Prefs.sideOpen.set(false) } }
            // The same six, in the same order, as those of the phone app (PagePicturesTest there).
            LiveStore.update(2) { it.copy(peakSpeed = (6.9 * MB).toLong(), torrent = it.torrent!!.copy(pieces = BooleanArray(2764) { i -> i < 650 || i % 17 == 0 || i in 1400..1560 }, downloadingPieces = ((650..664) + (1561..1572)).toSet())) }
            // A folder as on Windows. Here it is just one with a strange name.
            Prefs.downloadDir.set("C:\\Users\\Me\\Downloads\\Surge"); File(Prefs.downloadDir.value).mkdirs()
            window("w-details", 1360, 800) { page { Ui.details = 1 } }
            if (want.any { "w-video".startsWith(it) }) {
                val yt = FakeYtDlp(File(base, "yt").apply { mkdirs() }).apply { install() }
                fun v(id: String, h: Int, size: Int) = format(id, "https://r1.googlevideo.com/$id", "mp4", "avc1.640028", w = h * 16 / 9, h = h, size = size * MB, fps = 30)
                yt.video("aqz-KE-bpKQ", about("Big Buck Bunny", "Blender", 635.0), v("313", 2160, 640), v("271", 1440, 300), v("137", 1080, 158), v("136", 720, 82), v("135", 480, 41), v("134", 360, 24),
                    format("140", "https://r1.googlevideo.com/140", "m4a", audio = "mp4a.40.2", size = 10_200_000))
                window("w-video", 1360, 800, 500, Mouse(910f, 435f, click = true)) { page { Ui.over = Over.Add(AddRequest("https://youtu.be/aqz-KE-bpKQ")) } }
                com.surge.dm.engine.youtube.YtDlp.command = null
            }
            window("w-torrent", 1360, 800, mouse = Mouse(1060f, 500f, wheel = 24f)) { page { Ui.details = 2 } }
            window("w-song", 1360, 800) { page { Prefs.theme.set(2); Ui.details = 7 } }
            window("w-update", 1360, 800) { page { Updates.setForTests(Updates.State.Ready(Updates.News("1.0.10", "", 1, "", listOf("Downloads that come from another device wait in the list, paused, until you resume them.", "Finished videos that come from another device get their right name. Those that Surge 1.0.9 left as \".mp4.surge\" are renamed at the next start.", "Surge keeps the computer less busy while something in the list is paused.")))); Ui.over = Over.Update } }
            Link.setForTests(invitation = Invitation("3f".repeat(32), "Home PC", listOf("192.168.1.23"), 47821, "q83vEjRWeJASNFZ4mrze8A", "482913", 0))
            window("w-code", 1360, 800) { page { Ui.openSettings(); Ui.page = com.surge.dm.ui.Page.DEVICES; Ui.over = Over.ShowCode(true) } }
            Link.setForTests()
            window("w-schedule", 1360, 800) { page { Prefs.scheduleStart.set(true); Prefs.startAt.set(60); Prefs.scheduleStop.set(true); Prefs.stopAt.set(7 * 60); Ui.openSettings(); Ui.page = com.surge.dm.ui.Page.SCHEDULE } }
            Prefs.scheduleStart.set(false); Prefs.scheduleStop.set(false)
            if (want.any { "w-photos".startsWith(it) }) {
                val site = TestSite(); site.post(listOf("harbour", "crane", "ferry", "storm", "tide", "forest", "album"), null)
                window("w-photos", 1360, 800, 700, PHOTOS) { page { Ui.over = Over.Add(AddRequest(site.base + "/posts/1")) } }
                com.surge.dm.engine.youtube.Posts.more = emptyMap(); com.surge.dm.engine.youtube.Posts.facebook = "https://www.facebook.com"; site.close()
            }
            // The same window in some of the colors there are. What they are made of is written down for the phone's pictures.
            if (want.any { it.startsWith("w-look") }) {
                val looks = listOf("slate" to 1, "sage" to 1, "wallpaper" to 1, "stone" to 2, "blue" to 2, "black" to 2)
                looks.forEachIndexed { i, (c, t) -> window("w-look${i + 1}", 1360, 800) { page { Ui.details = 1; Prefs.colors.set(c); Prefs.theme.set(t); SystemLook.setForTests(false, 0xCA5010, 0xC2603A) } } }
                File(out, "looks.txt").writeText(looks.joinToString("") { (c, t) ->
                    Prefs.colors.set(c); Prefs.theme.set(t); var line = ""
                    ImageComposeScene(8, 8, Density(1f)) { SurgeTheme { line = with(scheme) { listOf(primary, onPrimary, primaryContainer, onPrimaryContainer, secondary, onSecondary, secondaryContainer, onSecondaryContainer, surface, onSurface, surfaceVariant, onSurfaceVariant,
                        outline, outlineVariant, surfaceContainerLowest, surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest, tertiary, onTertiary, tertiaryContainer, onTertiaryContainer) }.joinToString(" ") { "%06x".format(it.toArgb() and 0xFFFFFF) } } }.run { render(0).close(); close() }
                    (if (t == 2) "dark " else "light ") + line + "\n"
                })
            }
window("w-settings", 1360, 800) { page { Ui.openSettings() } }
        }
        // Linked devices. What goes on is only said so: nothing is sent.
        if (want.any { it.startsWith("l-") }) {
            val phone = Device("aa", "Pixel 8", Device.PHONE, since = 1); val pc = Device("bb", "Living room PC", Device.PC, since = 1)
            val code = Invitation("3f".repeat(32), "Home PC", listOf("192.168.1.23", "10.0.0.5"), 47821, "q83vEjRWeJASNFZ4mrze8A", "482913", 0)
            fun move(f: (Transfer) -> Transfer = { it }) = f(Transfer("t1", "aa", "ubuntu-24.04.3-desktop-amd64.iso", sending = true, move = true, itemId = 1, phase = Phase.MOVING, done = (2.1 * GB).toLong(), total = (3.6 * GB).toLong(), speed = (41.2 * MB).toLong()))
            fun linked(name: String, devices: List<Device> = listOf(phone), near: List<Device> = devices, transfers: List<Transfer> = emptyList(), notice: Link.Notice? = null, question: Link.Question? = null, invitation: Invitation? = null, w: Int = 1240, h: Int = 792, frames: Int = 90, mouse: Mouse? = null, before: () -> Unit = {}) {
                if (want.none { name.startsWith(it) }) return
                Link.setForTests(devices, near, transfers, notice, question, invitation)
                transfers.filter { it.sending && it.phase != Phase.WAITING }.forEach { t -> DownloadStore.update(t.itemId) { if (it.status == Status.COMPLETED) it else it.copy(status = Status.PAUSED, speed = 0) } }
                window(name, w, h, frames, mouse) { Prefs.colors.set("slate"); before() }
                Link.setForTests(); DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }; fill(Prefs.downloadDir.value)
            }
            fun page() { Ui.openSettings(); Ui.page = com.surge.dm.ui.Page.DEVICES; Ui.inPage = true }
            linked("l-set-none", emptyList()) { page() }; linked("l-set-two", listOf(phone, pc), listOf(phone)) { page() }; linked("l-set-gone", listOf(phone.copy(gone = true)), emptyList()) { page(); Prefs.theme.set(2) }
            linked("l-set-small", emptyList(), w = 640, h = 480) { page() }; linked("l-set-one") { page(); Prefs.deviceName.set("Study PC") }
            fun codes(t: Int = 1) { page(); Prefs.theme.set(t); Ui.over = Over.ShowCode(true) }
            linked("l-code", emptyList(), invitation = code) { codes() }; linked("l-code-dark", invitation = code) { codes(2) }; linked("l-code-small", emptyList(), invitation = code, w = 640, h = 480) { codes() }; linked("l-code-none", emptyList()) { codes() }
            linked("l-type", emptyList()) { page(); Ui.over = Over.TypeCode }
            linked("l-list") { Ui.details = 1 }; linked("l-list-full", w = 1920, h = 1032) { Ui.details = 1 }; linked("l-list-dark") { Ui.details = 7; Prefs.theme.set(2) }; linked("l-list-rail") { Prefs.sideOpen.set(false) }; linked("l-selected", mouse = Mouse(280f, 340f, click = true)); linked("l-selected-small", w = 640, h = 560, mouse = Mouse(120f, 250f, click = true)); linked("l-details-two", listOf(phone, pc)) { Ui.details = 1 }
            linked("l-send") { Ui.details = 1; Ui.over = Over.Send(listOf(1)) }; linked("l-send-done") { Ui.details = 10; Ui.over = Over.Send(listOf(10)) }; linked("l-send-many", listOf(phone, pc)) { Ui.over = Over.Send(listOf(1, 2, 4)) }; linked("l-send-none") { Prefs.theme.set(2); Ui.over = Over.Send(listOf(6)) }
            linked("l-send-away", near = emptyList()) { Ui.over = Over.Send(listOf(4)) }; linked("l-send-small", listOf(phone, pc), w = 640, h = 480) { Ui.over = Over.Send(listOf(4)) }
            linked("l-way", transfers = listOf(move())) { Ui.details = 1 }; linked("l-way-full", transfers = listOf(move()), w = 1920, h = 1032) { Ui.details = 1 }; linked("l-way-two", transfers = listOf(move(), Transfer("t2", "aa", "blender", true, true, itemId = 4))) { Prefs.theme.set(2) }
            linked("l-way-narrow", transfers = listOf(move()), w = 640, h = 560); linked("l-way-none", transfers = listOf(move { it.copy(sending = false, itemId = 0) })) { Ui.list(Type.ARCHIVES); Ui.query = "zzz" }
            linked("l-steps", transfers = listOf(move())) { Ui.details = 1; Ui.over = Over.Transfers(listOf("t1")) }; linked("l-steps-failed", transfers = listOf(move { it.copy(phase = Phase.FAILED, error = "Pixel 8 doesn't have enough space. It needs 3.60 GB, and 1.20 GB are free.") })) { Ui.over = Over.Transfers(listOf("t1")) }
            val arrived = Link.Notice("3.60 GB arrived from Pixel 8", "Paused · 2.30 GB still to download", 1); val failed = Link.Notice("Not sent to Pixel 8", "Pixel 8 doesn't have enough space. It needs 3.60 GB, and 1.20 GB are free.", 1, good = false)
            val waits = { DownloadStore.update(1) { it.copy(status = Status.PAUSED, speed = 0) }; Ui.details = 1 }
            linked("l-notice", notice = arrived) { waits() }; linked("l-notice-full", notice = arrived, w = 1920, h = 1032) { waits() }
            linked("l-notice-small", notice = failed, w = 640, h = 560); linked("l-notice-dark", notice = failed) { Prefs.theme.set(2) }
            linked("l-ask", question = Link.Question(phone, "ubuntu-24.04.3-desktop-amd64.iso", (3.6 * GB).toLong(), false)); linked("l-leave", transfers = listOf(move())) { Ui.leaving = true }
        }
        // Posts with photos to choose from. "-tick": one of them is clicked.
        if (want.any { it.startsWith("ph-") }) {
            val site = TestSite(); val yt = FakeYtDlp(File(base, "ph").apply { mkdirs() }).apply { install() }; val all = listOf("harbour", "crane", "ferry", "storm", "tide", "forest", "album")
            fun post(name: String, n: List<String>, video: Boolean = false, w: Int = 1240, h: Int = 792, mouse: Mouse? = null, before: () -> Unit = {}) {
                if (want.none { name.startsWith(it) }) return
                site.post(n, if (video) yt else null); window(name, w, h, 700, mouse) { Prefs.colors.set("slate"); Ui.over = Over.Add(AddRequest(site.base + "/posts/1")); before() }
            }
            post("ph-seven", all); post("ph-tick", all, mouse = Mouse(540f, 500f, click = true)); post("ph-full", all, w = 1920, h = 1032); post("ph-mixed", all.take(4), true); post("ph-dark", all.take(4), true) { Prefs.theme.set(2) }
            post("ph-two", all.take(2)); post("ph-three", all.take(3)); post("ph-five", all.take(5)); post("ph-one", all.take(1)); post("ph-video", emptyList(), true); post("ph-small", all, w = 640, h = 480)
            com.surge.dm.engine.youtube.Posts.more = emptyMap(); com.surge.dm.engine.youtube.Posts.facebook = "https://www.facebook.com"; com.surge.dm.engine.youtube.YtDlp.command = null; site.close()
        }
        // A new version of Surge.
        val news = Updates.News("1.0.7", "${Updates.PAGE}/releases/download/x", 91_000_000, "0".repeat(64), listOf("Videos from two more sites", "Torrents with many files open faster", "The list keeps its place after a download finishes"))
        fun update(s: Updates.State) { Prefs.colors.set("slate"); Updates.setForTests(s) }
        window("u-ready", 1920, 1032) { update(Updates.State.Ready(news)) }; window("u-ask", 1920, 1032) { update(Updates.State.Ready(news)); Ui.over = Over.Update }
        window("u-rail") { update(Updates.State.Ready(news)); Prefs.sideOpen.set(false) }; window("u-dark") { update(Updates.State.Ready(news)); Prefs.theme.set(2) }
        window("u-set", 1920, 1032) { update(Updates.State.Ready(news)); Ui.openSettings(); Ui.page = com.surge.dm.ui.Page.UPDATES }
        window("u-none", 1920, 1032) { update(Updates.State.None); Ui.openSettings(); Ui.page = com.surge.dm.ui.Page.UPDATES }; window("u-load") { update(Updates.State.Loading(news, 0.42f)); Ui.openSettings(); Ui.page = com.surge.dm.ui.Page.UPDATES }
        window("u-look") { update(Updates.State.Looking); Ui.openSettings(); Ui.page = com.surge.dm.ui.Page.UPDATES }; window("u-creator", 1920, 1032) { update(Updates.State.None); Ui.openSettings(); Ui.page = com.surge.dm.ui.Page.ABOUT; Ui.over = Over.Creator }
        window("u-crash", 1920, 1032) { update(Updates.State.None); Ui.over = Over.Crash(com.surge.dm.util.CrashLog.Report(System.currentTimeMillis(), "Surge crashed", "Surge 1.0.6 for Windows\njava.lang.IllegalStateException: example\n\tat com.surge.dm.engine.Example.run(Example.kt:12)")) }
        update(Updates.State.None)
        window("b-find") { Ui.openSettings(); Ui.find = "me" }; window("b-narrow", 760, 560) { Ui.openSettings() }; window("b-small", 640, 480) { Ui.openSettings() }; window("b-full", 1920, 1032) { Ui.openSettings() }; window("b-dark") { Prefs.theme.set(2); Ui.openSettings() }; window("b-grey", 1920, 1032) { Prefs.colors.set("graphite"); Ui.openSettings() }
        window("c1-new") { Ui.over = Over.Add(AddRequest()) }; window("c2-torrent") { Ui.over = Over.Add(AddRequest("magnet:?xt=urn:btih:c9e15763f722f23e98a29decdfae341b98d53056&dn=Fedora-Workstation&tr=udp://a&tr=udp://b")) }
        // YouTube's robot check, and a video that is private.
        fun refused(why: String) { com.surge.dm.engine.youtube.YtDlp.command = { _, _ -> ProcessBuilder("python3", "-I", "-c", "import sys; sys.stderr.write('ERROR: [youtube] xbuwOIJ-WUI: $why'); sys.exit(1)") } }
        window("cr-robot", 1920, 1032, 700) { refused("Sign in to confirm you are not a bot"); Prefs.colors.set(""); Ui.over = Over.Add(AddRequest("https://youtu.be/xbuwOIJ-WUI")) }
        window("cr-private", 1920, 1032, 700) { refused("Private video"); Prefs.colors.set(""); Ui.over = Over.Add(AddRequest("https://youtu.be/xbuwOIJ-WUI")) }
        com.surge.dm.engine.youtube.YtDlp.command = null
        window("c3-many") { Ui.over = Over.Add(AddRequest(mode = AddMode.BATCH, links = "https://example.com/a.zip\nhttps://open.spotify.com/track/1\nhttps://example.com/c.zip")) }
        fun page(name: String, grab: Grab) { if (want.isEmpty() || want.any { name.startsWith(it) }) shot(name, out, 700, 640) { SurgeTheme { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.background(scheme.surfaceContainerLow)) {
            val choice = androidx.compose.runtime.remember { PageChoice().also { c -> grab.files.filter { !it.page }.drop(1).take(3).forEach { c.tick(it, true) } } }
            androidx.compose.foundation.lazy.LazyColumn(androidx.compose.ui.Modifier.padding(20.dp)) { item { PageCard(grab, choice) }; pageFiles(grab, choice) }
        } } } }
        val sizes = listOf(1080 to 220, 720 to 120, 360 to 48).map { (h, mb) -> StreamPick(false, "$h", "a", "${h}p", mb * MB * 8 / 600, 600.0, page = true, height = h) }
        page("c4-page", Grab("https://example.com/gallery", "Summer gallery", listOf(
            GrabFile("https://example.com/film.m3u8", "Summer film", Category.VIDEO, qualities = sizes), GrabFile("https://example.com/a.zip", "All pictures.zip", Category.ARCHIVE, 412 * MB),
            GrabFile("https://example.com/1.jpg", "beach at sunset with a very long name that goes on and on.jpg", Category.IMAGE, 4 * MB), GrabFile("https://example.com/2.jpg", "hills.jpg", Category.IMAGE, 3 * MB), GrabFile("https://example.com/s.mp3", "waves.mp3", Category.MUSIC, 9 * MB)), busy = false, notes = listOf("One video on this page is protected and can't be saved.")))
        page("c5-songs", Grab("https://open.spotify.com/album/x", "Evening by the Lake · 8 tracks", List(8) { GrabFile("https://open.spotify.com/track/$it", "Song number ${it + 1}", Category.MUSIC, qualities = YouTube.songs(214.0), ofList = true) }, busy = false))
        window("d1-delete") { Ui.over = Over.Delete(setOf(1, 2)) }; window("d2-power") { Ui.leaving = true }; window("d3-privacy") { Ui.over = Over.Privacy }; window("d4-licenses") { Ui.over = Over.Licenses }; window("d5-creator") { Ui.over = Over.Creator }
        window("d6-again") { Ui.over = Over.Again(4) }; window("d7-snack") { Notifier.say("Download started") }
        window("d8-crash") { Ui.over = Over.Crash(com.surge.dm.util.CrashLog.Report(System.currentTimeMillis(), "Surge crashed", "Surge 1.0.0\njava.lang.IllegalStateException: example\n" + "  at com.surge.dm.Example.run(Example.kt:12)\n".repeat(30))) }
        if (want.isEmpty() || want.any { it == "e" }) {
            val i = DownloadStore.get(10)!!
            shot("e-pops", out, 420, 700) { SurgeTheme { Popups(listOf(
                Notice("Copied link", "LibreOffice_25.8.4_Win_x86-64.msi", "download.documentfoundation.org", link = CopiedLink("https://x/y.msi", "y.msi", Category.APP), actions = listOf("Download" to NoticeAction.DOWNLOAD_COPIED, "Options" to NoticeAction.COPIED_OPTIONS)),
                Notice("Download finished", i.fileName, "512 MB · studio.blender.org", i, actions = listOf("Open" to NoticeAction.OPEN_FILE, "Show in folder" to NoticeAction.SHOW_IN_FOLDER)),
                Notice("Surge", "Downloading", "debian-13.2.0-amd64-netinst.iso"),
            ), null) } }
        }
        Runtime.getRuntime().halt(0)
    }
}
