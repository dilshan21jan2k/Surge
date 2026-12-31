package com.surge.dm

import com.surge.dm.engine.TorrentEngine
import com.sun.net.httpserver.HttpServer
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentBuilder
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.load_torrent_limits
import org.libtorrent4j.swig.settings_pack
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest

/**
 * People who share a torrent, on this computer: each has an address of its own, as Surge connects to each address once,
 * and a port of its own (from [port] on), as Wine gives a port out only once. 127.0.0.1 is Surge itself.
 */
class TorrentSwarm(private val work: File, private val port: Int, val data: ByteArray, val piece: Int) {
    val seeders = mutableListOf<SessionManager>()
    @Volatile var asked = 0
        private set
    private var hosts = 0
    private val tracker = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/announce") { x ->
            asked++
            val out = ByteArrayOutputStream()
            out.write("d8:intervali60e12:min intervali1e5:peers${hosts * 6}:".toByteArray())
            (1..hosts).forEach { val p = port + it - 1; out.write(byteArrayOf(127, 0, 0, (it + 1).toByte(), (p shr 8).toByte(), p.toByte())) }
            out.write("e".toByteArray())
            x.sendResponseHeaders(200, out.size().toLong()); x.responseBody.use { it.write(out.toByteArray()) }
        }
        start()
    }
    val announce = "http://127.0.0.1:${tracker.address.port}/announce"

    fun v1Hashes(of: ByteArray = data): ByteArray = of.indices.step(piece)
        .map { MessageDigest.getInstance("SHA-1").digest(of.copyOfRange(it, minOf(it + piece, of.size))) }
        .fold(ByteArrayOutputStream()) { o, h -> o.apply { write(h) } }.toByteArray()

    /** The kind of torrent there has always been: SHA-1 checksums only. */
    fun plain(): ByteArray {
        val hashes = v1Hashes()
        val out = ByteArrayOutputStream()
        out.write("d8:announce${announce.length}:${announce}4:infod6:lengthi${data.size}e4:name7:big.bin12:piece lengthi${piece}e6:pieces${hashes.size}:".toByteArray())
        out.write(hashes)
        out.write("ee".toByteArray())
        return out.toByteArray()
    }

    /** A "hybrid" one, as newer programs make them: the same file with SHA-1 (v1) and with SHA-256 (v2) checksums. */
    fun hybrid(): ByteArray = build(TorrentBuilder())

    /** With SHA-256 (v2) checksums only. */
    fun v2Only(): ByteArray = build(TorrentBuilder().flags(TorrentBuilder.V2_ONLY))

    private fun build(b: TorrentBuilder): ByteArray {
        val f = File(File(work, "make").apply { mkdirs() }, "big.bin").apply { writeBytes(data) }
        return b.path(f).pieceSize(piece).addTracker(announce).generate().entry().bencode().also { f.delete() }
    }

    /**
     * Shares [torrent] from as many addresses as there are [files]. Those after the first [unchecked] look through theirs
     * first, as real programs do, and so know the checksum of every block. The others send what they have, right or wrong.
     * With [onePerAddress] they refuse somebody whose earlier connection they still hold.
     */
    fun share(torrent: ByteArray, files: List<() -> ByteArray>, unchecked: Int = files.size, onePerAddress: Boolean = false, speed: (Int) -> Int = { 2 shl 20 }) {
        val info = TorrentInfo.bdecode(torrent)
        val path = File(work, "shared.torrent").apply { writeBytes(torrent) }
        files.forEachIndexed { i, content ->
            val dir = File(work, "seed$i").apply { mkdirs() }
            File(dir, "big.bin").writeBytes(content())
            val s = SessionManager(false).also { seeders += it }
            s.start(SessionParams(SettingsPack().listenInterfaces("127.0.0.${i + 2}:${port + i}").uploadRateLimit(speed(i)).apply {
                setEnableDht(false); setEnableLsd(false)
                setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false)
                setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false)
                setBoolean(settings_pack.bool_types.allow_multiple_connections_per_ip.swigValue(), !onePerAddress)
                setBoolean(settings_pack.bool_types.disable_hash_checks.swigValue(), i < unchecked)
            }))
            TorrentEngine.treatLocalPeersAlike(s)
            val p = libtorrent.load_torrent_file(path.path, error_code(), load_torrent_limits())
            p.save_path = dir.path
            p.flags = (if (i < unchecked) p.flags.or_(TorrentFlags.SEED_MODE) else p.flags).and_(TorrentFlags.PAUSED.inv())
            s.swig().async_add_torrent(p)
        }
        hosts = files.size
        val until = System.currentTimeMillis() + 30_000
        while (seeders.any { it.find(info.infoHash())?.status()?.isSeeding != true }) {
            check(System.currentTimeMillis() < until) { "The senders never got ready" }
            Thread.sleep(50)
        }
        hash = info.infoHash()
    }

    lateinit var hash: org.libtorrent4j.Sha1Hash
    fun sent(): Long = seeders.sumOf { it.find(hash).status().allTimeUpload() }

    /** Everybody goes away. [share] brings others. */
    fun leave() {
        seeders.forEach { runCatching { it.stop() } }
        seeders.clear()
    }

    fun close() {
        leave()
        tracker.stop(0)
    }
}
