@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.surge.dm.ui

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import android.net.Uri
import android.webkit.URLUtil
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.surge.dm.data.Prefs
import com.surge.dm.data.categoryOf
import com.surge.dm.engine.FatalDownloadException
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.Http
import com.surge.dm.engine.MagnetRedirectException
import com.surge.dm.engine.grab.Grab
import com.surge.dm.engine.grab.GrabResult
import com.surge.dm.engine.grab.Grabber
import com.surge.dm.engine.grab.HiddenBrowser
import com.surge.dm.engine.Thumbs
import com.surge.dm.engine.grab.Ext
import com.surge.dm.engine.grab.GrabFile
import com.surge.dm.engine.stream.urlExtension
import com.surge.dm.ui.components.FileTile
import com.surge.dm.ui.components.rememberPicture
import com.surge.dm.engine.youtube.Sites
import com.surge.dm.engine.youtube.Spotify
import com.surge.dm.engine.youtube.YouTube
import com.surge.dm.engine.youtube.YtMusic
import com.surge.dm.engine.ProbeResult
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.TorrentLink
import com.surge.dm.util.normalizeMagnet
import com.surge.dm.engine.TorrentEngine
import com.surge.dm.engine.TorrentMeta
import com.surge.dm.ui.components.TypeTile
import com.surge.dm.util.Checksum
import com.surge.dm.util.Storage
import com.surge.dm.util.extractUrl
import com.surge.dm.util.formatBytes
import com.surge.dm.util.isMagnet
import com.surge.dm.util.parseMagnet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AddMode(val label: String) { LINK("Link"), TORRENT("Torrent"), BATCH("Multiple") }

data class AddRequest(
    val url: String = "",
    val fileName: String = "",
    val mime: String? = null,
    val torrentUri: Uri? = null,
    val mode: AddMode? = null,
)

private sealed interface ProbeState {
    data object Idle : ProbeState
    data object Loading : ProbeState
    /** One file. [link] is where it really is, which can differ from the share page that was pasted. */
    data class Ready(val result: ProbeResult, val link: String, val from: RequestSpec) : ProbeState {
        /** The same as one of the files on a page, to find a picture for it. Looking inside only works where parts can be asked for. */
        fun asFile() = GrabFile(
            link, result.fileName, categoryOf(result.fileName, result.mime), if (result.resumable) result.size else -1, result.mime, from.referer, from.cookies, from.userAgent,
        )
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
    data class File(val meta: TorrentMeta, val bytes: ByteArray) : TorrentState
    data class Error(val message: String) : TorrentState
}

/** Links that mean a song, and not a video of it. */
private fun isSong(link: String) = Spotify.isSpotify(link) || YtMusic.isMusic(link)

@Composable
fun AddDownloadSheet(request: AddRequest, onDismiss: () -> Unit, preview: Boolean = false) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current

