package com.surge.dm

import com.surge.dm.engine.youtube.YtDlp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The program that waits with yt-dlp loaded. Everything in it is real; only the pages come from this computer. */
@RunWith(FreshSurge::class)
class HelperTest {
    private lateinit var site: TestSite
    private val usual = YtDlp.helper
    private val patience = YtDlp.patienceMs
    private val ctx get() = App.ctx

    @Before fun setUp() {
        site = TestSite()
        YtDlp.forget(); YtDlp.command = null
        File(ctx.noBackupFilesDir, "youtube").deleteRecursively()
        ctx.getSharedPreferences("youtube", 0).edit().clear().commit()
        YtDlp.helper = { script, program -> usual!!(script, program).apply { environment()["NO_PROXY"] = "*" } }
    }
    @After fun tearDown() { YtDlp.close(); YtDlp.forget(); YtDlp.helper = usual; YtDlp.patienceMs = patience; site.close() }

    private fun ask(path: String, keep: Boolean = false, timeoutMs: Long = 60_000) = runBlocking {
        YtDlp.run(ctx, listOf("--no-warnings", "--print", "%(.{title,url})j", "--", site.base + path), timeoutMs, keep)
    }
    private fun String.name() = JSONObject(this).getString("title").removeSuffix(" (1)")
    private fun waitUntil(ms: Long, check: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (check()) return true; Thread.sleep(20) }
        return check()
    }
    private fun film(path: String, title: String) = site.page(path, "<title>$title</title><video src='/yt/mix.mp4'></video>")

    /** One helper answers one question after the other, also after one that went wrong. */
    @Test fun answers() {
        film("/1", "Ferry"); film("/2", "Fähre ✓"); film("/3", "Third")
        assertEquals("Ferry", ask("/1").single().name())
        val first = YtDlp.staff.single()
        val t = System.currentTimeMillis()
        assertEquals("Fähre ✓", ask("/2", keep = true).single().name())
        assertTrue("${System.currentTimeMillis() - t} ms", System.currentTimeMillis() - t < 1500)
        try { ask("/gone", keep = true); fail() } catch (e: YtDlp.Failed) { assertTrue(e.output, "404" in e.message!!) }
        try { runBlocking { YtDlp.run(ctx, listOf("--no-such-option", "--", site.base)) }; fail() } catch (e: YtDlp.Failed) { assertTrue(e.output, "no such option" in e.output) }
        assertEquals("Third", ask("/3", keep = true).single().name())
        assertEquals("still the same one", first.pid(), YtDlp.staff.single().pid())
    }

    /**
     * YouTube wants some connections to prove that nobody is a robot. Coming back with the id it gave is mostly enough, and
     * it's shown at once for the next videos. If it isn't, that ends after a few tries, and sooner the next time.
     */
    @Test fun comesBackAsTheSameVisitor() {
        val program = java.nio.file.Files.createTempDirectory("surge-visitor").toFile()
        val asked = File(program, "asked"); val plan = File(program, "plan")
        for ((name, text) in mapOf("__init__" to PROGRAM, "version" to "__version__ = '1'", "utils" to "class DownloadCancelled(Exception): pass\nclass DownloadError(Exception): pass", "extractor/__init__" to "", "extractor/youtube/__init__" to YOUTUBE))
            File(program, "yt_dlp/$name.py").apply { parentFile.mkdirs(); writeText(text) }
        YtDlp.helper = { script, _ -> usual!!(script, program) }
        fun watch(id: String) = runBlocking { try { YtDlp.run(ctx, listOf(id), 30_000, keep = true).single() } catch (e: YtDlp.Failed) { e.output.trim() } } to asked.readLines().also { asked.delete() }
        try {
            plan.writeText("open")
            assertEquals("OK" to listOf("a None"), watch("a"))
            assertEquals("nobody asked who we are, so nothing is said", "OK" to listOf("b None"), watch("b"))
            plan.writeText("id3")
            assertEquals("OK" to listOf("c None", "c id3"), watch("c"))
            assertEquals("known from now on", "OK" to listOf("d id3"), watch("d"))
            plan.writeText("nobody")
            assertEquals("Sign in to confirm you\u2019re not a bot" to List(3) { "e id3" }, watch("e"))
            assertEquals("as somebody new, and only once", "Sign in to confirm you\u2019re not a bot" to listOf("f None"), watch("f"))
            plan.writeText("id9")
            assertEquals("with the new id", "OK" to listOf("g id9"), watch("g"))
            plan.writeText("private")
            assertEquals("no reason to ask again", "This video is private" to listOf("h id9"), watch("h"))
            plan.writeText("nobody")
            assertEquals("as often as before", List(3) { "i id9" }, watch("i").second)
        } finally { program.deleteRecursively() }
    }

    /** Getting ready asks nobody anything, and the next question finds the helper there. */
    @Test fun warm() {
        film("/1", "Ferry")
        YtDlp.warm(ctx); YtDlp.warm(ctx)
        assertTrue(waitUntil(20_000) { YtDlp.staff.isNotEmpty() })
        Thread.sleep(300); YtDlp.warm(ctx); Thread.sleep(300)
        val one = YtDlp.staff.single()
        assertEquals(0, site.hits.size)
        ask("/1")
        assertEquals(one.pid(), YtDlp.staff.single().pid())
    }

    @Test fun twoAtOnce() {
        for (i in 1..4) film("/$i", "Film $i")
        site.delayMs = 150
        val all = runBlocking { (1..4).map { i -> async(Dispatchers.IO) { ask("/$i").single().name() } }.awaitAll() }
        assertEquals((1..4).map { "Film $it" }, all)
        assertTrue("${YtDlp.staff.size}", YtDlp.staff.size in 1..2)
    }

    /** Nobody wants the answer any more, or it takes too long: the helper goes, and the next question gets another one. */
    @Test fun stops() {
        film("/1", "Ferry"); ask("/1")
        val old = YtDlp.staff.single()
        site.delayMs = 8_000
        runBlocking {
            val hits = site.hits.size
            val job = launch(Dispatchers.Default) { YtDlp.run(ctx, listOf("--print", "title", "--", site.base + "/1")) }
            assertTrue(waitUntil(5_000) { site.hits.size > hits })
            val t = System.currentTimeMillis()
            job.cancelAndJoin()
            assertTrue("${System.currentTimeMillis() - t} ms", System.currentTimeMillis() - t < 1500)
        }
        assertTrue(waitUntil(1_000) { !old.isAlive })
        site.delayMs = 0
        assertEquals("Ferry", ask("/1").single().name())
    }
    @Test fun takesTooLong() {
        film("/1", "Ferry"); ask("/1")
        val old = YtDlp.staff.single()
        site.delayMs = 5_000
        val t = System.currentTimeMillis()
        try { ask("/1", timeoutMs = 700); fail() } catch (e: YtDlp.Failed) { assertTrue(e.message!!, "Timed out" in e.message!!) }
        assertTrue("${System.currentTimeMillis() - t} ms", System.currentTimeMillis() - t < 2500)
        site.delayMs = 0
        assertTrue(waitUntil(2_000) { !old.isAlive })
        assertEquals("Ferry", ask("/1").single().name())
    }

    /** It can't work on this computer: every question is still answered, by starting yt-dlp for it. */
    @Test fun broken() {
        film("/1", "Ferry")
        var tries = 0
        YtDlp.helper = { _, _ -> tries++; ProcessBuilder("python3", "-I", "-c", "print('hello')") }
        repeat(5) { assertEquals("Ferry", ask("/1").single().name()) }
        assertEquals("not tried forever", 3, tries)
        YtDlp.forget(); tries = 0
        YtDlp.helper = { _, _ -> tries++; ProcessBuilder("/no/such/program") }
        assertEquals("Ferry", ask("/1").single().name()); assertEquals(1, tries)
        assertEquals(0, YtDlp.staff.size)
    }

    /** It ended while it waited, which isn't a reason to do without one. */
    @Test fun endedMeanwhile() {
        film("/1", "Ferry"); ask("/1")
        val old = YtDlp.staff.single(); old.destroyForcibly().waitFor()
        assertEquals("Ferry", ask("/1").single().name())
        assertFalse(old.pid() == YtDlp.staff.single().pid())
    }

    @Test fun leavesWhenNothingComes() {
        YtDlp.patienceMs = 700
        film("/1", "Ferry"); ask("/1")
        val p = YtDlp.staff.single()
        assertTrue(p.isAlive); assertTrue(waitUntil(4_000) { !p.isAlive }); assertEquals(0, YtDlp.staff.size)
    }

    /** Nothing stays behind when Surge ends, whether it says so or not. */
    @Test fun endsWithSurge() {
        film("/1", "Ferry"); ask("/1")
        val p = YtDlp.staff.single()
        YtDlp.close()
        assertTrue(waitUntil(2_000) { !p.isAlive })
        YtDlp.warm(ctx); Thread.sleep(200); assertEquals("none after the end", 0, YtDlp.staff.size)
        YtDlp.forget(); ask("/1")
        val q = YtDlp.staff.single(); q.outputStream.close()
        assertTrue(waitUntil(3_000) { !q.isAlive })
    }

    private companion object {
        /** As much of yt-dlp as the helper touches. */
        val PROGRAM = """
            import sys
            from types import SimpleNamespace
            from . import utils, version
            plugin_dirs = SimpleNamespace(value=[])
            def parse_options(args): return None, SimpleNamespace(plugin_dirs=[]), args[-1:], {}
            class YoutubeDL:
                def __init__(self, params): pass
                def __enter__(self): return self
                def __exit__(self, *a): pass
                def close(self): pass
                def download(self, ids):
                    from .extractor.youtube import YoutubeIE
                    s = YoutubeIE()._extract_player_response('any', ids[0], visitor_data=None)['playabilityStatus']
                    print(s.get('reason') or s['status'], file=sys.stderr if s.get('reason') else sys.stdout)
                    return 1 if s.get('reason') else 0
        """.trimIndent()
        /** Lets in everybody ("open"), or only who comes with the id in the plan. Every answer has a new id. */
        val YOUTUBE = """
            import os
            home = os.path.abspath(__file__).replace(os.sep, '/').split('/yt_dlp/')[0]
            class YoutubeIE:
                answers = 0
                def _extract_player_response(self, client, video_id, visitor_data=None):
                    with open(home + '/asked', 'a') as f: f.write(f'{video_id} {visitor_data}\n')
                    YoutubeIE.answers += 1
                    plan = open(home + '/plan').read()
                    if plan == 'private': s = {'status': 'LOGIN_REQUIRED', 'reason': 'This video is private'}
                    elif plan in ('open', visitor_data): s = {'status': 'OK'}
                    else: s = {'status': 'LOGIN_REQUIRED', 'reason': 'Sign in to confirm you\u2019re not a bot'}
                    return {'playabilityStatus': s, 'responseContext': {'visitorData': f'id{YoutubeIE.answers}'}}
        """.trimIndent()
    }
}
