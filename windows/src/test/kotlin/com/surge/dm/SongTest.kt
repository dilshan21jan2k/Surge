package com.surge.dm

import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.SoundFormat
import com.surge.dm.data.Status
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.grab.Grab
import com.surge.dm.engine.grab.GrabResult
import com.surge.dm.engine.grab.Grabber
import com.surge.dm.engine.stream.Mp3File
import com.surge.dm.engine.stream.Mp4
import com.surge.dm.engine.stream.OpusFile
import com.surge.dm.engine.stream.Tags
import com.surge.dm.engine.youtube.Song
import com.surge.dm.engine.youtube.Spotify
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.engine.youtube.YtMusic
import com.surge.dm.ui.SoundChoice
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import kotlin.math.abs

/** Gives [site] and [yt] the real answers of Spotify and YouTube Music for "Never Gonna Give You Up". The pages in resources/streams/songs are theirs, shortened. */
internal fun songSite(site: TestSite, yt: FakeYtDlp) {
    fun saved(n: String) = File(TestSite.STREAMS, "songs/$n").readText().replace("https://yt3.googleusercontent.com", site.base + "/yt3")
    site.file("/yt3/eC9DfRcYSk4FE-fvDCJSu_4xsKdVMKxwmFTYFZwP8OqB7R4TKxAjKoR-Kp1lXeRi2WddPFYulSte4eW-=w544-h544-l90-rj", File(TestSite.STREAMS, "songs/cover.jpg").readBytes(), "image/jpeg")
    YtMusic.web = site.base; YtMusic.forget()
    Spotify.web = site.base + "/spotify"; Spotify.forgetAll()
    for ((path, page) in mapOf("track/4PTG3Z6ehGkBFwjybzWkR8" to "track", "album/6eUW0wxWtzkFdaEFsTJto6" to "album", "artist/0gxyHStUsqpMadRV0Di1Qt" to "top", "playlist/37i9dQZF1DXcBWIGoYBM5M" to "hits", "track/0000000000000000000404" to "unknown", "track/0000000000000000000403" to "closed"))
        site.page("/spotify/embed/$path", saved("$page.html").replace("BASE", site.base))
    site.page("/spotify/track/4PTG3Z6ehGkBFwjybzWkR8", "<head><meta property=\"og:description\" content=\"Rick Astley · Whenever You Need Somebody · Song · 1987\"/></head>")
    site.ask = { path, q ->
        val o = JSONObject(q)
        when {
            path.endsWith("/search") -> if ("Never Gonna" in o.getString("query")) saved("rick.json") else "{}"
            path.endsWith("/next") -> if (o.getString("videoId") == "lYBUbBu4W08") saved("next.json") else "{}"
            path.endsWith("/browse") -> if (o.getString("browseId").startsWith("MPREb")) saved("album.json") else saved("artist.json")
            else -> null
        }
    }
    YouTube.forget("lYBUbBu4W08")
    fun f(id: String, file: String, ext: String, codec: String, kbps: Double) = format(id, "${site.base}/songs/$file", ext, audio = codec, size = File(TestSite.STREAMS, "songs/$file").length(), tbr = kbps)
    yt.video("lYBUbBu4W08", about("Never Gonna Give You Up", "Rick Astley", 7.0),
        f("139", "high.m4a", "m4a", "mp4a.40.5", 48.9), f("249", "low.webm", "webm", "opus", 48.5), f("250", "low.webm", "webm", "opus", 64.3), f("140", "high.m4a", "m4a", "mp4a.40.2", 129.6), f("251", "high.webm", "webm", "opus", 129.1))
}

@RunWith(FreshSurge::class)
class SongTest {
    private lateinit var site: TestSite
    private lateinit var yt: FakeYtDlp
    private val dir: File by lazy { Files.createTempDirectory("surge-song").toFile() }
    private val rick = "https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8"
    private fun sample(n: String) = File(TestSite.STREAMS, "songs/$n")

