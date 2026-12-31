package com.surge.dm.engine

import com.surge.dm.platform.moveTo
import com.surge.dm.platform.Context
import com.surge.dm.platform.SystemClock
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.LiveStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.data.SoundFormat
import com.surge.dm.data.StreamPick
import com.surge.dm.engine.stream.AesKey
import com.surge.dm.engine.stream.ByteRange
import com.surge.dm.engine.stream.CantRepackException
import com.surge.dm.engine.stream.Dash
import com.surge.dm.engine.stream.Hls
import com.surge.dm.engine.stream.Mp4
import com.surge.dm.engine.stream.Piece
import com.surge.dm.engine.stream.Mp3File
import com.surge.dm.engine.stream.OpusFile
import com.surge.dm.engine.stream.ProtectedStreamException
import com.surge.dm.engine.stream.Tags
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.Song
import com.surge.dm.engine.youtube.Spotify
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtMusic
import com.surge.dm.engine.youtube.YtVideo
import com.surge.dm.util.Storage
import com.surge.dm.util.formatBytes
import com.surge.dm.util.sanitizeFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

/**
 * Saves a streamed video (HLS or DASH). Such a video is not one file but hundreds of small pieces, often with
 * the sound in pieces of its own. Several are fetched at once, joined in order while the rest still arrive, and
 * put into one normal MP4 at the end. A paused download goes on with the pieces that are still missing.
 */
internal object StreamDownloader {
    /** Size of the parts a DASH video that is one big file is fetched in. */
    private const val PART = 4L shl 20

    /** Next to the finished video, on the same disk: the biggest disk is seldom the one Windows is on. */
    fun tempDir(ctx: Context, item: DownloadItem): File = if (item.dir.isBlank()) File(ctx.filesDir, "streams/${item.id}") else File(item.dir, ".surge-${item.id}")

    /** The video while it's being put together. Not named after it: an unfinished download with the same name may be using that. */
    fun saveFile(item: DownloadItem): File = File(item.dir, "${item.id}.surge")

    /** What is here of a piece can stay when it's interrupted. (Encrypted ones can only be read from their beginning.) */
    private fun keeps(p: Piece) = p.key == null

    /** The picture or the sound: its pieces, and the file they are joined into. */
    private class Lane(val name: String, val pieces: List<Piece>, dir: File, val base: Int) {
        val joinedFile = File(dir, "$name.bin")
        private val mark = File(dir, "$name.txt")
        private val dir = dir
        val done = BooleanArray(pieces.size)
        private var joined = 0
        private var length = 0L

        fun pieceFile(i: Int) = File(dir, "$name%05d".format(i))

        /** Finds out what an earlier run already has. Returns the bytes on disk. */
        fun restore(): Long {
            val (n, l) = runCatching { mark.readText().trim().split(' ').map { it.toLong() } }.getOrNull()?.takeIf { it.size == 2 } ?: listOf(0L, 0L)
            if (n in 1..pieces.size.toLong() && joinedFile.length() >= l) { joined = n.toInt(); length = l } else joinedFile.delete()
            var bytes = length
            for (i in pieces.indices) {
                val f = pieceFile(i)
                if (i < joined) { done[i] = true; f.delete() }
                else if (f.exists()) { done[i] = true; bytes += f.length() }
                else File(f.path + ".part").let { if (keeps(pieces[i])) bytes += it.length() else it.delete() }
            }
            join()
            return bytes
        }