    var mode by remember {
        mutableStateOf(request.mode ?: if (request.torrentUri != null || isMagnet(request.url)) AddMode.TORRENT else AddMode.LINK)
    }
    // Magnet links, and links that were opened as torrents (…/file.torrent), go in the Torrent tab's box.
    val torrentLink = isMagnet(request.url) || (request.mode == AddMode.TORRENT && request.url.isNotBlank())
    var url by remember { mutableStateOf(if (torrentLink) "" else request.url) }
    var magnet by remember { mutableStateOf(if (torrentLink) normalizeMagnet(request.url) else "") }
    var batch by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(request.fileName) }
    var nameEdited by remember { mutableStateOf(request.fileName.isNotBlank()) }
    var dir by remember { mutableStateOf(Prefs.downloadDir.value) }
    var threads by remember { mutableFloatStateOf(Prefs.threads.value.toFloat()) }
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
    var linkBefore by remember { mutableIntStateOf(0) }
    /** Goes up with every "Try again". */
    var attempt by remember { mutableIntStateOf(0) }
    val choice = remember { PageChoice() }
    val activity = LocalActivity.current
    var torrent by remember { mutableStateOf<TorrentState>(TorrentState.Idle) }
    var needAccess by remember { mutableStateOf(false) }

    fun spec(link: String) = RequestSpec(
        url = link.trim(),
        referer = referer.ifBlank { null },
        cookies = cookies.ifBlank { null },
        userAgent = userAgent.ifBlank { null },
        headers = extraHeaders.lines().mapNotNull { line ->
            val k = line.substringBefore(':', "").trim()
            if (k.isEmpty()) null else k to line.substringAfter(':').trim()
        }.toMap(),
        user = user.ifBlank { null },
        pass = pass.ifBlank { null },
    )

    // Pick up a copied link when the sheet opens empty.
    LaunchedEffect(Unit) {
        // What reads video links needs a moment to start: long enough to paste one.
        if (!preview) YouTube.warm()
        if (url.isBlank() && magnet.isBlank() && request.torrentUri == null) {
            clipboard.getText()?.text?.let(::extractUrl)?.let {
                if (isMagnet(it)) { magnet = it; mode = AddMode.TORRENT } else url = it
            }
        }
    }

    // A magnet link typed into the Link box belongs to the Torrent tab.
    LaunchedEffect(url) {
        if (isMagnet(url)) { magnet = url.trim(); url = ""; mode = AddMode.TORRENT }
    }

    // Check the link: size, name, and whether it can be split into parts.
    LaunchedEffect(url, referer, cookies, user, pass, userAgent, attempt) {
        val link = url.trim()
        // While somebody is typing, wait for the end of the link. A pasted one is there at once.
        val typed = kotlin.math.abs(link.length - linkBefore) <= 2
        linkBefore = link.length
        if (!URLUtil.isNetworkUrl(link)) { probe = ProbeState.Idle; return@LaunchedEffect }
        delay(if (typed) 600 else 50)
        probe = ProbeState.Loading
        choice.reset()
        val browser = if (preview) null else activity?.let(::HiddenBrowser)
        try {
            Grabber(spec(link), browser).run().collect { r ->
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
            probe = ProbeState.Error(e.message ?: "Couldn't reach the link", again = e !is FatalDownloadException)
        }
        (probe as? ProbeState.Ready)?.let { if (!nameEdited) name = it.result.fileName }
    }

    // Torrent input: a picked file, a magnet link, or a link to a .torrent file.
    val pickTorrent = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            torrent = TorrentState.Loading
            torrent = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    TorrentState.File(TorrentEngine.parse(bytes), bytes)
                }.getOrElse { TorrentState.Error("That file isn't a valid .torrent") }
            }
            magnet = ""
        }
    }
    LaunchedEffect(Unit) {
        request.torrentUri?.let { uri ->
            torrent = TorrentState.Loading
            torrent = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    TorrentState.File(TorrentEngine.parse(bytes), bytes)
                }.getOrElse { TorrentState.Error("That file isn't a valid .torrent") }
            }
        }
    }
    LaunchedEffect(magnet) {
        val m = magnet.trim()
        when {
            m.isEmpty() -> if (torrent !is TorrentState.File && torrent !is TorrentState.Loading) torrent = TorrentState.Idle
            isMagnet(m) -> {
                val clean = normalizeMagnet(m)
                if (clean != m) magnet = clean // e.g. "&amp;" copied from a web page would hide the trackers
                else torrent = parseMagnet(m)?.let { TorrentState.Magnet(it.name, it.hash, it.trackers) }
                    ?: TorrentState.Error("That magnet link has no info hash")
            }
            URLUtil.isNetworkUrl(m) -> {
                delay(500)
                torrent = TorrentState.Loading
                val result = withContext(Dispatchers.IO) { runCatching { Http.fetchTorrent(RequestSpec(m)) } }
                result.fold(
                    onSuccess = { got ->
                        when (got) {
                            // The site sent us on to a magnet link: use that instead.
                            is TorrentLink.Magnet -> magnet = got.uri
                            is TorrentLink.File -> torrent = runCatching { TorrentState.File(TorrentEngine.parse(got.bytes), got.bytes) }
                                .getOrElse { TorrentState.Error("That link didn't give a valid .torrent file") }
                        }
                    },
                    onFailure = { torrent = TorrentState.Error(it.message ?: "Couldn't load a .torrent file from that link") },
                )
            }
            else -> torrent = TorrentState.Error("Paste a magnet link or a link to a .torrent file")
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val path = uri?.let(Storage::treeUriToPath)
        if (path != null) {
            dir = path
            if (!Storage.canWrite(path) && !Storage.hasAllFilesAccess()) needAccess = true
        }
    }

    fun close() {
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }

    val batchLinks = batch.lines().mapNotNull { extractUrl(it) }.distinct()
    val checksumValid = checksum.isBlank() || Checksum.guessAlgorithm(checksum) != null
    val page = (probe as? ProbeState.Page)?.grab?.takeIf { mode == AddMode.LINK }
    val chosen = page?.let(choice::chosen).orEmpty()
    val canStart = when (mode) {
        AddMode.LINK -> URLUtil.isNetworkUrl(url.trim()) && checksumValid && (page == null || chosen.isNotEmpty())
        AddMode.BATCH -> batchLinks.isNotEmpty()
        AddMode.TORRENT -> torrent is TorrentState.Magnet || torrent is TorrentState.File
    }

    fun start() {
        when (mode) {
            AddMode.LINK -> if (page != null) {
                // Several at once always go through the queue, so the "downloads at the same time" limit applies.
                val now = startNow && chosen.size == 1
                chosen.forEach { f ->
                    val own = spec(f.url)
                    val from = RequestSpec(
                        f.url, f.referer, f.cookies, f.agent ?: own.userAgent, if (f.ownSite) own.headers else emptyMap(),
                        own.user.takeIf { f.ownSite }, own.pass.takeIf { f.ownSite },
                    )
                    val pick = choice.quality(f)
                    val picture = f.picture ?: f.cover
                    val id = when {
                        f.magnet -> DownloadEngine.addTorrent(normalizeMagnet(f.url), null, f.name, dir, now)
                        f.torrent -> { DownloadEngine.addTorrentLink(from, f.name, dir, threads.toInt(), now); null }
                        pick != null -> DownloadEngine.addStream(from, pick, f.nameFor(pick), dir, threads.toInt(), now, picture, f.guessed)
                        else -> DownloadEngine.addHttp(from, f.name, dir, threads.toInt(), f.mime, startNow = now, picture = picture)
                    }
                    if (id != null) Thumbs.keep(id, f)
                }
            } else {
                val hash = checksum.trim().lowercase()
                val id = DownloadEngine.addHttp(
                    spec((probe as? ProbeState.Ready)?.link ?: url), name.trim(), dir, threads.toInt(), request.mime,
                    checksum = Checksum.guessAlgorithm(hash)?.let { "$it:$hash" }, startNow = startNow,
                )
                (probe as? ProbeState.Ready)?.let { Thumbs.keep(id, it.asFile()) }
            }
            AddMode.BATCH -> batchLinks.forEach { link ->
                if (isMagnet(link)) DownloadEngine.addTorrent(link, null, parseMagnet(link)?.name ?: "Magnet link", dir, startNow = false)
                else if (isSong(link)) DownloadEngine.addStream(RequestSpec(link), SoundChoice.of(YouTube.songs(0.0))!!, "", dir, threads.toInt(), startNow = false)
                else if (YouTube.videoId(link) != null) DownloadEngine.addStream(RequestSpec(YouTube.watch(YouTube.videoId(link)!!)), YouTube.usual(), "", dir, threads.toInt(), startNow = false, picture = YouTube.preview(YouTube.videoId(link)!!))
                else if (Sites.knows(link) && !Ext.known(urlExtension(link))) DownloadEngine.addStream(RequestSpec(link, referer.ifBlank { null }, cookies.ifBlank { null }), YouTube.usual(), "", dir, threads.toInt(), startNow = false)
                else DownloadEngine.addHttp(spec(link), "", dir, threads.toInt(), startNow = false)
                // Batches always go through the queue, so the "downloads at the same time" limit applies.
            }
            AddMode.TORRENT -> when (val t = torrent) {
                is TorrentState.File -> DownloadEngine.addTorrent(magnet.takeIf { isMagnet(it) }, t.bytes, t.meta.name, dir, startNow)
                is TorrentState.Magnet -> DownloadEngine.addTorrent(magnet.trim(), null, t.name ?: "Magnet link", dir, startNow)
                else -> return
            }
        }
        close()
    }

    val scroll = rememberScrollState()
    val list = rememberLazyListState()
    LaunchedEffect(mode) { scroll.scrollTo(0) }
    // The window keeps one height for every tab. Opening "Advanced" takes it to full screen
    // and scrolls the options into view; closing it brings the window back down.
    val fullScreen = mode == AddMode.LINK && advanced
    val height by animateFloatAsState(if (fullScreen) 1f else 0.92f, tween(380, easing = FastOutSlowInEasing), label = "sheet height")
    val advancedView = remember { BringIntoViewRequester() }
    LaunchedEffect(fullScreen) {
        if (fullScreen) {
            delay(400) // let the window grow and the options unfold first
            if (page != null) list.animateScrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
            else advancedView.bringIntoView()
        }
    }
    val linkField: @Composable () -> Unit = {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Link") },
            placeholder = { Text("https://…") },
            trailingIcon = {
                IconButton(onClick = { clipboard.getText()?.text?.let { url = extractUrl(it) ?: it } }) {
                    Icon(Icons.Rounded.ContentPaste, "Paste")
                }
            },
            isError = url.isNotBlank() && !URLUtil.isNetworkUrl(url.trim()),
            maxLines = 3,
            shape = RoundedCornerShape(20.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    val saveTo: @Composable () -> Unit = {
        Column {
            Label("Save to")
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable { pickFolder.launch(null) },
            ) {
                Row(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(Storage.pretty(dir), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(10.dp))
                    Icon(Icons.Rounded.Folder, "Change folder", tint = MaterialTheme.colorScheme.primary)
                }
            }
            val free = remember(dir) { Storage.freeSpace(dir) }
            if (free >= 0) Text(
                "${formatBytes(free)} free",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, top = 6.dp),
            )
        }
    }
    val connections: @Composable () -> Unit = {
        val single = (probe as? ProbeState.Ready)?.result?.resumable == false && mode == AddMode.LINK
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Connections", Modifier.weight(1f))
                Text(
                    if (single) "1 of 1" else "${threads.toInt()} of 16",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = threads,
                onValueChange = {
                    val snapped = Math.round(it).toFloat()
                    if (snapped != threads) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    threads = snapped
                },
                valueRange = 1f..16f, steps = 14, enabled = !single,
            )
            Text(
                if (single) "This server sends the file in one piece, so only one connection can be used."
                else "Each connection downloads a separate part of the file at the same time.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    val advancedCard: @Composable () -> Unit = {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().animateContentSize().bringIntoViewRequester(advancedView),
        ) {
            Column {
                Row(
                    Modifier.fillMaxWidth().clickable { advanced = !advanced }.padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Key, null)
                    Spacer(Modifier.width(14.dp))
                    Text("Advanced · login, cookies, headers", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
                AnimatedVisibility(advanced) {
                    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SmallField(user, { user = it }, "Username", Modifier.weight(1f))
                            SmallField(pass, { pass = it }, "Password", Modifier.weight(1f), password = true)
                        }
                        SmallField(referer, { referer = it }, "Referer (page the link came from)")
                        SmallField(cookies, { cookies = it }, "Cookies  (name=value; name2=value2)")
                        SmallField(userAgent, { userAgent = it }, "User agent")
                        SmallField(extraHeaders, { extraHeaders = it }, "Extra headers (Name: value, one per line)", singleLine = false)
                        SmallField(
                            checksum, { checksum = it }, "Checksum to verify (MD5, SHA-1 or SHA-256)",
                            isError = !checksumValid,
                            supporting = Checksum.guessAlgorithm(checksum)?.let { "Will verify with $it when finished" },
                        )
                    }
                }
            }
        }
    }
    val body: @Composable () -> Unit = {
        // One fixed height for every tab, so switching tabs never makes the window jump.
        // The title and tabs stay on top, the buttons stay at the bottom, and the middle scrolls.
        Column(Modifier.fillMaxWidth().fillMaxHeight(height)) {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("New download", style = MaterialTheme.typography.headlineMedium)

                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    AddMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = mode == m,
                            onClick = { mode = m },
                            shape = SegmentedButtonDefaults.itemShape(i, AddMode.entries.size),
                            icon = {
                                SegmentedButtonDefaults.Icon(mode == m) {
                                    Icon(
                                        when (m) {
                                            AddMode.LINK -> Icons.Rounded.Link
                                            AddMode.BATCH -> Icons.AutoMirrored.Rounded.List
                                            AddMode.TORRENT -> Icons.Rounded.Hub
                                        },
                                        null, Modifier.size(SegmentedButtonDefaults.IconSize),
                                    )
                                }
                            },
                        ) { Text(m.label) }
                    }
                }
            }
            if (page != null) LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(top = 16.dp, bottom = 8.dp)) {
                val side = 20.dp
                fun part(key: String, content: @Composable () -> Unit) = item(key) { Box(Modifier.padding(start = side, end = side, bottom = 12.dp)) { content() } }
                part("link", linkField)
                part("page") { PageCard(page, choice) }
                if (page.files.isNotEmpty()) part("save") {
                    // One line here, so the files get the room.
                    Surface(onClick = { pickFolder.launch(null) }, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(horizontal = 20.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Save to", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(12.dp))
                            Text(Storage.pretty(dir), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.StartEllipsis, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.width(10.dp))
                            Icon(Icons.Rounded.Folder, "Change folder", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        }
                    }
                }
                pageFiles(page, choice, side)
                item("gap") { Spacer(Modifier.height(16.dp)) }
                part("connections", connections)
                part("advanced", advancedCard)
            }
            else Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 20.dp).padding(top = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (mode) {
                    AddMode.LINK -> {
                        linkField()
                        ProbeCard(probe, name, threads.toInt(), onAgain = { linkBefore = Int.MIN_VALUE / 2; attempt++ })
                        val probed = (probe as? ProbeState.Ready)?.result
                        if (probed != null && (probed.mime == "application/x-bittorrent" || probed.fileName.endsWith(".torrent", true))) {
                            InfoCard {
                                Icon(Icons.Rounded.Hub, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                                Spacer(Modifier.width(14.dp))
                                Text("This link is a .torrent file. Open it as a torrent to download what it points to.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Spacer(Modifier.width(8.dp))
                                TextButton(onClick = { magnet = url.trim(); url = ""; mode = AddMode.TORRENT }) { Text("Open") }
                            }
                        }
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it; nameEdited = true },
                            label = { Text("File name") },
                            placeholder = { Text("Detected automatically") },
                            singleLine = true,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    AddMode.BATCH -> {
                        OutlinedTextField(
                            value = batch,
                            onValueChange = { batch = it },
                            label = { Text("Links, one per line") },
                            minLines = 5,
                            maxLines = 10,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.fillMaxWidth(),
                            supportingText = {
                                Text(if (batchLinks.isEmpty()) "Paste several links; magnet links work too" else "${batchLinks.size} link${if (batchLinks.size == 1) "" else "s"} found")
                            },
                        )
                        if (batchLinks.any(::isSong)) Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                            SoundOptions(YouTube.songs(0.0), Modifier.padding(16.dp), scope = "For songs from Spotify and YouTube Music")
                        }
                        TextButton(onClick = { clipboard.getText()?.text?.let { batch = (batch + "\n" + it).trim() } }) {
                            Icon(Icons.Rounded.ContentPaste, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Paste from clipboard")
                        }
                    }
                    AddMode.TORRENT -> {
                        OutlinedTextField(
                            value = magnet,
                            onValueChange = { magnet = it },
                            label = { Text("Magnet link or .torrent URL") },
                            placeholder = { Text("magnet:?xt=urn:btih:…") },
                            trailingIcon = {
                                IconButton(onClick = { clipboard.getText()?.text?.let { magnet = extractUrl(it) ?: it } }) {
                                    Icon(Icons.Rounded.ContentPaste, "Paste")
                                }
                            },
                            maxLines = 3,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedButton(
                            onClick = { pickTorrent.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*")) },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                        ) {
                            Icon(Icons.Rounded.UploadFile, null)
                            Spacer(Modifier.width(10.dp))
                            Text("Choose a .torrent file")
                        }
                        TorrentCard(torrent)
                    }
                }

                saveTo()

                if (mode != AddMode.TORRENT) connections()
                if (mode == AddMode.LINK) advancedCard()
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp)) {
                SegmentedButton(selected = startNow, onClick = { startNow = true }, shape = SegmentedButtonDefaults.itemShape(0, 2)) {
                    Text("Start now")
                }
                SegmentedButton(selected = !startNow, onClick = { startNow = false }, shape = SegmentedButtonDefaults.itemShape(1, 2)) {
                    Text("Add to queue")
                }
            }
            Row(
                Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(onClick = ::close, modifier = Modifier.weight(1f).height(56.dp)) { Text("Cancel") }
                // "Download 24 photos" has to fit in one line on a narrow phone, too.
                Button(onClick = ::start, enabled = canStart, modifier = Modifier.weight(1.8f).height(56.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Icon(Icons.Rounded.Download, null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            mode == AddMode.BATCH && batchLinks.size > 1 -> "Download ${batchLinks.size} files"
                            mode == AddMode.TORRENT -> "Download torrent"
                            page != null && chosen.isEmpty() -> if (page.files.any { it.photo }) "Choose photos" else "Choose files"
                            chosen.size > 1 && chosen.all { it.photo } -> "Download ${chosen.size} photos"
                            chosen.size > 1 -> "Download ${chosen.size} files"
                            else -> "Download"
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
    if (preview) Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) { Box(Modifier.padding(top = 24.dp)) { body() } }
    else ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) { body() }

    if (needAccess) {
        AlertDialog(
            onDismissRequest = { needAccess = false },
            title = { Text("Allow access to this folder") },
            text = { Text("Surge can save to Download/ without extra permission. For other folders, Android needs \"All files access\".") },
            confirmButton = {
                TextButton(onClick = { needAccess = false; ctx.startActivity(Storage.allFilesAccessIntent(ctx)) }) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = { needAccess = false; dir = Prefs.downloadDir.value }) { Text("Use default") }
            },
        )
    }
}

@Composable
private fun Label(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 6.dp, bottom = 8.dp),
    )
}

@Composable
private fun SmallField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    password: Boolean = false,
    singleLine: Boolean = true,
    isError: Boolean = false,
    supporting: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 2,
        isError = isError,
        supportingText = supporting?.let { { Text(it) } },
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier,
    )
}

