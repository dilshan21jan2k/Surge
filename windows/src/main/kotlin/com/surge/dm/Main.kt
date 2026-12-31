package com.surge.dm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.CopiedLinks
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.Notice
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.Shutdown
import com.surge.dm.engine.Updates
import com.surge.dm.engine.grab.HiddenBrowser
import com.surge.dm.engine.youtube.YtDlp
import com.surge.dm.platform.Context
import com.surge.dm.platform.Links
import com.surge.dm.platform.Native
import com.surge.dm.platform.Win
import com.surge.dm.ui.*
import com.surge.dm.ui.theme.Colors
import com.surge.dm.ui.theme.LocalDark
import com.surge.dm.ui.theme.SurgeTheme
import com.surge.dm.ui.theme.SystemLook
import com.surge.dm.ui.theme.bar
import com.surge.dm.util.CrashLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.io.File
import kotlin.math.roundToInt

/** Where Surge keeps its list, its settings and what it needs for a while. */
private fun home(): Context {
    val base = File(System.getProperty("surge.data") ?: System.getenv("LOCALAPPDATA")?.let { "$it\\Surge" } ?: (System.getProperty("user.home") + "/.surge"))
    return Context(File(base, "data"), File(base, "cache"))
}

fun main(args: Array<String>) {
    val ctx = home()
    App.start(ctx)
    HiddenBrowser.clean(File(ctx.cacheDir, "browser"))
    SystemLook.read()
    Links.apply()
    // Opening Surge continues what was kept when it was shut down, unless that is planned for later.
    if (!Prefs.scheduleStart.value || "--scheduled" in args) DownloadEngine.resumeHeld()
    // The installer of an update opened Surge: whatever ran before it goes on in any case.
    if ("--updated" in args) Updates.goOn()
    val fresh = Updates.justUpdated()
    Updates.watch()
    // Whatever ends the program: nothing is lost.
    Runtime.getRuntime().addShutdownHook(Thread { Shutdown.forWindows() })
    Win.listen(FromWindows)
    Ui.onScreen {
        val quiet = "--quiet" in args || "--scheduled" in args
        val crash = CrashLog.pending(ctx)
        val note = Notifier.lastNote(ctx)
        if (quiet) Ui.showSmall()
        if (!quiet) { opened(args.toList(), first = true); if (note != null) Notifier.say(note) else if (fresh) Notifier.say("Surge is updated to ${CrashLog.version()}") }
        // Nothing is asked in front of somebody who only signed in to Windows.
        else if (crash != null) Notifier.show(Notice("Surge", "Surge closed unexpectedly", "Downloads that were running are paused. Click for more.", ms = 20_000))
        if (crash != null) Ui.over = Over.Crash(crash)
    }
    application(exitProcessOnExit = false) { Program() }
    // The windows are gone. Shutdown ends the program once everything is saved; whatever else closed it does the same.
    if (!Shutdown.closing.value) Shutdown.now(ctx, keep = false)
}

/** Surge was opened, maybe with a link or a file, or once more while it is running already. */
private fun opened(words: List<String>, first: Boolean = false) {
    val things = words.filter { !it.startsWith("--") && it.isNotBlank() }
    when {
        things.isNotEmpty() -> {
            Ui.show()
            val files = things.map { it.removePrefix("file:///") }.map(::File).filter { it.isFile }
            // The question about a crash waits until the link is dealt with.
            dropped(files, if (files.isEmpty()) things.joinToString("\n") else null)
        }
        first || words.none { it.startsWith("--") } -> Ui.show()
    }
}

private val buttons = mutableIntStateOf(0)

private object FromWindows : Win.Listener {
    override fun copied() { if (Prefs.watchCopied.value && !focused) CopiedLinks.look(Win.clipboard(), Clip.own) }
    override fun started(words: String): Boolean {
        if (Shutdown.closing.value) return false
        val all = words.split('\n')
        // The installer needs Surge out of the way. What was running goes on when Surge is opened again.
        if ("--quit" in all) Shutdown.now(App.ctx, keep = true) else Ui.onScreen { opened(all) }
        return true
    }
    override fun ending() = Shutdown.forWindows()
    override fun colors() = SystemLook.read()
    override fun buttons(state: Int) = Ui.onScreen { buttons.intValue = state }
}
/** Surge's own window has the keyboard: a link copied there is one that Surge knows already. */
@Volatile private var focused = false

