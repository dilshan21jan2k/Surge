package com.surge.dm

import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.grab.HiddenBrowser
import com.surge.dm.engine.grab.Seen
import com.surge.dm.engine.grab.Why
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The browser behind the window, with a real one. */
@RunWith(FreshSurge::class)
class HiddenBrowserTest {
    private lateinit var site: TestSite
    private lateinit var other: TestSite
    private val folder = File(System.getProperty("java.io.tmpdir"), "surge-browser-${System.nanoTime()}")

    @Before fun setUp() {
        HiddenBrowser.path = File("/opt/pw-browsers/chromium"); HiddenBrowser.extra = arrayOf("--no-sandbox", "--no-proxy-server")
        assumeTrue(HiddenBrowser.program()!!.exists())
        site = TestSite(); other = TestSite()
    }
    @After fun tearDown() { site.close(); other.close(); folder.deleteRecursively() }

    private fun visit(spec: RequestSpec, b: HiddenBrowser = HiddenBrowser(folder)) = runBlocking { b.visit(spec).toList() }

    @Test(timeout = 60_000) fun seesWhatThePageLoads() {
        site.page("/", """<title>Boats</title><body><video id=v muted></video><script>
            document.cookie='pass=42';
            setTimeout(function(){ document.getElementById('v').src='/film/one.mp4?token=1'; fetch('/api/list'); }, 300);
            setTimeout(function(){ alert('hello'); window.open('/advert'); location.href='${other.base.replace("127.0.0.1", "localhost")}/away'; }, 800);
            setTimeout(function(){ var a=document.createElement('a'); a.href='/get/file'; a.click(); }, 1500);
            setTimeout(function(){ location.href='magnet:?xt=urn:btih:0123456789012345678901234567890123456789'; }, 2500);
            </script><iframe src="${other.base.replace("127.0.0.1", "localhost")}/player"></iframe></body>""")
        site.page("/api/list", """{"file":"/x"}""", "application/json")
        site.file("/get/file", ByteArray(500), headers = mapOf("Content-Disposition" to "attachment; filename=\"boats.zip\""))
        other.page("/player", "<body><script>fetch('/hls/master.m3u8')</script></body>")
        other.page("/hls/master.m3u8", "#EXTM3U", "application/vnd.apple.mpegurl")
        val b = HiddenBrowser(folder)
        val all = visit(RequestSpec(site.base + "/", cookies = "mine=1", referer = "https://example.org/"), b)
        val links = all.filterIsInstance<Seen.Link>()
        assertTrue("the player's film", links.any { it.url == site.base + "/film/one.mp4?token=1" && it.why == Why.MEDIA })
        assertTrue("in a frame of another site", links.any { it.url.endsWith("/hls/master.m3u8") })
        assertTrue("a download the page started", links.any { it.url == site.base + "/get/file" && it.why == Why.BUTTON && it.name == "boats.zip" })
        assertTrue("a magnet link", links.any { it.url.startsWith("magnet:") })
        assertTrue("the page itself", all.any { it is Seen.Html && it.main && "Boats" in it.html })
        assertTrue("not led away", other.hits.none { it.path == "/away" })
        assertTrue("no new windows", site.hits.none { it.path == "/advert" })
        val first = site.hits.first { it.path == "/" }
        assertTrue("" + first.headers["cookie"], first.headers["cookie"]!!.contains("mine=1"))
        assertTrue("" + first.headers["referer"], first.headers["referer"]!!.startsWith("https://example.org"))
        assertFalse("doesn't say it is hidden", site.hits.any { "headless" in it.headers["user-agent"].orEmpty().lowercase() })
        assertEquals(first.headers["user-agent"], b.userAgent)
        assertTrue("cookies of the page: ${b.cookies(site.base + "/film/one.mp4")}", b.cookies(site.base + "/film/one.mp4").orEmpty().contains("pass=42"))
        // Nothing stays behind.
        val until = System.currentTimeMillis() + 8_000
        while (folder.list()!!.isNotEmpty() && System.currentTimeMillis() < until) Thread.sleep(50)
        assertEquals(0, folder.list()!!.size)
        assertTrue("no process either", ProcessHandle.current().descendants().noneMatch { it.isAlive })
    }

    @Test(timeout = 60_000) fun givesTheLoginOnlyToTheSite() {
        val got = java.util.concurrent.CopyOnWriteArrayList<String?>()
        site.refuse = { ex -> val a = ex.requestHeaders.getFirst("Authorization"); if (ex.requestURI.path == "/") { got += a; if (a == null) { ex.responseHeaders.add("WWW-Authenticate", "Basic realm=x"); 401 } else null } else null }
        site.page("/", "<title>In</title><body><p>${"Some words. ".repeat(30)}</p><a href=/a.zip>a</a><iframe src='${other.base.replace("127.0.0.1", "localhost")}/secret'></iframe></body>")
        val asked = java.util.concurrent.CopyOnWriteArrayList<String?>()
        other.refuse = { ex -> asked += ex.requestHeaders.getFirst("Authorization"); ex.responseHeaders.add("WWW-Authenticate", "Basic realm=y"); 401 }
        val all = visit(RequestSpec(site.base + "/", user = "me", pass = "word"))
        assertTrue(all.any { it is Seen.Html && "a.zip" in it.html })
        assertEquals("Basic " + java.util.Base64.getEncoder().encodeToString("me:word".toByteArray()), got.last())
        assertTrue("not to others", asked.isNotEmpty() && asked.all { it == null })
    }
}