@Composable
private fun InfoCard(content: @Composable RowScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

@Composable
private fun OkBadge(ok: Boolean) {
    Box(
        Modifier.clip(CircleShape).background(if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Text(
            if (ok) "OK" else "Error",
            color = if (ok) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onError,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
private fun ProbeCard(state: ProbeState, name: String, threads: Int, onAgain: () -> Unit) {
    when (state) {
        ProbeState.Idle -> Unit
        ProbeState.Loading -> InfoCard {
            LoadingIndicator(Modifier.size(44.dp))
            Spacer(Modifier.width(14.dp))
            Text("Checking the link…", style = MaterialTheme.typography.bodyLarge)
        }
        is ProbeState.Page -> Unit
        is ProbeState.Error -> InfoCard {
            Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(state.message, style = MaterialTheme.typography.bodyMedium)
                if (state.again) FilledTonalButton(onAgain, Modifier.align(Alignment.End).padding(top = 6.dp)) { Text("Try again") }
            }
            if (!state.again) {
                Spacer(Modifier.width(8.dp))
                OkBadge(false)
            }
        }
        is ProbeState.Ready -> InfoCard {
            val r = state.result
            FileTile(categoryOf(name.ifBlank { r.fileName }, r.mime), rememberPicture(state.asFile()), 52.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    (if (r.size > 0) "Size ${formatBytes(r.size)}" else "Size unknown") + if (r.resumable) " · resumable" else "",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    r.host + if (r.resumable) " · split into $threads parts ✓" else " · single connection",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            OkBadge(true)
        }
    }
}

@Composable
private fun TorrentCard(state: TorrentState) {
    when (state) {
        TorrentState.Idle -> Unit
        TorrentState.Loading -> InfoCard {
            LoadingIndicator(Modifier.size(44.dp))
            Spacer(Modifier.width(14.dp))
            Text("Reading torrent…")
        }
        is TorrentState.Error -> InfoCard {
            Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Text(state.message, Modifier.weight(1f))
        }
        is TorrentState.Magnet -> InfoCard {
            TypeTile(com.surge.dm.data.Category.TORRENT, 52.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(state.name ?: "Magnet link", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "Size and files are fetched from peers" + if (state.trackers > 0) " · ${state.trackers} tracker${if (state.trackers == 1) "" else "s"}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
        }
        is TorrentState.File -> InfoCard {
            val m = state.meta
            TypeTile(com.surge.dm.data.Category.TORRENT, 52.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(m.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "${formatBytes(m.size)} · ${m.files} file${if (m.files == 1) "" else "s"} · ${m.pieces} pieces of ${formatBytes(m.pieceSize.toLong())}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            OkBadge(true)
        }
    }
}
