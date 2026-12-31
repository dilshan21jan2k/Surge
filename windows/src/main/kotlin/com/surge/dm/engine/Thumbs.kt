package com.surge.dm.engine

import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Status
import com.surge.dm.data.categoryOf
import com.surge.dm.engine.grab.GrabFile
import com.surge.dm.engine.stream.Dash
import com.surge.dm.engine.stream.Hls
import com.surge.dm.engine.stream.Media
import com.surge.dm.engine.youtube.Spotify
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtMusic
import com.surge.dm.platform.Context
import com.surge.dm.platform.Picture
import com.surge.dm.platform.Pictures
import com.surge.dm.platform.Win
import com.surge.dm.platform.moveTo
import com.surge.dm.util.Storage
import com.surge.dm.util.sanitizeFileName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/**
 * A small picture of every file that has one: what the site shows for a video, or else a frame of the video itself, the
 * cover of a song or a book, the icon of an app, the first page of a PDF. Pictures of downloads are kept in the app's
 * own folder, so they are still there when the site's own is gone.
 */
object Thumbs {
    /** Longest side of the pictures for lists, and of the big ones for the details. */
    private const val SIDE = 480
    private const val BIG = 2048
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @OptIn(ExperimentalCoroutinesApi::class) private val net = Dispatchers.IO.limitedParallelism(4)
    /** Looking into videos takes work. Two at a time are enough. */
    @OptIn(ExperimentalCoroutinesApi::class) private val frames = Dispatchers.IO.limitedParallelism(2)

    /** The pictures looked at last, up to [most] bytes of them. */
    private class Memory(private val most: Long) {
        private val all = LinkedHashMap<String, Picture>(64, 0.75f, true)
        private var bytes = 0L
        @Synchronized fun get(key: String): Picture? = all[key]
        @Synchronized fun put(key: String, b: Picture) {
            all.put(key, b)?.let { bytes -= Pictures.bytes(it) }
            bytes += Pictures.bytes(b)
            val old = all.entries.iterator()
            while (bytes > most && all.size > 1 && old.hasNext()) { bytes -= Pictures.bytes(old.next().value); old.remove() }
        }
        @Synchronized fun remove(key: String) { all.remove(key)?.let { bytes -= Pictures.bytes(it) } }
        @Synchronized fun evictAll() { all.clear(); bytes = 0 }
    }
    private val memory = Memory(60L shl 20)
    private val posters = Memory(48L shl 20)
    /** Looked, and there was nothing. Not tried again before the app starts anew. */
    private val none: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val _changes = MutableStateFlow<Map<Long, Int>>(emptyMap())
    /** Counts up for a download that got a (new) picture. */
    val changes: StateFlow<Map<Long, Int>> = _changes

    fun init(context: Context) {
        app = context.applicationContext
        // Pictures of downloads that left the list since.
        scope.launch { folder().listFiles()?.forEach { f -> if (f.name.substringBefore('.').toLongOrNull()?.let(DownloadStore::get) == null) f.delete() } }
    }

    /** For tests. */
    internal fun forget() { memory.evictAll(); posters.evictAll(); none.clear() }

    private fun folder() = File(app.filesDir, "thumbs")
    private fun file(id: Long) = File(folder(), "$id")
    private fun bigFile(id: Long) = File(folder(), "$id.big")

    // ── Before the download: what the add window shows ──

    fun ready(f: GrabFile): Picture? = memory.get("grab ${f.key}")

    /** The picture for a file that was found behind a link, or null. */
    suspend fun of(f: GrabFile): Picture? {
        if (!::app.isInitialized || f.page || f.torrent) return null
        val key = "grab ${f.key}"
        memory.get(key)?.let { return it }
        if (key in none) return null
        val spec = RequestSpec(f.url, f.referer, f.cookies, f.agent)
        val metered = NetworkMonitor.metered.value
        val bitmap = (f.picture ?: Spotify.picture(f.url))?.let { fetch(it, f.referer ?: f.url) }
            ?: when {
                f.category == Category.IMAGE -> if (f.size > (if (metered) 3L else 12L) shl 20) null else fetch(f.url, f.referer, spec)
                f.qualities.firstOrNull()?.page == true || metered -> null
                f.qualities.isNotEmpty() -> look { firstPiece(f, spec) }
                (f.category == Category.VIDEO || f.category == Category.MUSIC) && f.size > 0 -> look { inside(f.category) { Remote(spec, f.size) } }
                else -> null
            }
            ?: f.cover?.let { fetch(it, f.referer ?: f.url) }
        if (bitmap != null) memory.put(key, bitmap) else none += key
        return bitmap
    }

