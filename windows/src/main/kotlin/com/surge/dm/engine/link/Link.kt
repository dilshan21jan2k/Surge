package com.surge.dm.engine.link

import com.surge.dm.data.DownloadStore
import com.surge.dm.data.Kind
import com.surge.dm.data.Prefs
import com.surge.dm.data.Status
import com.surge.dm.engine.DownloadService
import com.surge.dm.engine.Notifier
import com.surge.dm.engine.Shutdown
import com.surge.dm.platform.Context
import com.surge.dm.platform.VisibleForTesting
import com.surge.dm.util.CrashLog
import com.surge.dm.util.formatBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Linked devices, for the rest of the app. A phone or another PC with Surge in the same network can send downloads here,
 * and this PC can send its own there.
 *
 * The PC can be reached for as long as Surge runs, if it was linked with a device. Otherwise nothing listens.
 */
object Link : LinkHost {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var hub: Hub? = null

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    /** The devices that were linked once. */
    val devices: StateFlow<List<Device>> = _devices
    private val _near = MutableStateFlow<List<Device>>(emptyList())
    /** Those that can be reached right now. */
    val near: StateFlow<List<Device>> = _near
    private val _transfers = MutableStateFlow<List<Transfer>>(emptyList())
    val transfers: StateFlow<List<Transfer>> = _transfers

    /** Something arrived, or didn't. Shown for a moment. */
    data class Notice(val title: String, val text: String, val itemId: Long? = null, val good: Boolean = true, val at: Long = System.nanoTime())
    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice
    fun seen(n: Notice) { _notice.compareAndSet(n, null) }

    /** Another device wants to send something, and the user wants to be asked. */
    class Question(val from: Device, val title: String, val bytes: Long, val linkOnly: Boolean, internal val answer: CompletableFuture<Boolean> = CompletableFuture()) {
        fun say(yes: Boolean) { answer.complete(yes) }
    }
    private val _question = MutableStateFlow<Question?>(null)
    val question: StateFlow<Question?> = _question
    private val asking = Any()

    val busy: Boolean get() = _transfers.value.any { !it.phase.over }
    @Volatile var closing = false
        private set

    /** The transfers whose window is open: how they end is shown there. */
    private var watched = emptySet<String>()
    fun watch(ids: Collection<String>) = synchronized(ended) { watched = watched + ids }

    /** The window closes. What has ended was seen there; the rest is told when it ends. */
    fun unwatch(ids: Collection<String>) = synchronized(ended) {
        watched = watched - ids.toSet()
        _transfers.value.filter { it.id in ids && it.phase.over }.forEach { if (ended.add(it.id)) { arrivals.remove(it.id); dismiss(it.id) } }
    }

    private fun book() = File(app.noBackupFilesDir, "link.json")

    fun init(context: Context) {
        app = context.applicationContext
        scope.launch {
            runCatching { Arrival.cleanUp(app) }
            runCatching { Arrival.nameVideos() }
            if (book().isFile) hub()
        }
    }

    @Synchronized private fun hub(): Hub = hub ?: Hub(book(), this).also { h ->
        hub = h
        scope.launch { h.devices.collect { _devices.value = it; update() } }
        scope.launch { combine(h.devices, h.online) { all, on -> all.filter { it.id in on } }.collect { _near.value = it } }
        scope.launch { h.invitation.collect { _invitation.value = it } }
        scope.launch { h.transfers.all.collect(::onTransfers) }
    }

    private fun update() { hub?.let { if (!closing && it.devices.value.isNotEmpty()) it.start() else it.stop() } }

    /** An address of this computer has changed. */
    fun networkChanged() { hub?.networkChanged() }

    /** Surge shuts down. What is on its way is called off, and the downloads stay here. */
    suspend fun close() {
        val h = hub ?: return
        closing = true
        h.transfers.cancelAll()
        repeat(30) { if (h.transfers.busy) delay(100) }
        h.stop()
    }

    // ------------------------------------------------------------------ linking

    /** Shows this PC's own code for some minutes. Null without a network. */
    suspend fun invite(): Invitation? = withContext(Dispatchers.IO) { hub().invite() }
    /** What another device can scan or type right now. Null once that has happened, or the time is over. */
    val invitation: StateFlow<Invitation?> get() = _invitation
    private val _invitation = MutableStateFlow<Invitation?>(null)
    fun closeInvitation() { scope.launch { hub?.closeInvitation() } }

    /** Links with the device whose code was scanned. Throws a [LinkException] that says what went wrong. */
    suspend fun join(i: Invitation): Device = withContext(Dispatchers.IO) { hub().join(i) }
    suspend fun join(code: String): Device = withContext(Dispatchers.IO) { hub().join(code) }
    fun rename(id: String, name: String) { scope.launch { hub().rename(id, name) } }
    /** What the other devices call this PC from now on. Empty: what Windows calls it. */
    fun callMe(name: String) {
        Prefs.deviceName.set(name.trim().let { n -> if (n.isEmpty() || cleanName(n) == cleanName(usualName)) "" else cleanName(n) })
        scope.launch { hub?.nameChanged() }
    }
    fun forget(id: String) { scope.launch { hub().forget(id) } }

    // ------------------------------------------------------------------ sending