    @Before fun setUp() {
        NetworkMonitor.setForTests(online = true, metered = true)
        Prefs.retries.set(1); Prefs.autoRetry.set(false); Prefs.speedLimitKb.set(0); Prefs.maxConcurrent.set(3)
        site = TestSite()
        yt = FakeYtDlp(File(dir, "yt").apply { mkdirs() }).apply { install() }
        Mp3File.decoder = { com.surge.dm.engine.stream.MediaSamples(it) }
        songSite(site, yt)
    }

    @After fun tearDown() {
        DownloadStore.items.value.forEach { DownloadEngine.delete(it.id, deleteFile = true) }
        val end = System.currentTimeMillis() + 10_000
        while (DownloadEngine.running > 0 && System.currentTimeMillis() < end) Thread.sleep(20)
        site.close(); YtDlp.command = null; YtDlp.forget()
        dir.deleteRecursively()
    }

    private fun finish(id: Long, status: Status = Status.COMPLETED): DownloadItem {
        val end = System.currentTimeMillis() + 40_000
        while (DownloadStore.get(id)!!.status !in setOf(Status.COMPLETED, Status.FAILED) && System.currentTimeMillis() < end) Thread.sleep(20)
        return DownloadStore.get(id)!!.also { assertEquals(it.error, status, it.status) }
    }
    private fun add(link: String, f: SoundFormat, kbps: Int, name: String = "") = DownloadEngine.addStream(RequestSpec(link), YouTube.song(f, kbps, 0.0), name, dir.path + "/out", 4)
    private fun grab(url: String): Grab = runBlocking { Grabber(RequestSpec(url), null).run().toList().filterIsInstance<GrabResult.Page>().last().grab }
    private fun why(what: suspend () -> Unit): String = try { runBlocking { what() }; fail("no error"); "" } catch (e: FatalDownloadException) { e.message!! }

    // ── The files ──

    private val tags get() = Tags("Déjà vu 夜", listOf("Beyoncé", "JAY-Z"), "B'Day", "2006", sample("cover.jpg").readBytes())

    private fun check(f: File, seconds: Double = 7.0): Map<String, String> {
        assertEquals("", Probe.complaints(f))
        val t = Probe.tags(f)
        println("${f.name} ${f.length()} $t")
        assertEquals("Déjà vu 夜", t["title"]); assertTrue(t["artist"]!!, "Beyoncé" in t["artist"]!! && "JAY-Z" in t["artist"]!!)
        assertEquals("B'Day", t["album"]); assertEquals("2006", t["date"]); assertEquals("mjpeg 64x64", t["picture"])
        assertTrue(t["duration"], abs(t["duration"]!!.toDouble() - seconds) < 0.06)
        return t
    }

    @Test fun opusFile() {
        assumeTrue(Probe.installed)
        for (n in listOf("high", "low")) {
            val f = File(dir, "$n.opus")
            var last = 0f
            OpusFile.write(sample("$n.webm"), f, tags) { last = it }
            assertEquals(1f, last)
            assertEquals("opus", check(f)["codec"])
            assertEquals("Not one packet changed", Probe.packets(sample("$n.webm")), Probe.packets(f))
        }
        // A big cover needs several pages, and without details it still plays.
        val big = ByteArray(300_000) { (it * 31).toByte() }.also { sample("cover.jpg").readBytes().copyInto(it) }
        File(dir, "big.opus").let { OpusFile.write(sample("low.webm"), it, Tags("x", listOf("y"), cover = big)); assertEquals("mjpeg 64x64", Probe.tags(it)["picture"]); assertEquals("", Probe.complaints(it)) }
        File(dir, "plain.opus").let { OpusFile.write(sample("low.webm"), it, null); assertEquals("", Probe.complaints(it)) }
        // Cut off in the middle: what is there still plays.
        val half = File(dir, "half.webm").apply { writeBytes(sample("high.webm").readBytes().let { it.copyOf(it.size / 2) }) }
        File(dir, "half.opus").let { OpusFile.write(half, it, null); assertEquals("", Probe.complaints(it)); assertTrue(Probe.tags(it)["duration"]!!.toDouble() in 3.0..4.0) }
        for (bad in listOf(sample("high.m4a"), File(TestSite.STREAMS, "yt/v.webm"))) try { OpusFile.write(bad, File(dir, "bad"), null); fail() } catch (_: com.surge.dm.engine.stream.CantRepackException) { }
    }