    /** The user chose this file: its picture goes with the download. */
    fun keep(id: Long, f: GrabFile) {
        val bitmap = ready(f) ?: return
        memory.put("$id", bitmap)
        scope.launch { save(id, bitmap) }
    }

    /** A file on a server, read in blocks where the reader wants them. A video's index can be at its very end. */
    private class Remote(private val spec: RequestSpec, override val size: Long) : Media.Source {
        private val until = System.nanoTime() + 14_000_000_000L
        private val blocks = HashMap<Long, ByteArray>()
        override fun read(at: Long, to: ByteArray, n: Int): Int {
            if (at >= size) return -1
            val i = at / BLOCK
            val b = blocks.getOrPut(i) {
                if (blocks.size >= 24 || System.nanoTime() > until) throw java.io.IOException("enough")
                val c = Http.open(spec, "bytes=${i * BLOCK}-${minOf(size, (i + 1) * BLOCK) - 1}", timeoutMs = 8_000)
                try {
                    if (c.responseCode != 206) throw java.io.IOException("no parts")
                    c.inputStream.use { it.readNBytes(BLOCK) }
                } finally { c.disconnect() }
            }
            val from = (at - i * BLOCK).toInt()
            val k = minOf(n, b.size - from)
            if (k > 0) System.arraycopy(b, from, to, 0, k)
            return k
        }
        override fun close() = blocks.clear()
        private companion object { const val BLOCK = 512 * 1024 }
    }

    private suspend fun fetch(url: String, referer: String?, spec: RequestSpec? = null): Picture? = withContext(net) {
        runCatching { decode(Http.fetchBytes(spec ?: RequestSpec(url, referer?.takeIf { it.startsWith("http") }), 12 shl 20)) }.getOrNull()
    }

    /** Not longer than this: a picture is only nice to have. */
    private suspend fun <T> look(work: () -> T?): T? {
        val job = scope.async(frames) { runCatching(work).getOrNull() }
        return withTimeoutOrNull(15_000) { job.await() }
    }

    /** A frame from the start of a streamed video. */
    private fun firstPiece(f: GrabFile, spec: RequestSpec): Picture? {
        val pick = f.qualities.lastOrNull { it.video != null } ?: return null // the smallest
        val pieces = if (pick.dash) Http.fetchText(spec, 10_000).let { (t, at) -> Dash(t, at).pieces(pick.video!!) }
        else Http.fetchText(spec.copy(url = pick.video!!), 10_000).let { (t, at) -> Hls.media(t, at).pieces }
        val start = pieces.filter { it.init }.take(1) + pieces.filter { !it.init }.take(1)
        if (start.isEmpty() || start.any { it.key != null }) return null
        val temp = File.createTempFile("piece", ".bin", app.cacheDir)
        try {
            temp.outputStream().use { out ->
                for (p in start) {
                    val c = Http.open(spec.copy(url = p.url), p.range?.let { "bytes=${it.start}-${it.start + it.length - 1}" } ?: "bytes=0-${(4 shl 20) - 1}", timeoutMs = 10_000)
                    try {
                        Http.checkResponse(c)
                        c.inputStream.use { input ->
                            val buf = ByteArray(64 * 1024); var left = 4 shl 20
                            while (left > 0) { val n = input.read(buf, 0, minOf(buf.size, left)); if (n < 0) break; out.write(buf, 0, n); left -= n }
                        }
                    } finally { c.disconnect() }
                }
            }
            return inside(Category.VIDEO) { Media.Disk(temp) }
        } finally {
            temp.delete()
        }
    }

    // ── Downloads ──

    fun ready(id: Long): Picture? = memory.get("$id")

    /** Looks that are going on. Several screens can want the same picture. */
    private val looking = HashMap<String, Deferred<Picture?>>()

    /** The picture of a download, or null if there is none (yet). */
    suspend fun of(item: DownloadItem): Picture? {
        if (!::app.isInitialized) return null
        ready(item.id)?.let { return it }
        val link = item.picture ?: YouTube.videoId(item.url)?.let(YouTube::preview)
        // Tried once for the address, once with the first part of the file, and once with all of it.
        val stage = "${item.id} ${link.orEmpty()} ${stage(item)}"
        val job = synchronized(looking) {
            looking.getOrPut(stage) {
                scope.async {
                    try { find(item, link, stage) } finally { synchronized(looking) { looking.remove(stage) } }
                }
            }
        }
        return job.await()
    }

