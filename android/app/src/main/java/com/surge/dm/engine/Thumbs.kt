package com.surge.dm.engine

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.surge.dm.data.Category
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Status
import com.surge.dm.data.categoryOf
import com.surge.dm.engine.grab.Ext
import com.surge.dm.engine.grab.GrabFile
import com.surge.dm.engine.stream.Dash
import com.surge.dm.engine.stream.Hls
import com.surge.dm.engine.youtube.Spotify
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.util.Storage
import com.surge.dm.util.sanitizeFileName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import kotlin.math.abs

/**
 * A small picture of every file that has one: what the site shows for a video, or else a frame of the video itself, the
 * cover of a song or a book, the icon of an app, the first page of a PDF. Pictures of downloads are kept in the app's
 * own folder, so they are still there when the site's own is gone.
 */
object Thumbs {
    /** Longest side of the pictures that are kept. */
    private const val SIDE = 480
    /** Longest side of the pictures in the details: more than a phone's screen can show. */
    private const val FULL = 1920
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @OptIn(ExperimentalCoroutinesApi::class) private val net = Dispatchers.IO.limitedParallelism(4)
    /** Looking into videos takes the phone's video hardware. One at a time, and two while something is stuck. */
    @OptIn(ExperimentalCoroutinesApi::class) private val frames = Dispatchers.IO.limitedParallelism(2)

    private val memory = object : LruCache<String, Bitmap>(28 shl 20) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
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
    internal fun forget() { memory.evictAll(); sharp.evictAll(); none.clear() }

    private fun folder() = File(app.filesDir, "thumbs")
    private fun file(id: Long) = File(folder(), "$id")

    // ── Before the download: what the add window shows ──

    fun ready(f: GrabFile): Bitmap? = memory.get("grab ${f.key}")

    /** The picture for a file that was found behind a link, or null. */
    suspend fun of(f: GrabFile): Bitmap? {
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
                (f.category == Category.VIDEO || f.category == Category.MUSIC) && f.size > 0 -> look { inside(f.category) { it.setDataSource(f.url, headers(spec)) } }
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

    private fun headers(spec: RequestSpec) = buildMap {
        put("User-Agent", spec.userAgent?.takeIf { it.isNotBlank() } ?: Http.DEFAULT_UA)
        spec.referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
        spec.cookies?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
    }

    private suspend fun fetch(url: String, referer: String?, spec: RequestSpec? = null): Bitmap? = withContext(net) {
        runCatching { decode(Http.fetchBytes(spec ?: RequestSpec(url, referer?.takeIf { it.startsWith("http") }), 12 shl 20)) }.getOrNull()
    }

    /** Android's own reader can wait for a slow server for minutes, and can't be stopped: go on without it then. */
    private suspend fun look(work: () -> Bitmap?): Bitmap? {
        val job = scope.async(frames) { runCatching(work).getOrNull() }
        return withTimeoutOrNull(15_000) { job.await() }
    }

    /** A frame from the start of a streamed video. */
    private fun firstPiece(f: GrabFile, spec: RequestSpec): Bitmap? {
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
            return inside(Category.VIDEO) { it.setDataSource(temp.path) }
        } finally {
            temp.delete()
        }
    }

    // ── In the details, as sharp as the site has it ──

    private val sharp = LruCache<String, Bitmap>(2)
    private val GOOGLE = Regex("(?:googleusercontent|ggpht)\\.com/")
    private val SIZE = Regex("=w\\d+-h\\d+")
    private val SPOTIFY = Regex("^(https://[\\w.\\-]+/image/ab67616d0000)[0-9a-f]{4}([0-9a-f]{24})$")

    fun readyFull(item: DownloadItem): Bitmap? = if (::app.isInitialized) sharp.get(fullFile(item).name) else null

    /** Addresses that say how big a picture is wanted, asked for the original (Google and Spotify, which have album covers). */
    internal fun bigger(url: String): List<String> = when {
        GOOGLE.containsMatchIn(url) -> listOf(url.replace(SIZE, "=w2000-h2000"))
        else -> SPOTIFY.find(url)?.destructured?.let { (site, picture) -> listOf("82c1", "b273").map { "$site$it$picture" } }.orEmpty()
    } + url

