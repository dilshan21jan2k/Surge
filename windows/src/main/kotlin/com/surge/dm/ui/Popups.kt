package com.surge.dm.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.surge.dm.App
import com.surge.dm.engine.DownloadEngine
import com.surge.dm.engine.Notice
import com.surge.dm.engine.NoticeAction
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.Scheduler
import com.surge.dm.engine.Shutdown
import com.surge.dm.ui.components.*
import com.surge.dm.util.formatWhen
import com.surge.dm.util.isMagnet
import kotlinx.coroutines.delay

/** What a pop-up does when it, or one of its buttons, is clicked. */
fun act(n: Notice, a: NoticeAction) {
    Notifier.close(n.id)
    val item = n.item?.let { i -> com.surge.dm.data.DownloadStore.items.value.firstOrNull { it.id == i.id } }
    when (a) {
        NoticeAction.OPEN_SURGE -> Ui.show()
        NoticeAction.SHOW -> if (item != null) Ui.showDetails(item.id) else Ui.show()
        NoticeAction.OPEN_FILE -> item?.let(::openDownload)
        NoticeAction.SHOW_IN_FOLDER -> item?.let(::showInFolder)
        NoticeAction.RETRY -> item?.let { DownloadEngine.resume(it.id) }
        NoticeAction.COPIED_OPTIONS -> n.link?.let { Ui.add(AddRequest(it.url)) }
        NoticeAction.DOWNLOAD_COPIED -> n.link?.let { l ->
            val dir = com.surge.dm.data.Prefs.downloadDir.value
            if (!com.surge.dm.util.Storage.canWrite(dir)) { Ui.add(AddRequest(l.url)); Notifier.say("Surge can't write to $dir. Choose another folder."); return }
            addAtOnce(RequestSpec(l.url), startNow = true)
            if (Ui.open && !Ui.small) Notifier.say("Download started") else Notifier.show(Notice("Surge", if (isMagnet(l.url)) "Downloading torrent" else "Downloading", l.name, ms = 4000))
        }
    }
}

/** Around the cards, for their shadows. */
val POP_EDGE = 14.dp

/** The small windows in the corner of the screen, the newest at the bottom. */
@Composable
fun Popups(notices: List<Notice>, countdown: Shutdown.Countdown?) = CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodyMedium, LocalContentColor provides scheme.onSurface) {
    Column(Modifier.padding(POP_EDGE), Arrangement.spacedBy(10.dp)) {
        notices.forEach { n -> key(n.id) { Pop(n) } }
        if (countdown != null) CountdownPop(countdown)
    }
}

@Composable
private fun Card(head: String, onClose: () -> Unit, onClick: (() -> Unit)?, touch: MutableInteractionSource = remember { MutableInteractionSource() }, content: @Composable ColumnScope.() -> Unit) {
    val up = remember { Animatable(1f) }
    LaunchedEffect(Unit) { up.animateTo(0f, spring(0.8f, 500f)) }
    val shape = RoundedCornerShape(28.dp)
    Column(
        Modifier.graphicsLayer { translationY = up.value * 12.dp.toPx(); alpha = 1f - up.value }.width(392.dp).shadow(8.dp, shape).background(scheme.surfaceContainerHigh, shape).clip(shape)
            .hoverable(touch).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(18.dp),
    ) {
        Row(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Ic(Glyphs.Surge, 18, scheme.onSurfaceVariant)
            Txt(head, 13, color = scheme.onSurfaceVariant, line = 18, modifier = Modifier.weight(1f))
            // The button is bigger than the line it stands in.
            Box(Modifier.size(18.dp), Alignment.Center) { Box(Modifier.requiredSize(34.dp)) { IconBtn(Icons.Rounded.Close, "Close", side = 34.dp, size = 20, onClick = onClose) } }
        }
        content()
    }
}

@Composable
private fun Pop(n: Notice) {
    val touch = remember { MutableInteractionSource() }
    val over by touch.collectIsHoveredAsState()
    // Stays while the mouse rests on it.
    LaunchedEffect(n.id, over) { if (!over) { delay(n.ms); Notifier.close(n.id) } }
    Card(n.head, { Notifier.close(n.id) }, { act(n, n.click) }, touch) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (n.item != null) FileTile(n.item.category, rememberPicture(n.item), 48.dp) else if (n.link != null) TypeTile(n.link.kind)
            Column(Modifier.weight(1f)) {
                Txt(n.title, 16, 600, line = 22, max = 2)
                if (n.text.isNotBlank()) Txt(n.text, 14, color = scheme.onSurfaceVariant, line = 20, max = 4)
            }
        }
        if (n.actions.isNotEmpty()) Row(Modifier.padding(top = 16.dp), Arrangement.spacedBy(8.dp)) {
            n.actions.forEachIndexed { i, (label, a) -> Btn(label, look = if (i == 0) Look.FILLED else Look.TONAL, height = 44.dp, modifier = if (i == 0) Modifier.weight(1f) else Modifier.width(IntrinsicSize.Max)) { act(n, a) } }
        }
    }
}

/** The same question as in the window, for when that's only in the taskbar. */
@Composable
private fun CountdownPop(c: Shutdown.Countdown) = Card("Surge", Shutdown::cancelCountdown, null) {
    val (title, now, soon) = countdownWords(c)
    Txt(title, 16, 600, line = 22)
    Txt(soon, 14, color = scheme.onSurfaceVariant, line = 20)
    Row(Modifier.padding(top = 16.dp), Arrangement.spacedBy(8.dp)) {
        Btn(if (c.what == 1) "Keep open" else "Cancel", height = 44.dp, modifier = Modifier.weight(1f), onClick = Shutdown::cancelCountdown)
        Btn(now, look = Look.TONAL, height = 44.dp, modifier = Modifier.width(IntrinsicSize.Max)) { Shutdown.confirmCountdown(App.ctx) }
    }
}

/** Title, button and text of the countdown. */
fun countdownWords(c: Shutdown.Countdown): Triple<String, String, String> {
    val stop = c.reason == Shutdown.Reason.SCHEDULED_STOP
    val (title, now, soon) = when (c.what) {
        2 -> Triple("All downloads are done", "Sleep now", "The computer goes to sleep in ${c.seconds} s.")
        3 -> Triple("All downloads are done", "Turn off now", "The computer turns off in ${c.seconds} s. Save your work in other programs, or cancel.")
        else -> Triple(if (stop) "Scheduled stop" else "All downloads are done", "Shut down now", "Surge shuts down in ${c.seconds} s.")
    }
    val next = Scheduler.nextStart()
    return Triple(title, now, (if (stop) "Downloads stopped. " + (if (next != null) "They continue ${formatWhen(null, next)}. " else "Start them again when you like. ") else "") + soon)
}
