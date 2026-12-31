package com.surge.dm.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** One connection of an HTTP download, as shown in the details page. */
data class ConnLive(
    val start: Long,
    val end: Long,
    val done: Long,
    val speed: Long,
    val active: Boolean,
)

data class PeerLive(val ip: String, val client: String, val down: Long, val up: Long, val progress: Float)

data class TorrentLive(
    val state: String = "Starting",
    val peers: Int = 0,
    val seeds: Int = 0,
    val connections: Int = 0,
    val uploadRate: Long = 0,
    val numPieces: Int = 0,
    val pieceSize: Int = 0,
    val pieces: BooleanArray = BooleanArray(0),
    val downloadingPieces: Set<Int> = emptySet(),
    val files: List<Pair<String, Long>> = emptyList(),
    val fileProgress: LongArray = LongArray(0),
    val peerList: List<PeerLive> = emptyList(),
    val availability: Float = 0f,
)

/** Live numbers that change every second and are never saved to disk. */
data class Live(
    val history: List<Float> = emptyList(),
    val connections: List<ConnLive> = emptyList(),
    val activeConnections: Int = 0,
    val peakSpeed: Long = 0,
    val note: String? = null,
    val torrent: TorrentLive? = null,
    /** Streams: which pieces are here, and which are being fetched. */
    val pieces: BooleanArray? = null,
    val busyPieces: Set<Int> = emptySet(),
)

object LiveStore {
    private const val HISTORY = 90
    private val _stats = MutableStateFlow<Map<Long, Live>>(emptyMap())
    val stats: StateFlow<Map<Long, Live>> = _stats

    fun update(id: Long, change: (Live) -> Live) {
        _stats.update { it + (id to change(it[id] ?: Live())) }
    }

    fun pushSpeed(id: Long, speed: Long) = update(id) {
        it.copy(history = (it.history + speed.toFloat()).takeLast(HISTORY), peakSpeed = maxOf(it.peakSpeed, speed))
    }

    fun clear(id: Long) = _stats.update { it - id }
}