    private suspend fun find(item: DownloadItem, link: String?, stage: String): Picture? {
        runCatching { file(item.id).takeIf { it.isFile }?.readBytes()?.let { decode(it) } }.getOrNull()?.let { memory.put("${item.id}", it); return it }
        if (!none.add(stage)) return null
        val bitmap = link?.let { l -> if (none.add("${item.id} $l")) fetch(l, item.referer ?: item.url) else null }
            ?: when (stage(item)) {
                2 -> look { of(item.file, item.category) }
                1 -> look { early(item, SIDE) }
                else -> null
            }
        if (bitmap == null || DownloadStore.get(item.id) == null) return null
        memory.put("${item.id}", bitmap)
        save(item.id, bitmap)
        return bitmap
    }

    /** Gets the picture of a new download at once: by the time someone looks, its address may have run out. */
    fun prepare(item: DownloadItem) {
        if (!::app.isInitialized || item.picture == null) return
        scope.launch {
            if (ready(item.id) == null && of(item) != null) changed(item.id)
            if (!NetworkMonitor.metered.value) big(item)
        }
    }
    private fun changed(id: Long) = _changes.update { it + (id to (it[id] ?: 0) + 1) }

    /** The download has got another picture than before. The old one stays until the new one is here. */
    fun renew(item: DownloadItem) {
        if (!::app.isInitialized) return
        scope.launch {
            val b = fetch(item.picture ?: return@launch, item.referer ?: item.url) ?: return@launch
            replace(item, b)
            big(item)
        }
    }
    private fun replace(item: DownloadItem, b: Picture) {
        memory.put("${item.id}", b); save(item.id, b)
        posters.remove("${item.id}"); bigFile(item.id).delete(); none.removeIf { it.startsWith("big ${item.id} ") }
        changed(item.id)
    }

    // ── The same as big as it gets, for the details ──

    fun bigReady(id: Long): Picture? = posters.get("$id")

    /** The picture of a download in the best quality there is, or null if there is nothing better than the small one (yet). */
    suspend fun big(item: DownloadItem): Picture? {
        if (!::app.isInitialized) return null
        bigReady(item.id)?.let { return it }
        val key = "big ${item.id} ${item.poster.orEmpty()} ${item.picture.orEmpty()} ${stage(item)}"
        val job = synchronized(looking) { looking.getOrPut(key) { scope.async { try { findBig(item, key) } finally { synchronized(looking) { looking.remove(key) } } } } }
        return job.await()
    }

    /** Where it can be, the best first. */
    private fun addresses(item: DownloadItem): List<String> {
        val video = YouTube.videoId(item.url)
        return buildList {
            item.poster?.let { add(YtMusic.sized(it, 1200)); add(it) }
            // Songs have their album's cover instead of a preview of the video.
            if (video != null && (item.picture == null || item.picture == YouTube.preview(video))) addAll(YouTube.posters(video))
            item.picture?.let { add(YtMusic.sized(it, 1200)); add(it) }
        }.distinct()
    }

    private suspend fun findBig(item: DownloadItem, key: String): Picture? {
        fun shown(b: Picture) = b.also { posters.put("${item.id}", it) }
        val done = stage(item) == 2
        // Pictures are their own preview.
        if (item.category == Category.IMAGE) return if (done) look { of(item.file, Category.IMAGE, BIG) }?.let(::shown) else null
        if (item.category == Category.APP || item.category == Category.DOCUMENT || item.category == Category.ARCHIVE) return null
        runCatching { bigFile(item.id).takeIf { it.isFile }?.readBytes()?.let { decode(it, BIG) } }.getOrNull()?.let { return shown(it) }
        if (key in none) return null
        var best: Picture? = null
        var bytes: ByteArray? = null
        fun offer(b: Picture?, raw: ByteArray?) { val old = best; if (b != null && (old == null || b.width > old.width)) { best = b; bytes = raw } }
        // A song that is here can bring its cover along.
        if (item.category == Category.MUSIC) look { cover(if (done) item.file else first(item)) }?.let { offer(it.first, it.second) }
        var answered = true
        if ((best?.width ?: 0) < 600) for (a in addresses(item)) {
            val raw = withContext(net) { runCatching { Http.fetchBytes(RequestSpec(a, (item.referer ?: item.url).takeIf { it.startsWith("http") }), 20 shl 20) } }
                .onFailure { if (it is java.io.IOException && it !is FatalDownloadException) answered = false }.getOrNull() ?: continue
            val b = decode(raw, BIG) ?: continue
            val clean = if ("/sddefault." in a || "/hqdefault." in a) Pictures.unbarred(b) else b
            offer(clean, raw.takeIf { clean === b })
            if (clean.width >= 160) break
        }
        if (best == null && done) offer(look { of(item.file, item.category, BIG) }, null)
        val b = best
        // Without a connection it's worth another try the next time.
        if (b == null) { if (answered) none += key; return null }
        if (DownloadStore.get(item.id) == null) return null
        runCatching { store(bigFile(item.id), bytes ?: Pictures.encode(b, 93) ?: return@runCatching) }
        return shown(b)
    }

