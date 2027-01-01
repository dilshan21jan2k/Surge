package com.surge.dm.engine.link

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A device this one is linked with. [id] is the fingerprint of its certificate. */
data class Device(
    val id: String, val name: String, val kind: String, val address: String = "", val port: Int = 0, val since: Long = 0,
    /** The user gave it this name, so it stays. */
    val named: Boolean = false,
    /** It said that it doesn't know this device any more. */
    val gone: Boolean = false,
) {
    val isPc: Boolean get() = kind == PC

    companion object { const val PC = "pc"; const val PHONE = "phone" }
}

/** What the linking needs to know about the device it runs on, and whom it hands downloads to. */
interface LinkHost {
    val name: String
    val kind: String
    val version: String

    /** Makes a connection use the home network, if the device also has another one. */
    fun route(socket: Socket, to: InetAddress) {}
    fun route(socket: DatagramSocket) {}

    /** From now on, or no longer, this device listens for others. */
    fun listening(on: Boolean) {}

    /** Another device sends something. May take its time to ask the user. Throws a [LinkException] that says why not. */
    fun receive(from: Device, offer: Offer): Incoming
    fun log(text: String, e: Throwable? = null) {}
}

/** Who this device is and whom it knows, in one file. It holds the key, so it has to be in a place only Surge can read. */
internal class Book(private val file: File) {
    val me: Identity
    val devices = MutableStateFlow<List<Device>>(emptyList())
    /** Transfers that arrived whole. The other device may ask again if the connection broke at the last moment. */
    private val arrived = ArrayDeque<String>()

    init {
        val o = runCatching { JSONObject(file.readText()) }.getOrNull()
        val b64 = Base64.getDecoder()
        me = o?.let { runCatching { Identity.of(b64.decode(it.getString("key")), b64.decode(it.getString("certificate"))) }.getOrNull() } ?: Identity.create()
        o?.optJSONArray("devices")?.let { a ->
            devices.value = List(a.length()) { a.getJSONObject(it) }.map { d ->
                Device(d.getString("id"), d.optString("name"), d.optString("kind"), d.optString("address"), d.optInt("port"), d.optLong("since"), d.optBoolean("named"), d.optBoolean("gone"))
            }
        }
        o?.optJSONArray("arrived")?.let { a -> repeat(a.length()) { arrived += a.getString(it) } }
    }

    fun change(f: (List<Device>) -> List<Device>) { val before = devices.value; devices.update(f); if (devices.value != before) save() }
    fun change(id: String, f: (Device) -> Device) = change { l -> l.map { if (it.id == id) f(it) else it } }

    fun hasArrived(transfer: String) = synchronized(arrived) { transfer in arrived }
    fun arrived(transfer: String) { synchronized(arrived) { arrived += transfer; while (arrived.size > 100) arrived.removeFirst() }; save() }

    @Synchronized private fun save() {
        val b64 = Base64.getEncoder()
        val o = JSONObject().put("key", b64.encodeToString(me.keyBytes)).put("certificate", b64.encodeToString(me.certificateBytes))
            .put("devices", JSONArray(devices.value.map { d ->
                JSONObject().put("id", d.id).put("name", d.name).put("kind", d.kind).put("address", d.address).put("port", d.port).put("since", d.since).put("named", d.named).put("gone", d.gone)
            }))
            .put("arrived", JSONArray(synchronized(arrived) { arrived.toList() }))
        val fresh = File(file.path + ".new")
        file.parentFile?.mkdirs()
        FileOutputStream(fresh).use { it.write(o.toString().toByteArray()); runCatching { it.fd.sync() } }
        // The old one stays until the new one is in its place: without the key, nobody would know this device any more.
        // Windows refuses for a moment while a virus scanner looks at the file.
        repeat(40) {
            try { Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); return } catch (_: IOException) { }
            Thread.sleep(50)
        }
    }
}

/** A connection to a linked device, on which both sides may say something at any time. */
internal class Session(val wire: Wire, val device: String, val called: Boolean) {
    val alive: Boolean get() = !wire.closed
}

