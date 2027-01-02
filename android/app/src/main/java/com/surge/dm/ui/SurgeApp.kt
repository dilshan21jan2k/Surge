package com.surge.dm.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.surge.dm.data.DownloadStore

sealed interface Route {
    data object Home : Route
    data class Detail(val id: Long) : Route
    data object Settings : Route
    data class Page(val page: SettingsPage) : Route
    /** Looking for the code of another device. */
    data object Scan : Route

    companion object {
        /** The open pages stay when Android builds the screen anew, for other colors or another font size. */
        val saver = listSaver<SnapshotStateList<Route>, String>(
            save = { all -> all.map { r -> when (r) { Home -> "home"; Settings -> "settings"; Scan -> "scan"; is Detail -> "detail ${r.id}"; is Page -> "page ${r.page.name}" } } },
            restore = { all ->
                all.mapNotNull { s ->
                    val of = s.substringAfter(' ', "")
                    when (s.substringBefore(' ')) {
                        "home" -> Home
                        "settings" -> Settings
                        "scan" -> Scan
                        "detail" -> of.toLongOrNull()?.let(::Detail)
                        "page" -> SettingsPage.entries.firstOrNull { it.name == of }?.let(::Page)
                        else -> null
                    }
                }.takeIf { it.firstOrNull() == Home }?.toMutableStateList()
            },
        )
    }
}

@Composable
fun SurgeApp(pending: AddRequest?, openId: Long?, onConsumed: () -> Unit) {
    val stack = rememberSaveable(saver = Route.saver) { mutableStateListOf(Route.Home) }
    var forward by remember { mutableStateOf(true) }
    // Stays when Android builds the screen anew, so a shared link isn't lost.
    var adding by rememberSaveable(stateSaver = Adding.saver) { mutableStateOf<Adding?>(null) }

    // What is to be sent to another device, and the transfers whose window is open.
    var sending by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }
    var watching by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var showing by rememberSaveable { mutableStateOf(false) }

    fun push(r: Route) { forward = true; stack.add(r) }
    fun pop() { if (stack.size > 1) { forward = false; stack.removeAt(stack.lastIndex) } }

    LaunchedEffect(pending, openId) {
        if (pending != null) { adding = Adding(pending); sending = emptyList(); watching = emptyList() }
        if (openId != null && stack.lastOrNull() != Route.Detail(openId)) push(Route.Detail(openId))
        if (pending != null || openId != null) onConsumed()
    }
    BackHandler(enabled = stack.size > 1) { pop() }

    // Linked: it's shown among the devices, whichever way there was taken.
    fun linked() {
        typing = false; showing = false
        if (stack.last() == Route.Scan) pop()
        if (stack.last() != Route.Page(SettingsPage.DEVICES)) push(Route.Page(SettingsPage.DEVICES))
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = stack.last(),
            transitionSpec = {
                val dir = if (forward) 1 else -1
                (slideInHorizontally(tween(320)) { it / 4 * dir } + fadeIn(tween(220))) togetherWith
                    (slideOutHorizontally(tween(320)) { -it / 6 * dir } + fadeOut(tween(160)))
            },
            label = "nav",
        ) { route ->
            when (route) {
                Route.Home -> HomeScreen(
                    onOpen = { push(Route.Detail(it)) },
                    onSettings = { push(Route.Settings) },
                    onAdd = { adding = Adding(AddRequest()) },
                    onDevices = { push(Route.Page(SettingsPage.DEVICES)) },
                    onSend = { sending = it },
                    onWatch = { watching = it },
                )
                is Route.Detail -> DetailScreen(route.id, onBack = ::pop, onSend = { sending = it }, onWatch = { watching = it })
                Route.Settings -> SettingsScreen(onBack = ::pop, onOpen = { push(Route.Page(it)) })
                is Route.Page -> SettingsPageScreen(route.page, onBack = ::pop, onScan = { push(Route.Scan) }, onType = { typing = true }, onShow = { showing = true })
                Route.Scan -> ScanScreen(onBack = ::pop, onLinked = { linked() })
            }
        }
        // On the home page above the + button.
        val space by animateDpAsState(if (stack.last() == Route.Home) 108.dp else 16.dp, label = "notice")
        LinkNotice(
            onOpen = { id -> if (DownloadStore.get(id) != null && stack.last() != Route.Detail(id)) push(Route.Detail(id)) },
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = space),
        )
    }

    if (typing) CodeDialog(onDismiss = { typing = false }, onLinked = { linked() })
    if (showing) ShowCodeSheet(onDismiss = { showing = false }, onLinked = { linked() })
    if (sending.isNotEmpty()) SendSheet(sending, onDismiss = { sending = emptyList() }, onSent = { watching = it })
    if (watching.isNotEmpty()) key(watching) { TransferSheet(watching, onDismiss = { watching = emptyList() }, onAgain = { watching = it }) }
    LinkQuestion()

    // A link that is shared while the window is still open gets a new one. The old one may say afterwards that it has closed.
    adding?.let { now -> key(now) { AddDownloadSheet(now.request, onDismiss = { if (adding === now) adding = null }) } }
}

/** One opening of the add window. Two are never the same, even with the same link. */
private class Adding(val request: AddRequest) {
    companion object {
        val saver = listSaver<Adding?, String?>(
            save = { a -> a?.request?.run { listOf(url, fileName, mime, torrentUri?.toString(), mode?.name) }.orEmpty() },
            restore = { (url, name, mime, torrent, mode) ->
                Adding(AddRequest(url.orEmpty(), name.orEmpty(), mime, torrent?.toUri(), mode?.let(AddMode::valueOf)))
            },
        )
    }
}
