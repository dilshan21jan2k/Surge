package com.surge.dm.data

import com.surge.dm.platform.replaceText
import com.surge.dm.platform.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File

/** All downloads, kept in memory and saved to a JSON file so progress survives restarts. */
object DownloadStore {
    private lateinit var file: File
    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Any()
    @Volatile private var dirty = false

    /** [resume]: downloads that were running come back queued and continue; otherwise they come back paused. */
    fun init(context: Context, resume: Boolean = false) {
        file = File(context.filesDir, "downloads.json")
        val loaded = runCatching {
            val arr = JSONArray(file.readText())
            List(arr.length()) { DownloadItem.fromJson(arr.getJSONObject(it)) }
        }.getOrElse {
            // Not readable: keep it for a rescue instead of writing over it.
            if (file.exists()) runCatching { file.copyTo(File(file.path + ".damaged"), overwrite = true) }
            emptyList()
        }
        _items.value = loaded.map {
            when {
                !it.status.isActive -> it.copy(speed = 0)
                resume -> it.copy(status = Status.QUEUED, speed = 0)
                else -> it.copy(status = Status.PAUSED, speed = 0, error = null, retryAt = 0, autoRetries = 0)
            }
        }
        scope.launch {
            while (true) {
                delay(1500)
                if (dirty) { dirty = false; runCatching { write() }.onFailure { dirty = true } }
            }
        }
    }

    fun get(id: Long): DownloadItem? = _items.value.firstOrNull { it.id == id }

    fun add(item: DownloadItem) {
        _items.update { listOf(item) + it }
        saveNow()
    }

    fun update(id: Long, persistNow: Boolean = false, change: (DownloadItem) -> DownloadItem) {
        _items.update { list -> list.map { if (it.id == id) change(it) else it } }
        if (persistNow) saveNow() else dirty = true
    }

    fun remove(id: Long) {
        _items.update { list -> list.filterNot { it.id == id } }
        saveNow()
    }

    fun removeCompleted(keep: (DownloadItem) -> Boolean = { false }) {
        _items.update { list -> list.filterNot { it.status == Status.COMPLETED && !keep(it) } }
        saveNow()
    }

    /** Writes the list to disk right now, on this thread (before the app shuts down). */
    fun flush() {
        if (!::file.isInitialized) return
        dirty = false
        runCatching { write() }
    }

    /** The same, and it has really reached the storage. False if that didn't work. */
    fun secure(): Boolean = runCatching { dirty = false; write() }.onFailure { dirty = true }.isSuccess

    private fun saveNow() {
        dirty = false
        scope.launch { runCatching { write() }.onFailure { dirty = true } }
    }

    private fun write() = synchronized(writeLock) {
        val arr = JSONArray()
        _items.value.forEach { arr.put(it.toJson()) }
        file.replaceText(arr.toString()) // on the disk, or the old list stays
    }
}
