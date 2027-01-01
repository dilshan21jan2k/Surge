package com.surge.dm

import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.grab.GrabResult
import com.surge.dm.engine.grab.Grabber
import com.surge.dm.engine.youtube.Sites
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/** Not a test: reads links of real sites the way the "New download" window does, without the hidden browser. */
object AskSites {
    @JvmStatic fun main(args: Array<String>) {
        val home = java.nio.file.Files.createTempDirectory("surge-ask").toFile()
        App.start(com.surge.dm.platform.Context(java.io.File(home, "data").apply { mkdirs() }, java.io.File(home, "cache").apply { mkdirs() }))
        for (link in args) runBlocking {
            val t = System.nanoTime(); fun ms() = (System.nanoTime() - t) / 1_000_000
            println("== $link"); println("   leads to ${Sites.unshorten(link).substringBefore("&share_url")} (${ms()} ms)")
            try {
                when (val r = Grabber(RequestSpec(link), null).run().toList().last()) {
                    is GrabResult.Page -> { println("   ${ms()} ms: ${r.grab.title.take(70)}"); r.grab.files.forEach { f -> println("   ${f.name.take(60)} | ${if (f.photo) "photo ${f.width}x${f.height} " else ""}${f.qualities.joinToString { it.label + "=" + it.bandwidth / 1000 }} | ${f.url.take(90)} | picture ${f.picture != null}, big ${f.poster != null}") }; r.grab.notes.forEach { println("   note: $it") } }
                    else -> println("   ${ms()} ms: $r")
                }
            } catch (e: Exception) { println("   ${ms()} ms: ${e.message}") }
        }
        // With -Dsurge.save=720p the first link is saved, too, the way "Retry" and "Download" do it.
        System.getProperty("surge.save")?.let { size -> runBlocking {
            val t = System.nanoTime()
            val f = (Grabber(RequestSpec(args[0]), null).run().toList().last() as GrabResult.Page).grab.files.first()
            val id = com.surge.dm.engine.DownloadEngine.addStream(RequestSpec(f.url), f.qualities.first { it.label == size }, f.name, java.io.File(home, "out").path, 8)
            fun item() = com.surge.dm.data.DownloadStore.get(id)!!
            while (item().status !in setOf(com.surge.dm.data.Status.COMPLETED, com.surge.dm.data.Status.FAILED) && System.nanoTime() - t < 60e9) Thread.sleep(200)
            println("saved: ${item().status} ${item().error} ${item().file} ${item().file.length()} bytes, ${(System.nanoTime() - t) / 1_000_000} ms")
        } }
        com.surge.dm.engine.youtube.YtDlp.close()
        System.exit(0)
    }
}
