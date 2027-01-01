package com.surge.dm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.surge.dm.App
import com.surge.dm.data.Category
import com.surge.dm.data.Prefs
import com.surge.dm.data.categoryOf
import com.surge.dm.engine.inWords
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.Http
import com.surge.dm.engine.MagnetRedirectException
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.ProbeResult
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.engine.TorrentLink
import com.surge.dm.engine.TorrentMeta
import com.surge.dm.engine.grab.Ext
import com.surge.dm.engine.grab.Grab
import com.surge.dm.engine.grab.GrabFile
import com.surge.dm.engine.grab.GrabResult
import com.surge.dm.engine.grab.Grabber
import com.surge.dm.engine.grab.HiddenBrowser
import com.surge.dm.engine.stream.urlExtension
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.Spotify
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.engine.youtube.YtMusic
import com.surge.dm.ui.components.*
import com.surge.dm.util.Checksum
import com.surge.dm.util.Storage
import com.surge.dm.util.extractUrl
import com.surge.dm.util.formatBytes
import com.surge.dm.util.isMagnet
import com.surge.dm.util.normalizeMagnet
import com.surge.dm.util.parseMagnet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

sealed interface ProbeState {
    data object Idle : ProbeState
    data object Loading : ProbeState
    /** One file. [link] is where it really is, which can differ from the share page that was pasted. */
    data class Ready(val result: ProbeResult, val link: String, val from: RequestSpec) : ProbeState {
        /** The same as one of the files on a page, to find a picture for it. Looking inside only works where parts can be asked for. */
        fun asFile() = GrabFile(link, result.fileName, categoryOf(result.fileName, result.mime), if (result.resumable) result.size else -1, result.mime, from.referer, from.cookies, from.userAgent)
    }
    /** A web page, and the files found on it so far. */
    data class Page(val grab: Grab) : ProbeState
    /** [again]: it may work the next time. */
    data class Error(val message: String, val again: Boolean) : ProbeState
}

private sealed interface TorrentState {
    data object Idle : TorrentState
    data object Loading : TorrentState
    data class Magnet(val name: String?, val hash: String?, val trackers: Int) : TorrentState
    class Ready(val meta: TorrentMeta, val bytes: ByteArray) : TorrentState
    data class Error(val message: String) : TorrentState
}

fun isWebLink(text: String) = Regex("(?i)https?://[^\\s/]+.*").matches(text.trim())
/** Links that mean a song, and not a video of it. */
private fun isSong(link: String) = Spotify.isSpotify(link) || YtMusic.isMusic(link)

/** Starts what is behind a link without asking about it: the usual quality, the usual folder. */
fun addAtOnce(spec: RequestSpec, dir: String = Prefs.downloadDir.value, threads: Int = Prefs.threads.value, startNow: Boolean) {
    val link = spec.url
    val video = YouTube.videoId(link)
    val plain = RequestSpec(link, spec.referer, spec.cookies)
    when {
        isMagnet(link) -> DownloadEngine.addTorrent(normalizeMagnet(link), null, parseMagnet(link)?.name ?: "Magnet link", dir, startNow = startNow)
        urlExtension(link) == "torrent" -> DownloadEngine.addTorrentLink(spec, link.substringBefore('?').substringAfterLast('/'), dir, threads, startNow = startNow)
        isSong(link) -> DownloadEngine.addStream(RequestSpec(link), SoundChoice.of(YouTube.songs(0.0))!!, "", dir, threads, startNow = startNow)
        video != null -> DownloadEngine.addStream(RequestSpec(YouTube.watch(video)), YouTube.usual(), "", dir, threads, startNow = startNow, picture = YouTube.preview(video))
        Sites.knows(link) && !Ext.known(urlExtension(link)) -> DownloadEngine.addStream(plain, YouTube.usual(), "", dir, threads, startNow = startNow)
        else -> DownloadEngine.addHttp(spec, "", dir, threads, startNow = startNow)
    }
}

