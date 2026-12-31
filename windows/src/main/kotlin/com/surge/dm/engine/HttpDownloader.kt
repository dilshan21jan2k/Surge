package com.surge.dm.engine

import com.surge.dm.platform.moveTo
import com.surge.dm.platform.Context
import com.surge.dm.platform.SystemClock
import com.surge.dm.data.ConnLive
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Segment
import com.surge.dm.data.Status
import com.surge.dm.util.Checksum
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import com.surge.dm.util.sanitizeFileName
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

/** A byte range of the file and the connection working on it. */
private class Part(val start: Long, end: Long, done: Long) {
    val end = AtomicLong(end)       // inclusive, -1 = unknown size
    val done = AtomicLong(done)
    @Volatile var active = false
    @Volatile var finished = false  // reached end of stream (unknown size)
    @Volatile var lastDone = done
    @Volatile var speed = 0L

    val pos: Long get() = start + done.get()
    fun complete(): Boolean = finished || end.get().let { it >= 0 && pos > it }
    fun remaining(): Long = end.get().let { if (it < 0) Long.MAX_VALUE else it - pos + 1 }
    fun counted(): Long = end.get().let { e -> if (e < 0) done.get() else min(done.get(), e - start + 1) }
    fun toSegment() = Segment(start, end.get(), counted())
}

/**
 * Downloads a file over several connections at once.
 *
 * The file is split into parts, one per connection, written in place with positional writes.
 * When a connection finishes its part early, it takes over the second half of the slowest
 * remaining part ("smart splitting"), so every connection stays busy until the end.
 */
internal object HttpDownloader {
    private const val MIN_SPLIT = 1L shl 20       // never split a part with less than 2 MB left
    private const val MIN_PART = 512L * 1024

    private fun initialParts(size: Long, threads: Int, resumable: Boolean): List<Segment> {
        if (!resumable || size <= 0) return listOf(Segment(0, if (size > 0) size - 1 else -1))
        val count = min(threads.toLong(), max(1L, size / MIN_PART)).toInt()
        val chunk = size / count
        return List(count) { i ->
            val start = i * chunk
            Segment(start, if (i == count - 1) size - 1 else start + chunk - 1)
        }
    }

