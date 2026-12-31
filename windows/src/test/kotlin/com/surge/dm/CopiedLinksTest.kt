package com.surge.dm

import com.surge.dm.data.Category
import com.surge.dm.data.Prefs
import com.surge.dm.engine.CopiedLinks
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.Notifier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What Surge offers after something was copied, and above all what it keeps quiet about. */
@RunWith(FreshSurge::class)
class CopiedLinksTest {
    private val hash = "0123456789abcdef0123456789abcdef01234567"

    @Before fun fresh() { Prefs.watchCopied.set(true); Notifier.closeCopied() }
    @After fun quiet() { Notifier.closeCopied(); Prefs.watchCopied.set(true) }

    private fun kind(link: String) = CopiedLinks.read(link)?.kind

    @Test fun offersWhatCanBeDownloaded() {
        assertEquals(Category.ARCHIVE, kind("https://example.com/files/big.zip"))
        assertEquals("My file 1.zip", CopiedLinks.read("  https://example.com/My%20file%201.zip?token=1#x\r\n")!!.name)
        assertEquals("a+b.zip", CopiedLinks.read("https://example.com/a+b.zip")!!.name)
        assertEquals(Category.TORRENT, kind("https://example.com/linux.torrent"))
        assertEquals(Category.TORRENT, kind("magnet:?xt=urn:btih:$hash&dn=Linux"))
        assertEquals("Linux", CopiedLinks.read("magnet:?xt=urn:btih:$hash&dn=Linux")!!.name)
        assertEquals(Category.VIDEO, kind("https://www.youtube.com/watch?v=aqz-KE-bpKQ"))
        assertEquals(Category.VIDEO, kind("https://youtu.be/aqz-KE-bpKQ"))
        for (u in listOf("https://www.facebook.com/share/r/1AAzYRTFf1/", "https://web.facebook.com/share/v/1QnFw7XE6X/", "https://www.facebook.com/reel/123")) assertEquals(u, Category.VIDEO, kind(u))
        assertEquals(Category.MUSIC, kind("https://music.youtube.com/watch?v=aqz-KE-bpKQ"))
        assertEquals(Category.MUSIC, kind("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC"))
        assertTrue(CopiedLinks.read("https://open.spotify.com/album/4uLU6hMCjMI75M1A2tKUQC")!!.many)
        assertTrue(CopiedLinks.read("https://www.youtube.com/playlist?list=PLabcdefghijk")!!.many)
    }

    @Test fun staysQuietAboutEverythingElse() {
        for (t in listOf(
            "", "hello", "example.com/file.zip", "https://", "https://example.com/", "https://example.com/news/today.html", "https://example.com/picture.jpg",
            "Look at https://example.com/big.zip", "https://example.com/a.zip\nhttps://example.com/b.zip", "http://localhost/a.zip", "http://127.0.0.1:8000/a.zip",
            "https://www.youtube.com/", "https://open.spotify.com/", "magnet:?dn=nothing", "C:\\Users\\me\\big.zip", "file:///C:/big.zip", "https://example.com/" + "a".repeat(9000) + ".zip",
        )) assertNull(t.take(60), CopiedLinks.read(t))
    }

    @Test fun asksOnceAndStartsNothing() {
        val link = "https://example.com/big.zip"
        CopiedLinks.look(link, null, now = 1_000_000)
        CopiedLinks.look(link, null, now = 1_000_500)
        val asked = Notifier.notices.value.filter { it.link != null }
        assertEquals(1, asked.size)
        assertEquals(link, asked[0].link!!.url)
        assertTrue("nothing starts by itself", DownloadEngine.idle)
    }

    @Test fun neitherWhenSwitchedOffNorForWhatSurgeCopied() {
        CopiedLinks.look("https://example.com/own.zip", "https://example.com/own.zip")
        Prefs.watchCopied.set(false)
        CopiedLinks.look("https://example.com/other.zip", null)
        assertTrue(Notifier.notices.value.none { it.link != null })
    }
}