private fun readTorrent(f: File): TorrentState = runCatching {
    check(f.length() < 60L shl 20)
    val bytes = f.readBytes()
    TorrentState.Ready(TorrentEngine.parse(bytes), bytes)
}.getOrElse { TorrentState.Error("That file isn't a valid .torrent") }

@Composable
fun AddDownload(request: AddRequest, onClose: () -> Unit) {
    // Magnet links, and links that were opened as torrents (…/file.torrent), go in the Torrent tab's box.
    val torrentLink = isMagnet(request.url) || (request.mode == AddMode.TORRENT && request.url.isNotBlank())
    var mode by remember { mutableStateOf(request.mode ?: if (request.torrent != null || torrentLink) AddMode.TORRENT else AddMode.LINK) }
    var url by remember { mutableStateOf(if (torrentLink) "" else request.url) }
    var magnet by remember { mutableStateOf(if (torrentLink) normalizeMagnet(request.url) else "") }
    var batch by remember { mutableStateOf(request.links) }
    var name by remember { mutableStateOf("") }
    var nameEdited by remember { mutableStateOf(false) }
    var dir by remember { mutableStateOf(Prefs.downloadDir.value) }
    var threads by remember { mutableIntStateOf(Prefs.threads.value) }
    var startNow by remember { mutableStateOf(true) }
    var advanced by remember { mutableStateOf(false) }
    var referer by remember { mutableStateOf("") }
    var userAgent by remember { mutableStateOf("") }
    var cookies by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var extraHeaders by remember { mutableStateOf("") }
    var checksum by remember { mutableStateOf("") }
    var probe by remember { mutableStateOf<ProbeState>(ProbeState.Idle) }
    val choice = remember { PageChoice() }
    var torrent by remember { mutableStateOf<TorrentState>(TorrentState.Idle) }
    var torrentFile by remember { mutableStateOf(request.torrent) }

    fun spec(link: String) = RequestSpec(
        url = link.trim(), referer = referer.ifBlank { null }, cookies = cookies.ifBlank { null }, userAgent = userAgent.ifBlank { null },
        headers = extraHeaders.lines().mapNotNull { line -> val k = line.substringBefore(':', "").trim(); if (k.isEmpty()) null else k to line.substringAfter(':').trim() }.toMap(),
        user = user.ifBlank { null }, pass = pass.ifBlank { null },
    )

    /** Somebody who types gets a pause before the link is checked. One that arrives whole is checked at once. */
    val pause = remember { object { private var last = ""; fun after(link: String): Long { val typing = kotlin.math.abs(link.length - last.length) <= 2 && (link.startsWith(last) || last.startsWith(link)); last = link; return if (typing) 500 else 0 }; fun skip() { last = "" } } }
    /** Goes up with every "Try again". */
    var attempt by remember { mutableStateOf(0) }

    LaunchedEffect(Unit) { YtDlp.warm(App.ctx) }
    // A link that is waiting on the clipboard is probably the one that was meant.
    LaunchedEffect(Unit) {
        if (url.isBlank() && magnet.isBlank() && batch.isBlank() && request.torrent == null) withContext(Dispatchers.IO) { Clip.get() }?.takeIf { it != Clip.own }?.let(::extractUrl)?.let {
            if (isMagnet(it)) { magnet = normalizeMagnet(it); mode = AddMode.TORRENT } else url = it
        }
    }
    // A magnet link typed into the Link box belongs to the Torrent tab, once the typing pauses.
    LaunchedEffect(url) { if (isMagnet(url)) { delay(250); magnet = url.trim(); url = ""; mode = AddMode.TORRENT } }

    // Check the link: size, name, and whether it can be split into parts.
    LaunchedEffect(url, referer, cookies, user, pass, userAgent, attempt) {
        val link = url.trim()
        val wait = pause.after(link)
        choice.reset()
        if (!isWebLink(link)) { probe = ProbeState.Idle; return@LaunchedEffect }
        delay(wait)
        probe = ProbeState.Loading
        try {
            Grabber(spec(link), HiddenBrowser(File(App.ctx.cacheDir, "browser"))).run().collect { r ->
                probe = when (r) {
                    is GrabResult.Single -> ProbeState.Ready(r.probe, r.url, spec(link))
                    is GrabResult.Page -> ProbeState.Page(r.grab).also { choice.tickTheOnlyOne(r.grab) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: MagnetRedirectException) {
            magnet = normalizeMagnet(e.magnet); url = ""; mode = AddMode.TORRENT
        } catch (e: Exception) {
            probe = ProbeState.Error(e.inWords() ?: "Couldn't reach the link", again = e !is FatalDownloadException)
        }
        (probe as? ProbeState.Ready)?.let { if (!nameEdited) name = it.result.fileName }
    }

    // A torrent: a file, a magnet link, or a link to a .torrent file.
    LaunchedEffect(torrentFile) {
        val f = torrentFile ?: return@LaunchedEffect
        magnet = ""
        torrent = TorrentState.Loading
        torrent = withContext(Dispatchers.IO) { readTorrent(f) }
    }
    LaunchedEffect(magnet) {
        val m = magnet.trim()
        when {
            m.isEmpty() -> if (torrentFile == null) torrent = TorrentState.Idle
            isMagnet(m) -> {
                torrentFile = null
                val clean = normalizeMagnet(m)
                if (clean != m) magnet = clean // "&amp;" copied from a web page would hide the trackers
                else torrent = parseMagnet(m)?.takeIf { !it.hash.isNullOrBlank() }?.let { TorrentState.Magnet(it.name, it.hash, it.trackers) } ?: TorrentState.Error("That magnet link has no info hash")
            }
            isWebLink(m) -> {
                torrentFile = null
                delay(500)
                torrent = TorrentState.Loading
                torrent = try {
                    when (val got = withContext(Dispatchers.IO) { Http.fetchTorrent(RequestSpec(m)) }) {
                        // The site sent us on to a magnet link: use that instead.
                        is TorrentLink.Magnet -> { magnet = got.uri; TorrentState.Loading }
                        is TorrentLink.File -> runCatching { TorrentState.Ready(TorrentEngine.parse(got.bytes), got.bytes) }.getOrElse { TorrentState.Error("That link didn't give a valid .torrent file") }
                    }
                } catch (e: CancellationException) { throw e } catch (e: Exception) { TorrentState.Error(e.message ?: "Couldn't load a .torrent file from that link") }
            }
            else -> torrent = TorrentState.Error("Paste a magnet link or a link to a .torrent file")
        }
    }

    val batchLinks = remember(batch) { batch.lines().mapNotNull { extractUrl(it) }.distinct() }
    val checksumValid = checksum.isBlank() || Checksum.guessAlgorithm(checksum) != null
    val page = (probe as? ProbeState.Page)?.grab?.takeIf { mode == AddMode.LINK }
    val chosen = page?.let(choice::chosen).orEmpty()
    val canStart = when (mode) {
        AddMode.LINK -> isWebLink(url) && checksumValid && (page == null || chosen.isNotEmpty())
        AddMode.BATCH -> batchLinks.isNotEmpty()
        AddMode.TORRENT -> torrent is TorrentState.Magnet || torrent is TorrentState.Ready
    }

    fun start() {
        if (!canStart) return
        if (!Storage.canWrite(dir)) { Notifier.say("Surge can't write to this folder. Choose another one."); return }
        var id: Long? = null
        var many = 1
        when (mode) {
            AddMode.LINK -> if (page != null) {
                // Several at once always go through the queue, so the "downloads at the same time" limit applies.
                val now = startNow && chosen.size == 1
                many = chosen.size
                chosen.forEach { f ->
                    val own = spec(f.url)
                    val from = RequestSpec(f.url, f.referer, f.cookies, f.agent ?: own.userAgent, if (f.ownSite) own.headers else emptyMap(), own.user.takeIf { f.ownSite }, own.pass.takeIf { f.ownSite })
                    val pick = choice.quality(f)
                    val picture = f.picture ?: f.cover
                    id = when {
                        f.magnet -> DownloadEngine.addTorrent(normalizeMagnet(f.url), null, f.name, dir, now)
                        f.torrent -> { DownloadEngine.addTorrentLink(from, f.name, dir, threads, now); null }
                        pick != null -> DownloadEngine.addStream(from, pick, f.nameFor(pick), dir, threads, now, picture, f.guessed, f.poster)
                        else -> DownloadEngine.addHttp(from, f.name, dir, threads, f.mime, startNow = now, picture = picture, poster = f.poster)
                    }
                    id?.let { Thumbs.keep(it, f) }
                }
            } else {
                val hash = checksum.trim().lowercase()
                val ready = probe as? ProbeState.Ready
                id = DownloadEngine.addHttp(spec(ready?.link ?: url), name.trim(), dir, threads, null, checksum = Checksum.guessAlgorithm(hash)?.let { "$it:$hash" }, startNow = startNow)
                ready?.let { Thumbs.keep(id!!, it.asFile()) }
            }
            // Batches always go through the queue, so the "downloads at the same time" limit applies.
            AddMode.BATCH -> { many = batchLinks.size; batchLinks.forEach { addAtOnce(spec(it), dir, threads, startNow = false) } }
            AddMode.TORRENT -> id = when (val t = torrent) {
                is TorrentState.Ready -> DownloadEngine.addTorrent(magnet.takeIf { isMagnet(it) }, t.bytes, t.meta.name, dir, startNow)
                is TorrentState.Magnet -> DownloadEngine.addTorrent(magnet.trim(), null, t.name ?: "Magnet link", dir, startNow)
                else -> return
            }
        }
        Ui.list(Type.ALL)
        if (many == 1 && id != null && Ui.details != null) Ui.details = id
        Notifier.say(if (many > 1) "$many downloads added" else if (startNow) "Download started" else "Added to the queue")
        onClose()
    }

    val untouched = url.isBlank() && magnet.isBlank() && batch.isBlank() && torrentFile == null
    val height = 652.dp
    val lists = AddMode.entries.associateWith { rememberLazyListState() }
    val first = remember { FocusRequester() }
    // Clicking beside the window by mistake doesn't throw away what was typed in.
    Sheet(onClose, 700.dp, Modifier.heightIn(max = height).fillMaxHeight(), scheme.surfaceContainerLow, clickOutside = untouched) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp)) {
            Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt("New download", 26, 700, line = 34, modifier = Modifier.weight(1f))
                IconBtn(Icons.Rounded.Close, "Close", onClick = onClose)
            }
            Seg(AddMode.entries.map { it.label }, mode.ordinal, Modifier.fillMaxWidth(), listOf(Icons.Rounded.Link, Icons.Rounded.Hub, Icons.AutoMirrored.Rounded.List)) { mode = AddMode.entries[it] }
        }
        Scroller(Modifier.weight(1f), lists.getValue(mode), PaddingValues(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 8.dp)) {
            fun part(key: String, content: @Composable () -> Unit) = item(key) { Box(Modifier.padding(bottom = 14.dp).fillMaxWidth()) { content() } }
            val saveTo: @Composable () -> Unit = { SaveTo(dir) { dir = it } }
            val connections: @Composable () -> Unit = {
                val single = (probe as? ProbeState.Ready)?.result?.resumable == false && mode == AddMode.LINK
                Column {
                    Row { Txt("Connections", 14, 500, scheme.onSurfaceVariant, modifier = Modifier.weight(1f)); Txt(if (single) "1 of 1" else "$threads of 16", 16, 500, scheme.primary, numbers = true) }
                    Dial(threads, 1..16, enabled = !single) { threads = it }
                    Txt(if (single) "This server sends the file in one piece, so only one connection can be used." else "Each connection downloads a separate part of the file at the same time.", 13, color = scheme.onSurfaceVariant, line = 18)
                }
            }
            when (mode) {
                AddMode.LINK -> {
                    part("url") {
                        Field(url, { url = it }, "Link", "https://…", focus = first, error = url.isNotBlank() && !isWebLink(url) && !isMagnet(url), onEnter = ::start) {
                            IconBtn(Icons.Rounded.ContentPaste, "Paste") { Clip.get()?.let { url = (extractUrl(it) ?: it).trim() } }
                        }
                    }
                    if (page != null) {
                        part("page") { PageCard(page, choice) }
                        pageFiles(page, choice)
                        item("gap") { Spacer(Modifier.height(14.dp)) }
                        if (page.files.isNotEmpty()) part("save", saveTo)
                    } else {
                        if (probe != ProbeState.Idle) part("probe") { ProbeCard(probe, name, threads) { pause.skip(); attempt++ } }
                        val probed = (probe as? ProbeState.Ready)?.result
                        if (probed != null && (probed.mime == "application/x-bittorrent" || probed.fileName.endsWith(".torrent", true))) part("torrent?") {
                            InfoCard {
                                Ic(Icons.Rounded.Hub, 26, scheme.primary)
                                Txt("This link is a .torrent file. Open it as a torrent to download what it points to.", modifier = Modifier.weight(1f))
                                TextBtn("Open") { magnet = url.trim(); url = ""; mode = AddMode.TORRENT }
                            }
                        }
                        part("name") {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Field(name, { name = it; nameEdited = it.isNotBlank() }, "File name", "Detected automatically", Modifier.weight(1f), onEnter = ::start)
                                Box(Modifier.weight(1f)) { saveTo() }
                            }
                        }
                    }
                    part("connections", connections)
                    part("advanced") {
                        Column(Modifier.background(scheme.surfaceContainerHigh, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp))) {
                            Row(Modifier.fillMaxWidth().height(52.dp).clickable { advanced = !advanced }.padding(horizontal = 18.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                                Ic(Icons.Rounded.Key, 22, scheme.onSurfaceVariant); Txt("Advanced · login, cookies, headers", w = 500, modifier = Modifier.weight(1f)); Ic(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore)
                            }
                            if (advanced) {
                                // The options come into view where they opened.
                                LaunchedEffect(Unit) { lists.getValue(AddMode.LINK).let { l -> l.animateScrollToItem((l.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) } }
                                val c = scheme.surfaceContainerHigh
                                Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 16.dp), Arrangement.spacedBy(14.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Field(user, { user = it }, "Username", modifier = Modifier.weight(1f), back = c, small = true)
                                        Field(pass, { pass = it }, "Password", modifier = Modifier.weight(1f), back = c, small = true, password = true)
                                    }
                                    Field(referer, { referer = it }, "Referer (page the link came from)", back = c, small = true)
                                    Field(cookies, { cookies = it }, "Cookies  (name=value; name2=value2)", back = c, small = true)
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Field(userAgent, { userAgent = it }, "User agent", modifier = Modifier.weight(1f), back = c, small = true)
                                        Field(checksum, { checksum = it }, Checksum.guessAlgorithm(checksum)?.let { "Checksum · $it" } ?: "Checksum (MD5, SHA-1 or SHA-256)", modifier = Modifier.weight(1f), back = c, small = true, error = !checksumValid)
                                    }
                                    Field(extraHeaders, { extraHeaders = it }, "Extra headers (Name: value, one per line)", back = c, small = true, lines = 2)
                                }
                            }
                        }
                    }
                }
                AddMode.TORRENT -> {
                    part("magnet") {
                        Field(magnet, { magnet = it }, "Magnet link or .torrent URL", "magnet:?xt=urn:btih:…", focus = first, onEnter = ::start) {
                            IconBtn(Icons.Rounded.ContentPaste, "Paste") { Clip.get()?.let { magnet = (extractUrl(it) ?: it).trim() } }
                        }
                    }
                    part("file") {
                        Btn("Choose a .torrent file", Icons.Rounded.UploadFile, Look.OUTLINE, modifier = Modifier.fillMaxWidth()) {
                            Pick.file("Open a .torrent file", "Torrent files", "*.torrent") { torrentFile = it }
                        }
                    }
                    if (torrent != TorrentState.Idle) part("torrent") { TorrentCard(torrent) }
                    part("save", saveTo)
                }
                AddMode.BATCH -> {
                    part("links") {
                        Column {
                            Field(batch, { batch = it }, "Links, one per line", "https://…", lines = 6, focus = first)
                            Txt(if (batchLinks.isEmpty()) "Paste several links; magnet links work too" else "${batchLinks.size} link${if (batchLinks.size == 1) "" else "s"} found", 13, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 14.dp, top = 8.dp))
                        }
                    }
                    if (batchLinks.any(::isSong)) part("audio") {
                        Box(Modifier.fillMaxWidth().background(scheme.surfaceContainerHigh, RoundedCornerShape(24.dp)).padding(16.dp)) { SoundOptions(YouTube.songs(0.0), scope = "For songs from Spotify and YouTube Music") }
                    }
                    part("save", saveTo)
                    part("connections", connections)
                }
            }
        }
        Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Seg(listOf("Start now", "Add to queue"), if (startNow) 0 else 1, Modifier.widthIn(max = 270.dp).fillMaxWidth(), check = false) { startNow = it == 0 } }
            Btn("Cancel", look = Look.OUTLINE, onClick = onClose)
            Btn(
                when {
                    mode == AddMode.BATCH && batchLinks.size > 1 -> "Download ${batchLinks.size} files"
                    mode == AddMode.TORRENT -> "Download torrent"
                    page != null && chosen.isEmpty() -> if (page.files.any { it.photo }) "Choose photos" else "Choose files"
                    chosen.size > 1 && chosen.all { it.photo } -> "Download ${chosen.size} photos"
                    chosen.size > 1 -> "Download ${chosen.size} files"
                    else -> "Download"
                }, Icons.Rounded.Download, enabled = canStart, onClick = ::start,
            )
        }
    }
}