        /** Appends the pieces that are next in line to the joined file, and forgets them. */
        @Synchronized
        fun join() {
            if (joined >= pieces.size || !done[joined]) return
            RandomAccessFile(joinedFile, "rw").use { out ->
                out.setLength(length)
                out.seek(length)
                val buf = ByteArray(256 * 1024)
                while (joined < pieces.size && done[joined]) {
                    val f = pieceFile(joined)
                    f.inputStream().use { input ->
                        while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); length += n }
                    }
                    joined++
                    mark.writeText("$joined $length")
                    f.delete()
                }
            }
        }

        val complete: Boolean get() = joined == pieces.size
    }

    /** No reader for this page after all: its link may be a plain file. */
    class NotAPage : Exception()

    suspend fun run(ctx: Context, id: Long, track: (HttpURLConnection, Boolean) -> Unit) {
        val page = DownloadStore.get(id)?.takeIf { it.stream?.page == true }
        var before = -1L
        while (true) {
            try {
                return attempt(ctx, id, track)
            } catch (e: FatalDownloadException) {
                // The links of YouTube and other sites stop working after some hours, or when the phone changes networks. New
                // ones for the same video go on where the old ones stopped; if even those bring nothing, it's refused.
                val done = DownloadStore.get(id)?.downloadedBytes ?: 0
                if (page == null || e.code !in setOf(401, 403, 404, 410) || done == before) throw e
                before = done
                forget(page)
            }
        }
    }

    /** Asks the site itself about this video the next time. */
    private fun forget(page: DownloadItem) {
        if (Spotify.isSpotify(page.url)) Spotify.forget(page.url) else YouTube.videoId(page.url)?.let(YouTube::forget) ?: Sites.forget(page.url, page.stream!!.part)
    }

    /** The versions in the file that tells what the pieces belong to: "v 137 1234|a 140 567" (picture or sound, id, size). */
    private fun versions(mark: String): List<Triple<String, String, Long>> = mark.split('|').mapNotNull { m ->
        val lane = m.substringBefore(' ', ""); val rest = m.substringAfter(' ', "")
        if (lane.isEmpty() || ' ' !in rest) null else Triple(lane, rest.substringBeforeLast(' '), rest.substringAfterLast(' ').toLongOrNull() ?: -1)
    }

    /**
     * Whether pieces that were fetched for [old] go with those of [now]. Sizes only matter where a file is cut into parts by
     * Surge: for everything else sites give estimates, which change from one time to the next.
     */
    private fun sameVersion(old: String, now: String, plan: List<Pair<String, List<Piece>>>): Boolean {
        if (old == now) return true
        val a = versions(old); val b = versions(now)
        return a.isNotEmpty() && a.map { it.first to it.second } == b.map { it.first to it.second } && a.indices.all { i ->
            val cut = plan.getOrNull(i)?.second.orEmpty()
            if (cut.any { it.range == null }) true
            else a[i].third <= 0 || a[i].third == b[i].third || a[i].third == cut.sumOf { it.range!!.length }
        }
    }

    private suspend fun attempt(ctx: Context, id: Long, track: (HttpURLConnection, Boolean) -> Unit) {
        val start = DownloadStore.get(id) ?: return
        val pick = start.stream ?: throw FatalDownloadException("This stream can't be downloaded")
        updateIfRunning(id) {
            it.copy(status = Status.CONNECTING, error = null, speed = 0, startedAt = it.startedAt.takeIf { s -> s > 0 } ?: System.currentTimeMillis())
        }
        LiveStore.update(id) { it.copy(note = if (pick.format != null) "Reading the link…" else "Reading the video's list of pieces…") }

        val dir = tempDir(ctx, start)
        val markFile = File(dir, "version.txt")
        val old = if (markFile.exists()) markFile.readText() else ""
        val here = dir.listFiles().orEmpty().sumOf { it.length() }
        val made = if (pick.page) pagePlan(id, start, pick, versions(old)) else Plan(HttpDownloader.withRetry { plan(start, pick) })
        val plan = made.lanes
        val mark = made.mark
        val total = plan.sumOf { it.second.size }
        val rate = DownloadStore.get(id)?.stream ?: pick
        if (start.pieces != total || !sameVersion(old, mark, plan)) {
            // The site has another version of the video now, or the pieces are gone. Starting over by itself would cost all that data again.
            if (start.downloadedBytes > Http.SMALL && here > Http.SMALL) {
                if (pick.page) forget(start)
                throw IOException("The site offers this video in another version right now, which doesn't fit the ${formatBytes(here)} that are here. To start over, use Download again.")
            }
            if (start.downloadedBytes > Http.SMALL) throw FatalDownloadException("What was downloaded so far is gone from the disk. Use Download again to start over.")
            dir.deleteRecursively()
        }
        if (!dir.isDirectory) { if (!dir.mkdirs()) throw FatalDownloadException("Can't store the pieces in ${Storage.pretty(start.dir)}. Is the disk full, or write-protected?"); Storage.hide(dir) }
        if (mark.isNotEmpty()) markFile.writeText(mark)
        val outDir = File(start.dir)
        if (!outDir.exists() && !outDir.mkdirs()) {
            throw FatalDownloadException("Can't create ${Storage.pretty(outDir.path)}..")
        }
        var base = 0
        val lanes = plan.map { (name, pieces) -> Lane(name, pieces, dir, base).also { base += pieces.size } }
        val bytes = AtomicLong(lanes.sumOf { it.restore() })
        fun doneCount() = lanes.sumOf { l -> l.done.count { it } }

        /** Total size, judged by the pieces that are here; before that, by the stream's announced data rate. */
        fun estimate(): Long {
            val n = doneCount()
            return when {
                n >= max(3, total / 50) -> bytes.get() * total / n
                rate.bandwidth > 0 && rate.seconds > 0 -> max(bytes.get(), (rate.bandwidth / 8 * rate.seconds).toLong())
                else -> -1
            }
        }
        val need = estimate()
        val free = Storage.freeSpace(outDir.path)
        // The pieces and the finished file exist side by side for a moment at the end.
        if (need > 0 && free >= 0 && free < need - bytes.get() + need / 10) {
            throw FatalDownloadException("Not enough space: needs about ${formatBytes(need * 2)}, ${formatBytes(free)} free")
        }
        updateIfRunning(id, persistNow = true) {
            it.copy(
                fileName = it.fileName.ifBlank { "video.mp4" }, pieces = total, piecesDone = doneCount(), resumable = true,
                downloadedBytes = bytes.get(), totalBytes = estimate(), status = Status.DOWNLOADING,
            )
        }

        // Picture and sound side by side, so both are at the same place if the download is stopped.
        val waiting = ArrayDeque(
            lanes.flatMap { l -> l.pieces.indices.filter { !l.done[it] }.map { l to it } }
                .sortedBy { (l, i) -> i.toDouble() / l.pieces.size }
        )
        val busy = ConcurrentHashMap.newKeySet<Int>()
        val keys = ConcurrentHashMap<String, ByteArray>()
        val missing = AtomicInteger()
        fun live() = LiveStore.update(id) { l ->
            l.copy(
                note = if (missing.get() > 0) "${missing.get()} missing on the server, skipped" else null,
                pieces = BooleanArray(total).also { a -> lanes.forEach { lane -> lane.done.copyInto(a, lane.base) } },
                busyPieces = busy.toSet(), activeConnections = busy.size,
            )
        }
        live()

        val began = SystemClock.elapsedRealtime()
        val baseActive = start.activeMs
        try {
            coroutineScope {
                val reporter = launch {
                    var lastBytes = bytes.get()
                    var lastTime = began
                    var speed = 0.0
                    while (isActive) {
                        delay(500)
                        val now = SystemClock.elapsedRealtime()
                        val have = bytes.get()
                        val instant = max(0L, have - lastBytes) * 1000.0 / max(1L, now - lastTime)
                        speed = if (speed == 0.0) instant else speed * 0.6 + instant * 0.4
                        lastBytes = have
                        lastTime = now
                        LiveStore.pushSpeed(id, speed.toLong())
                        live()
                        DownloadStore.update(id) {
                            it.copy(
                                downloadedBytes = have, totalBytes = max(estimate(), if (it.totalBytes > 0) have else -1), speed = speed.toLong(),
                                piecesDone = doneCount(), activeMs = baseActive + now - began,
                            )
                        }
                    }
                }
                val workers = min(start.threads.coerceAtLeast(1), max(1, waiting.size))
                var alive = workers
                List(workers) {
                    launch {
                        while (true) {
                            val (lane, i) = synchronized(waiting) { waiting.removeFirstOrNull().also { if (it == null) alive-- } } ?: break
                            val number = lane.base + i
                            busy += number
                            try {
                                fetch(made.base ?: start.spec(), lane.pieces[i], lane.pieceFile(i), keys, bytes, track)
                                lane.done[i] = true
                                lane.join()
                            } catch (e: FatalDownloadException) {
                                // A few pieces missing on the server shouldn't cost the whole video.
                                val gone = e.code == 404 || e.code == 410
                                if (!gone || made.strict || lane.pieces[i].init || doneCount() == 0 || missing.incrementAndGet() > max(1, total / 50)) throw e
                                File(lane.pieceFile(i).path + ".part").delete()
                                lane.pieceFile(i).writeBytes(ByteArray(0))
                                lane.done[i] = true
                                lane.join()
                            } catch (e: RetryLaterException) {
                                // "Too many requests" while others still work: go on with one connection less.
                                val leave = synchronized(waiting) {
                                    if (alive > 1) { alive--; waiting.addFirst(lane to i); true } else false
                                }
                                if (!leave) throw e
                                break
                            } finally {
                                busy -= number
                            }
                        }
                    }
                }.joinAll()
                reporter.cancel()
            }
        } finally {
            withContext(NonCancellable) {
                DownloadStore.update(id, persistNow = true) {
                    it.copy(
                        downloadedBytes = bytes.get(), piecesDone = doneCount(), speed = 0,
                        activeMs = baseActive + SystemClock.elapsedRealtime() - began,
                    )
                }
                busy.clear()
                live()
            }
        }
        coroutineContext.ensureActive()
        lanes.forEach { it.join() }
        if (lanes.any { !it.complete }) throw IOException("Some pieces did not finish")

        updateIfRunning(id) { it.copy(status = Status.SAVING) }
        LiveStore.update(id) { it.copy(note = "Putting the ${if (made.song != null) "song" else "video"} together…") }
        val item = DownloadStore.get(id) ?: return
        val saved = finish(item, lanes.map { it.joinedFile }, hasPicture = lanes.any { it.name == "v" }, made)
        dir.deleteRecursively()
        Storage.scan(ctx, saved)
        val size = saved.length()
        LiveStore.update(id) { it.copy(note = null) }
        DownloadStore.update(id, persistNow = true) {
            it.copy(
                status = Status.COMPLETED, completedAt = System.currentTimeMillis(), fileName = saved.name,
                mimeType = Storage.mimeOf(saved.name, SoundFormat.entries.firstOrNull { f -> f.ext == saved.extension }?.mime), totalBytes = size, downloadedBytes = size, piecesDone = it.pieces, speed = 0,
            )
        }
        DownloadStore.get(id)?.let { Thumbs.completed(it); Notifier.completed(ctx, it) }
    }

    /**
     * What to fetch: "v" for the picture (or everything) and "a" for sound that comes separately. The pieces of an earlier
     * run only fit if [mark] is still the same. [base] is what to ask with, if not with the download's own details.
     */
    private class Plan(
        val lanes: List<Pair<String, List<Piece>>>, val mark: String = "", val base: RequestSpec? = null, val strict: Boolean = false,
        /** It's one finished file that stays as it is, with this ending. */
        val keep: String? = null,
        /** The picture is only there because the site has no separate sound. */
        val soundOnly: Boolean = false,
        val song: SongFile? = null,
    )

    /** A song is saved as the kind of file that was chosen, and says what it is. */
    private class SongFile(val format: SoundFormat, val kbps: Int, val tags: Tags?)

    private fun plan(item: DownloadItem, pick: StreamPick): List<Pair<String, List<Piece>>> {
        try {
            val lists = if (pick.dash) {
                val link = item.url
                val (text, at) = Http.fetchText(item.spec())
                if (!Dash.isManifest(text)) throw FatalDownloadException("${hostText(link)} didn't answer with the video's list. The link may have expired.")
                val dash = Dash(text, at)
                if (dash.live) throw FatalDownloadException("This is a live stream. It can be saved once the broadcast is over.")
                listOf("v" to pick.video, "a" to pick.audio).filter { it.second != null }
                    .map { (n, rep) -> n to dash.pieces(rep!!).flatMap { splitWhole(item.spec(), it) } }
            } else {
                listOf("v" to pick.video, "a" to pick.audio).filter { it.second != null }.map { (n, link) ->
                    val (text, at) = Http.fetchText(item.spec().copy(url = link!!))
                    if (!Hls.isPlaylist(text)) throw FatalDownloadException("${hostText(link)} didn't answer with the video's list. The link may have expired.")
                    val list = Hls.media(text, at)
                    if (list.locked) throw ProtectedStreamException()
                    if (list.live) throw FatalDownloadException("This is a live stream. It can be saved once the broadcast is over.")
                    n to list.pieces
                }
            }
            if (lists.isEmpty() || lists.any { it.second.isEmpty() }) throw FatalDownloadException("The video's list of pieces is empty")
            return lists
        } catch (e: ProtectedStreamException) {
            throw FatalDownloadException(e.message!!)
        }
    }

    /** What to fetch for a video that is known by its page. */
    private suspend fun pagePlan(id: Long, item: DownloadItem, pick: StreamPick, before: List<Triple<String, String, Long>>): Plan {
        val say: (String) -> Unit = { step -> LiveStore.update(id) { it.copy(note = step) } }
        val spotify = if (Spotify.isSpotify(item.url)) Spotify.song(item.url, say) else null
        val name = spotify?.video?.id ?: YouTube.videoId(item.url)
        if (name == null && YtMusic.isMusic(item.url)) throw FatalDownloadException("This link holds several songs. Paste it under Link to choose from them.")
        val video = spotify ?: if (name != null) YouTube.video(name, song = pick.format != null, need = before.map { it.second }, onStep = say) else Sites.video(item.spec(), pick.part, say)
            // It was a video the last time, so the site is just not answering properly.
            ?: throw if (item.downloadedBytes > 0) IOException("The site doesn't show this video right now") else NotAPage()
        // What is here already belongs to a certain version: go on with that one, even if another would be chosen today.
        val chosen = before.map { (lane, version, _) -> video.find(version)?.let { lane to it } }.takeIf { it.isNotEmpty() && null !in it }?.filterNotNull() ?: video.choose(pick)
        val sound = chosen[0].first == "a"
        val first = chosen[0].second
        val about = if (pick.format != null) spotify?.details ?: YtMusic.about(name!!) else null
        val song = pick.format?.let { SongFile(it, pick.kbps.coerceAtMost(320), (about ?: Song(name.orEmpty(), video.title, listOf((video as YtVideo).channel.removeSuffix(" - Topic")))).tags(spotify?.match?.cover)) }
        if (song != null) updateIfRunning(id, persistNow = true) {
            val title = when { spotify != null -> spotify.title; YtMusic.isMusic(it.url) -> Song.named(song.tags!!.artists.joinToString(", "), song.tags.title); else -> video.title }
            it.copy(fileName = if (it.fileName.isBlank() || it.guessed) sanitizeFileName(title) + "." + song.format.ext else it.fileName, guessed = false, stream = YouTube.real(pick, first, video.seconds))
        }
        // A link from the "Multiple" tab, or from a list, has no name (and no picture) until now.
        else if (item.fileName.isBlank() || item.guessed) updateIfRunning(id, persistNow = true) { it.copy(guessed = false, fileName = sanitizeFileName(video.title) + if (!sound) ".mp4" else if (first.picture != null) ".m4a" else "." + YouTube.soundExt(first)) }
        // A song in a list only came with a preview of its video. Its album's cover is known now.
        val art = about?.picture?.takeIf { YtMusic.square(it) && (item.picture == null || name != null && item.picture == YouTube.preview(name)) }
        if (art != null) {
            updateIfRunning(id) { it.copy(picture = art, poster = about.cover) }
            DownloadStore.get(id)?.takeIf { it.picture == art }?.let(Thumbs::renew)
        } else if (item.picture == null && video.picture != null) {
            updateIfRunning(id) { it.copy(picture = video.picture, poster = video.poster) }
            DownloadStore.get(id)?.let(Thumbs::prepare)
        }
        if (song == null) if (pick.seconds <= 0 || pick.bandwidth <= 0 || pick.video != null && first.short != pick.height) {
            // The wish stays as it was: the next try may find it.
            video.describe(chosen)?.let { now -> updateIfRunning(id) { it.copy(stream = now.copy(video = pick.video, height = pick.height, part = pick.part)) } }
        }
        val wait = chosen.maxOf { it.second.from } * 1000 - System.currentTimeMillis()
        if (wait > 0) {
            // Where the site shows an advert first, the video isn't handed out before the advert would be over.
            LiveStore.update(id) { it.copy(note = "YouTube hands this video out in a moment…") }
            delay(min(wait, 60_000L))
        }
        LiveStore.update(id) { it.copy(note = null) }
        // Login data and cookies typed in for the page are not for the servers its video comes from.
        val blank = if (name != null) item.spec() else RequestSpec("")
        val lanes = HttpDownloader.withRetry {
            chosen.map { (lane, f) ->
                when {
                    f.hls -> {
                        var (text, at) = Http.fetchText(blank.copy(url = f.url, headers = f.headersFor(f.url)))
                        if (Hls.isMaster(text)) Hls.qualities(text, at).firstOrNull()?.let { q ->
                            val next = Http.fetchText(blank.copy(url = (q.video ?: q.audio)!!, headers = f.headersFor((q.video ?: q.audio)!!)))
                            text = next.first; at = next.second
                        }
                        if (!Hls.isPlaylist(text)) throw FatalDownloadException("${hostText(f.url)} didn't answer with the video's list. Try again later.")
                        val list = Hls.media(text, at)
                        if (list.locked) throw FatalDownloadException(ProtectedStreamException().message!!)
                        if (list.pieces.isEmpty()) throw FatalDownloadException("The video's list of pieces is empty")
                        if (list.live && name == null) throw FatalDownloadException("This is a live stream. It can be saved once the broadcast is over.")
                        lane to list.pieces.map { it.copy(headers = f.headersFor(it.url)) }
                    }
                    f.pieces.isNotEmpty() -> lane to f.pieces.mapIndexed { i, p -> Piece(p.url, p.seconds, init = i == 0 && p.seconds <= 0, headers = f.headersFor(p.url)) }
                    else -> {
                        val whole = Piece(f.url, 0.0, headers = f.headersFor(f.url))
                        lane to if (f.size > 0 && name != null) parts(whole, f.size) else splitWhole(blank, whole)
                    }
                }
            }
        }
        val one = chosen.size == 1 && first.direct && name == null
        val extract = sound && first.picture != null
        return Plan(
            lanes, chosen.joinToString("|") { (lane, f) -> "$lane ${f.id} ${f.size}" }, blank, strict = name != null,
            keep = if (one && !extract) (if (sound) YouTube.soundExt(first) else first.ext.takeIf { it in KNOWN && it != "ts" } ?: "mp4") else null, soundOnly = extract, song = song,
        )
    }

    private fun parts(p: Piece, size: Long): List<Piece> = (0 until size step PART).map { p.copy(range = ByteRange(it, min(PART, size - it))) }

    private fun hostText(link: String) = com.surge.dm.engine.stream.hostOf(link).ifBlank { "The site" }

    /** A DASH version can be one big file: fetch it in parts, if the server allows. */
    private fun splitWhole(spec: RequestSpec, p: Piece): List<Piece> {
        if (p.seconds > 0 || p.range != null || p.init) return listOf(p)
        val probe = Http.probe(spec.copy(url = p.url, headers = spec.headers + p.headers))
        return if (!probe.resumable || probe.size <= PART) listOf(p) else parts(p, probe.size)
    }

    /** Fetches one piece into [out], decrypting it if the playlist says how. Complete or not there at all. */
    private suspend fun fetch(
        spec: RequestSpec, piece: Piece, out: File, keys: ConcurrentHashMap<String, ByteArray>, bytes: AtomicLong, track: (HttpURLConnection, Boolean) -> Unit,
    ) {
        val part = File(out.path + ".part")
        val keep = keeps(piece)
        var attempt = 0
        var refused = 0
        while (true) {
            coroutineContext.ensureActive()
            var got = 0L
            // What an earlier try left. It's part of [bytes] already.
            var have = if (keep) part.length() else 0L
            try {
                if (piece.range != null && have >= piece.range.length) {
                    if (have == piece.range.length && part.moveTo(out)) return
                    bytes.addAndGet(-have); part.delete(); have = 0
                }
                val cipher = piece.key?.let { cipher(spec.copy(headers = spec.headers + piece.headers), it, piece.seq, keys) }
                val from = (piece.range?.start ?: 0) + have
                val range = piece.range?.let { "bytes=$from-${it.start + it.length - 1}" } ?: if (have > 0) "bytes=$from-" else null
                val conn = Http.open(spec.copy(url = piece.url, headers = spec.headers + piece.headers), range)
                track(conn, true)
                try {
                    if (conn.responseCode == 416 && piece.range == null && have > 0) {
                        // Nothing comes after what is here, or it's not the same file any more.
                        if (Http.contentRange(conn).second == have && part.moveTo(out)) return
                        bytes.addAndGet(-have); part.delete()
                        throw IOException("The rest of the file isn't there")
                    }
                    Http.checkResponse(conn)
                    if (conn.responseCode == 206) Http.checkContinues(conn, from, -1)
                    // A server that ignores ranges sends the whole file: step over what comes before.
                    var skip = if (piece.range != null && conn.responseCode == 200) from else 0L
                    if (piece.range == null && have > 0 && conn.responseCode != 206) {
                        if (have > Http.SMALL) throw Http.cantContinue(have)
                        bytes.addAndGet(-have); have = 0
                    }
                    var left = piece.range?.let { it.length - have } ?: Long.MAX_VALUE
                    val expected = if (piece.range == null && conn.getHeaderField("Content-Encoding") == null) conn.contentLengthLong else -1
                    val buf = ByteArray(64 * 1024)
                    FileOutputStream(part, have > 0).use { file ->
                        conn.inputStream.use { input ->
                            while (left > 0) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf, 0, min(buf.size.toLong(), if (skip > 0) skip else left).toInt())
                                if (n < 0) break
                                RateLimiter.acquire(n)
                                if (skip > 0) { skip -= n; continue }
                                if (left != Long.MAX_VALUE) left -= n
                                got += n
                                bytes.addAndGet(n.toLong())
                                if (cipher != null) cipher.update(buf, 0, n)?.let(file::write) else file.write(buf, 0, n)
                            }
                        }
                        if (piece.range != null && left > 0 || expected >= 0 && got < expected) throw IOException("Connection closed early")
                        // Some sites leave the padding out; what was decrypted so far is complete then.
                        if (cipher != null && got > 0) runCatching { cipher.doFinal() }.getOrNull()?.let(file::write)
                    }
                    if (!part.moveTo(out)) throw IOException("Can't store a piece")
                    return
                } finally {
                    conn.disconnect()
                    track(conn, false)
                }
            } catch (e: Throwable) {
                if (keep) {
                    // The next try goes on after this. (Count what is really there: the last bytes may not have fit.)
                    if (got > 0) bytes.addAndGet(part.length() - have - got)
                } else {
                    bytes.addAndGet(-got)
                    part.delete()
                }
                if (e !is IOException) throw e
                coroutineContext.ensureActive() // a pause closes the socket: that's a cancel, not an error
                // "Too many requests" twice: the caller goes on with fewer connections.
                if (++attempt > Prefs.retries.value || (e is RetryLaterException && e.code == 429 && ++refused > 1)) throw e
                val asked = (e as? RetryLaterException)?.afterMs ?: -1
                delay(if (asked >= 0) asked.coerceIn(1_000, 60_000) else min(30_000L, 1000L shl min(attempt - 1, 5)))
            }
        }
    }

    private fun cipher(spec: RequestSpec, key: AesKey, seq: Long, keys: ConcurrentHashMap<String, ByteArray>): Cipher {
        val secret = keys[key.url] ?: Http.fetchBytes(spec.copy(url = key.url), 1024).also {
            if (it.size != 16) throw FatalDownloadException("The site didn't give the video's key. The link may have expired.")
            keys[key.url] = it
        }
        val iv = key.iv ?: ByteArray(16).also { a -> for (i in 0 until 8) a[15 - i] = (seq ushr (8 * i)).toByte() }
        return Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(iv)) }
    }

    /** Makes the finished file: an MP4 (M4A for sound alone), or the pieces as they came if they don't fit in one. */
    private fun finish(item: DownloadItem, joined: List<File>, hasPicture: Boolean, plan: Plan): File {
        val dir = File(item.dir)
        val base = sanitizeFileName(item.fileName).let { n -> if (n.substringAfterLast('.', "").lowercase() in KNOWN) n.substringBeforeLast('.') else n }
        fun move(from: File, target: File): File {
            if (!from.moveTo(target)) {
                // Another disk (SD card): copy under a temporary name first.
                val temp = File(dir, "${target.name}.surge")
                from.copyTo(temp, overwrite = true)
                if (!temp.moveTo(target)) throw IOException("Can't write to ${Storage.pretty(dir.path)}")
                from.delete()
            }
            return target
        }
        fun place(name: String) = Storage.uniqueFile(dir, name)
        if (plan.song != null && joined.size == 1 && !plan.soundOnly) return song(item, joined[0], plan.song, base, ::place, ::move)
        if (joined.size == 1 && Mp4.sniff(joined[0]) == Mp4.Format.MP3) return move(joined[0], place("$base.mp3"))
        if (plan.keep != null) {
            val kind = Mp4.sniff(joined[0])
            if (kind == Mp4.Format.WEBM) return move(joined[0], place("$base." + if (plan.keep in setOf("mka", "mkv", "opus")) plan.keep else "webm"))
            // Files made for streaming don't show their length in many players, so those are still put together anew.
            if (kind != Mp4.Format.TS && kind != Mp4.Format.AAC && (kind != Mp4.Format.MP4 || !Mp4.isFragmented(joined[0]))) return move(joined[0], place("$base.${plan.keep}"))
        }
        // One ordinary film doesn't need anything done to it.
        if (joined.size == 1 && !plan.soundOnly && Mp4.sniff(joined[0]) == Mp4.Format.MP4 && !Mp4.isFragmented(joined[0])) return move(joined[0], place("$base." + if (hasPicture) "mp4" else "m4a"))
        val temp = saveFile(item)
        temp.delete()
        val film = place("$base.mp4")
        val song = place("$base.m4a")
        try {
            val picture = Mp4.repack(joined, temp, plan.soundOnly) { p -> LiveStore.update(item.id) { it.copy(note = "Putting the video together… ${(p * 100).toInt()}%") } }
            return move(temp, if (picture) film else song)
        } catch (e: ProtectedStreamException) {
            temp.delete()
            throw FatalDownloadException(e.message!!)
        } catch (e: CantRepackException) {
            temp.delete()
            val kinds = joined.map { Mp4.sniff(it) }
            fun ext(f: Mp4.Format, sound: Boolean) = when (f) {
                Mp4.Format.MP4 -> if (sound) "m4a" else "mp4"
                Mp4.Format.AAC -> "aac"
                Mp4.Format.MP3 -> "mp3"
                Mp4.Format.WEBM -> "webm"
                else -> "ts"
            }
            if (joined.size > 1) move(joined[1], place("$base (sound).${ext(kinds[1], true)}"))
            return move(joined[0], place("$base.${ext(kinds[0], !hasPicture)}"))
        } catch (e: FatalDownloadException) {
            temp.delete()
            throw e
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
    }

    /** Opus and M4A are the sound as it came, in a tidy file. An MP3 has to be made first. */
    private fun song(item: DownloadItem, from: File, song: SongFile, base: String, place: (String) -> File, move: (File, File) -> File): File {
        val temp = saveFile(item)
        temp.delete()
        val webm = Mp4.sniff(from) == Mp4.Format.WEBM
        // The few videos that don't have the wished kind give the other one.
        val kind = if (song.format == SoundFormat.MP3) song.format else if (webm) SoundFormat.OPUS else SoundFormat.M4A
        // Looked for before the unfinished file is there, which would seem to take the name.
        val target = place("$base.${kind.ext}")
        fun say(p: Float) {
            // An MP3 takes a while. Nobody wants it any more if the download was deleted meanwhile.
            if (DownloadStore.get(item.id)?.status != Status.SAVING) throw CancellationException()
            LiveStore.update(item.id) { it.copy(note = (if (kind == SoundFormat.MP3) "Making the MP3… " else "Putting the song together… ") + "${(p * 100).toInt()}%") }
        }
        try {
            when (kind) {
                SoundFormat.MP3 -> Mp3File.write(from, temp, song.kbps, song.tags, ::say)
                SoundFormat.OPUS -> OpusFile.write(from, temp, song.tags, ::say)
                SoundFormat.M4A -> Mp4.repack(listOf(from), temp, soundOnly = true, song.tags, ::say)
            }
            return move(temp, target)
        } catch (_: CantRepackException) {
            temp.delete()
            return move(from, place("$base." + if (webm) "webm" else "m4a"))
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    private val KNOWN = setOf("mp4", "m4a", "ts", "mkv", "webm", "m3u8", "mpd", "mp3", "aac", "m4v", "mov", "3gp", "flv", "ogv", "ogg", "oga", "opus", "flac", "wav", "wma", "mka", "aiff")
}
