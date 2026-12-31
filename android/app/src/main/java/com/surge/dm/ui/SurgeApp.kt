package com.surge.dm.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.core.net.toUri

sealed interface Route {
    data object Home : Route
    data class Detail(val id: Long) : Route
    data object Settings : Route
    data class Page(val page: SettingsPage) : Route
}

@Composable
fun SurgeApp(pending: AddRequest?, openId: Long?, onConsumed: () -> Unit) {
    val stack = remember { mutableStateListOf<Route>(Route.Home) }
    var forward by remember { mutableStateOf(true) }
    // Stays when Android builds the screen anew, so a shared link isn't lost.
    var adding by rememberSaveable(stateSaver = Adding.saver) { mutableStateOf<Adding?>(null) }

    fun push(r: Route) { forward = true; stack.add(r) }
    fun pop() { if (stack.size > 1) { forward = false; stack.removeAt(stack.lastIndex) } }

    LaunchedEffect(pending, openId) {
        if (pending != null) adding = Adding(pending)
        if (openId != null && stack.lastOrNull() != Route.Detail(openId)) push(Route.Detail(openId))
        if (pending != null || openId != null) onConsumed()
    }
    BackHandler(enabled = stack.size > 1) { pop() }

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
            )
            is Route.Detail -> DetailScreen(route.id, onBack = ::pop)
            Route.Settings -> SettingsScreen(onBack = ::pop, onOpen = { push(Route.Page(it)) })
            is Route.Page -> SettingsPageScreen(route.page, onBack = ::pop)
        }
    }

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
