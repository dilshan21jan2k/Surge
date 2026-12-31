package com.surge.dm

import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.engine.youtube.YtVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

private fun waitUntil(ms: Long, check: () -> Boolean): Boolean {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) { if (check()) return true; Thread.sleep(20) }
    return check()
}

/** YouTube links are asked about the quick way first, and thoroughly if that isn't enough. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QuickLinksTest {
    private lateinit var yt: FakeYtDlp
    private val dir: File by lazy { Files.createTempDirectory("surge-quick").toFile() }
    private val id = "dQw4w9WgXcQ"
    private val steps = ArrayList<String>()

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true, metered = true)
        YtDlp.releases = "http://127.0.0.1:9/release"
        yt = FakeYtDlp(dir).apply { install() }
    }

    @After fun tearDown() { YtDlp.command = null; YtDlp.forget(); YouTube.forgetAll(); dir.deleteRecursively() }

    private fun picture(id: String = "137", h: Int = 1080) = format(id, "https://x/$id?expire=${System.currentTimeMillis() / 1000 + 20_000}", "mp4", "avc1.640028", w = h * 16 / 9, h = h, size = 9000)
    private fun sound(id: String = "140") = format(id, "https://x/$id", "m4a", audio = "mp4a.40.2", size = 900, tbr = 129.0)
    private fun opus() = format("251", "https://x/251", "webm", audio = "opus", size = 800, tbr = 160.0)
    private fun mix() = format("18", "https://x/18", "mp4", "avc1.42001E", "mp4a.40.2", 640, 360, 5, 500.0)
    private fun reply(title: String, vararg f: JSONObject) = listOf(about(title).put("id", id).toString(), JSONArray(f.toList()).toString())
    private fun look(song: Boolean = false, needs: List<String> = emptyList(), of: String = id): YtVideo = runBlocking { YouTube.video(of, song, { steps += it }, needs) }
    /** Q: without the web page, P: with it, T: thorough, O: other players. */
    private val asked: String get() = yt.calls.joinToString("") { when { "player_skip=webpage" in it -> "Q"; "player_skip" in it -> "P"; "web_embedded" in it -> "O"; else -> "T" } }
    private fun quick(out: List<String> = emptyList(), err: String = "") = yt.on("player_skip=webpage", out = out, err = err)
    private fun page(out: List<String> = emptyList(), err: String = "") = yt.on("player_skip=configs", out = out, err = err)
    private fun rest(out: List<String> = emptyList(), err: String = "") = yt.on("watch?v=", out = out, err = err)
    private val bot = "ERROR: [youtube] $id: Sign in to confirm you’re not a bot. Use --cookies"

    @Test fun oneQuestionIsEnough() {
        quick(reply("Quick", picture(), sound(), opus())); rest(reply("Slow", picture(), sound(), opus()))
        assertEquals("Quick", look().title)
        look(); look(song = true)
        assertEquals("Q", asked)
        // Whoever starts yt-dlp directly has to name the player.
        assertTrue(yt.calls[0], "player_client=visionos;" in yt.calls[0])
        assertEquals("nothing is said about a thorough look", 1, steps.size)
    }

    /** YouTube wants to be sure that nobody's a robot: opening the web page first is mostly enough. It's remembered for the next videos. */
    @Test fun suspicious() {
        quick(err = bot); page(reply("With page", picture(), sound(), opus())); rest(reply("Slow", picture()))
        assertEquals("With page", look().title)
        assertEquals("QP", asked)
        look(of = "BBBBBBBBBBB")
        assertEquals("QPP", asked)
    }

    @Test fun notForEveryVideo() {
        quick(err = "ERROR: [youtube] $id: This video is not available"); rest(reply("For children", picture(), sound(), opus()))
        assertEquals("For children", look().title)
        assertEquals("QT", asked)
        assertEquals(2, steps.size)
    }

    /** The quick answer lacks something that videos usually have: the thorough one may know more. If it fails, the quick one has to do. */
    @Test fun notMuch() {
        quick(reply("Quick", mix())); rest(reply("Thorough", picture(), sound(), opus()))
        assertEquals("Thorough", look().title); assertEquals("QT", asked)
        YouTube.forgetAll()
        File(dir, "rules.json").writeText("[]")
        yt = FakeYtDlp(dir)
        quick(reply("Quick", mix())); rest(err = bot)
        assertEquals("Quick", look().title)
        assertEquals("QTQTO", asked)
    }

    @Test fun nobodyKnows() {
        quick(err = "ERROR: [youtube] $id: Private video"); rest(err = "ERROR: [youtube] $id: Private video. Sign in if you've been granted access")
        try { look(); fail() } catch (e: FatalDownloadException) { assertEquals("This video is private.", e.message) }
        assertEquals("QT", asked)
    }

    /** A download goes on with the version it began with, even if only the thorough way knows that. */
    @Test fun versionsThatAreNeeded() {
        quick(reply("Quick", picture(), sound(), opus())); rest(reply("Thorough", picture(), sound(), opus(), sound("258")))
        assertEquals("Quick", look().title)
        assertEquals("Quick", look(needs = listOf("137", "140")).title)
        assertEquals("Q", asked)
        assertEquals("Thorough", look(needs = listOf("137", "258")).title)
        assertEquals("QT", asked)
        YouTube.forgetAll()
        assertEquals("Thorough", look(needs = listOf("137", "258")).title)
        assertEquals("QTQT", asked)
        // There is no better answer than that one: it isn't asked for again and again.
        assertEquals("Thorough", look(needs = listOf("999")).title)
        assertEquals("QTQT", asked)
    }

    /** Links that never worked don't come from the quick way a second time. Links that ran out do. */
    @Test fun linksThatDontWork() {
        quick(reply("Quick", picture(), sound(), opus())); rest(reply("Thorough", picture(), sound(), opus()))
        look(); YouTube.forget(id); look()
        assertEquals("QQ", asked)
        YouTube.forget(id, never = true)
        assertEquals("Thorough", look().title)
        assertEquals("QQT", asked)
        YouTube.forget(id)
        look()
        assertEquals("QQTQ", asked)
    }
}

