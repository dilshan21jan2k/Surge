package com.surge.dm

import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.StreamDownloader
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.engine.link.Arrival
import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Hub
import com.surge.dm.engine.link.Incoming
import com.surge.dm.engine.link.Invitation
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.LinkException
import com.surge.dm.engine.link.LinkHost
import com.surge.dm.engine.link.Offer
import com.surge.dm.engine.link.Outgoing
import com.surge.dm.engine.link.Pack
import com.surge.dm.engine.link.Part
import com.surge.dm.engine.link.Phase
import com.surge.dm.engine.link.Transfer
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.libtorrent4j.TorrentBuilder
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** Downloads of this phone that go to another device, and come back from there. */
@RunWith(LibtorrentTestRunner::class)
@Config(sdk = [35])
class LinkMoveTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val work: File by lazy { Files.createTempDirectory("surge-link").toFile() }
    private val dir: File by lazy { File(work, "dl").apply { mkdirs() } }
    private val data = Random(5).nextBytes(24 shl 20)
    private val sent = AtomicLong()
    @Volatile private var slow = 0L
    private lateinit var server: HttpServer
    private lateinit var pc: Pc
    private var swarm: TorrentSwarm? = null

    /** The other device: keeps what comes, and can send it back. */
    private inner class Pc : LinkHost {
        override val name = "Home PC"; override val kind = Device.PC; override val version = "1"
        val hub = Hub(File(work, "pc.json"), this)
        val came = CopyOnWriteArrayList<Pair<Offer, List<File>>>()
        @Volatile var wait = false
        @Volatile var refuse: String? = null
        override fun receive(from: Device, offer: Offer): Incoming {
            while (wait) Thread.sleep(20)
            refuse?.let { throw LinkException(it) }
            val folder = File(work, "pc${System.nanoTime()}")
            return object : Incoming {
                override val title = offer.item.optString("fileName")
                override val files = offer.parts.indices.map { File(folder, "$it") }
                override fun finish() { came += offer to files }
                override fun drop() { folder.deleteRecursively() }
            }
        }
        fun back(what: Pair<Offer, List<File>>, move: Boolean = true): Transfer {
            val (offer, files) = what
            val id = hub.transfers.send(Link.hubForTests().me.id, object : Outgoing {
                override val itemId = 1L; override val title = "x"; override val move = move
                override fun open() = Pack(offer.item, offer.parts.mapIndexed { i, p -> Part(p.role, p.size, p.name, p.index, p.ranges, files[i]) }, offer.linkOnly)
                override fun delivered() {}
                override fun returned() {}
            })
            waitFor("the end of it ${hub.transfers.all.value}") { hub.transfers.all.value.first { it.id == id }.phase.over }
            return hub.transfers.all.value.first { it.id == id }
        }
    }

    private fun waitFor(what: String, seconds: Int = 40, until: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!until()) { if (System.nanoTime() > end) fail("Waited in vain: $what; ${DownloadStore.items.value}; ${Link.transfers.value}"); Thread.sleep(15) }
    }

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true)
        listOf(work, dir).forEach { ShadowStatFs.registerStats(it, 1 shl 20, 1 shl 20, 1 shl 20) }
        Prefs.retries.set(2); Prefs.autoRetry.set(false); Prefs.smartSplit.set(true); Prefs.speedLimitKb.set(0); Prefs.maxConcurrent.set(3)
        Prefs.downloadDir.set(dir.path); Prefs.receiveDir.set(""); Prefs.receiveFreely.set(true)
        DownloadStore.items.value.forEach { DownloadStore.remove(it.id) }
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/", ::serve); server.start()
        Link.resetForTests()
        pc = Pc()
        pc.hub.start()
        Link.hubForTests().start()
        Link.hubForTests().join(Invitation.read(pc.hub.invite()!!.text)!!)
        com.surge.dm.engine.Shutdown.onScreenShown()
        waitFor("connected") { Link.near.value.isNotEmpty() && pc.hub.online.value.isNotEmpty() }
    }

    @After fun tearDown() {
        Link.cancelAll()
        waitFor("nothing on its way") { !Link.busy }
        pc.hub.stop(); Link.resetForTests()
        com.surge.dm.engine.Shutdown.resetForTests()
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = true) }
        waitFor("nothing runs") { DownloadEngine.running == 0 }
        swarm?.close(); TorrentEngine.shutdown()
        server.stop(0)
        work.deleteRecursively()
    }

    private fun serve(ex: HttpExchange) {
        val asked = ex.requestHeaders.getFirst("Range")
        val (from, to) = asked?.removePrefix("bytes=")?.split('-')?.let { (a, b) -> a.toInt() to minOf(b.toIntOrNull() ?: Int.MAX_VALUE, data.size - 1) } ?: (0 to data.size - 1)
        try {
            if (asked != null) ex.responseHeaders.add("Content-Range", "bytes $from-$to/${data.size}")
            ex.sendResponseHeaders(if (asked != null) 206 else 200, if (ex.requestMethod == "HEAD") -1 else to - from + 1L)
            var pos = from
            while (ex.requestMethod != "HEAD" && pos <= to) {
                val n = minOf(32 * 1024, to - pos + 1)
                ex.responseBody.write(data, pos, n); pos += n
                if (to > from) sent.addAndGet(n.toLong())
                if (slow > 0) Thread.sleep(slow)
            }
        } catch (_: Exception) { } finally { ex.close() }
    }

    private fun link(name: String) = RequestSpec("http://127.0.0.1:${server.address.port}/$name", referer = "https://films.example/", cookies = "a=b")
    private fun get(id: Long) = DownloadStore.get(id)
    private val near get() = Link.near.value.first()
    private fun begin(name: String = "film.bin"): Long {
        slow = 15; sent.set(0)
        val id = DownloadEngine.addHttp(link(name), name, dir.path, 4)
        waitFor("a part of it") { get(id)!!.downloadedBytes > 6 shl 20 }
        return id
    }
    /** What came from the other device waits until it's started. */
    private fun waits(id: Long) {
        Thread.sleep(500)
        get(id)!!.let { assertEquals(Status.PAUSED, it.status); assertFalse(it.held) }; assertEquals(0, DownloadEngine.running)
        DownloadEngine.resume(id)
    }
    private fun finished(id: Long): DownloadItem {
        slow = 0
        waitFor("finished") { get(id)!!.status in setOf(Status.COMPLETED, Status.FAILED) }
        return get(id)!!.also { assertEquals(it.error, Status.COMPLETED, it.status) }
    }
    /** What is said next. */
    private fun said(): Link.Notice { waitFor("said") { Link.notice.value != null }; return Link.notice.value!!.also(Link::seen) }
    private fun gone(t: String) = waitFor("through") { Link.hubForTests().transfers.all.value.none { it.id == t && !it.phase.over } }

    @Test fun `an unfinished file moves to the PC and back, and nothing is fetched twice`() {
        Prefs.smartSplit.set(false) // what is on its way when a connection hands over its rest isn't counted exactly
        val id = begin()
        pc.wait = true
        val t = Link.send(id, near, linkOnly = false, move = true)!!
        waitFor("offered") { pc.hub.transfers.all.value.isNotEmpty() }
        // First paused, and nothing can change it.
        val at = get(id)!!
        assertEquals(Status.PAUSED, at.status); assertTrue(DownloadEngine.isLent(id)); assertEquals(0, DownloadEngine.running)
        DownloadEngine.resume(id); DownloadEngine.resumeAll(); DownloadEngine.restart(id); DownloadEngine.delete(id, true)
        assertEquals(at, get(id)); assertNull("only once", Link.send(id, near, false, true))
        assertTrue(at.tempFile.exists())
        pc.wait = false
        gone(t)
        waitFor("removed here") { get(id) == null }
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        assertEquals("Moved to Home PC", said().title)
        val had = pc.came.single().first.bytes
        assertEquals(at.downloadedBytes, had); assertTrue(had < data.size - (1 shl 20))

        // And back from there.
        File(dir, "film.bin").writeText("something else with this name")
        slow = 15; sent.set(0)
        assertEquals(Phase.DONE, pc.back(pc.came.single()).phase)
        val item = DownloadStore.items.value.single()
        assertEquals("film (1).bin", item.fileName); assertEquals("a=b", item.cookies); assertEquals("https://films.example/", item.referer)
        said().let { assertTrue("$it", it.title.endsWith("arrived from Home PC") && it.text.startsWith("Paused · ") && it.text.endsWith(" still to download")) }
        assertEquals(had, item.downloadedBytes); assertEquals("nothing before it's started", 0, sent.get())
        waits(item.id)
        val done = finished(item.id)
        assertArrayEquals(data, done.file.readBytes())
        assertTrue("$had were here, ${sent.get()} sent", sent.get() <= data.size - had + 2 * 1024 * 1024)
        assertEquals(setOf("film.bin", "film (1).bin"), dir.list()!!.toSet())
    }

    @Test fun `shared it goes on here too, cancelled or refused as well`() {
        val id = begin()
        gone(Link.send(id, near, linkOnly = false, move = false)!!)
        waitFor("goes on") { get(id)!!.status == Status.DOWNLOADING }
        assertEquals(1, pc.came.size); assertFalse(pc.came[0].first.move)
        assertEquals("Shared with Home PC", said().title)
        pc.refuse = "Not enough space on Home PC"
        gone(Link.send(id, near, linkOnly = false, move = true)!!)
        said().let { assertEquals("Not enough space on Home PC", it.text); assertFalse(it.good) }
        waitFor("goes on") { get(id)!!.status == Status.DOWNLOADING }
        pc.refuse = null; pc.wait = true
        val t = Link.send(id, near, linkOnly = false, move = true)!!
        waitFor("offered") { get(id)!!.status == Status.PAUSED && pc.hub.transfers.all.value.any { it.id == t } }
        Link.cancel(t)
        waitFor("goes on") { get(id)!!.status == Status.DOWNLOADING }
        pc.wait = false
        // Paused by hand before: it stays paused.
        DownloadEngine.pause(id)
        waitFor("stopped") { val b = get(id)!!.downloadedBytes; Thread.sleep(300); DownloadEngine.running == 0 && get(id)!!.downloadedBytes == b }
        val before = get(id)!!.downloadedBytes
        gone(Link.send(id, near, linkOnly = true, move = false)!!)
        assertEquals(Status.PAUSED, get(id)!!.status); assertEquals(before, get(id)!!.downloadedBytes)
        val only = pc.came.last().first
        assertTrue(only.linkOnly && only.parts.isEmpty() && !only.item.has("segments") && !only.item.has("downloadedBytes") && !only.item.has("dir"))
        DownloadEngine.resume(id)
        assertArrayEquals(data, finished(id).file.readBytes())
        // Only the link comes back: a new download from the beginning.
        assertEquals(Phase.DONE, pc.back(pc.came.last()).phase)
        val new = DownloadStore.items.value.first { it.id != id }
        waits(new.id)
        assertArrayEquals(data, finished(new.id).file.readBytes())
    }

    @Test fun `finished files, several at once`() {
        slow = 0
        val a = DownloadEngine.addHttp(link("a.bin"), "a.bin", dir.path, 4); val b = DownloadEngine.addHttp(link("b.bin"), "b.bin", dir.path, 4)
        finished(a); finished(b)
        // The link of a finished file: the file stays, whatever was chosen.
        gone(Link.send(a, near, linkOnly = true, move = true)!!)
        assertTrue(get(a)!!.file.isFile)
        val two = listOf(a to true, b to false).map { (id, move) -> Link.send(id, near, linkOnly = false, move = move)!! }
        two.forEach(::gone)
        waitFor("moved") { get(a) == null }
        assertEquals(listOf("b.bin"), dir.list()!!.toList())
        assertEquals(3, pc.came.size)
        Thread.sleep(300); Link.notice.value?.let(Link::seen)
        sent.set(0)
        assertEquals(Phase.DONE, pc.back(pc.came[1]).phase)
        val back = DownloadStore.items.value.first { it.id != b }
        assertEquals(Status.COMPLETED, back.status); assertEquals("a.bin", back.fileName); assertEquals(data.size.toLong(), back.totalBytes)
        assertArrayEquals(data, back.file.readBytes()); assertEquals("nothing from the internet", 0, sent.get())
        assertEquals("Arrived from Home PC", said().title)
        // Gone from its folder: it says so, and nothing is removed.
        back.file.delete()
        gone(Link.send(back.id, near, linkOnly = false, move = true)!!)
        assertNotNull(get(back.id)); said().let { assertTrue(it.text, "isn't in its folder" in it.text) }
    }

    @Test fun `this phone gets another name, and its usual one again`() {
        fun seen() = pc.hub.devices.value.single().name
        val usual = Link.usualName; assertEquals(usual, seen())
        Link.callMe("  Pocket "); waitFor("the new name") { seen() == "Pocket" }
        assertEquals("Pocket", Prefs.deviceName.value)
        Link.callMe(""); waitFor("the usual name") { seen() == usual }
        Link.callMe(usual); assertEquals("", Prefs.deviceName.value)
    }

    @Test fun `where files are on this phone isn't up to the other device`() {
        slow = 0
        val a = DownloadEngine.addHttp(link("a.bin"), "a.bin", dir.path, 4); finished(a)
        gone(Link.send(a, near, linkOnly = false, move = true)!!)
        val mine = File(work, "mine.txt").apply { writeText("mine") }; val other = File(work, "other").apply { mkdirs() }
        val (offer, files) = pc.came.single()
        offer.item.put("dir", other.path).put("torrentFile", mine.path).put("status", "FAILED").put("error", "x")
        assertEquals(Phase.DONE, pc.back(offer to files).phase)
        val back = DownloadStore.items.value.single()
        assertEquals(dir.path, back.dir); assertNull(back.torrentFile); assertNull(back.error); assertEquals(Status.COMPLETED, back.status)
        DownloadEngine.delete(back.id, deleteFile = true)
        waitFor("deleted") { dir.list()!!.isEmpty() }
        assertEquals("mine", mine.readText()); assertTrue(other.list()!!.isEmpty())
    }

    @Test fun `no space, asked first, and Surge ended in the middle`() {
        val id = begin()
        gone(Link.send(id, near, linkOnly = false, move = true)!!)
        waitFor("removed here") { get(id) == null }
        val what = pc.came.single()
        ShadowStatFs.registerStats(dir, 1 shl 20, 10, 10)
        var t = pc.back(what)
        assertEquals(Phase.FAILED, t.phase); assertTrue(t.error!!, "Not enough space" in t.error!!)
        ShadowStatFs.registerStats(dir, 1 shl 20, 1 shl 20, 1 shl 20)
        Prefs.receiveFreely.set(false)
        val ask = { yes: Boolean -> kotlin.concurrent.thread { waitFor("asked") { Link.question.value != null }; Link.question.value!!.say(yes) } }
        ask(false); t = pc.back(what)
        assertEquals(Phase.FAILED, t.phase); assertTrue(t.error!!, t.error!!.startsWith("Declined"))
        assertTrue(DownloadStore.items.value.isEmpty() && dir.list()!!.isEmpty())
        // Ended while it arrives: the next start cleans up.
        val a = Arrival(app, what.first.let { Offer("x", it.item, it.parts, false, true) })
        a.files.forEach { it.writeBytes(ByteArray(100)) }
        assertEquals(1, dir.list()!!.size)
        Arrival.cleanUp(app)
        assertEquals(0, dir.list()!!.size); assertTrue(File(app.noBackupFilesDir, "arriving").list()!!.isEmpty())
        ask(true); t = pc.back(what)
        assertEquals(t.error, Phase.DONE, t.phase)
        val last = DownloadStore.items.value.single().id
        waits(last)
        assertArrayEquals(data, finished(last).file.readBytes())
    }

    @Test fun `shutting down calls it off and the download waits for the next start`() {
        val id = begin()
        pc.wait = true
        Link.send(id, near, linkOnly = false, move = true)!!
        waitFor("offered") { pc.hub.transfers.all.value.isNotEmpty() && get(id)!!.status == Status.PAUSED }
        kotlinx.coroutines.runBlocking { Link.close() }
        DownloadEngine.stopAll(hold = true)
        assertFalse(Link.busy); assertTrue(get(id)!!.held && get(id)!!.status == Status.PAUSED); assertFalse(DownloadEngine.isLent(id))
        assertTrue(get(id)!!.tempFile.exists())
        pc.wait = false
    }

    @Test fun `the pieces of a video`() {
        val site = TestSite()
        try {
            site.delayMs = 400
            val id = DownloadEngine.addStream(RequestSpec(site.base + "/ts/a.m3u8"), StreamPick(false, site.base + "/ts/a.m3u8", null, "Original"), "My film.mp4", dir.path, 1)
            waitFor("some pieces") { get(id)!!.piecesDone > 0 }
            assertEquals(Status.DOWNLOADING, get(id)!!.status)
            gone(Link.send(id, near, linkOnly = false, move = true)!!)
            waitFor("removed here") { get(id) == null }
            val what = pc.came.single()
            site.delayMs = 0
            assertTrue(what.first.parts.toString(), what.first.parts.isNotEmpty() && what.first.parts.all { it.role == "piece" })
            waitFor("cleaned up") { !StreamDownloader.tempDir(app, id).exists() }
            val hits = site.hits.count { it.path.endsWith(".ts") }
            assertEquals(Phase.DONE, pc.back(what).phase)
            val item = DownloadStore.items.value.single()
            assertEquals("the pieces are still there", what.first.parts.size, StreamDownloader.tempDir(app, item.id).list()!!.size)
            waits(item.id)
            val done = finished(item.id)
            assertEquals("My film.mp4", done.fileName); assertTrue(done.file.length() > 10_000)
            assertEquals("Only the finished file is left", listOf("My film.mp4"), dir.list()!!.toList())
            val all = site.hits.filter { it.path.endsWith(".ts") }
            println("pieces fetched: $hits, then ${all.size - hits}, of ${all.map { it.path }.toSet().size}")
            assertTrue("What was here isn't fetched again", all.size - hits < all.map { it.path }.toSet().size)
            // Finished, it goes there and back as one file, with its own name.
            val film = done.file.readBytes()
            gone(Link.send(done.id, near, linkOnly = false, move = true)!!)
            waitFor("removed here") { get(done.id) == null }
            assertEquals(Phase.DONE, pc.back(pc.came.last()).phase)
            val back = DownloadStore.items.value.single()
            assertEquals(Status.COMPLETED, back.status); assertEquals(listOf("My film.mp4"), dir.list()!!.toList()); assertArrayEquals(film, back.file.readBytes())
        } finally { site.close() }
    }

    // ------------------------------------------------------------------ torrents

    private fun native() {
        val lib = File("src/test/native/libtorrent4j.so").absoluteFile
        assumeTrue("the torrent library for Linux is not in src/test/native", lib.isFile)
        System.setProperty("libtorrent4j.jni.path", lib.path)
        TorrentEngine.saveEveryMs = 1_000
    }
    private fun torrentBegin(t: ByteArray, until: Long): Long {
        val id = DownloadEngine.addTorrent(null, t, TorrentEngine.parse(t).name, dir.path)
        waitFor("a part of it", 60) { get(id)!!.downloadedBytes > until }
        return id
    }

    @Test fun `an unfinished torrent goes on elsewhere`() {
        native()
        val big = Random(9).nextBytes(48 shl 20)
        val s = TorrentSwarm(work, 47991, big, 1 shl 20).also { swarm = it }
        val t = s.hybrid()
        s.share(t, List(4) { { big } })
        val id = torrentBegin(t, 12L shl 20)
        gone(Link.send(id, near, linkOnly = false, move = true)!!)
        waitFor("removed here ${Link.notice.value}") { get(id) == null }
        val (offer, files) = pc.came.single()
        assertEquals(listOf("state", "file"), offer.parts.map { it.role })
        val places = offer.parts[1].ranges!!
        val had = places.sumOf { it.last - it.first + 1 }
        assertTrue("$had", had in (10L shl 20)..(47L shl 20))
        val got = files[1].readBytes()
        places.forEach { r -> assertArrayEquals(big.copyOfRange(r.first.toInt(), r.last.toInt() + 1), got.copyOfRange(r.first.toInt(), r.last.toInt() + 1)) }
        waitFor("removed from the storage") { dir.list()!!.isEmpty() }

        val before = s.sent()
        assertEquals(Phase.DONE, pc.back(pc.came.single()).phase)
        val item = DownloadStore.items.value.single()
        waits(item.id)
        waitFor("goes on") { get(item.id)!!.status == Status.DOWNLOADING }
        val start = get(item.id)!!.downloadedBytes
        // The same one a second time is refused.
        val again = pc.back(pc.came.single())
        assertEquals(Phase.FAILED, again.phase); assertTrue(again.error!!, "already in the list" in again.error!!)
        val done = finished(item.id)
        assertArrayEquals(big, done.file.readBytes())
        val fetched = s.sent() - before
        println("here: $had, goes on at $start, fetched: $fetched of ${big.size - had}")
        assertTrue("$had were here, and it went on at $start", start >= had - (1 shl 20))
        // At the end several peers are asked for the same blocks, so it's always a bit more than the rest.
        assertTrue("$had were here, $fetched fetched", fetched < big.size - had + had / 2)
        // And finished.
        gone(Link.send(item.id, near, linkOnly = false, move = true)!!)
        waitFor("removed here ${Link.notice.value}") { get(item.id) == null }
        assertEquals(Phase.DONE, pc.back(pc.came.last()).phase)
        val last = DownloadStore.items.value.single()
        assertEquals(Status.COMPLETED, last.status); assertArrayEquals(big, last.file.readBytes())
    }

    @Test fun `a torrent with many files, and one nobody has the state of`() {
        native()
        val folder = File(work, "make/Album").apply { mkdirs() }
        val contents = (1..7).associate { "CD ${it % 2}/track $it.bin" to Random(it).nextBytes(it * 700_001) } + ("empty.txt" to ByteArray(0))
        contents.forEach { (n, b) -> File(folder, n).apply { parentFile!!.mkdirs(); writeBytes(b) } }
        val t = TorrentBuilder().path(folder).pieceSize(64 * 1024).generate().entry().bencode()
        val id = DownloadEngine.newId()
        // Nobody shares it. What is here came from before, as a part of it.
        val names = TorrentEngine.plan(t).files
        val some = contents.entries.filterIndexed { i, _ -> i % 2 == 0 }.associate { "Album/${it.key}" to it.value }
        assertTrue(names.containsAll(some.keys))
        some.forEach { (n, b) -> File(dir, n).apply { parentFile!!.mkdirs(); writeBytes(b) } }
        DownloadStore.add(DownloadItem(id, Kind.TORRENT, "", "Album", dir.path, 1, 1, Status.PAUSED, totalBytes = contents.values.sumOf { it.size.toLong() }, downloadedBytes = 5_000_000, resumable = true,
            torrentFile = TorrentEngine.saveTorrentFile(id, t), infoHash = TorrentEngine.plan(t).hashes.first()))
        File(dir, "Other").writeText("not of this torrent")
        gone(Link.send(id, near, linkOnly = false, move = true)!!)
        waitFor("removed here ${Link.notice.value}") { get(id) == null }
        assertEquals(listOf("Other"), dir.list()!!.toList())
        // There is something with this name: it gets its own folder.
        File(dir, "Album").mkdirs(); File(dir, "Album/mine.txt").writeText("mine")
        assertEquals(Phase.DONE, pc.back(pc.came.single()).phase)
        val item = DownloadStore.items.value.single()
        waits(item.id)
        assertEquals(File(dir, "Album (1)").path, item.dir)
        some.forEach { (n, b) -> if (b.isNotEmpty()) assertArrayEquals(b, File(item.dir, n).readBytes()) }
        assertEquals(listOf("mine.txt"), File(dir, "Album").list()!!.toList())
        // libtorrent looks through it and knows what is there.
        waitFor("looked through") { get(item.id)!!.status == Status.DOWNLOADING && get(item.id)!!.downloadedBytes > 3_000_000 }
        // Only the link of a torrent from a file: the .torrent file goes along.
        gone(Link.send(item.id, near, linkOnly = true, move = false)!!)
        val only = pc.came.last().first
        assertTrue(only.linkOnly && only.item.optString("torrent").isNotEmpty() && only.parts.isEmpty())
    }
}