    /** Where the picture of a download is in its full size, the best first. */
    internal fun originals(item: DownloadItem): List<String> {
        val id = YouTube.videoId(item.url)
        val shown = item.picture ?: id?.let(YouTube::preview)
        return (item.art?.let(::bigger).orEmpty() + (if (id != null && shown!!.startsWith(YouTube.previews)) YouTube.originals(id) else emptyList()) + shown?.let(::bigger).orEmpty()).distinct()
    }

    /** Which addresses a kept picture was found with is part of its name: with better ones it's fetched anew. */
    private fun fullFile(item: DownloadItem) = File(folder(), "${item.id}.${Integer.toHexString(originals(item).hashCode())}")

    /** The picture of a download the way its site has it. A finished picture, video or song without one shows its own. Null if there is nothing better than [of]. */
    suspend fun full(item: DownloadItem): Bitmap? {
        if (!::app.isInitialized) return null
        readyFull(item)?.let { return it }
        val done = item.status == Status.COMPLETED
        val own = suspend { if (done) look { runCatching { of(item.file, item.category, FULL) }.getOrNull() } else null }
        val b = when (item.category) {
            Category.IMAGE -> own()
            Category.VIDEO, Category.MUSIC -> original(item) ?: own()
            else -> null
        } ?: return null
        if (DownloadStore.get(item.id) != null) sharp.put(fullFile(item).name, b)
        return b
    }

