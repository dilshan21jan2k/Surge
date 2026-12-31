package com.surge.dm.ui.components

import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.surge.dm.data.DownloadItem
import com.surge.dm.data.Kind
import com.surge.dm.data.Live
import com.surge.dm.data.Status
import com.surge.dm.data.TorrentLive
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** A slice of the file for the partition bar. */
data class PartView(val start: Long, val length: Long, val done: Long, val active: Boolean)

fun partsOf(item: DownloadItem, live: Live?): List<PartView> {
    if (item.status == Status.COMPLETED) return emptyList()
    val t = live?.torrent
    if (t != null && t.numPieces > 0) {
        // Torrents: show the file as 10 equal blocks, filled by the pieces that arrived.
        val blocks = min(10, t.numPieces)
        val per = ceil(t.numPieces / blocks.toDouble()).toInt()
        return List(blocks) { b ->
            val from = b * per
            val to = min(t.numPieces, from + per)
            val have = (from until to).count { t.pieces.getOrElse(it) { false } }
            val busy = (from until to).any { it in t.downloadingPieces }
            PartView(from.toLong(), (to - from).toLong(), have.toLong(), busy && item.status.isActive)
        }
    }
    val pieces = live?.pieces
    if (item.kind == Kind.STREAM && pieces != null && pieces.size >= 10) return List(10) { b ->
        val from = b * pieces.size / 10
        val to = (b + 1) * pieces.size / 10
        PartView(from.toLong(), (to - from).toLong(), (from until to).count { pieces[it] }.toLong(), live.busyPieces.any { it in from until to } && item.status.isActive)
    }
    if (item.totalBytes <= 0 || item.segments.isEmpty()) return emptyList()
    val activeStarts = live?.connections?.filter { it.active }?.map { it.start }?.toSet() ?: emptySet()
    return item.segments.sortedBy { it.start }.map {
        val len = if (it.end >= 0) it.end - it.start + 1 else item.totalBytes
        PartView(it.start, len, min(it.done, len), it.start in activeStarts && item.status.isActive)
    }
}

/**
 * The file split into its parts, each drawn in proportion to its size,
 * with the part's progress filled in.
 */
@Composable
fun PartitionBar(parts: List<PartView>, moving: Boolean, modifier: Modifier = Modifier, track: Color = MaterialTheme.colorScheme.surfaceContainerHighest) {
    val fill = if (moving) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Canvas(modifier.fillMaxWidth().height(8.dp)) {
        if (parts.isEmpty()) return@Canvas
        val gap = if (parts.size > 24) 1.dp.toPx() else 3.dp.toPx()
        val total = parts.sumOf { it.length }.toFloat().coerceAtLeast(1f)
        val usable = size.width - gap * (parts.size - 1)
        val h = size.height
        val r = CornerRadius(h / 2, h / 2)
        var x = 0f
        parts.forEach { p ->
            val w = max(2f, usable * (p.length / total))
            drawRoundRect(track, Offset(x, 0f), Size(w, h), r)
            val fw = w * (p.done.toFloat() / p.length.coerceAtLeast(1))
            // The fill follows the part's rounded shape, so a sliver of progress stays a sliver, not a dot.
            if (fw > 0f) clipPath(Path().apply { addRoundRect(RoundRect(x, 0f, x + w, h, r)) }) {
                drawRect(fill, Offset(x, 0f), Size(fw, h))
            }
            x += w + gap
        }
    }
}

/** Cells for the piece map: how much of each cell is done (0..1) and whether it is being fetched right now. */
class PieceCells(val done: FloatArray, val active: BooleanArray)

fun httpCells(item: DownloadItem, live: Live?, count: Int = 400): PieceCells? {
    val total = item.totalBytes
    if (total <= 0) return null
    val done = FloatArray(count)
    val active = BooleanArray(count)
    if (item.status == Status.COMPLETED) return PieceCells(FloatArray(count) { 1f }, active)
    val cellLen = total.toDouble() / count
    for (s in item.segments) {
        val a = s.start
        val b = s.start + s.done
        if (b <= a) continue
        var i = (a / cellLen).toInt().coerceIn(0, count - 1)
        val last = ((b - 1) / cellLen).toInt().coerceIn(0, count - 1)
        while (i <= last) {
            val cs = i * cellLen
            val ce = cs + cellLen
            val overlap = min(b.toDouble(), ce) - max(a.toDouble(), cs)
            if (overlap > 0) done[i] = (done[i] + (overlap / cellLen).toFloat()).coerceAtMost(1f)
            i++
        }
    }
    live?.connections?.forEach { c ->
        if (c.active) active[((c.start + c.done) / cellLen).toInt().coerceIn(0, count - 1)] = true
    }
    return PieceCells(done, active)
}