    /** Pictures are their own, and icons and pages belong to their files. */
    fun canSave(item: DownloadItem) = item.category !in setOf(Category.IMAGE, Category.APP, Category.DOCUMENT, Category.ARCHIVE)

    /** Puts the picture beside the download, as big as there is and just as the site sent it. Null if there is none. */
    suspend fun export(item: DownloadItem): File? = withContext(Dispatchers.IO) {
        val best = big(item)
        val b = best ?: of(item) ?: return@withContext null
        val bytes = (if (best != null) bigFile(item.id) else file(item.id)).takeIf { it.isFile && it.length() > 0 }?.readBytes() ?: Pictures.encode(b, 95) ?: return@withContext null
        val name = item.fileName.let { n -> if (item.kind == Kind.TORRENT || n.substringAfterLast('.', "").length !in 2..5) n else n.substringBeforeLast('.') }
        val dir = File(item.dir).apply { mkdirs() }
        val to = File(dir, sanitizeFileName(name.ifBlank { "Picture" } + "." + Pictures.ending(bytes)))
        // Saved before: once is enough.
        if (to.length() == bytes.size.toLong() && to.readBytes().contentEquals(bytes)) return@withContext to
        Storage.uniqueFile(dir, to.name).also { f -> try { f.writeBytes(bytes) } catch (e: java.io.IOException) { f.delete(); throw e } }
    }

    /** The cover inside a song, and the bytes it came as. */
    private fun cover(f: File): Pair<Picture, ByteArray>? {
        if (!f.isFile || f.length() == 0L) return null
        val raw = runCatching { Media(Media.Disk(f)) }.getOrNull()?.use { it.cover() } ?: return null
        return decode(raw, BIG)?.let { it to raw }
    }

    /** Enough is here to see something. */
    private fun DownloadItem.started() = when (kind) {
        Kind.HTTP -> (segments.firstOrNull()?.done ?: 0) > 3 shl 20
        Kind.STREAM -> piecesDone > 2
        Kind.TORRENT -> false
    }

    /** Changes when looking again may bring a picture. */
    fun stage(item: DownloadItem): Int = if (item.status == Status.COMPLETED) 2 else if (item.started()) 1 else 0

    /** Looks at the beginning of a file that is still arriving, without asking its server for anything. */
    private fun early(item: DownloadItem, side: Int): Picture? {
        val f = first(item)
        if (item.category != Category.VIDEO && item.category != Category.MUSIC || f.length() == 0L) return null
        return inside(item.category, side) { Media.Disk(f) }
    }
    private fun first(item: DownloadItem) = if (item.kind == Kind.STREAM) File(StreamDownloader.tempDir(app, item), "v.bin") else item.tempFile

    /** The download is complete. A picture shows itself then, and a song its own cover, and not what its page showed. */
    fun completed(item: DownloadItem) {
        if (!::app.isInitialized || item.category != Category.IMAGE && !(item.category == Category.MUSIC && item.kind == Kind.HTTP)) return
        scope.launch { replace(item, runCatching { of(item.file, item.category) }.getOrNull() ?: return@launch) }
    }

    fun delete(id: Long) {
        memory.remove("$id"); posters.remove("$id")
        if (::app.isInitialized) scope.launch { file(id).delete(); bigFile(id).delete() }
    }

