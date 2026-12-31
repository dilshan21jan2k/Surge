package com.surge.dm

import com.sun.net.httpserver.HttpServer
import com.surge.dm.engine.Http
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.TorrentLink
import com.surge.dm.util.normalizeMagnet
import com.surge.dm.util.parseMagnet
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.zip.GZIPOutputStream

/** Links to .torrent files, the way torrent sites actually serve them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TorrentLinkTest {
    private lateinit var server: HttpServer
    private val torrent = "d8:announce30:udp://tracker.example:1337/ann4:infod6:lengthi5e4:name5:a.txt12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaaee".toByteArray()
    private val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Some+Film"

    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun route(path: String, code: Int, type: String?, body: ByteArray, headers: Map<String, String> = emptyMap()) =
            server.createContext(path) { ex ->
                type?.let { ex.responseHeaders.add("Content-Type", it) }
                headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
                ex.sendResponseHeaders(code, if (body.isEmpty()) -1 else body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        route("/plain.torrent", 200, "application/x-bittorrent", torrent)
        route("/download.php", 302, null, ByteArray(0), mapOf("Location" to magnet))
        route("/hop", 301, null, ByteArray(0), mapOf("Location" to "/download.php"))
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(torrent) } }.toByteArray()
        route("/gzipped.torrent", 200, "application/x-bittorrent", gz)
        route("/login", 200, "text/html; charset=utf-8", "<!DOCTYPE html><html><body>Sign in</body></html>".toByteArray())
        route("/magnet.txt", 200, "text/plain", "$magnet\n".toByteArray())
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    @Test
    fun plainTorrentFile() {
        val got = Http.fetchTorrent(RequestSpec("$base/plain.torrent"))
        assertArrayEquals(torrent, (got as TorrentLink.File).bytes)
    }

    @Test
    fun redirectToMagnetLinkIsFollowed() {
        assertEquals(TorrentLink.Magnet(magnet), Http.fetchTorrent(RequestSpec("$base/download.php")))
        assertEquals(TorrentLink.Magnet(magnet), Http.fetchTorrent(RequestSpec("$base/hop")))
    }

    @Test
    fun gzippedTorrentIsUnpacked() {
        val got = Http.fetchTorrent(RequestSpec("$base/gzipped.torrent"))
        assertArrayEquals(torrent, (got as TorrentLink.File).bytes)
    }

    @Test
    fun magnetLinkSentAsText() {
        assertEquals(TorrentLink.Magnet(magnet), Http.fetchTorrent(RequestSpec("$base/magnet.txt")))
    }

    @Test
    fun webPageGivesAClearMessage() {
        try {
            Http.fetchTorrent(RequestSpec("$base/login"))
            fail("expected an error")
        } catch (e: Exception) {
            assertTrue(e.message, e.message!!.contains("web page"))
        }
    }

    @Test
    fun magnetCopiedFromHtmlKeepsItsTrackers() {
        val raw = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&amp;dn=My Film&amp;tr=udp%3A%2F%2Fa%3A1&amp;amp;tr=udp%3A%2F%2Fb%3A2\n"
        val clean = normalizeMagnet(raw)
        assertEquals("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=My%20Film&tr=udp%3A%2F%2Fa%3A1&tr=udp%3A%2F%2Fb%3A2", clean)
        assertEquals(2, parseMagnet(clean)!!.trackers)
        assertEquals("My Film", parseMagnet(clean)!!.name)
        assertEquals(clean, normalizeMagnet(clean))
        assertEquals("https://x.org/a b", normalizeMagnet(" https://x.org/a b "))
    }
}