private val sign by lazy { BitmapPainter(org.jetbrains.skia.Bitmap.makeFromImage(org.jetbrains.skia.Image.makeFromEncoded(App::class.java.getResource("/icon.png")!!.readBytes())).asComposeImageBitmap()) }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ApplicationScope.Program() {
    val closing by Shutdown.closing.collectAsState()
    // Keeps the program going while the window is opened anew after an error.
    LaunchedEffect(Unit) { while (true) delay(60_000) }
    LaunchedEffect(closing) { if (closing) exitApplication() }
    if (closing) return
    // An error in the window closes only the window. Downloads have nothing to do with it and go on.
    CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides WindowExceptionHandlerFactory { WindowExceptionHandler { e -> windowFailed(e) } }) {
        if (Ui.open) MainWindow()
        PopupWindow()
    }
}

private var failedAt = 0L
private fun windowFailed(e: Throwable) {
    val report = CrashLog.window(e)
    Ui.onScreen {
        val small = Ui.small
        Ui.open = false; Ui.closeSettings(); Ui.leaving = false; Ui.details = null
        val now = System.nanoTime() / 1_000_000
        // A window that can't be opened any more: Surge doesn't run on where nobody sees it.
        if (failedAt > 0 && now - failedAt < 20_000) { Shutdown.now(App.ctx, keep = true); return@onScreen }
        failedAt = now
        Ui.over = Over.Crash(report)
        javax.swing.Timer(400) { if (small) Ui.showSmall() else Ui.show() }.apply { isRepeats = false; start() }
    }
}

// ── The window ──

private fun screens(): List<Rectangle> = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration.bounds }

/** Where the window was the last time, if that is still on a screen. */
private fun lastPlace(): WindowState {
    val n = Prefs.window.value.split(',').mapNotNull { it.toIntOrNull() }
    val area = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
    val usual = DpSize(minOf(1240, area.width - 40).dp, minOf(792, area.height - 40).dp)
    if (n.size < 5 || n[2] < 400 || n[3] < 300) return WindowState(size = usual, position = WindowPosition(androidx.compose.ui.Alignment.Center))
    // The top of the window has to be in reach of the mouse.
    val seen = screens().any { it.intersects(Rectangle(n[0] + 40, n[1] + 4, n[2] - 80, 30)) }
    return WindowState(
        if (n[4] == 1) WindowPlacement.Maximized else WindowPlacement.Floating, false,
        if (seen) WindowPosition(n[0].dp, n[1].dp) else WindowPosition(androidx.compose.ui.Alignment.Center), DpSize(n[2].dp, n[3].dp),
    )
}