    private suspend fun original(item: DownloadItem): Bitmap? = withContext(net) {
        val kept = fullFile(item)
        if (kept.exists()) runCatching { decode(ImageDecoder.createSource(kept), FULL) }.getOrNull()?.let { return@withContext unframed(it) }
        var missed = false
        for (link in originals(item)) {
            ensureActive()
            val bytes = try {
                Http.fetchBytes(RequestSpec(link, (item.referer ?: item.url).takeIf { it.startsWith("http") }), 10 shl 20)
            } catch (_: IOException) {
                missed = true // The connection, and not the picture. A smaller one will do for now.
                continue
            } catch (_: Exception) {
                continue
            }
            // YouTube has a grey stand-in for sizes that a video doesn't have.
            val b = runCatching { decode(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)), FULL) }.getOrNull()?.takeIf { maxOf(it.width, it.height) > 120 } ?: continue
            if (!missed && DownloadStore.get(item.id) != null) runCatching {
                folder().listFiles { f -> f.name.startsWith("${item.id}.") }?.forEach { it.delete() }
                folder().mkdirs()
                val temp = File(folder(), "${item.id}.part${System.nanoTime()}")
                temp.writeBytes(bytes); temp.renameTo(kept)
            }
            return@withContext unframed(b)
        }
        null
    }

    /**
     * Puts the picture of a video or a song next to it as a file of its own, just as its site sent it (or as it is in the
     * song). Saved before, it's that one again. Throws an [IOException] if it can't be written, and gives null without a picture.
     */
    suspend fun export(item: DownloadItem): File? = withContext(Dispatchers.IO) {
        val shown = full(item) ?: return@withContext null
        if (!fullFile(item).isFile) original(item) // the connection may have been bad before
        val bytes = (fullFile(item).takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() } ?: inSong(item))?.takeIf { b ->
            // With black bars, or smaller than what's on the screen: what's on the screen is better.
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(b, 0, b.size, it) }
            maxOf(o.outWidth, o.outHeight) >= maxOf(shown.width, shown.height) && abs(o.outWidth * shown.height - o.outHeight * shown.width) <= 4 * maxOf(o.outWidth, o.outHeight)
        } ?: ByteArrayOutputStream().also { shown.compress(if (shown.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
        val ext = item.fileName.substringAfterLast('.', "").lowercase()
        val name = sanitizeFileName((if (Ext.known(ext)) item.fileName.dropLast(ext.length + 1) else item.fileName).ifBlank { "Picture" } + "." + kindOf(bytes))
        val dir = File(item.dir)
        File(dir, name).takeIf { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }?.let { return@withContext it }
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("No such folder")
        val temp = File(dir, ".surge-picture-${System.nanoTime()}.tmp")
        try {
            temp.writeBytes(bytes)
            val target = Storage.uniqueFile(dir, name)
            if (!temp.renameTo(target)) throw IOException("Couldn't be named")
            Storage.scan(app, target)
            target
        } finally {
            temp.delete()
        }
    }

    private fun inSong(item: DownloadItem): ByteArray? = if (item.category != Category.MUSIC || item.status != Status.COMPLETED) null else runCatching {
        val r = MediaMetadataRetriever()
        try { r.setDataSource(item.file.path); r.embeddedPicture } finally { runCatching { r.release() } }
    }.getOrNull()

    /** What kind of picture this is, by how it begins. */
    internal fun kindOf(b: ByteArray): String {
        fun has(at: Int, text: String) = b.size >= at + text.length && text.indices.all { b[at + it] == text[it].code.toByte() }
        return when {
            has(1, "PNG") -> "png"
            has(0, "GIF8") -> "gif"
            has(0, "RIFF") && has(8, "WEBP") -> "webp"
            has(4, "ftypavi") -> "avif"
            has(4, "ftyphei") || has(4, "ftypmif") -> "heic"
            else -> "jpg"
        }
    }

    /** YouTube's older pictures are 4:3, with black bars above and below a wide video. */
    internal fun unframed(b: Bitmap): Bitmap {
        if (b.width * 3 != b.height * 4) return b
        val bar = b.height / 8
        val black = listOf(bar / 4, bar / 2, b.height - 1 - bar / 2, b.height - 1 - bar / 4).all { y ->
            (1..15).all { x -> b.getPixel(b.width * x / 16, y).let { Color.red(it) + Color.green(it) + Color.blue(it) < 60 } }
        }
        return if (black) Bitmap.createBitmap(b, 0, bar, b.width, b.height - 2 * bar) else b
    }

    /** Some sites' addresses stop working after some hours, so their pictures are fetched while the download starts. */
    fun prepareOriginal(item: DownloadItem) {
        if (!::app.isInitialized || item.art == null || NetworkMonitor.metered.value || fullFile(item).exists()) return
        scope.launch { original(item) }
    }

    // ── Downloads ──

    fun ready(id: Long): Bitmap? = memory.get("$id")

    /** Looks that are going on. Several screens can want the same picture. */
    private val looking = HashMap<String, Deferred<Bitmap?>>()

    /** The picture of a download, or null if there is none (yet). */
    suspend fun of(item: DownloadItem): Bitmap? {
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

    private suspend fun find(item: DownloadItem, link: String?, stage: String): Bitmap? {
        runCatching { BitmapFactory.decodeFile(file(item.id).path) }.getOrNull()?.let { memory.put("${item.id}", it); return it }
        if (!none.add(stage)) return null
        val bitmap = link?.let { l -> if (none.add("${item.id} $l")) fetch(l, item.referer ?: item.url) else null }
            ?: when (stage(item)) {
                2 -> look { of(item.file, item.category) }
                1 -> look { early(item) }
                else -> null
            }
        if (bitmap == null || DownloadStore.get(item.id) == null) return null
        memory.put("${item.id}", bitmap)
        save(item.id, bitmap)
        return bitmap
    }

    /** Gets the picture of a new download at once: by the time someone looks, its address may have run out. */
    fun prepare(item: DownloadItem) {
        if (!::app.isInitialized || item.picture == null || ready(item.id) != null) return
        scope.launch { if (of(item) != null) _changes.update { it + (item.id to (it[item.id] ?: 0) + 1) } }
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
    private fun early(item: DownloadItem): Bitmap? {
        val f = if (item.kind == Kind.STREAM) File(StreamDownloader.tempDir(app, item.id), "v.bin") else item.tempFile
        if (item.category != Category.VIDEO && item.category != Category.MUSIC || f.length() == 0L) return null
        return inside(item.category) { it.setDataSource(f.path) }
    }

    /** The download is complete. A picture shows itself then, and not what its page showed. */
    fun completed(item: DownloadItem) {
        if (!::app.isInitialized || item.category != Category.IMAGE) return
        scope.launch {
            val bitmap = runCatching { of(item.file, Category.IMAGE) }.getOrNull() ?: return@launch
            memory.put("${item.id}", bitmap)
            save(item.id, bitmap)
            _changes.update { it + (item.id to (it[item.id] ?: 0) + 1) }
        }
    }

    fun delete(id: Long) {
        memory.remove("$id"); sharp.snapshot().keys.filter { it.startsWith("$id.") }.forEach(sharp::remove)
        if (::app.isInitialized) scope.launch { file(id).delete(); folder().listFiles { f -> f.name.startsWith("$id.") }?.forEach { it.delete() } }
    }

    private fun save(id: Long, b: Bitmap) {
        if (DownloadStore.get(id) == null) return
        runCatching {
            folder().mkdirs()
            val temp = File(folder(), "$id.new")
            temp.outputStream().use { b.compress(if (b.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 86, it) }
            temp.renameTo(file(id))
        }
    }

    // ── Files on the phone ──

    /** A picture of a finished file; for a folder, of the biggest video, or else of a picture in it. */
    internal fun of(f: File, kind: Category, side: Int = SIDE): Bitmap? {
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
            category == Category.VIDEO || category == Category.MUSIC -> inside(category, side) { it.setDataSource(f.path) }
            category == Category.IMAGE -> decode(ImageDecoder.createSource(f), side)
            ext == "apk" -> icon(f)
            ext == "pdf" -> firstPage(f)
            ext in setOf("epub", "cbz", "xapk", "apks", "apkm", "docx", "pptx", "xlsx", "odt", "odp", "ods") -> packed(f, ext)
            else -> null
        }
    }

    /** The cover of a song, or a frame of a video. The very start is often black, so it looks a little further in. */
    private fun inside(category: Category, side: Int = SIDE, open: (MediaMetadataRetriever) -> Unit): Bitmap? {
        val r = MediaMetadataRetriever()
        try {
            open(r)
            val cover = { r.embeddedPicture?.let { decode(it, side) } }
            if (category == Category.MUSIC) return cover()
            val length = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            var best: Bitmap? = null
            for (at in listOf((length / 10).coerceAtMost(20_000), length / 3, length * 2 / 3, 0L).distinct()) {
                val b = runCatching { r.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side) }.getOrNull() ?: continue
                if (!dull(b)) return small(b, side)
                if (best == null) best = b
            }
            return best?.let { small(it, side) } ?: cover()
        } finally {
            runCatching { r.release() }
        }
    }

    /** All black, or all one colour. */
    internal fun dull(b: Bitmap): Boolean {
        val s = Bitmap.createScaledBitmap(b, 12, 12, true)
        val px = IntArray(144)
        (if (s.config == Bitmap.Config.HARDWARE) s.copy(Bitmap.Config.ARGB_8888, false) else s).getPixels(px, 0, 12, 0, 0, 12, 12)
        val light = px.map { (Color.red(it) * 3 + Color.green(it) * 6 + Color.blue(it)) / 10 }
        return light.max() < 24 || light.max() - light.min() < 6
    }

    private fun decode(bytes: ByteArray, side: Int = SIDE): Bitmap? = decode(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)), side)

    private fun decode(source: ImageDecoder.Source, side: Int = SIDE): Bitmap? = ImageDecoder.decodeBitmap(source) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (w, h) = info.size.width to info.size.height
        val k = maxOf(w, h).toFloat() / side
        if (k > 1) d.setTargetSize((w / k).toInt().coerceAtLeast(1), (h / k).toInt().coerceAtLeast(1))
    }.takeIf { it.width >= 16 && it.height >= 16 }

    private fun small(b: Bitmap, side: Int = SIDE): Bitmap {
        val k = maxOf(b.width, b.height).toFloat() / side
        return if (k <= 1) b else Bitmap.createScaledBitmap(b, (b.width / k).toInt().coerceAtLeast(1), (b.height / k).toInt().coerceAtLeast(1), true)
    }

    private fun icon(f: File): Bitmap? {
        val pm: PackageManager = app.packageManager
        val info = pm.getPackageArchiveInfo(f.path, 0)?.applicationInfo ?: return null
        info.sourceDir = f.path; info.publicSourceDir = f.path // otherwise its own icon isn't found
        val d = info.loadIcon(pm) ?: return null
        (d as? BitmapDrawable)?.bitmap?.let { return small(it) }
        return Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888).also { b -> d.setBounds(0, 0, 192, 192); d.draw(Canvas(b)) }
    }

    private fun firstPage(f: File): Bitmap? = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { pdf ->
            if (pdf.pageCount == 0) return null
            pdf.openPage(0).use { p ->
                val k = maxOf(p.width, p.height).toFloat() / SIDE
                Bitmap.createBitmap((p.width / k).toInt().coerceAtLeast(1), (p.height / k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
                    it.eraseColor(Color.WHITE)
                    p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    it.setHasAlpha(false)
                }
            }
        }
    }

    /** Books, comics, app bundles and office files are archives, most with a picture of themselves inside. */
    private fun packed(f: File, ext: String): Bitmap? = ZipFile(f).use { zip ->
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
