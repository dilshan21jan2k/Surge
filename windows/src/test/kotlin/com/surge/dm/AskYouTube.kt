package com.surge.dm

import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import kotlinx.coroutines.runBlocking

/** Not a test: asks the real YouTube about the videos given, the way Surge does, and says how long each answer took. */
object AskYouTube {
    @JvmStatic fun main(args: Array<String>) = runBlocking {
        val home = java.nio.file.Files.createTempDirectory("surge-ask").toFile()
        App.start(com.surge.dm.platform.Context(java.io.File(home, "data").apply { mkdirs() }, java.io.File(home, "cache").apply { mkdirs() }))
        val t0 = System.nanoTime(); fun ms(from: Long) = (System.nanoTime() - from) / 1_000_000
        YtDlp.warm(App.ctx); while (YtDlp.staff.isEmpty()) Thread.sleep(5); println("helper there after ${ms(t0)} ms"); Thread.sleep(3000)
        for (id in args) {
            val t = System.nanoTime()
            try {
                val v = YouTube.video(id)
                println("$id ${ms(t)} ms: ${v.title.length} letters, sound ${v.sound?.id} ${v.sound?.language}, " + v.picks().joinToString { it.label + "=" + it.bandwidth / 1000 } + "; quick ${YouTube.quick(id)}; formats ${v.formats.size}; sound picks ${v.soundPicks().size}")
            } catch (e: Exception) { println("$id ${ms(t)} ms: ${e.message}") }
            Thread.sleep(2000)
        }
        YtDlp.close()
    }
}