/** The helper that stays ready with yt-dlp loaded, here with a small program in yt-dlp's place. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HelperTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val home by lazy { File(app.noBackupFilesDir, "youtube") }
    private val program by lazy { File(home, "yt-dlp") }
    private val calls get() = File(home, "calls").takeIf { it.exists() }?.readLines().orEmpty().map { it.split(' ', limit = 2) }

    @Before fun setUp() {
        YtDlp.forget()
        home.deleteRecursively(); File(program, "yt_dlp").mkdirs()
        app.getSharedPreferences("youtube", 0).edit().clear().commit()
        File(program, "__main__.py").writeText("import yt_dlp\nyt_dlp.main()\n")
        File(program, "yt_dlp/__init__.py").writeText(PROGRAM)
        YtDlp.command = { _, folder -> ProcessBuilder("python3", "-I", folder.path, "--always") }
    }

    @After fun tearDown() { YtDlp.patience = 4 * 60_000L; YtDlp.command = null; YtDlp.forget(); home.deleteRecursively() }

    private fun ask(vararg a: String, ms: Long = 20_000) = runBlocking { YtDlp.run(app, a.toList(), ms) }
    private fun runs(pid: String) = File("/proc/$pid/stat").let { f -> runCatching { f.readText().substringAfterLast(") ")[0] != 'Z' }.getOrDefault(false) }

    @Test fun oneForAllQuestions() {
        val first = ask("say", "Grüße, 東京 \"quoted\"\nnext")
        assertEquals(listOf("Grüße, 東京 \"quoted\"", "next"), first)
        assertEquals("visionos", ask("say", "@quick").single())
        val long = "x".repeat(700_000)
        assertEquals(long, ask("long").single())
        // The same program answered, with the fixed options in front.
        assertEquals(1, calls.map { it[0] }.distinct().size)
        assertTrue(calls[0][1], calls[0][1].startsWith("--always --ignore-config --no-plugin-dirs --cache-dir "))
    }

    /** What yt-dlp says when something is wrong comes back the way it does without a helper, and the helper goes on. */
    @Test fun trouble() {
        for ((kind, words) in listOf("error" to "ERROR: no such video", "raise" to "ValueError: oops", "words" to "ERROR: in words", "nothing" to "yt-dlp stopped (code 0)"))
            try { ask(kind); fail(kind) } catch (e: YtDlp.Failed) { assertTrue(kind + ": " + e.output, words in e.output) }
        assertEquals(listOf("some"), ask("partly"))
        assertEquals(1, calls.map { it[0] }.distinct().size)
    }

    /** Closing the add window ends the helper at once, and the program it was waiting for. */
    @Test fun stops() = runBlocking<Unit> {
        ask("say", "a")
        val job = launch(Dispatchers.Default) { YtDlp.run(app, listOf("child")) }
        val mark = File(home, "child")
        assertTrue(waitUntil(10_000) { mark.exists() && mark.readText().endsWith("\n") })
        val child = mark.readText().trim(); val helper = calls[0][0]
        assertTrue(runs(child) && runs(helper))
        val t = System.currentTimeMillis()
        job.cancelAndJoin()
        assertTrue("${System.currentTimeMillis() - t}", System.currentTimeMillis() - t < 1_000)
        assertTrue(waitUntil(2_000) { !runs(child) && !runs(helper) })
        assertEquals(listOf("b"), ask("say", "b"))
    }

    @Test fun takesTooLong() {
        val t = System.currentTimeMillis()
        try { ask("child", ms = 1_500); fail() } catch (e: YtDlp.Failed) { assertTrue(e.output, "Timed out" in e.output) }
        assertTrue(System.currentTimeMillis() - t < 4_000)
        assertTrue(waitUntil(2_000) { !runs(calls[0][0]) })
        assertEquals(listOf("b"), ask("say", "b"))
    }

    /**
     * The program can end before the cancellation gets to the thread that reads from it. That is no trouble with the
     * program: it must not be asked again, nor count as broken. Seen on a very slow Android.
     */
    @Test fun endsBeforeTheCancellation() = runBlocking<Unit> {
        var ended = java.util.concurrent.CountDownLatch(1)
        val stop = { ended.countDown(); Thread.sleep(150) }
        val read = { ended.await(); throw java.io.IOException("read interrupted") }
        // Does everything at once, so the end of the program always comes first.
        val eager = java.util.concurrent.Executor { it.run() }.asCoroutineDispatcher()
        withContext(eager) { try { YtDlp.finish(200, stop, read); fail() } catch (e: YtDlp.Failed) { assertTrue("Timed out" in e.output) } }
        ended = java.util.concurrent.CountDownLatch(1)
        var end: Throwable? = null
        val job = launch(eager) { try { YtDlp.finish(20_000, stop, read) } catch (e: Throwable) { end = e; throw e } }
        delay(200); job.cancelAndJoin()
        assertTrue("$end", end is kotlinx.coroutines.CancellationException)
        // The same with real helpers: none of them was broken.
        ask("say", "a")
        repeat(3) { try { ask("child", ms = 400); fail() } catch (_: YtDlp.Failed) { } }
        assertEquals(0, YtDlp.failures); assertEquals(listOf("b"), ask("say", "b"))
    }

    /** Android ends programs that wait when it needs their memory. */
    @Test fun endedMeanwhile() {
        ask("say", "a")
        ProcessBuilder("kill", "-9", calls[0][0]).start().waitFor()
        assertEquals(listOf("b"), ask("say", "b"))
        assertNotEquals(calls[0][0], calls[1][0])
        // And in the middle of a question it's asked again.
        assertEquals(listOf("at last"), ask("dieonce"))
    }

    /** If a new yt-dlp doesn't get along with the helper, it's started for every question. */
    @Test fun withoutHelper() {
        File(program, "yt_dlp/__init__.py").writeText("import sys\nif 'helper' in sys.argv[0]: raise ImportError('new here')\n$PROGRAM")
        assertEquals(listOf("a"), ask("say", "a"))
        assertEquals(listOf("visionos"), ask("say", "@quick"))
        assertEquals(2, calls.map { it[0] }.distinct().size)
    }

    /**
     * YouTube asks some connections to prove that nobody is a robot. Coming back with the id it gave is mostly enough,
     * and it's enough for the next videos too. If not, the helper gives up after a while, and sooner the next time.
     */
    @Test fun comesBack() {
        val site = File(program, "yt_dlp/extractor/youtube").apply { mkdirs() }
        File(site.parentFile, "__init__.py").writeText(""); File(site, "__init__.py").writeText(YOUTUBE)
        val asked = File(home, "asked"); val plan = File(home, "plan")
        fun asked() = asked.readLines().also { asked.delete() }
        plan.writeText("open")
        assertEquals("OK by someone", ask("watch", "a").single()); assertEquals("OK by someone", ask("watch", "b").single())
        assertEquals("nobody asked who we are, so nothing is said", listOf("a None", "b None"), asked())
        plan.writeText("id3")
        assertEquals("OK by someone", ask("watch", "c").single())
        assertEquals(listOf("c None", "c id3"), asked())
        ask("watch", "d"); assertEquals("known from now on", listOf("d id3"), asked())
        plan.writeText("id8")
        assertEquals("an id that isn't good any more", "OK by someone", ask("watch", "e").single())
        assertEquals(listOf("e id3", "e id3", "e id3", "e id8"), asked())
        plan.writeText("nobody")
        assertEquals("LOGIN_REQUIRED by someone", ask("watch", "f").single())
        assertEquals(List(3) { "f id8" } + List(3) { "f id12" }, asked())
        ask("watch", "g"); assertEquals(listOf("g None", "g id16"), asked())
        plan.writeText("open")
        assertEquals("OK by someone", ask("watch", "h").single()); assertEquals(listOf("h None"), asked())
    }

    @Test fun warm() {
        YtDlp.warm(app)
        val mark = File(home, "loaded")
        assertTrue(waitUntil(10_000) { mark.exists() })
        YtDlp.warm(app); YtDlp.warm(app); Thread.sleep(400)
        assertEquals("one is enough", 1, mark.readLines().size)
        ask("say", "a")
        assertEquals(mark.readLines().single(), calls.single()[0])
    }

    /** It doesn't take up memory for long, and goes at once when the phone runs out of it. */
    @Test fun goesAway() {
        YtDlp.patience = 700
        ask("say", "a"); Thread.sleep(400); ask("say", "b"); Thread.sleep(400)
        val pid = calls[0][0]
        assertTrue("the wait starts again with every question", runs(pid)); assertEquals(pid, calls[1][0])
        assertTrue(waitUntil(3_000) { !runs(pid) })
        YtDlp.patience = 60_000
        ask("say", "c")
        val next = calls[2][0]
        assertTrue(runs(next)); app.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertTrue(waitUntil(3_000) { !runs(next) })
    }

    @Test fun twoAtOnce() = runBlocking<Unit> {
        val t = System.currentTimeMillis()
        val all = (1..4).map { async(Dispatchers.Default) { YtDlp.run(app, listOf("wait", "$it")) } }.map { it.await().single() }
        assertEquals(listOf("1", "2", "3", "4"), all)
        assertEquals(2, calls.map { it[0] }.distinct().size)
        assertTrue(System.currentTimeMillis() - t >= 1_200)
        assertFalse(calls.map { it[0] }.any { !runs(it) })
    }

    companion object {
        /** Lets in everybody ("open"), or only who comes with the id in the plan. Every refusal has a new id. */
        private val YOUTUBE = """
            import os
            home = os.environ['TMPDIR'] and os.path.dirname(os.path.abspath(__file__)).split('/yt-dlp/')[0]
            class YoutubeIE:
                answers = 0
                def _extract_player_response(self, client, video_id, visitor_data=None):
                    with open(home + '/asked', 'a') as f: f.write(f'{video_id} {visitor_data}\n')
                    YoutubeIE.answers += 1
                    plan = open(home + '/plan').read()
                    good = plan == 'open' or visitor_data == plan
                    return {'playabilityStatus': {'status': 'OK'} if good else {'status': 'LOGIN_REQUIRED', 'reason': 'Sign in to confirm you\u2019re not a bot'},
                            'responseContext': {'visitorData': f'id{YoutubeIE.answers}'}, 'videoDetails': {'author': 'someone'}}
                def _real_extract(self, url):
                    return {'status': self._extract_player_response('visionos', video_id=url, visitor_data=None)['playabilityStatus']['status']}
        """.trimIndent() + "\n"
        private val PROGRAM = """
            import os, subprocess, sys, time
            home = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
            with open(home + '/loaded', 'a') as f: f.write(str(os.getpid()) + '\n')
            def main(argv=None):
                args = sys.argv[1:] if argv is None else argv
                with open(home + '/calls', 'a') as f: f.write(str(os.getpid()) + ' ' + ' '.join(args).replace('\n', ' ') + '\n')
                what, rest = args[5], args[6:]
                if what == 'say': print(rest[0])
                elif what == 'long': print('x' * 700000)
                elif what == 'watch':
                    from yt_dlp.extractor.youtube import YoutubeIE
                    i = YoutubeIE()._real_extract(rest[0]); print(i['status'], 'by', i.get('uploader'))
                elif what == 'wait': time.sleep(0.6); print(rest[0])
                elif what == 'error': sys.stderr.write('ERROR: no such video\n'); sys.exit(1)
                elif what == 'raise': raise ValueError('oops')
                elif what == 'words': sys.exit('ERROR: in words')
                elif what == 'partly': print('some'); sys.exit(1)
                elif what == 'dieonce':
                    if not os.path.exists(home + '/died'): open(home + '/died', 'w').close(); os._exit(3)
                    print('at last')
                elif what == 'child':
                    p = subprocess.Popen(['sleep', '60'])
                    with open(home + '/child', 'w') as f: f.write(str(p.pid) + '\n')
                    p.wait()
                sys.exit(0)
        """.trimIndent() + "\n"
    }
}