    /** Sends a download: it's paused first, and goes on afterwards unless it was moved. Returns the number of the transfer. */
    fun send(itemId: Long, to: Device, linkOnly: Boolean, move: Boolean): String? {
        if (sendingOf(itemId) != null || DownloadStore.get(itemId) == null) return null
        return hub().transfers.send(to.id, Departure(app, itemId, linkOnly, move))
    }

    /** Several, one after the other, for a window that shows right away how they go: also those that are through in no time. */
    fun send(items: List<Long>, to: Device, linkOnly: Boolean, move: Boolean): List<String> =
        synchronized(ended) { items.mapNotNull { send(it, to, linkOnly, move) }.also(::watch) }

    /** The transfer a download of this PC is in. */
    fun sendingOf(itemId: Long): Transfer? = hub?.transfers?.holding(itemId) ?: _transfers.value.firstOrNull { it.sending && it.itemId == itemId && !it.phase.over }
    fun cancel(id: String) { scope.launch { hub().transfers.cancel(id) } }
    fun cancelAll() { scope.launch { hub().transfers.cancelAll() } }
    fun dismiss(id: String) { scope.launch { hub().transfers.dismiss(id) } }

    fun nameOf(device: String): String = _devices.value.firstOrNull { it.id == device }?.name ?: "the other device"

    private val arrivals = ConcurrentHashMap<String, Arrival>()
    private val ended = HashSet<String>()

    private fun onTransfers(all: List<Transfer>) {
        val was = busy
        _transfers.value = all
        if (busy && !was) DownloadService.ensureRunning(app) // no going to sleep now
        synchronized(ended) { all.filter { it.phase.over && (it.id !in watched || !Shutdown.visible) && ended.add(it.id) } }.forEach { t ->
            val n = noticeOf(t)
            arrivals.remove(t.id)
            hub?.transfers?.dismiss(t.id)
            if (closing) return@forEach
            if (Shutdown.visible) _notice.value = n else if (!t.sending || !n.good) Notifier.link(app, n)
        }
    }

    private fun noticeOf(t: Transfer): Notice {
        val name = nameOf(t.device)
        val item = arrivals[t.id]?.result
        return when {
            t.phase == Phase.FAILED -> Notice(if (t.sending) "Not sent to $name" else "Didn't arrive from $name", t.error ?: t.title, t.itemId.takeIf { t.sending }, good = false)
            t.sending -> Notice(if (t.move) "Moved to $name" else "Shared with $name", t.title, t.itemId.takeIf { !t.move })
            t.linkOnly -> Notice("$name sent a download", "Paused · ${item?.fileName?.ifBlank { null } ?: t.title}", item?.id)
            item?.status == Status.COMPLETED || item == null -> Notice("Arrived from $name", t.title, item?.id)
            else -> {
                val rest = item.totalBytes - item.downloadedBytes
                Notice("${formatBytes(t.total)} arrived from $name", if (item.kind != Kind.STREAM && rest > 0) "Paused · ${formatBytes(rest)} still to download" else "Paused · the rest is still to download", item.id)
            }
        }
    }

    // ------------------------------------------------------------------ what the hub asks

    override val name: String get() = Prefs.deviceName.value.ifBlank { usualName }

    /** What Windows calls this PC. */
    val usualName: String by lazy {
        // Windows's own short form of it is in capitals.
        runCatching { InetAddress.getLocalHost().hostName.substringBefore('.') }.getOrNull()?.takeIf { n -> n.isNotBlank() && !n.equals("localhost", true) && n.any { it.isLetter() } }
            ?: System.getenv("COMPUTERNAME")?.takeIf { it.isNotBlank() } ?: "PC"
    }
    override val kind: String get() = Device.PC
    override val version: String get() = CrashLog.version()

    override fun receive(from: Device, offer: Offer): Incoming {
        if (!Prefs.receiveFreely.value) synchronized(asking) { ask(from, offer) }
        return Arrival(app, offer).also { arrivals[offer.id] = it }
    }

    private fun ask(from: Device, offer: Offer) {
        val q = Question(from, offer.item.optString("fileName").ifBlank { offer.item.optString("url") }, offer.bytes, offer.linkOnly)
        _question.value = q
        if (!Shutdown.visible) Notifier.link(app, Notice("${from.name} wants to send something", q.title))
        try {
            repeat(5 * 60 * 4) {
                try { if (q.answer.get(250, TimeUnit.MILLISECONDS)) return else throw LinkException("Declined on $name") } catch (_: TimeoutException) { }
                if (hub?.transfers?.all?.value?.none { it.id == offer.id && !it.phase.over } != false) throw LinkException("Cancelled")
            }
            throw LinkException("Nobody answered on $name")
        } finally { _question.value = null }
    }

    override fun log(text: String, e: Throwable?) { System.err.println("Link: $text ${e ?: ""}") }

    /** Tests start afresh, and stand in for a device that is there. */
    @VisibleForTesting
    internal fun setForTests(devices: List<Device> = emptyList(), near: List<Device> = devices, transfers: List<Transfer> = emptyList(), notice: Notice? = null, question: Question? = null, invitation: Invitation? = null) {
        _devices.value = devices; _near.value = near; _transfers.value = transfers; _notice.value = notice; _question.value = question; _invitation.value = invitation
    }
    @VisibleForTesting
    internal fun hubForTests(): Hub = hub()
    @VisibleForTesting
    internal fun resetForTests() { hub?.stop(); hub = null; closing = false; watched = emptySet(); ended.clear(); setForTests() }
}