/**
 * Finds the linked devices in the same network and keeps a connection to each. Both sides listen and both sides call, and
 * whichever gets through first is used: a PC's firewall often lets calls out but not in.
 *
 * Nothing in here runs while there is nobody to be linked with: no open port, nothing sent into the network.
 */
class Hub(file: File, private val host: LinkHost, private val port: Int = PORT) {
    private val book = Book(file)
    val me: Identity get() = book.me
    val devices: StateFlow<List<Device>> = book.devices

    private val _online = MutableStateFlow<Set<String>>(emptySet())
    /** The linked devices that can be reached right now. */
    val online: StateFlow<Set<String>> = _online

    private val _invitation = MutableStateFlow<Invitation?>(null)
    /** What is on the screen to be scanned or typed, while it holds. */
    val invitation: StateFlow<Invitation?> = _invitation

    private val sessions = ConcurrentHashMap<String, Session>()
    private val calling = ConcurrentHashMap.newKeySet<String>()
    private val workers = Executors.newCachedThreadPool { r -> Thread(r, "surge-link").apply { isDaemon = true } }
    private val strangers = Semaphore(8)

    @Volatile private var server: ServerSocket? = null
    @Volatile private var ears: DatagramSocket? = null
    private var clock: ScheduledExecutorService? = null
    /** The app wants to be reachable. */
    @Volatile private var wanted = false
    private var startedAt = 0L
    private var toldAt = 0L
    private var triedAt = 0L

    val transfers = Transfers(this, host, book)

    val running: Boolean get() = server != null

    // ------------------------------------------------------------------ on and off

    /** Be reachable, and look for the linked devices. */
    fun start() { wanted = true; update() }

    /** Surge isn't used any more: say goodbye. */
    fun stop() { wanted = false; update() }

    /** Another network: the old connections are dead, even if they don't know it yet. */
    fun networkChanged() {
        if (!running) return
        workers.execute { sessions.values.toList().forEach { it.wire.close() }; synchronized(this) { startedAt = Wire.now(); toldAt = 0; triedAt = 0 } }
    }

    /** Runs as long as there is somebody to talk to, or somebody is being invited. */
    private fun update() = workers.execute {
        synchronized(this) {
            val on = wanted && devices.value.any { !it.gone } || _invitation.value != null || joining > 0
            if (on && !running) open() else if (!on && running) shut()
        }
    }