@Composable
private fun SaveTo(dir: String, onPick: (String) -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(scheme.surfaceContainerHigh).clickable { Pick.folder(dir, "Save downloads to") { onPick(it.path) } }.heightIn(min = 56.dp).padding(start = 18.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    val free by produceState(-1L, dir) { value = withContext(Dispatchers.IO) { Storage.freeSpace(dir) } }
    Column(Modifier.weight(1f)) {
        Txt(Storage.pretty(dir), 14, max = 2)
        Txt("Save to" + if (free >= 0) " · ${formatBytes(free)} free" else "", 12, color = scheme.onSurfaceVariant, line = 16)
    }
    Ic(Icons.Rounded.Folder, 24, scheme.primary, what = "Change folder")
}

/** A box to type in, with its name in the line around it. */
@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, hint: String = "", modifier: Modifier = Modifier.fillMaxWidth(), lines: Int = 1, small: Boolean = false, password: Boolean = false, error: Boolean = false,
    back: Color = scheme.surfaceContainerLow, focus: FocusRequester? = null, onEnter: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null,
) {
    val touch = remember { MutableInteractionSource() }
    val focused by touch.collectIsFocusedAsState()
    // Text that wasn't typed here has the cursor at its end.
    var typed by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val shown = if (typed.text == value) typed else TextFieldValue(value, TextRange(value.length))
    val shape = RoundedCornerShape(if (small) 16.dp else 20.dp)
    val line = if (error) scheme.error else if (focused) scheme.primary else scheme.outline
    val height: Dp = if (small) 50.dp else 56.dp
    // Ready to type in at once.
    if (focus != null) LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = if (small) 14.sp else 16.sp, lineHeight = if (small) 20.sp else 24.sp, color = scheme.onSurface))
    Box(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = height).border(if (focused || error) 2.dp else 1.dp, line, shape).padding(start = 18.dp, end = if (trailing == null) 18.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                shown, { typed = it; if (it.text != value) onChange(it.text) }, Modifier.weight(1f).padding(vertical = 15.dp).then(if (focus != null) Modifier.focusRequester(focus) else Modifier).semantics { contentDescription = label },
                textStyle = style, singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else lines + 2, cursorBrush = SolidColor(scheme.primary), interactionSource = touch,
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(imeAction = if (lines == 1) ImeAction.Done else ImeAction.Default), keyboardActions = KeyboardActions(onDone = { onEnter?.invoke() }),
                decorationBox = { inner -> Box { if (value.isEmpty() && hint.isNotEmpty()) Txt(hint, if (small) 14 else 16, color = scheme.onSurfaceVariant.copy(alpha = 0.8f), line = if (small) 20 else 24, max = 1); inner() } },
            )
            trailing?.invoke()
        }
        Txt(label, 12, color = if (error) scheme.error else if (focused) scheme.primary else scheme.onSurfaceVariant, line = 16, max = 1, modifier = Modifier.offset(14.dp, (-8).dp).background(back).padding(horizontal = 5.dp))
    }
}