fun torrentCells(t: TorrentLive, maxCells: Int = 600): PieceCells? = pieceCells(t.numPieces, t.pieces, t.downloadingPieces, maxCells)

/** The pieces of a streamed video. After a restart, before it runs again, only how many are here is known. */
fun streamCells(item: DownloadItem, live: Live?): PieceCells? = when {
    item.status == Status.COMPLETED -> item.pieces.takeIf { it > 0 }?.let { PieceCells(FloatArray(min(it, 600)) { 1f }, BooleanArray(min(it, 600))) }
    live?.pieces != null -> pieceCells(live.pieces.size, live.pieces, live.busyPieces)
    else -> pieceCells(item.pieces, BooleanArray(item.pieces) { it < item.piecesDone }, emptySet())
}

private fun pieceCells(n: Int, have: BooleanArray, busy: Set<Int>, maxCells: Int = 600): PieceCells? {
    if (n <= 0) return null
    val group = max(1, ceil(n / maxCells.toDouble()).toInt())
    val cells = ceil(n / group.toDouble()).toInt()
    val done = FloatArray(cells)
    val active = BooleanArray(cells)
    for (c in 0 until cells) {
        val from = c * group
        val to = min(n, from + group)
        var here = 0
        for (p in from until to) {
            if (have.getOrElse(p) { false }) here++
            if (p in busy) active[c] = true
        }
        done[c] = here / (to - from).toFloat()
    }
    return PieceCells(done, active)
}

@Composable
fun PieceMap(cells: PieceCells, modifier: Modifier = Modifier, columns: Int = 25) {
    val n = cells.done.size
    val rows = max(1, ceil(n / columns.toDouble()).toInt())
    val doneColor = MaterialTheme.colorScheme.primary
    val activeColor = MaterialTheme.colorScheme.tertiary
    val empty = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier.fillMaxWidth().aspectRatio(columns / rows.toFloat())) {
        val cell = size.width / columns
        val gap = cell * 0.16f
        val r = CornerRadius(cell * 0.22f, cell * 0.22f)
        for (i in 0 until n) {
            val x = (i % columns) * cell
            val y = (i / columns) * cell
            val f = cells.done[i]
            val color = when {
                cells.active[i] -> activeColor
                f >= 0.999f -> doneColor
                f > 0f -> doneColor.copy(alpha = 0.25f + 0.5f * f)
                else -> empty
            }
            drawRoundRect(color, Offset(x + gap / 2, y + gap / 2), Size(cell - gap, cell - gap), r)
        }
    }
}

/** Smooth real-time speed graph with a soft fill underneath. */
@Composable
fun SpeedGraph(history: List<Float>, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        for (k in 1..3) {
            val y = h * k / 4f
            drawLine(grid, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
        }
        if (history.size < 2) return@Canvas
        val maxV = (history.maxOrNull() ?: 1f).coerceAtLeast(1f) * 1.15f
        val slots = 89f
        val step = w / slots
        val offset = (slots + 1 - history.size) * step
        val pts = history.mapIndexed { i, v -> Offset(offset + i * step, h - (v / maxV) * h) }
        val line = Path().apply {
            moveTo(pts[0].x, pts[0].y)
            for (i in 1 until pts.size) {
                val p = pts[i - 1]
                val c = pts[i]
                val mx = (p.x + c.x) / 2
                cubicTo(mx, p.y, mx, c.y, c.x, c.y)
            }
        }
        val area = Path().apply {
            addPath(line)
            lineTo(pts.last().x, h)
            lineTo(pts.first().x, h)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.35f), color.copy(alpha = 0.02f))))
        drawPath(line, color, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, 4.dp.toPx(), pts.last())
    }
}