    @Test fun packetLengths() {
        fun p(kind: Int, count: Int, vararg more: Int) = byteArrayOf((kind shl 3 or count).toByte()) + more.map { it.toByte() }
        assertEquals(960, OpusFile.samples(p(31, 0))); assertEquals(1920, OpusFile.samples(p(31, 1))); assertEquals(1920, OpusFile.samples(p(31, 2)))
        assertEquals(120 * 5, OpusFile.samples(p(16, 3, 0xC5))); assertEquals(2880, OpusFile.samples(p(3, 0))); assertEquals(480, OpusFile.samples(p(12, 0))); assertEquals(960, OpusFile.samples(p(15, 0)))
    }

    @Test fun m4aFile() {
        assumeTrue(Probe.installed)
        val f = File(dir, "a.m4a")
        Mp4.repack(listOf(sample("high.m4a")), f, soundOnly = true, tags)
        assertEquals("aac", check(f)["codec"])
        assertEquals(Probe.packets(sample("high.m4a")), Probe.packets(f))
    }

    @Test fun mp3File() {
        assumeTrue(Probe.installed)
        for (kbps in SoundFormat.MP3.rates) {
            val f = File(dir, "$kbps.mp3")
            Mp3File.write(sample("high.webm"), f, kbps, tags)
            val t = check(f)
            assertEquals("mp3", t["codec"]); assertEquals("${kbps * 1000}", t["kbps"]); assertEquals("48000", t["rate"])
        }
        // It's the same tune: 440 Hz on the left and 660 Hz on the right.
        val s = Probe.sound(File(dir, "192.mp3"), 48_000, 2)
        fun tone(hz: Int, side: Int): Double { var a = 0.0; var b = 0.0; val n = 48_000; for (i in 0 until n) { val v = s[(i + 96_000) * 2 + side] / 32768.0; val w = 2 * Math.PI * hz * i / 48_000; a += v * Math.sin(w); b += v * Math.cos(w) }; return Math.hypot(a, b) * 2 / n }
        assertEquals(0.3, tone(440, 0), 0.02); assertEquals(0.3, tone(660, 1), 0.02); assertEquals(0.0, tone(660, 0), 0.02)
        // Mono and other rates.
        for ((rate, channels) in listOf(44_100 to 1, 44_100 to 2, 24_000 to 2, 48_000 to 6)) {
            Mp3File.decoder = { TestSamples(it, rate, channels) }
            val f = File(dir, "$rate-$channels.mp3")
            Mp3File.write(sample("high.webm"), f, 128, tags)
            check(f)
        }
        Mp3File.decoder = { throw java.io.IOException("no such decoder") }
        assertTrue(why { Mp3File.write(sample("high.webm"), File(dir, "x.mp3"), 128, null) }.contains("Choose M4A or Opus"))
    }

    // ── Finding the right song ──

    private fun song(title: String, artist: String, seconds: Double, album: String? = null, explicit: Boolean = false, id: String = title) = Song(id, title, listOf(artist), seconds, album, null, explicit)