    private fun open() {
        val s = runCatching { listen(port) }.getOrElse { listen(0) }
        server = s
        host.listening(true)
        startedAt = Wire.now(); toldAt = 0; triedAt = 0
        thread(isDaemon = true, name = "surge-link-door") {
            while (true) {
                val c = try { s.accept() } catch (_: IOException) { break }
                workers.execute { answer(c) }
            }
        }
        runCatching {
            val u = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(this@Hub.port)) }
            ears = u
            thread(isDaemon = true, name = "surge-link-ears") { listenTo(u) }
        }.onFailure { host.log("Can't listen for other devices", it) }
        clock = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "surge-link-clock").apply { isDaemon = true } }
            .apply { scheduleWithFixedDelay({ runCatching(::tick).onFailure { host.log("tick", it) } }, 0, 1, TimeUnit.SECONDS) }
    }

    private fun listen(at: Int) = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(at)) }

    private fun shut() {
        clock?.shutdownNow(); clock = null
        runCatching { server?.close() }; server = null
        runCatching { ears?.close() }; ears = null
        host.listening(false)
        sessions.values.toList().forEach { s -> runCatching { s.wire.write(message("bye", "why" to "closing")) }; s.wire.closeGently() }
    }

    private fun tick() {
        val now = Wire.now()
        _invitation.value?.let { if (System.currentTimeMillis() > it.until) closeInvitation() }
        for (s in sessions.values) if (now - s.wire.spokeAt > PING_MS) workers.execute { runCatching { s.wire.ping() }.onFailure { s.wire.close() } }
        transfers.tick()
        val away = devices.value.filter { !it.gone && !sessions.containsKey(it.id) }
        if (away.isEmpty()) return
        // Often in the beginning, when somebody is waiting for it.
        val calm = now - startedAt > 60_000
        if (now - toldAt >= if (calm) 15_000 else 4_000) { toldAt = now; shout(message("here", "surge" to 1, "id" to me.id.take(16), "port" to (server?.localPort ?: return))) }
        if (now - triedAt >= if (calm) 30_000 else 8_000) { triedAt = now; away.filter { it.address.isNotEmpty() }.forEach { call(it, it.address, it.port) } }
    }

    // ------------------------------------------------------------------ finding each other

    /** The addresses of this device in home networks, with the address that reaches everybody there. */
    private fun places(): List<Pair<Inet4Address, InetAddress?>> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { n -> runCatching { n.isUp && !n.isLoopback && !n.isPointToPoint }.getOrDefault(false) && NOT_HOME.none { n.name.startsWith(it) } }
            .flatMap { n -> n.interfaceAddresses.mapNotNull { a -> (a.address as? Inet4Address)?.takeIf { !it.isLoopbackAddress }?.let { it to a.broadcast } } }
    }.getOrDefault(emptyList())

    private fun shout(m: JSONObject, from: DatagramSocket? = null) {
        val bytes = m.toString().toByteArray()
        runCatching {
            val s = from ?: DatagramSocket().apply { broadcast = true; host.route(this) }
            try {
                (places().mapNotNull { it.second } + InetAddress.getByName("255.255.255.255")).distinct()
                    .forEach { to -> runCatching { s.send(DatagramPacket(bytes, bytes.size, to, port)) } }
            } finally { if (from == null) s.close() }
        }
    }

    private fun listenTo(u: DatagramSocket) {
        val p = DatagramPacket(ByteArray(1024), 1024)
        while (!u.isClosed) {
            p.length = 1024
            try { u.receive(p) } catch (_: IOException) { if (u.isClosed) break else continue }
            val m = runCatching { JSONObject(String(p.data, 0, p.length)) }.getOrNull()?.takeIf { it.optInt("surge") == 1 } ?: continue
            when (m.type) {
                "here" -> {
                    val id = m.optString("id").takeIf { it.length == 16 } ?: continue
                    val d = devices.value.firstOrNull { it.id.startsWith(id) && !it.gone && !sessions.containsKey(it.id) } ?: continue
                    call(d, p.address.hostAddress.orEmpty(), m.optInt("port"))
                }
                // Somebody typed a code and looks for the device that shows it.
                "who" -> if (_invitation.value != null) runCatching {
                    val a = message("me", "surge" to 1, "port" to (server?.localPort ?: 0)).toString().toByteArray()
                    u.send(DatagramPacket(a, a.size, p.socketAddress))
                }
            }
        }
    }

    // ------------------------------------------------------------------ connections

    private fun dial(address: String, port: Int): Wire {
        val s = Socket()
        try {
            val to = InetAddress.getByName(address)
            host.route(s, to)
            s.connect(InetSocketAddress(to, port), 3_000)
            s.tcpNoDelay = true
            s.soTimeout = HANDSHAKE_MS
            return Wire(s, me.secure(s, calling = true))
        } catch (e: Exception) { runCatching { s.close() }; throw if (e is IOException) e else IOException(e) }
    }

    private fun hello() = message("hello", "v" to 1, "name" to host.name, "kind" to host.kind, "app" to host.version, "port" to (server?.localPort ?: 0))

    private fun call(d: Device, address: String, port: Int) {
        if (port !in 1..65535 || !calling.add(d.id)) return
        workers.execute {
            try {
                val w = dial(address, port)
                try {
                    if (w.peer != d.id) { w.close(); return@execute } // another device has this address now
                    w.write(hello())
                    val h = expect(w, "hello")
                    val a = w.read().message ?: throw IOException()
                    when {
                        a.type == "linked" -> serve(Session(w, d.id, called = true), h)
                        a.type == "bye" && a.optString("why") == UNKNOWN -> { w.close(); gone(d.id) }
                        else -> w.close()
                    }
                } catch (e: Exception) { w.close(); throw e }
            } catch (_: Exception) { } finally { calling -= d.id }
        }
    }

    private fun expect(w: Wire, type: String): JSONObject {
        val m = w.read().message
        if (m?.type == "bye") throw LinkException(if (m.optString("why") == UNKNOWN) UNKNOWN else "The other device said no")
        return m?.takeIf { it.type == type } ?: throw IOException("Expected $type")
    }

    /** Somebody calls. */
    private fun answer(c: Socket) {
        if (!strangers.tryAcquire()) { runCatching { c.close() }; return }
        var free = true
        fun letIn() { if (free) { free = false; strangers.release() } }
        try {
            c.tcpNoDelay = true
            c.soTimeout = HANDSHAKE_MS
            val w = Wire(c, me.secure(c, calling = false))
            try {
                val h = expect(w, "hello")
                w.write(hello())
                val known = devices.value.any { it.id == w.peer }
                val token = h.optString("token")
                val open = _invitation.value
                when {
                    token.isNotEmpty() && open != null && MessageDigest.isEqual(token.toByteArray(), open.token.toByteArray()) && _invitation.compareAndSet(open, null) -> link(w, h)
                    h.optBoolean("code") && open != null -> {
                        val ok = try { CodeCheck(w, me.id, open.code).run(asking = false) } catch (_: IOException) { false }
                        if (!ok) { newCode(open); runCatching { w.write(message("bye", "why" to "code")) }; w.closeGently(); return }
                        if (!_invitation.compareAndSet(open, null)) throw IOException("Used up")
                        link(w, h)
                    }
                    known -> book.change(w.peer) { it.copy(gone = false) }
                    else -> { w.write(message("bye", "why" to UNKNOWN)); w.closeGently(); return }
                }
                w.write(message("linked"))
                letIn()
                serve(Session(w, w.peer, called = false), h)
            } catch (e: Exception) { w.close(); throw e }
        } catch (e: Exception) { runCatching { c.close() } } finally { letIn() }
    }

    private fun link(w: Wire, hello: JSONObject) {
        val d = Device(w.peer, cleanName(hello.optString("name")), hello.optString("kind"), w.address, hello.optInt("port"), System.currentTimeMillis())
        book.change { l -> l.filter { it.id != d.id } + (l.firstOrNull { it.id == d.id && it.named }?.let { d.copy(name = it.name, named = true) } ?: d) }
        update()
    }

    /** Reads from a linked device until the connection ends. */
    private fun serve(s: Session, hello: JSONObject) {
        val w = s.wire
        w.longest = 64 shl 20
        w.patience(SILENCE_MS)
        synchronized(sessions) {
            val old = sessions[s.device]
            // Both called at the same time. Both sides have to keep the same one: that of the device with the smaller id.
            val mine = me.id < s.device
            if (old != null && old.alive && Wire.now() - old.wire.heardAt < 8_000 && old.called != s.called && s.called != mine) { w.closeGently(); return }
            sessions[s.device] = s
            old?.wire?.close()
            _online.update { it + s.device }
        }
        // Switched off while this connection was being made: nobody else closes it.
        if (!running) w.close()
        book.change(s.device) { d ->
            d.copy(address = w.address, port = hello.optInt("port", d.port), name = if (d.named) d.name else cleanName(hello.optString("name", d.name)), gone = false)
        }
        try {
            while (true) {
                val f = w.read()
                val m = f.message
                when {
                    m == null -> transfers.onData(s, f.number, f.place, w.buffer, f.length)
                    m.type == "ping" -> Unit
                    m.type == "name" -> book.change(s.device) { d -> if (d.named) d else d.copy(name = cleanName(m.optString("name", d.name))) }
                    m.type == "bye" -> { if (m.optString("why") == UNKNOWN) gone(s.device); break }
                    else -> transfers.onMessage(s, m)
                }
            }
        } catch (_: SocketTimeoutException) {
        } catch (_: IOException) {
        } catch (e: Exception) { host.log("Connection to ${s.device.take(8)}", e)
        } finally {
            w.close()
            synchronized(sessions) { if (sessions.remove(s.device, s)) _online.update { it - s.device } }
            transfers.onClosed(s)
        }
    }

    /** The other device was told to forget this one. */
    private fun gone(id: String) { book.change(id) { it.copy(gone = true) }; update() }

    internal fun session(device: String): Session? = sessions[device]?.takeIf { it.alive }
    internal fun work(what: () -> Unit) = workers.execute(what)

    // ------------------------------------------------------------------ linking

    /** Opens an invitation. It goes away by itself after some minutes, or when somebody has accepted it. */
    fun invite(): Invitation? {
        val addresses = places().map { it.first.hostAddress.orEmpty() }
        synchronized(this) {
            if (addresses.isEmpty()) return null
            if (!running) open()
            return Invitation(me.id, host.name, addresses, server!!.localPort, Invitation.newToken(), Invitation.newCode(), System.currentTimeMillis() + Invitation.MINUTES * 60_000L)
                .also { wrong = 0; _invitation.value = it }
        }
    }

    private var wrong = 0
    /** A wrong code uses it up. (The bits that were right are known to whoever tried.) */
    private fun newCode(old: Invitation) = synchronized(this) {
        if (_invitation.value !== old) return
        if (++wrong >= 20) closeInvitation()
        else _invitation.value = Invitation(old.id, old.name, old.addresses, old.port, old.token, Invitation.newCode(), old.until)
    }

    fun closeInvitation() { _invitation.value = null; update() }

    /** The other device is told where this one listens, so it does already. */
    private fun openly(join: () -> Device): Device {
        synchronized(this) { joining++; if (!running) open() }
        try { return join() } finally { synchronized(this) { joining-- }; update() }
    }
    private var joining = 0

    /** Links with the device whose code was scanned. Takes a moment. Returns it, or throws a [LinkException]. */
    fun join(i: Invitation): Device = openly {
        if (i.id == me.id) throw LinkException("That's this device's own code.")
        val answers = java.util.concurrent.LinkedBlockingQueue<Any>()
        i.addresses.forEach { a -> workers.execute { answers += runCatching { dial(a, i.port) }.getOrElse { it } } }
        var wire: Wire? = null
        repeat(i.addresses.size) {
            val w = (if (wire == null) answers.poll(12, TimeUnit.SECONDS) else return@repeat) as? Wire ?: return@repeat
            if (w.peer == i.id) wire = w else w.close()
        }
        val w = wire ?: throw LinkException("Can't reach ${i.name}. Are both devices in the same Wi-Fi? On the PC, Windows has to allow Surge in this network.")
        settle(w, hello().put("token", i.token), "This code isn't valid any more. Show a new one on ${i.name} and scan it again.")
    }

    /** Links with a device in this network that shows this code. Takes a moment. */
    fun join(code: String): Device = openly { find(code) }

    /**
     * Typed digits that somebody has learned a part of: how many did, and when the first one was. Each time one bit more
     * gets known, so a device that only pretends to show the code must not be asked for them again and again.
     */
    private val spent = HashMap<String, Pair<Int, Long>>()
    private fun timesSpent(digits: String): Int = synchronized(spent) {
        spent.values.removeIf { Wire.now() - it.second > Invitation.MINUTES * 60_000L }
        spent[digits]?.first ?: 0
    }
    private fun spend(digits: String) = synchronized(spent) { spent[digits] = timesSpent(digits) + 1 to (spent[digits]?.second ?: Wire.now()) }

    private fun find(code: String): Device {
        val digits = code.filter { it.isDigit() }
        if (digits.length != 6) throw LinkException("The code has six digits.")
        // It was wrong, or it's used up: the device that shows it has a new one by now.
        if (timesSpent(digits) > 0) throw LinkException("This code was used already. The other device shows a new one now.")
        val found = LinkedHashSet<Pair<String, Int>>()
        DatagramSocket().use { u ->
            u.broadcast = true
            host.route(u)
            val p = DatagramPacket(ByteArray(1024), 1024)
            for (round in 0 until 4) {
                shout(message("who", "surge" to 1), u)
                val end = Wire.now() + 800
                while (true) {
                    val left = end - Wire.now(); if (left <= 0) break
                    u.soTimeout = left.toInt(); p.length = 1024
                    try { u.receive(p) } catch (_: SocketTimeoutException) { break }
                    val m = runCatching { JSONObject(String(p.data, 0, p.length)) }.getOrNull() ?: continue
                    if (m.optInt("surge") == 1 && m.type == "me" && m.optInt("port") in 1..65535) found += p.address.hostAddress.orEmpty() to m.optInt("port")
                }
                if (found.isNotEmpty()) break
            }
        }
        if (found.isEmpty()) throw LinkException("No device found that shows a code. Are both devices in the same Wi-Fi?")
        var wrong = false
        for ((address, port) in found) {
            if (timesSpent(digits) >= MOST_ASKED) break
            val w = runCatching { dial(address, port) }.getOrNull() ?: continue
            if (w.peer == me.id) { w.close(); continue }
            try { return settle(w, hello().put("code", true), WRONG_CODE, digits) } catch (e: LinkException) { wrong = true } catch (_: IOException) { }
        }
        throw LinkException(if (wrong) WRONG_CODE else "Can't reach the other device. On the PC, Windows has to allow Surge in this network.")
    }

    private fun settle(w: Wire, hello: JSONObject, refused: String, code: String? = null): Device {
        try {
            w.write(hello)
            val theirs = expect(w, "hello")
            if (code != null) {
                val check = CodeCheck(w, me.id, code)
                try { if (!check.run(asking = true)) throw LinkException(refused) } finally { if (check.told) spend(code) }
            }
            val a = w.read().message
            if (a?.type != "linked") throw LinkException(refused)
            link(w, theirs)
            workers.execute { serve(Session(w, w.peer, called = true), theirs) }
            return devices.value.first { it.id == w.peer }
        } catch (e: Exception) {
            w.close()
            throw if (e is LinkException && e.message != UNKNOWN && e.message != CodeCheck.WRONG) e else LinkException(refused)
        }
    }

    /** This device has another name now. Who is connected is told, the others hear it when they come. */
    fun nameChanged() {
        sessions.values.forEach { s -> workers.execute { synchronized(s) { runCatching { s.wire.write(message("name", "name" to host.name)) } } } }
    }

    /** Another name for a linked device, only here. */
    fun rename(id: String, name: String) = name.trim().let { n -> if (n.isNotEmpty()) book.change(id) { it.copy(name = cleanName(n), named = true) } }

    /** Ends the link. The other device learns of it right away, or the next time it calls. */
    fun forget(id: String) {
        transfers.cancelAll(id)
        book.change { l -> l.filter { it.id != id } }
        workers.execute {
            sessions[id]?.let { s -> runCatching { s.wire.write(message("bye", "why" to UNKNOWN)) }; s.wire.closeGently() }
            update()
        }
    }

    companion object {
        /** Where a device listens, if the port is free; also where devices call out to each other. */
        const val PORT = 47821
        private const val UNKNOWN = "unknown"
        private const val WRONG_CODE = "That wasn't the code. The other device shows a new one now."
        /** So many devices that seem to show a code are asked for the same digits. */
        private const val MOST_ASKED = 3
        private const val HANDSHAKE_MS = 8_000
        private const val PING_MS = 3_000
        private const val SILENCE_MS = 20_000
        /** Mobile data, VPNs and virtual networks: nobody is at home there. */
        private val NOT_HOME = listOf("rmnet", "ccmni", "pdp", "tun", "ppp", "dummy", "docker", "veth", "virbr")
    }
}