@Composable
private fun InfoCard(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().background(scheme.surfaceContainerHigh, RoundedCornerShape(22.dp)).heightIn(min = 68.dp).padding(horizontal = 14.dp, vertical = 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically, content = content,
)

@Composable
private fun Badge(ok: Boolean) = Box(Modifier.background(if (ok) scheme.primary else scheme.error, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 4.dp)) { Txt(if (ok) "OK" else "Error", 14, 600, if (ok) scheme.onPrimary else scheme.onError) }

@Composable
private fun RowScope.Two(title: String, text: String) = Column(Modifier.weight(1f)) { Txt(title, 16, 500, line = 22, max = 2); Txt(text, 13, color = scheme.onSurfaceVariant, line = 18, max = 2) }

@Composable
private fun ProbeCard(state: ProbeState, name: String, threads: Int, onAgain: () -> Unit) = when (state) {
    ProbeState.Idle, is ProbeState.Page -> Unit
    ProbeState.Loading -> InfoCard { LoadingIndicator(Modifier.size(44.dp)); Txt("Checking the link…", 16, 500) }
    is ProbeState.Error -> InfoCard { Ic(Icons.Rounded.ErrorOutline, 28, scheme.error); Txt(state.message, modifier = Modifier.weight(1f)); if (state.again) Btn("Try again", look = Look.TONAL, height = 40.dp, onClick = onAgain) else Badge(false) }
    is ProbeState.Ready -> InfoCard {
        val r = state.result
        FileTile(categoryOf(name.ifBlank { r.fileName }, r.mime), rememberPicture(state.asFile()), 48.dp)
        Two((if (r.size > 0) "Size ${formatBytes(r.size)}" else "Size unknown") + if (r.resumable) " · resumable" else "", r.host + if (r.resumable) " · split into $threads parts ✓" else " · single connection")
        Badge(true)
    }
}

@Composable
private fun TorrentCard(state: TorrentState) = when (state) {
    TorrentState.Idle -> Unit
    TorrentState.Loading -> InfoCard { LoadingIndicator(Modifier.size(44.dp)); Txt("Reading torrent…", 16, 500) }
    is TorrentState.Error -> InfoCard { Ic(Icons.Rounded.ErrorOutline, 28, scheme.error); Txt(state.message, modifier = Modifier.weight(1f)) }
    is TorrentState.Magnet -> InfoCard {
        TypeTile(Category.TORRENT)
        Two(state.name ?: "Magnet link", "Size and files are fetched from peers" + if (state.trackers > 0) " · ${state.trackers} tracker${if (state.trackers == 1) "" else "s"}" else "")
        Ic(Icons.Rounded.CheckCircle, 24, scheme.primary)
    }
    is TorrentState.Ready -> InfoCard {
        val m = state.meta
        TypeTile(Category.TORRENT)
        Two(m.name, "${formatBytes(m.size)} · ${m.files} file${if (m.files == 1) "" else "s"} · ${m.pieces} pieces of ${formatBytes(m.pieceSize.toLong())}")
        Badge(true)
    }
}