@OptIn(FlowPreview::class)
@Composable
private fun MainWindow() {
    val state = remember { lastPlace().apply { isMinimized = Ui.small } }
    val frame = remember { Frame({ state.isMinimized = true }, { state.placement = if (state.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized }, Ui::close) }
    Window(Ui::close, state, title = "Surge", icon = sign, undecorated = !Native.windows, onKeyEvent = { keys(it, frame) }) {
        LaunchedEffect(Unit) { window.minimumSize = java.awt.Dimension(640, 480) }
        LaunchedEffect(state) {
            snapshotFlow { Triple(state.position, state.size, state.placement) }.drop(1).debounce(400).collect { (p, s, how) ->
                // The place of a window that fills the screen is not where it should come back.
                val old = Prefs.window.value.split(',')
                if (how == WindowPlacement.Floating && !state.isMinimized && p is WindowPosition.Absolute) Prefs.window.set("${p.x.value.roundToInt()},${p.y.value.roundToInt()},${s.width.value.roundToInt()},${s.height.value.roundToInt()},0")
                else if (how == WindowPlacement.Maximized && old.size == 5) Prefs.window.set((old.take(4) + "1").joinToString(","))
                else if (how == WindowPlacement.Maximized) Prefs.window.set("80,60,1240,792,1")
            }
        }
        LaunchedEffect(state.placement) { frame.big = state.placement == WindowPlacement.Maximized }
        LaunchedEffect(state.isMinimized) { Ui.small = state.isMinimized; Shutdown.visible = !state.isMinimized }
        LaunchedEffect(Unit) { snapshotFlow { buttons.intValue }.collect { frame.state = it } }
        DisposableEffect(Unit) { onDispose { Shutdown.visible = false; focused = false; Pick.window = 0 } }
        LaunchedEffect(Ui.front) {
            if (Ui.small) return@LaunchedEffect
            // A window that comes to the front before it can be seen would never hear that it has the keyboard.
            while (!window.isShowing) delay(15)
            state.isMinimized = false; window.toFront()
            if (Native.windows) Win.toFront(window.windowHandle) else window.requestFocus()
        }
        val has = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
        SideEffect { focused = has }
        // A link may come next: be ready to look behind it. Not while the window itself still opens.
        LaunchedEffect(has) { if (has) { delay(1_200); YtDlp.warm(App.ctx) } }
        // Pictures that change by themselves don't always tell.
        LaunchedEffect(has) { if (has && Prefs.colors.value == Colors.WALLPAPER.id) withContext(Dispatchers.IO) { SystemLook.readWallpaper() } }
        SurgeTheme {
            val dark = LocalDark.current
            val back = MaterialTheme.colorScheme.bar
            Dressed(frame, state)
            LaunchedEffect(dark, back) { window.background = java.awt.Color(back.toArgb()); if (Native.windows) Win.frameColor(window.windowHandle, dark) }
            TaskbarProgress()
            if (Native.windows) Surge(frame) else WindowDraggableArea { Surge(frame) }
        }
    }
}

/** Surge paints its own title bar; Windows still moves the window by it, and knows its buttons. */
@Composable
private fun FrameWindowScope.Dressed(frame: Frame, state: WindowState) {
    if (!Native.windows) return
    val density = LocalDensity.current
    DisposableEffect(density) {
        val hwnd = window.windowHandle
        Pick.window = hwnd
        frame.native = Win.dress(hwnd)
        frame.moved = { holes, three ->
            fun put(l: List<androidx.compose.ui.geometry.Rect>) = l.flatMap { listOf(it.left, it.top, it.right, it.bottom) }.map { it.roundToInt() }.toIntArray()
            Win.titleBar(hwnd, with(density) { TOP.roundToPx() }, put(holes), put(three))
        }
        frame.tell()
        onDispose { frame.moved = { _, _ -> } }
    }
}

/** The green bar behind Surge's picture in the taskbar. */
@Composable
private fun FrameWindowScope.TaskbarProgress() {
    if (!Native.windows) return
    LaunchedEffect(Unit) {
        var last: Pair<Int, Int>? = null
        DownloadStore.items.collect { items ->
            val on = items.filter { it.status.isActive && it.status != Status.QUEUED && it.totalBytes > 0 }
            val failed = items.any { it.status == Status.FAILED }
            val now = if (on.isEmpty()) -1 to 0 else (on.sumOf { it.downloadedBytes } * 1000 / on.sumOf { it.totalBytes }.coerceAtLeast(1)).toInt() to if (failed) 2 else 0
            if (now != last) { last = now; Win.taskbar(window.windowHandle, now.first / 1000f, now.second) }
            delay(300)
        }
    }
}

// ── In the corner of the screen ──

/** What is measured freely, and tells how big it became. */
private fun Modifier.free(onSize: (Int, Int) -> Unit) = layout { m, _ -> val p = m.measure(Constraints()); layout(p.width, p.height) { p.place(0, 0) } }.onSizeChanged { onSize(it.width, it.height) }

@Composable
private fun PopupWindow() {
    val notices by Notifier.notices.collectAsState()
    val countdown by Shutdown.countdown.collectAsState()
    val count = countdown.takeIf { !Ui.open || Ui.small }
    if (notices.isEmpty() && count == null) return
    val state = rememberWindowState(size = DpSize(420.dp, 200.dp), position = WindowPosition((-3000).dp, 0.dp))
    Window({}, state, title = "Surge", icon = sign, undecorated = true, transparent = true, resizable = false, focusable = false, alwaysOnTop = true) {
        LaunchedEffect(Unit) { if (Native.windows) Win.quiet(window.windowHandle) }
        SurgeTheme {
            val density = LocalDensity.current
            Box(Modifier.wrapContentSize(androidx.compose.ui.Alignment.BottomEnd, unbounded = true).free { w, h ->
                val area = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
                with(density) {
                    val size = DpSize(w.toDp(), h.toDp())
                    state.size = size
                    // The cards end 14 from the edges, like Windows's own; the rest is room for their shadows.
                    state.position = WindowPosition((area.x + area.width).dp - size.width, (area.y + area.height).dp - size.height)
                }
            }) { Popups(notices, count) }
        }
    }
}
