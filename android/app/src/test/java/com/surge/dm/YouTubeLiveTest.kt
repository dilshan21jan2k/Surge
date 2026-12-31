package com.surge.dm

import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.NetworkMonitor
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.grab.GrabResult
import com.surge.dm.engine.grab.Grabber
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.engine.youtube.YtFound
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File

/**
 * The real YouTube and the real yt-dlp inside Surge, run by this computer's Python and Node. Only runs when asked:
 * SURGE_LIVE=480 ./gradlew :app:testDebugUnitTest --tests '*YouTubeLiveTest'   (the number is the size to get)
 */
@RunWith(SongTestRunner::class)
@Config(sdk = [35])
class YouTubeLiveTest {
    /** Real links of other sites, one after another: SURGE_LINKS="https://… https://…", and for songs also SURGE_SONG="MP3 192" */
    @Test fun links() {
        val links = System.getenv("SURGE_LINKS").orEmpty().split(' ').filter { it.isNotBlank() }
        assumeTrue(links.isNotEmpty())
        val dir = File("build/live").apply { deleteRecursively(); mkdirs() }
        NetworkMonitor.setForTests(online = true, metered = true)
        ShadowStatFs.registerStats(dir.absoluteFile, 1 shl 20, 1 shl 20, 1 shl 20)
        Prefs.autoRetry.set(false)
        TestSamples.install()
        YtDlp.command = { _, folder -> ProcessBuilder("python3", "-I", folder.path, "--js-runtimes", "node") }
        try {
            for (link in links) try {
                var at = System.currentTimeMillis()
                fun ms() = (System.currentTimeMillis() - at).also { at = System.currentTimeMillis() }
                val g = runBlocking { Grabber(RequestSpec(link), null).run().toList() }.filterIsInstance<GrabResult.Page>().last().grab
                println("LIVE $link ${ms()} ms: ${g.title} ${g.notes}")
                for (f in g.files) println("LIVE    ${f.name} guessed=${f.guessed} ${f.url.take(60)} · picture=${f.picture?.take(60)} · " + f.qualities.joinToString { "${it.label} ${it.seconds}s ${it.bandwidth}" })
                val f = g.files.firstOrNull { it.qualities.isNotEmpty() } ?: continue
                val wish = System.getenv("SURGE_SONG")?.split(' ')
                val pick = f.qualities.filter { it.format?.name == wish?.get(0) }.takeIf { wish != null }?.minByOrNull { kotlin.math.abs(it.kbps - wish!![1].toInt()) } ?: f.qualities.filter { it.height <= 480 }.maxByOrNull { it.height } ?: f.qualities.last()
                val id = DownloadEngine.addStream(RequestSpec(f.url, f.referer, f.cookies, f.agent), pick, f.nameFor(pick), dir.absolutePath, 4, guessed = f.guessed)
                while (DownloadStore.get(id)!!.status !in setOf(Status.COMPLETED, Status.FAILED)) Thread.sleep(100)
                val item = DownloadStore.get(id)!!
                println("LIVE  → ${item.status} ${item.error} ${item.fileName} ${item.totalBytes} bytes, ${item.pieces} pieces, ${ms()} ms")
                if (item.status == Status.COMPLETED && Probe.installed) println("LIVE  → ${Probe.streams(item.file)} complaints: '${Probe.complaints(item.file)}'")
                if (f.song && item.status == Status.COMPLETED) println("LIVE  → ${item.stream!!.label} ${Probe.tags(item.file)}")
                DownloadStore.remove(id)
            } catch (e: Exception) { println("LIVE $link: ${e.javaClass.simpleName} ${e.message}") }
        } finally { YtDlp.command = null; YtDlp.forget() }
    }

    @Test fun film() {
        val height = System.getenv("SURGE_LIVE")?.toIntOrNull()
        assumeTrue(height != null)
        val dir = File("build/live").apply { deleteRecursively(); mkdirs() }
        NetworkMonitor.setForTests(online = true, metered = true)
        ShadowStatFs.registerStats(dir.absoluteFile, 1 shl 20, 1 shl 20, 1 shl 20)
        Prefs.autoRetry.set(false)
        YtDlp.command = { _, folder -> ProcessBuilder("python3", "-I", folder.path, "--js-runtimes", "node") }
        try {
            // "Big Buck Bunny" by the Blender Foundation, free to copy.
            val t = System.currentTimeMillis()
            val v = (runBlocking { YouTube.look("https://youtu.be/aqz-KE-bpKQ") } as YtFound.One).video
            println("LIVE ${System.currentTimeMillis() - t} ms: ${v.title} · ${v.channel} · ${v.seconds} s · " + v.picks().joinToString { "${it.label} ${it.bandwidth / 8 * it.seconds / 1e6} MB" })
            for (pick in listOf(v.picks().first { it.height <= height!! }, v.soundPick()!!)) {
                val at = System.currentTimeMillis()
                val id = DownloadEngine.addStream(RequestSpec(v.link), pick, "", dir.absolutePath, 6)
                while (DownloadStore.get(id)!!.status !in setOf(Status.COMPLETED, Status.FAILED)) Thread.sleep(100)
                val item = DownloadStore.get(id)!!
                assertEquals(item.error, Status.COMPLETED, item.status)
                println("LIVE ${item.fileName} ${item.totalBytes} bytes, ${item.pieces} pieces, ${System.currentTimeMillis() - at} ms, announced ${(pick.bandwidth / 8 * pick.seconds).toLong()}")
                if (Probe.installed) println("LIVE ${Probe.streams(item.file)} complaints: '${Probe.complaints(item.file)}'")
                DownloadStore.remove(id)
            }
        } finally { YtDlp.command = null; YtDlp.forget() }
    }
}