    private fun save(id: Long, b: Picture) {
        if (DownloadStore.get(id) == null) return
        runCatching { store(file(id), Pictures.encode(b) ?: return) }
    }
    private fun store(to: File, bytes: ByteArray) {
        folder().mkdirs()
        val temp = File(folder(), "${to.name}.new")
        temp.writeBytes(bytes)
        temp.moveTo(to)
    }

    // ── Files on the disk ──

    /** A picture of a finished file; for a folder, of the biggest video, or else of a picture in it. */
    internal fun of(f: File, kind: Category, side: Int = SIDE): Picture? {
        // Downloads of torrents don't say what's in them.
        val category = if (kind == Category.TORRENT || kind == Category.OTHER) categoryOf(f.name, null) else kind
        if (f.isDirectory) {
            val all = f.walkTopDown().maxDepth(4).filter { it.isFile }.take(3000).toList()
            fun kind(x: File) = categoryOf(x.name, null)
            val film = all.filter { kind(it) == Category.VIDEO }.maxByOrNull { it.length() }
            val image = all.filter { kind(it) == Category.IMAGE }.let { l -> l.firstOrNull { Regex("(?i)cover|folder|front|poster").containsMatchIn(it.name) } ?: l.maxByOrNull { it.length() } }
            val song = all.firstOrNull { kind(it) == Category.MUSIC }
            return listOfNotNull(film, image, song).firstNotNullOfOrNull { of(it, kind(it), side) }
        }
        if (!f.isFile || f.length() == 0L) return null
        val ext = f.extension.lowercase()
        return when {
            category == Category.VIDEO || category == Category.MUSIC -> inside(category, side) { Media.Disk(f) }
            category == Category.IMAGE -> if (f.length() > 80L shl 20) null else decode(f.readBytes(), side) ?: Win.icon(f.path, SIDE, preview = true)?.let(Pictures::of)
            ext == "exe" || ext == "msi" -> Win.icon(f.path, 256, preview = false)?.let(Pictures::of)
            ext == "pdf" -> Win.icon(f.path, SIDE, preview = true)?.let(Pictures::of)
            ext in setOf("epub", "cbz", "xapk", "apks", "apkm", "docx", "pptx", "xlsx", "odt", "odp", "ods") -> packed(f, ext)
            else -> null
        }
    }

    /** The cover of a song, or a frame of a video. The very start is often black, so it looks a little further in. */
    private fun inside(category: Category, side: Int = SIDE, open: () -> Media.Source): Picture? = runCatching { Media(open()) }.getOrNull()?.use { m ->
        val cover = { m.cover()?.let { decode(it, side) } }
        if (category == Category.MUSIC) return cover()
        val length = m.length
        var best: Picture? = null
        for (at in listOf((length / 10).coerceAtMost(20_000), length / 3, length * 2 / 3, 0L).distinct()) {
            val b = runCatching { m.frame(at, side)?.let(Pictures::of) }.getOrNull() ?: continue
            if (!dull(b)) return b
            if (best == null) best = b
        }
        best ?: cover()
    }

    /** All black, or all one colour. */
    internal fun dull(b: Picture): Boolean {
        val light = List(144) { i -> b.getColor((i % 12 * 2 + 1) * b.width / 24, (i / 12 * 2 + 1) * b.height / 24).let { c -> ((c ushr 16 and 255) * 3 + (c ushr 8 and 255) * 6 + (c and 255)) / 10 } }
        return light.max() < 24 || light.max() - light.min() < 6
    }

    private fun decode(bytes: ByteArray, side: Int = SIDE): Picture? = Pictures.decode(bytes, side)

    /** Books, comics, app bundles and office files are archives, most with a picture of themselves inside. */
    private fun packed(f: File, ext: String): Picture? = ZipFile(f).use { zip ->
        val images = zip.entries().asSequence().take(5000).filter { !it.isDirectory && it.size < 20 shl 20 && it.name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif") }.toList()
        val e = when (ext) {
            "cbz" -> images.minByOrNull { it.name.lowercase() }
            "xapk", "apks", "apkm" -> images.firstOrNull { it.name.lowercase() in setOf("icon.png", "icon.webp", "icon.jpg") }
            "epub" -> images.filter { "cover" in it.name.lowercase() }.maxByOrNull { it.size } ?: images.maxByOrNull { it.size }
            else -> images.firstOrNull { it.name.lowercase().substringBeforeLast('.').endsWith("thumbnail") }
        } ?: return null
        zip.getInputStream(e).use { decode(it.readBytes()) }
    }
}