    suspend fun run(ctx: Context, id: Long, track: (HttpURLConnection, Boolean) -> Unit) {
        var item = DownloadStore.get(id) ?: return
        val now = System.currentTimeMillis()
        updateIfRunning(id) {
            it.copy(status = Status.CONNECTING, error = null, speed = 0, startedAt = it.startedAt.takeIf { s -> s > 0 } ?: now)
        }
        LiveStore.update(id) { it.copy(note = "Connecting…") }

        val dir = File(item.dir)
        val begun = item.segments.isNotEmpty() && item.fileName.isNotBlank()
        val here = begun && item.tempFile.exists()
        if (begun && !here) {
            // Surge was ended right after the finished file got its name.
            if (item.totalBytes > 0 && item.segments.all { it.complete } && item.file.length() == item.totalBytes) return finish(ctx, id, item, item.file)
            // Starting over by itself would cost all that data again, and it may well still be there.
            if (item.downloadedBytes > Http.SMALL) throw FatalDownloadException(
                if (!Storage.canWrite(item.dir)) "Can't reach ${Storage.pretty(item.dir)}, where the unfinished file is. Connect the disk it is on, then try again."
                else "The unfinished file is gone from ${Storage.pretty(item.dir)}. Use Download again to start over."
            )
        }
        if (!here) {
            val probe = withRetry { Http.probe(item.spec()) }
            if (!dir.exists() && !dir.mkdirs()) {
                throw FatalDownloadException("Can't create ${Storage.pretty(dir.path)}..")
            }
            val free = Storage.freeSpace(dir.path)
            if (probe.size > 0 && free in 0 until probe.size) {
                throw FatalDownloadException("Not enough space: needs ${formatBytes(probe.size)}, ${formatBytes(free)} free")
            }
            if (Storage.tooBig(dir.path, probe.size)) throw FatalDownloadException("This disk can't hold files of 4 GB and more (it is formatted as FAT32), and this one has ${formatBytes(probe.size)}. Choose another folder.")
            // An unfinished file with this name belongs to another download, which still needs it.
            val target = Storage.uniqueFile(dir, sanitizeFileName(item.fileName.ifBlank { probe.fileName }))
            val temp = File(dir, target.name + ".surge")
            try {
                // "Sparse": otherwise Windows first fills everything before a part that begins further in with zeros.
                java.nio.file.Files.newByteChannel(temp.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.SPARSE).close()
                RandomAccessFile(temp, "rw").use { if (probe.size > 0) it.setLength(probe.size) }
            } catch (e: IOException) {
                throw FatalDownloadException("Can't write to ${Storage.pretty(dir.path)}..")
            }
            val parts = initialParts(probe.size, item.threads, probe.resumable)
            DownloadStore.update(id, persistNow = true) {
                it.copy(
                    fileName = target.name, totalBytes = probe.size, resumable = probe.resumable,
                    mimeType = it.mimeType ?: probe.mime, segments = parts, downloadedBytes = 0, activeMs = 0,
                )
            }
            item = DownloadStore.get(id) ?: return
        }

        val parts = CopyOnWriteArrayList(item.segments.map { Part(it.start, it.end, it.done) })
        val lock = Any()
        val smart = Prefs.smartSplit.value && item.resumable

        fun claim(): Part? {
          synchronized(lock) {
            parts.firstOrNull { !it.active && !it.complete() }?.let { it.active = true; return it }
            if (!smart) return null
            val victim = parts.filter { it.active && it.end.get() >= 0 }.maxByOrNull { it.remaining() } ?: return null
            val left = victim.remaining()
            if (left < 2 * MIN_SPLIT) return null
            val mid = victim.pos + left / 2
            val oldEnd = victim.end.get()
            victim.end.set(mid - 1)
            return Part(mid, oldEnd, 0).also { it.active = true; parts.add(it) }
          }
        }

        fun total(): Long = parts.sumOf { it.counted() }
        fun snapshot() = parts.sortedBy { it.start }.map { it.toSegment() }

        val startedAt = SystemClock.elapsedRealtime()
        val baseActive = item.activeMs
        coroutineContext.ensureActive()
        updateIfRunning(id) { it.copy(status = Status.DOWNLOADING) }
        LiveStore.update(id) { it.copy(note = null) }

        RandomAccessFile(item.tempFile, "rw").use { raf ->
            val channel = raf.channel
            try {
                coroutineScope {
                    val reporter = launch {
                        var lastTotal = total()
                        var lastTime = SystemClock.elapsedRealtime()
                        var speed = 0.0
                        while (isActive) {
                            delay(500)
                            val t = SystemClock.elapsedRealtime()
                            val dt = max(1L, t - lastTime)
                            val bytes = total()
                            val instant = (bytes - lastTotal) * 1000.0 / dt
                            speed = if (speed == 0.0) instant else speed * 0.6 + instant * 0.4
                            lastTotal = bytes
                            lastTime = t
                            parts.forEach { p ->
                                val d = p.done.get()
                                val inst = (d - p.lastDone) * 1000 / dt
                                p.speed = if (p.active) (p.speed * 6 + inst * 4) / 10 else 0
                                p.lastDone = d
                            }
                            val conns = parts.sortedBy { it.start }.map {
                                ConnLive(it.start, it.end.get(), it.counted(), it.speed, it.active && !it.complete())
                            }
                            LiveStore.update(id) { it.copy(connections = conns, activeConnections = conns.count { c -> c.active }) }
                            LiveStore.pushSpeed(id, speed.toLong())
                            DownloadStore.update(id) {
                                it.copy(
                                    downloadedBytes = bytes, speed = speed.toLong(), segments = snapshot(),
                                    activeMs = baseActive + (t - startedAt),
                                )
                            }
                        }
                    }
                    val workers = if (item.resumable) item.threads else 1
                    // Connections still working. One that the server turns away ("too many requests") or that
                    // keeps failing steps back for good, as long as another one is left to finish its part.
                    var alive = workers
                    var refused = 0
                    val tryLeave: (Part) -> Boolean = { p ->
                        synchronized(lock) {
                            if (alive > 1) { alive--; p.active = false; true } else false
                        }
                    }
                    val onFewer: () -> Unit = {
                        val now = synchronized(lock) { refused++; max(1, workers - refused) }
                        // Remember it, so a retry or resume doesn't knock with too many connections again.
                        DownloadStore.update(id, persistNow = true) { it.copy(threads = min(it.threads, now)) }
                        LiveStore.update(id) { it.copy(note = "The server allows fewer connections · using $now") }
                    }
                    List(workers) {
                        launch {
                            while (true) {
                                // Taking a part and giving up when none is left happen together, so a part that
                                // another connection just stepped back from is never left behind.
                                val p = synchronized(lock) { claim().also { if (it == null) alive-- } } ?: break
                                val left = try {
                                    fetchPart(item, channel, p, tryLeave, onFewer, track)
                                } finally {
                                    p.active = false
                                }
                                if (left) break
                            }
                        }
                    }.joinAll()
                    reporter.cancel()
                }
            } finally {
                withContext(NonCancellable) {
                    DownloadStore.update(id, persistNow = true) {
                        it.copy(
                            downloadedBytes = total(), segments = snapshot(), speed = 0,
                            activeMs = baseActive + (SystemClock.elapsedRealtime() - startedAt),
                        )
                    }
                    LiveStore.update(id) { l -> l.copy(connections = l.connections.map { it.copy(active = false, speed = 0) }, activeConnections = 0) }
                }
            }
            if (parts.any { !it.complete() }) throw IOException("Some parts did not finish")
            if (item.totalBytes <= 0) raf.setLength(total())
        }

        // Every part is done: give the file its real name.
        coroutineContext.ensureActive()
        updateIfRunning(id) { it.copy(status = Status.SAVING) }
        val done = DownloadStore.get(id) ?: return
        val temp = done.tempFile
        var target = done.file
        if (target.exists()) target = Storage.uniqueFile(File(done.dir), done.fileName)
        if (!temp.moveTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        finish(ctx, id, done, target)
    }

    /** The file has its name: checks it, and tells the user. */
    private fun finish(ctx: Context, id: Long, done: DownloadItem, target: File) {
        Storage.scan(ctx, target)

        var checksumOk: Boolean? = null
        done.checksum?.let { expected ->
            LiveStore.update(id) { it.copy(note = "Verifying checksum…") }
            val algo = expected.substringBefore(':')
            val hash = expected.substringAfter(':')
            checksumOk = runCatching { Checksum.compute(target, algo).equals(hash.trim(), ignoreCase = true) }.getOrNull()
            LiveStore.update(id) { it.copy(note = null) }
        }

        val size = target.length()
        DownloadStore.update(id, persistNow = true) {
            it.copy(
                status = Status.COMPLETED, completedAt = System.currentTimeMillis(), fileName = target.name,
                mimeType = Storage.mimeOf(target.name, it.mimeType), totalBytes = size, downloadedBytes = size,
                speed = 0, checksumOk = checksumOk,
            )
        }
        DownloadStore.get(id)?.let { Thumbs.completed(it); Notifier.completed(ctx, it) }
    }

    /** Fetches one part. Returns true if this connection stepped back and the others take over its part. */
    private suspend fun fetchPart(
        item: DownloadItem,
        channel: FileChannel,
        part: Part,
        tryLeave: (Part) -> Boolean,
        onFewer: () -> Unit,
        track: (HttpURLConnection, Boolean) -> Unit,
    ): Boolean {
        var attempt = 0
        val maxRetries = Prefs.retries.value
        val buf = ByteArray(128 * 1024)
        while (!part.complete()) {
            coroutineContext.ensureActive()
            try {
                val end = part.end.get()
                val from = part.pos
                // Even if the server didn't promise it: with luck it goes on from here.
                val range = if (item.resumable || from > 0) "bytes=$from-${if (end >= 0) end.toString() else ""}" else null
                val conn = Http.open(item.spec(), range)
                track(conn, true)
                try {
                    val code = conn.responseCode
                    if (code == 416 && end < 0 && from > 0 && Http.contentRange(conn).second == from) {
                        part.finished = true // there is nothing after what is here
                        break
                    }
                    Http.checkResponse(conn)
                    if (code == 206) {
                        Http.checkContinues(conn, from, item.totalBytes)
                        if (!item.resumable) DownloadStore.update(item.id) { it.copy(resumable = true) }
                    } else if (from > 0) {
                        // The whole file instead of the rest. A server that could do better before may do so again soon.
                        if (item.resumable) throw IOException("The server doesn't continue the download right now")
                        if (from > Http.SMALL) throw Http.cantContinue(from)
                        part.done.set(0)
                    }
                    conn.inputStream.use { input ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val e = part.end.get()
                            val left = if (e >= 0) e - part.pos + 1 else Long.MAX_VALUE
                            if (left <= 0) break
                            val n = input.read(buf, 0, min(buf.size.toLong(), left).toInt())
                            if (n < 0) {
                                if (e < 0) part.finished = true
                                break
                            }
                            RateLimiter.acquire(n)
                            val pos = part.pos
                            var off = 0
                            while (off < n) off += channel.write(ByteBuffer.wrap(buf, off, n - off), pos + off)
                            // A split may have shortened this part meanwhile: only count what is still ours.
                            val e2 = part.end.get()
                            part.done.addAndGet(if (e2 >= 0) min(n.toLong(), e2 - pos + 1).coerceAtLeast(0) else n.toLong())
                            attempt = 0
                        }
                    }
                    if (!part.complete()) throw IOException("Connection closed early")
                } finally {
                    conn.disconnect()
                    track(conn, false)
                }
            } catch (e: FatalDownloadException) {
                // The server refusing one more connection while the others are fine is a connection limit,
                // not a dead link: step back. If this is the last connection, the refusal is real.
                if (e.code in 400..499 && tryLeave(part)) { onFewer(); return true }
                throw e
            } catch (e: IOException) {
                coroutineContext.ensureActive() // a pause closes the socket: that's a cancel, not an error
                // "Too many requests" / "busy" on one connection while others still download: use fewer.
                if (e is RetryLaterException && (e.code == 429 || e.code == 503) && tryLeave(part)) { onFewer(); return true }
                attempt++
                if (attempt > maxRetries) {
                    // Let the connections that still work finish the file; only the last one gives up.
                    if (tryLeave(part)) return true
                    throw IOException((e.message ?: "Network error") + " (gave up after $maxRetries retries)", e)
                }
                val backoff = min(30_000L, 1000L shl min(attempt, 5))
                val asked = (e as? RetryLaterException)?.afterMs ?: -1
                delay(if (asked >= 0) asked.coerceIn(1_000, 120_000) else backoff)
            }
        }
        return false
    }

    suspend fun <T> withRetry(block: () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                attempt++
                if (attempt > Prefs.retries.value) throw e
                val asked = (e as? RetryLaterException)?.afterMs ?: -1
                delay(if (asked >= 0) asked.coerceIn(1_000, 120_000) else 1000L shl min(attempt, 4))
            }
        }
    }
}