    /** The real answer for this song also holds covers of it by others, some just as long. */
    @Test fun realSearch() {
        val hits = runBlocking { YtMusic.search("Rick Astley Never Gonna Give You Up") }
        println(hits.joinToString("\n") { "${it.id} ${it.title} | ${it.artists} | ${it.album} | ${it.seconds} | ${it.explicit}" })
        assertEquals(20, hits.size)
        val first = hits[0]
        assertEquals("lYBUbBu4W08", first.id); assertEquals("Never Gonna Give You Up", first.title); assertEquals(listOf("Rick Astley"), first.artists)
        assertEquals("Whenever You Need Somebody", first.album); assertEquals(214.0, first.seconds, 0.0); assertTrue(first.cover!!, "=w544-h544" in first.cover!!)
        val wanted = song("Never Gonna Give You Up", "Rick Astley", 213.573)
        assertEquals("lYBUbBu4W08", YtMusic.best(wanted, hits)!!.id)
        assertEquals("Also if it isn't first", "lYBUbBu4W08", YtMusic.best(wanted, hits.reversed())!!.id)
        assertNull("Nobody else's version", YtMusic.best(wanted, hits.filter { h -> h.artists.none { "Astley" in it } }))
        assertNull(YtMusic.best(song("Never Gonna Give You Up", "Barry White", 288.0), hits.filter { h -> h.artists.none { "White" in it } }))
        // YouTube Music also answers in another way, without saying which name is what.
        site.ask = { _, _ -> sample("rick2.json").readText() }
        val other = runBlocking { YtMusic.search("Rick Astley Never Gonna Give You Up") }
        assertEquals(20, other.size)
        assertEquals("Whenever You Need Somebody", other[0].album); assertEquals(listOf("Rick Astley"), other[0].artists); assertEquals(214.0, other[0].seconds, 0.0)
        assertEquals("lYBUbBu4W08", YtMusic.best(wanted, other)!!.id)
        fun row(vararg t: String) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"AAAAAAAAAAA"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"x"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[${t.joinToString(",") { "{\"text\":\"$it\"}" }}]}}}]}}"""
        fun parsed(vararg t: String) = runBlocking { site.ask = { _, _ -> row(*t) }; YtMusic.search("x").single() }
        assertEquals(listOf("Simon & Garfunkel"), parsed("Simon & Garfunkel", " • ", "1984", " • ", "3:05").artists); assertEquals("1984", parsed("a", " • ", "1984", " • ", "3:05").album)
        assertEquals(listOf("KAROL G", "Judeline", "rusowsky"), parsed("KAROL G", ", ", "Judeline", " & ", "rusowsky", " • ", "x", " • ", "1:02:03").artists); assertEquals(3723.0, parsed("a", " • ", "x", " • ", "1:02:03").seconds, 0.0)
        assertNull(parsed("a", " • ", "2.1M views", " • ", "7K likes").album)
        songSite(site, yt)
        val about = runBlocking { YtMusic.about("lYBUbBu4W08") }!!
        assertEquals("1987", about.year); assertEquals("Whenever You Need Somebody", about.album); assertEquals("Rick Astley - Never Gonna Give You Up", about.name)
    }

    @Test fun sameRecording() {
        fun best(s: Song, vararg h: Song) = YtMusic.best(s, h.toList())?.id
        val hello = song("Hello", "Adele", 295.0, "25")
        assertNull("Live", best(hello, song("Hello (Live at the NRJ Awards)", "Adele", 296.0)))
        assertNull("Too long", best(hello, song("Hello", "Adele", 340.0)))
        assertNull("Another song", best(hello, song("Someone Like You", "Adele", 295.0)))
        assertNull("Karaoke", best(hello, song("Hello (Karaoke Version)", "Adele Karaoke", 295.0)))
        assertEquals("b", best(hello, song("Hello", "Adele", 301.0, id = "a"), song("Hello", "Adele", 295.0, "25", id = "b")))
        assertEquals("a", best(song("Hello - Live", "Adele", 300.0), song("Hello", "Adele", 300.0, id = "x"), song("Hello (Live)", "Adele", 301.0, id = "a")))
        // Everyone writes guests and versions differently.
        assertEquals("a", best(song("Umbrella", "Rihanna, JAY-Z", 275.9), song("Umbrella (feat. JAY-Z)", "Rihanna", 276.0, id = "a")))
        assertEquals("a", best(song("Heroes - 2017 Remaster", "David Bowie", 371.0), song("\"Heroes\" (2017 Remaster)", "David Bowie", 371.0, id = "a")))
        assertEquals("a", best(song("Déjà Vu (feat. Jay-Z)", "Beyoncé", 240.0), song("Deja Vu", "Beyonce", 240.0, id = "a")))
        assertEquals("a", best(song("Titanium (feat. Sia)", "David Guetta, Sia", 245.0), song("Titanium", "David Guetta & Sia", 246.0, id = "a")))
        // The clean and the explicit one.
        assertEquals("b", best(song("Lose Yourself", "Eminem", 322.0, explicit = true), song("Lose Yourself", "Eminem", 322.0, id = "a"), song("Lose Yourself", "Eminem", 323.0, explicit = true, id = "b")))
        // Names in other letters: only if the length fits exactly and it's right on top.
        assertEquals("a", best(song("群青", "YOASOBI", 248.0), song("Gunjou", "YOASOBI", 248.0, id = "a")))
        assertEquals("a", best(song("Lemon", "Kenshi Yonezu", 256.0), song("Lemon", "米津玄師", 256.0, id = "a")))
        assertNull(best(song("Lemon", "Kenshi Yonezu", 256.0), song("Lemon", "米津玄師", 262.0, id = "a")))
        assertNull(best(song("Intro", "The xx", 128.0), song("Intro", "alt-J", 128.0)))
    }

    @Test fun noSuchSong() {
        site.page("/spotify/embed/track/1111111111111111111111", File(TestSite.STREAMS, "songs/track.html").readText().replace("Never Gonna Give You Up", "A Song Nobody Has"))
        assertEquals("YouTube Music doesn't have “A Song Nobody Has” by Rick Astley in this version, so it can't be saved.", why { Spotify.song(Spotify.link("1111111111111111111111")) })
        assertTrue(finish(add(Spotify.link("1111111111111111111111"), SoundFormat.M4A, 128), Status.FAILED).error!!.startsWith("YouTube Music doesn't have"))
        assertEquals("Spotify doesn't know this link. Private playlists can't be read either.", why { Spotify.look(Spotify.link("0000000000000000000404")) })
        assertEquals("Spotify doesn't show this in your country.", why { Spotify.look(Spotify.link("0000000000000000000403")) })
        assertTrue(why { Spotify.look("https://open.spotify.com/episode/4rOoJ6Egrf8K2IrywzwOMk") }.contains("podcasts"))
        assertTrue(why { Spotify.song("https://open.spotify.com/album/6eUW0wxWtzkFdaEFsTJto6") }.contains("several songs"))
    }

    // ── From the link to the file ──

    @Test fun fromSpotify() {
        val item = finish(add("$rick?si=abc", SoundFormat.M4A, 128))
        assertEquals("Rick Astley - Never Gonna Give You Up.m4a", item.fileName); assertEquals(Category.MUSIC, item.category); assertEquals("M4A · 128 kbps", item.stream!!.label)
        assertEquals(listOf(item.fileName), item.file.parentFile!!.list()!!.toList())
        val opus = finish(add("https://open.spotify.com/intl-de/track/4PTG3Z6ehGkBFwjybzWkR8", SoundFormat.OPUS, 50))
        val mp3 = finish(add(rick, SoundFormat.MP3, 256))
        assertEquals("Rick Astley - Never Gonna Give You Up.opus", opus.fileName); assertEquals("Rick Astley - Never Gonna Give You Up.mp3", mp3.fileName)
        assertEquals("audio/mpeg", mp3.mimeType)
        assertEquals("Nothing is taken from Spotify but pages and covers", emptyList<String>(), site.hits.map { it.path }.filter { "spotify" in it && "/embed/track/" !in it && "/spotify/track/" !in it })
        assumeTrue(Probe.installed)
        for (f in listOf(item, opus, mp3)) {
            assertEquals("", Probe.complaints(f.file))
            val t = Probe.tags(f.file)
            println("${f.fileName} $t")
            assertEquals("Never Gonna Give You Up", t["title"]); assertEquals("Rick Astley", t["artist"]); assertEquals("Whenever You Need Somebody", t["album"]); assertEquals("1987", t["date"]); assertEquals("mjpeg 64x64", t["picture"])
        }
        assertEquals("The small one was wished", Probe.packets(sample("low.webm")), Probe.packets(opus.file))
        assertEquals("256000", Probe.tags(mp3.file)["kbps"])
        assertTrue(site.hits.any { "high.webm" in it.path })
    }

    @Test fun fromYouTubeMusic() {
        val item = finish(add("https://music.youtube.com/watch?v=lYBUbBu4W08&si=x", SoundFormat.MP3, 320))
        assertEquals("Rick Astley - Never Gonna Give You Up.mp3", item.fileName); assertEquals(Category.MUSIC, item.category)
        assertTrue(item.picture!!, "=w226-h226" in item.picture!!); assertTrue(item.poster!!, "=w544-h544" in item.poster!!)
        // In a playlist it only had a preview of its video. The album's cover takes its place.
        val shot = YouTube.preview("lYBUbBu4W08")
        fun listed(f: SoundFormat) = finish(DownloadEngine.addStream(RequestSpec("https://music.youtube.com/watch?v=lYBUbBu4W08"), YouTube.song(f, 128, 0.0), "Song.m4a", dir.path + "/list", 2, picture = shot))
        val song = listed(SoundFormat.M4A)
        assertEquals("Song.m4a", song.fileName); assertEquals(item.picture, song.picture); assertEquals(item.poster, song.poster)
        // From the normal site it keeps the video's name.
        val plain = finish(add("https://youtu.be/lYBUbBu4W08", SoundFormat.OPUS, 130))
        assertEquals("Never Gonna Give You Up.opus", plain.fileName)
        if (Probe.installed) Probe.tags(item.file).let { assertEquals("1987", it["date"]); assertEquals("mjpeg 64x64", it["picture"]); assertEquals("320000", it["kbps"]) }
        assertTrue(finish(add("https://music.youtube.com/playlist?list=PLabc", SoundFormat.MP3, 320), Status.FAILED).error!!.contains("several songs"))
        // A chosen name stays.
        assertEquals("Mine.opus", finish(add(rick, SoundFormat.OPUS, 130, "Mine.opus")).fileName)
    }

    /** Spotify's cover server doesn't answer: YouTube Music has the same picture. */
    @Test fun otherCover() {
        assumeTrue(Probe.installed)
        site.refuse = { ex -> if (ex.requestURI.path == "/songs/cover.jpg") 403 else null }
        val item = finish(add(rick, SoundFormat.M4A, 128))
        assertEquals("mjpeg 64x64", Probe.tags(item.file)["picture"])
        site.refuse = { ex -> if ("cover" in ex.requestURI.path || "/yt3/" in ex.requestURI.path) 403 else null }
        assertNull("A song without a picture is still a song", Probe.tags(finish(add(rick, SoundFormat.M4A, 128)).file)["picture"])
    }

    /** Deleted while the MP3 is being made: no file turns up afterwards. */
    @Test fun deletedMeanwhile() {
        val began = java.util.concurrent.CountDownLatch(1); val on = java.util.concurrent.CountDownLatch(1)
        Mp3File.decoder = { f -> val s = com.surge.dm.engine.stream.MediaSamples(f); object : com.surge.dm.engine.stream.Samples by s { override fun next(): ShortArray? { began.countDown(); on.await(); return s.next() } } }
        val id = add(rick, SoundFormat.MP3, 320)
        assertTrue(began.await(60, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(Status.SAVING, DownloadStore.get(id)!!.status)
        DownloadEngine.delete(id, deleteFile = true); on.countDown()
        val end = System.currentTimeMillis() + 10_000
        while (DownloadEngine.running > 0 && System.currentTimeMillis() < end) Thread.sleep(20)
        Thread.sleep(300)
        assertEquals(emptyList<String>(), File(dir, "out").list().orEmpty().toList())
    }

    /** Not every video has Opus sound: then it's the M4A, and the name says so. */
    @Test fun missingKind() {
        yt.video("AAAAAAAAAAA", about("Old clip", seconds = 7.0), format("140", "${site.base}/songs/high.m4a", "m4a", audio = "mp4a.40.2", size = sample("high.m4a").length(), tbr = 129.0))
        YouTube.forget("AAAAAAAAAAA")
        val item = finish(add("https://youtu.be/AAAAAAAAAAA", SoundFormat.OPUS, 130))
        assertEquals("Old clip.m4a", item.fileName)
        val v = runBlocking { YouTube.video("AAAAAAAAAAA", song = true) }
        assertEquals(listOf("M4A · 128 kbps", "MP3 · 320 kbps", "MP3 · 256 kbps", "MP3 · 192 kbps", "MP3 · 128 kbps"), v.soundPicks().map { it.label })
    }

    /** What a list is told to take as "best" is whatever each song has, and the list of qualities starts with it. */
    @Test fun highestQuality() {
        fun f(id: String, ext: String, codec: String, kbps: Double) = format(id, "${site.base}/songs/" + if (ext == "m4a") "high.m4a" else "high.webm", ext, audio = codec, size = 9, tbr = kbps)
        yt.video("AAAAAAAAAAA", about("Rare", seconds = 7.0), f("140", "m4a", "mp4a.40.2", 129.0), f("141", "m4a", "mp4a.40.2", 257.0), f("251", "webm", "opus", 131.0), f("774", "webm", "opus", 262.0))
        YouTube.forget("AAAAAAAAAAA")
        val rare = runBlocking { YouTube.video("AAAAAAAAAAA", song = true) }; val usual = runBlocking { YouTube.video("lYBUbBu4W08", song = true) }
        assertEquals(listOf("M4A · 256 kbps", "M4A · 128 kbps", "Opus · 256 kbps", "Opus · 130 kbps"), rare.soundPicks().map { it.label }.take(4))
        Prefs.soundFormat.set("M4A"); listOf(Prefs.m4aRate, Prefs.opusRate, Prefs.mp3Rate).forEach { it.set(SoundFormat.BEST) }
        val lists = YouTube.songs(7.0)
        fun of(o: List<StreamPick>) = SoundChoice.of(o)!!
        assertEquals("M4A · 256 kbps", of(rare.soundPicks()).label); assertEquals("M4A · 128 kbps", of(usual.soundPicks()).label); assertEquals("M4A · best quality", of(lists).label)
        assertEquals("141", rare.choose(of(lists)).single().second.id); assertEquals("140", usual.choose(of(lists)).single().second.id)
        SoundChoice.choose(SoundFormat.OPUS)
        assertEquals("774", rare.choose(of(lists)).single().second.id); assertEquals("251", usual.choose(of(lists)).single().second.id)
        SoundChoice.choose(SoundFormat.MP3)
        assertEquals("MP3 · 320 kbps", of(lists).label); assertEquals("774", rare.choose(of(lists)).single().second.id)
        // A smaller one stays smaller, and the best of one song is the best of the next one too.
        SoundChoice.choose(SoundFormat.M4A, 48, usual.soundPicks().filter { it.format == SoundFormat.M4A })
        assertEquals(48, of(lists).kbps); assertEquals(128, of(rare.soundPicks()).kbps)
        SoundChoice.choose(SoundFormat.M4A, 128, usual.soundPicks().filter { it.format == SoundFormat.M4A }); assertEquals(256, of(rare.soundPicks()).kbps)
        SoundChoice.choose(SoundFormat.M4A, 128, rare.soundPicks().filter { it.format == SoundFormat.M4A }); assertEquals("M4A · best quality", of(lists).label); assertEquals(128, of(rare.soundPicks()).kbps)
        // The download says what it really became.
        val item = finish(DownloadEngine.addStream(RequestSpec(rick), of(lists), "", dir.path + "/out", 4))
        assertEquals("M4A · 128 kbps", item.stream!!.label)
    }

    // ── The add window's list ──

    @Test fun links() {
        val one = grab(rick)
        assertEquals("Rick Astley - Never Gonna Give You Up", one.title)
        val f = one.files.single()
        assertEquals("Rick Astley - Never Gonna Give You Up.m4a", f.name); assertTrue(f.song)
        assertEquals(listOf("M4A · 128 kbps", "M4A · 48 kbps", "Opus · 130 kbps", "Opus · 65 kbps", "Opus · 50 kbps", "MP3 · 320 kbps", "MP3 · 256 kbps", "MP3 · 192 kbps", "MP3 · 128 kbps"), f.qualities.map { it.label })
        assertEquals("Rick Astley - Never Gonna Give You Up.mp3", f.nameFor(f.qualities.last()))
        assertEquals(listOf("Found on YouTube Music: “Never Gonna Give You Up” by Rick Astley, from “Whenever You Need Somebody”."), one.notes)
        val album = grab("https://open.spotify.com/album/6eUW0wxWtzkFdaEFsTJto6?si=1")
        assertEquals("Whenever You Need Somebody · Rick Astley", album.title); assertEquals(10, album.files.size)
        assertEquals("Rick Astley - Never Gonna Give You Up.m4a", album.files[0].name); assertTrue(album.files.all { it.ofList && it.song && it.picture != null })
        assertEquals(50, grab("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M").files.size)
        assertEquals(10, grab("https://open.spotify.com/artist/0gxyHStUsqpMadRV0Di1Qt").files.size)
        assertEquals("Lists alone don't search", 1, site.hits.count { "/search" in it.path })
    }

    @Test fun musicLinks() {
        val one = grab("https://music.youtube.com/watch?v=lYBUbBu4W08")
        assertEquals("Never Gonna Give You Up · Rick Astley · Whenever You Need Somebody", one.title)
        assertEquals(listOf("Rick Astley - Never Gonna Give You Up.m4a"), one.files.map { it.name })
        // A music video: the song first, and the video with it.
        yt.video("BBBBBBBBBBB", about("Harbour", "Harbour Band - Topic", 7.0), format("137", "${site.base}/one/m-stream0.mp4", "mp4", "avc1.640028", w = 1920, h = 1080, size = 9), format("140", "${site.base}/songs/high.m4a", "m4a", audio = "mp4a.40.2", size = 9, tbr = 129.0))
        YouTube.forget("BBBBBBBBBBB")
        val video = grab("https://music.youtube.com/watch?v=BBBBBBBBBBB&feature=share")
        assertEquals(listOf("Harbour Band - Harbour.m4a", "Harbour Band - Harbour.mp4"), video.files.map { it.name })
        assertEquals(2, video.files.map { it.key }.toSet().size)
        // An album, by its page and by its list.
        fun e(id: String, title: String) = JSONObject().put("id", id).put("title", title).put("duration", 214).put("playlist_title", "Album - Whenever You Need Somebody").put("channel", "Rick Astley").toString()
        yt.on("playlist?list=OLAK5uy_nmDUsWOMoEcz0SsVqUwir0oxu-k1oUyXE", out = listOf(e("lYBUbBu4W08", "Never Gonna Give You Up"), e("CCCCCCCCCCC", "Together Forever")))
        for (link in listOf("https://music.youtube.com/browse/MPREb_dcYZhAh5urI", "https://music.youtube.com/playlist?list=OLAK5uy_nmDUsWOMoEcz0SsVqUwir0oxu-k1oUyXE&si=x")) {
            val album = grab(link)
            assertEquals("Whenever You Need Somebody", album.title)
            assertEquals(listOf("Rick Astley - Never Gonna Give You Up.m4a", "Rick Astley - Together Forever.m4a"), album.files.map { it.name })
            assertTrue(album.files.all { it.url.startsWith("https://music.youtube.com/watch?v=") })
        }
        // An artist's page leads to the top songs.
        println(runBlocking { YtMusic.listOf("https://music.youtube.com/channel/UCwZEU0wAwIyZb4x5G_KJp2w") })
    }

    @Test fun remembered() {
        val pick = YouTube.song(SoundFormat.MP3, 192, 5.0)
        val item = DownloadItem(id = 1, url = rick, fileName = "", dir = "/x", stream = pick, kind = com.surge.dm.data.Kind.STREAM, threads = 4, createdAt = 1)
        assertEquals(Category.MUSIC, item.category)
        assertEquals(pick, DownloadItem.fromJson(item.toJson()).stream)
        assertNull(DownloadItem.fromJson(item.copy(stream = StreamPick(false, null, "x", page = true)).toJson()).stream!!.format)
    }
}
