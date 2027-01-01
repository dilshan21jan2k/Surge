package com.surge.dm.engine.link

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.min

/**
 * One file that goes over. [role] says what it is for the download, [name] and [index] which one. [ranges] are the places
 * (first, last) that are here if it's unfinished; null if it's whole. The sender has it in [file], or short ones in [bytes].
 */
class Part(val role: String, val size: Long, val name: String = "", val index: Int = -1, val ranges: List<LongRange>? = null, val file: File? = null, val bytes: ByteArray? = null) {
    internal fun toJson() = JSONObject().put("r", role).put("s", size).apply {
        if (name.isNotEmpty()) put("n", name)
        if (index >= 0) put("i", index)
        ranges?.let { l -> put("g", JSONArray().apply { l.forEach { put(it.first); put(it.last) } }) }
    }

    internal companion object {
        fun fromJson(o: JSONObject): Part {
            val size = o.getLong("s")
            if (size < 0) throw IOException("A file without a size")
            val ranges = o.optJSONArray("g")?.let { a -> List(a.length() / 2) { a.getLong(it * 2)..a.getLong(it * 2 + 1) } }
            var at = -1L
            ranges?.forEach { r -> if (r.first <= at || r.last < r.first || r.last >= size) throw IOException("Places that make no sense"); at = r.last }
            return Part(o.getString("r"), size, o.optString("n"), o.optInt("i", -1), ranges)
        }
    }
}

/** What is sent: [item] describes the download, [parts] are its files. [linkOnly]: the other device fetches it itself. */
class Pack(val item: JSONObject, val parts: List<Part>, val linkOnly: Boolean)

/** What another device wants to send. */
class Offer(val id: String, val item: JSONObject, val parts: List<Part>, val linkOnly: Boolean, val move: Boolean) {
    val bytes: Long = parts.sumOf { p -> p.ranges?.sumOf { it.last - it.first + 1 } ?: p.size }
}

/** A download on its way out. */
interface Outgoing {
    val itemId: Long
    val title: String
    val move: Boolean

    /** Gets the download ready: it mustn't change any more. Throws a [LinkException] if it can't be sent. */
    fun open(): Pack
    /** The other device has everything, and has checked it. */
    fun delivered()
    /** It didn't work out: everything here as before. */
    fun returned()
}

/** A download on its way in. */
interface Incoming {
    val title: String
    /** Where each of the parts goes, in the order of the offer. */
    val files: List<File>
    /** Everything is here and checked: it becomes a download. */
    fun finish()
    /** It won't be finished: nothing of it stays. */
    fun drop()
}

enum class Phase {
    /** Another one is being sent, or the device is away for the moment. */
    WAITING,
    PREPARING,
    /** The other device asks its user. */
    ASKING,
    MOVING, CHECKING, DONE, FAILED;

    val over: Boolean get() = this == DONE || this == FAILED
}

/** A transfer as it's shown. */
data class Transfer(
    val id: String, val device: String, val title: String, val sending: Boolean, val move: Boolean, val linkOnly: Boolean = false,
    /** The download here that's being sent. */
    val itemId: Long = 0, val phase: Phase = Phase.WAITING, val done: Long = 0, val total: Long = 0, val speed: Long = 0, val error: String? = null,
    /** While waiting: the connection broke off. */
    val lost: Boolean = false,
) {
    val progress: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else if (phase == Phase.DONE) 1f else 0f
}

/** All places of all parts one after the other, as one long row of bytes. */
private class Row(private val parts: List<Part>) {
    private class Piece(val part: Int, val from: Long, val length: Long, val at: Long)
    private val pieces = ArrayList<Piece>()
    val size: Long

    init {
        var at = 0L
        parts.forEachIndexed { i, p -> (p.ranges ?: listOf(0 until p.size)).forEach { r -> val n = r.last - r.first + 1; if (n > 0) { pieces += Piece(i, r.first, n, at); at += n } } }
        size = at
    }

    val blocks: Int get() = ((size + BLOCK - 1) / BLOCK).toInt()

    /** Goes through [length] bytes from place [at]: which part, where in it, how many. */
    fun each(at: Long, length: Int, use: (part: Int, place: Long, n: Int) -> Unit) {
        var low = 0; var high = pieces.size - 1
        while (low < high) { val mid = (low + high + 1) / 2; if (pieces[mid].at <= at) low = mid else high = mid - 1 }
        var i = low; var pos = at; var left = length
        while (left > 0) {
            val p = pieces[i++]
            val n = min(left.toLong(), p.at + p.length - pos).toInt()
            use(p.part, p.from + pos - p.at, n)
            pos += n; left -= n
        }
    }

    companion object { const val BLOCK = 16L shl 20 }
}

/** Reads or writes the files of a transfer. They come one after the other, so only one is open at a time. */
private class Files(private val parts: List<Part>, private val files: List<File?>, private val writing: Boolean) : AutoCloseable {
    private var at = -1
    private var channel: FileChannel? = null

    private fun channel(part: Int): FileChannel {
        if (at != part || channel == null) {
            close()
            channel = FileChannel.open(files[part]!!.toPath(), if (writing) setOf(StandardOpenOption.WRITE, StandardOpenOption.READ) else setOf(StandardOpenOption.READ))
            at = part
        }
        return channel!!
    }

    fun read(part: Int, place: Long, into: ByteArray, offset: Int, n: Int) {
        parts[part].bytes?.let { System.arraycopy(it, place.toInt(), into, offset, n); return }
        val b = ByteBuffer.wrap(into, offset, n); var pos = place; val c = channel(part)
        while (b.hasRemaining()) { val r = c.read(b, pos); if (r < 0) throw IOException("The file is shorter than it was"); pos += r }
    }

    fun write(part: Int, place: Long, from: ByteArray, offset: Int, n: Int) {
        val b = ByteBuffer.wrap(from, offset, n); var pos = place; val c = channel(part)
        while (b.hasRemaining()) pos += c.write(b, pos)
    }

    /** Written data is only safe once it's on the storage. */
    override fun close() { channel?.let { c -> try { if (writing) c.force(true) } finally { c.close() } }; channel = null; at = -1 }
}

/**
 * Sends downloads to linked devices and takes theirs.
 *
 * The sender offers a download with a list of its files and the places in them that are here. The other device says from
 * where it wants them (from the beginning, or from where an interrupted transfer stopped). After every 16 MB comes their
 * checksum. When everything is there, the other device reads it back from its storage, compares, and asks for blocks again
 * that aren't right. Only when it says "done" is a moved download removed here.
 */
class Transfers internal constructor(private val hub: Hub, private val host: LinkHost, private val book: Book) {
    private val _all = MutableStateFlow<List<Transfer>>(emptyList())
    /** What is going on, newest last. Finished ones stay until [dismiss]. */
    val all: StateFlow<List<Transfer>> = _all

    val busy: Boolean get() = _all.value.any { !it.phase.over }

    /** The transfer that holds a download of this device, which must not be touched meanwhile. */
    fun holding(itemId: Long): Transfer? = _all.value.firstOrNull { it.sending && it.itemId == itemId && !it.phase.over }

    private val sending = ConcurrentHashMap<String, Sending>()
    private val receiving = ConcurrentHashMap<String, Receiving>()
    private val queues = ConcurrentHashMap<String, LinkedBlockingQueue<Sending>>()

    /** How long a transfer waits for the other device to come back. */
    internal var patienceMs = 10 * 60_000L
    /** Tests damage what arrives with this. */
    internal var onWritten: ((File) -> Unit)? = null

    private fun show(t: Transfer) = _all.update { it + t }
    private fun change(id: String, f: (Transfer) -> Transfer) = _all.update { l -> l.map { if (it.id == id) f(it) else it } }
    fun dismiss(id: String) = _all.update { l -> l.filterNot { it.id == id && it.phase.over } }

    private class Stopped : Exception()

    // ------------------------------------------------------------------ sending

    private inner class Sending(val id: String, val device: String, val parcel: Outgoing) {
        val inbox = LinkedBlockingQueue<JSONObject>()
        val number = UUID.randomUUID().hashCode()
        @Volatile var stopped = false
    }

    /** Sends a download. One after the other goes to the same device. Returns the transfer's id. */
    fun send(device: String, parcel: Outgoing): String {
        val s = Sending(UUID.randomUUID().toString(), device, parcel)
        sending[s.id] = s
        show(Transfer(s.id, device, parcel.title, sending = true, move = parcel.move, itemId = parcel.itemId))
        synchronized(queues) {
            queues[device]?.let { it += s; return s.id }
            val q = LinkedBlockingQueue<Sending>().apply { add(s) }
            queues[device] = q
            hub.work {
                while (true) {
                    val next = synchronized(queues) { q.poll() ?: run { queues.remove(device); null } } ?: break
                    runCatching { run(next) }.onFailure { host.log("Sending", it) }
                }
            }
        }
        return s.id
    }

    private fun run(s: Sending) {
        try {
            val pack = try {
                if (s.stopped) throw Stopped()
                change(s.id) { it.copy(phase = Phase.PREPARING) }
                s.parcel.open()
            } catch (e: Exception) { s.parcel.returned(); throw e }
            try {
                val row = Row(pack.parts)
                change(s.id) { it.copy(total = row.size, linkOnly = pack.linkOnly) }
                while (true) {
                    val session = await(s)
                    try { deliver(s, session, pack, row); break } catch (_: Gone) { if (hub.session(s.device) === session) session.wire.close() }
                }
            } catch (e: Exception) { s.parcel.returned(); throw e }
            s.parcel.delivered()
            change(s.id) { it.copy(phase = Phase.DONE, done = it.total, speed = 0, lost = false) }
        } catch (_: Stopped) {
            hub.session(s.device)?.let { w -> runCatching { w.wire.write(message("cancel", "id" to s.id)) } }
            _all.update { l -> l.filterNot { it.id == s.id } }
        } catch (e: Exception) {
            hub.session(s.device)?.let { w -> runCatching { w.wire.write(message("cancel", "id" to s.id)) } }
            if (e !is LinkException) host.log("Sending failed", e)
            change(s.id) { it.copy(phase = Phase.FAILED, error = e.message ?: "It couldn't be sent", speed = 0, lost = false) }
        } finally { sending.remove(s.id) }
    }

    /** A connection to the device; if there is none, it may come back in a while. */
    private fun await(s: Sending): Session {
        val end = Wire.now() + patienceMs
        while (true) {
            if (s.stopped) throw Stopped()
            val d = book.devices.value.firstOrNull { it.id == s.device && !it.gone } ?: throw LinkException("The devices aren't connected any more")
            hub.session(s.device)?.let { return it }
            change(s.id) { it.copy(phase = Phase.WAITING, lost = true, speed = 0) }
            if (Wire.now() > end) throw LinkException("${d.name} didn't come back")
            Thread.sleep(200)
        }
    }

    private fun hear(s: Sending, session: Session, ms: Long): JSONObject? {
        if (s.stopped) throw Stopped()
        val m = s.inbox.poll(ms, TimeUnit.MILLISECONDS)
        if (m == null) { if (!session.alive || hub.session(s.device) !== session) throw Gone(); return null }
        if (m.type == "no") throw LinkException(m.optString("why").take(300).ifEmpty { "The other device said no" })
        return m
    }

    private fun deliver(s: Sending, session: Session, pack: Pack, row: Row) {
        s.inbox.clear()
        val name = { book.devices.value.firstOrNull { it.id == s.device }?.name ?: "The other device" }
        session.wire.write(message("offer", "id" to s.id, "n" to s.number, "move" to s.parcel.move, "link" to pack.linkOnly, "item" to pack.item, "files" to JSONArray(pack.parts.map { it.toJson() })))
        var heard = Wire.now()
        while (true) {
            val m = hear(s, session, 500)
            if (m == null) { if (Wire.now() - heard > patienceMs) throw LinkException("${name()} didn't answer"); continue }
            heard = Wire.now()
            when (m.type) {
                "wait" -> change(s.id) { it.copy(phase = Phase.ASKING, lost = false) }
                "go" -> {
                    val from = m.getLong("from").coerceIn(0, row.size) / Row.BLOCK * Row.BLOCK
                    change(s.id) { it.copy(phase = Phase.MOVING, lost = false, done = from) }
                    Files(pack.parts, pack.parts.map { it.file }, writing = false).use { f ->
                        for (b in (from / Row.BLOCK).toInt() until row.blocks) block(s, session, row, f, b)
                    }
                    session.wire.write(message("sent", "id" to s.id))
                }
                "ack" -> progress(s, m)
                "checking" -> change(s.id) { it.copy(phase = Phase.CHECKING, done = m.optLong("at"), speed = 0) }
                "again" -> {
                    change(s.id) { it.copy(phase = Phase.MOVING) }
                    val blocks = m.getJSONArray("blocks")
                    Files(pack.parts, pack.parts.map { it.file }, writing = false).use { f -> repeat(blocks.length()) { i -> blocks.getInt(i).let { if (it in 0 until row.blocks) block(s, session, row, f, it) } } }
                    session.wire.write(message("sent", "id" to s.id))
                }
                "done" -> return
            }
        }
    }

    private fun progress(s: Sending, m: JSONObject) { val at = m.optLong("at"); change(s.id) { it.copy(done = if (it.phase == Phase.MOVING) maxOf(it.done, at) else it.done) } }

    /** Sends 16 MB and their checksum. */
    private fun block(s: Sending, session: Session, row: Row, files: Files, number: Int) {
        val sum = MessageDigest.getInstance("SHA-256")
        val frame = ByteArray(Wire.DATA_HEAD + Wire.DATA)
        var at = number * Row.BLOCK
        val end = min(at + Row.BLOCK, row.size)
        while (at < end) {
            val n = min(Wire.DATA.toLong(), end - at).toInt()
            var filled = Wire.DATA_HEAD
            row.each(at, n) { part, place, k -> files.read(part, place, frame, filled, k); filled += k }
            sum.update(frame, Wire.DATA_HEAD, n)
            session.wire.write(s.number, at, frame, n)
            at += n
            while (true) { val m = s.inbox.peek() ?: break; if (m.type != "ack" && m.type != "no") break; hear(s, session, 0)?.let { progress(s, it) } }
            if (s.stopped) throw Stopped()
        }
        session.wire.write(message("sum", "id" to s.id, "b" to number, "v" to sum.digest().hex()))
    }

    // ------------------------------------------------------------------ receiving

    private inner class Receiving(val id: String, val device: String, val number: Int, val offer: Offer) {
        val row = Row(offer.parts)
        val sums = arrayOfNulls<String>(row.blocks)
        val good = BooleanArray(row.blocks)
        @Volatile var session: Session? = null
        @Volatile var target: Incoming? = null
        var files: Files? = null
        @Volatile var stopped = false
        @Volatile var working = false
        @Volatile var lostAt = 0L
        var at = 0L
        var told = 0L
        var toldAt = 0L
        var rounds = 0

        /** From where to go on: behind the last block that came with its checksum. */
        fun from(): Long = sums.indexOfFirst { it == null }.let { if (it < 0) row.size else it * Row.BLOCK }
        fun say(m: JSONObject) { runCatching { session?.wire?.write(m) } }
    }

    private fun Receiving.fail(why: String) {
        if (receiving.remove(id, this)) {
            stopped = true
            say(message("no", "id" to id, "why" to why))
            change(id) { it.copy(phase = Phase.FAILED, error = why, speed = 0) }
        }
        hub.work { clean() }
    }

    private fun Receiving.clean() = synchronized(this) { runCatching { files?.close() }; files = null; if (!working) target?.let { t -> target = null; runCatching { t.drop() } } }

    internal fun onMessage(session: Session, m: JSONObject) {
        val id = m.optString("id")
        when (m.type) {
            "offer" -> offered(session, id, m)
            "cancel" -> receiving[id]?.takeIf { it.device == session.device }?.let { r ->
                receiving.remove(id); r.stopped = true
                _all.update { l -> l.filterNot { it.id == id } }
                hub.work { r.clean() }
            }
            "sum" -> receiving[id]?.takeIf { it.session === session }?.let { r -> m.getInt("b").let { b -> if (b in r.sums.indices) { r.sums[b] = m.getString("v"); r.good[b] = false } } }
            "sent" -> receiving[id]?.takeIf { it.session === session && !it.working }?.let { r -> r.working = true; hub.work { check(r) } }
            else -> sending[id]?.takeIf { it.device == session.device }?.let { it.inbox += m }
        }
    }

    private fun offered(session: Session, id: String, m: JSONObject) {
        if (book.hasArrived(id)) { session.wire.write(message("done", "id" to id)); return }
        receiving[id]?.takeIf { it.device == session.device }?.let { r ->
            r.session = session; r.lostAt = 0
            if (r.target == null) { r.say(message("wait", "id" to id)); return } // still asking
            change(id) { it.copy(lost = false, phase = if (it.phase == Phase.WAITING) Phase.MOVING else it.phase) }
            if (r.working) return // checking; the answer follows
            val from = r.from(); r.at = from; r.told = from
            r.say(message("go", "id" to id, "from" to from))
            return
        }
        val device = book.devices.value.firstOrNull { it.id == session.device } ?: return
        val offer = Offer(id, m.getJSONObject("item"), m.getJSONArray("files").let { a -> List(a.length()) { Part.fromJson(a.getJSONObject(it)) } }, m.optBoolean("link"), m.optBoolean("move"))
        val r = Receiving(id, session.device, m.getInt("n"), offer)
        r.session = session
        receiving[id] = r
        show(Transfer(id, device.id, cleanTitle(offer.item.optString("fileName")), sending = false, move = offer.move, linkOnly = offer.linkOnly, phase = Phase.ASKING, total = r.row.size))
        hub.work {
            try {
                r.say(message("wait", "id" to id))
                val t = host.receive(device, offer)
                if (r.stopped) { t.drop(); return@work }
                try {
                    if (t.files.size != offer.parts.size) throw IOException("Files don't fit")
                    offer.parts.forEachIndexed { i, p -> make(t.files[i], p.size) }
                } catch (e: Exception) { t.drop(); throw e }
                r.files = Files(offer.parts, t.files, writing = true)
                r.target = t
                if (r.stopped) { r.clean(); return@work }
                change(id) { it.copy(phase = Phase.MOVING, title = t.title) }
                r.say(message("go", "id" to id, "from" to 0L))
            } catch (e: Exception) {
                if (e !is LinkException) host.log("Receiving", e)
                r.fail(if (e is LinkException) e.message!! else "It can't be saved there: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** A new file of this size, without writing all of it: most of an unfinished one may be missing. */
    private fun make(f: File, size: Long) {
        f.parentFile?.mkdirs()
        FileChannel.open(f.toPath(), setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SPARSE)).use { c ->
            if (size > 0) c.write(ByteBuffer.wrap(ByteArray(1)), size - 1)
        }
    }

    internal fun onData(session: Session, number: Int, place: Long, bytes: ByteArray, length: Int) {
        val r = receiving.values.firstOrNull { it.number == number && it.session === session } ?: return // cancelled, but still on its way
        if (place < 0 || place + length > r.row.size || r.working) { r.fail("The other device sent something that doesn't fit"); return }
        try {
            synchronized(r) {
                val f = r.files ?: return
                var used = 0
                r.row.each(place, length) { part, at, n -> f.write(part, at, bytes, used, n); used += n }
            }
        } catch (e: IOException) { r.fail("It can't be saved there: ${e.message}"); return }
        r.at = place + length
        val now = Wire.now()
        if (r.at - r.told >= 2 shl 20 || now - r.toldAt > 300) {
            r.told = r.at; r.toldAt = now
            r.say(message("ack", "id" to r.id, "at" to r.at))
            change(r.id) { it.copy(done = r.at, phase = Phase.MOVING) }
        }
    }

    /** Everything has come: reads it back from the storage, and compares. */
    private fun check(r: Receiving) {
        var more = false
        try {
            if (r.stopped) return
            change(r.id) { it.copy(phase = Phase.CHECKING, done = 0, speed = 0) }
            r.say(message("checking", "id" to r.id, "at" to 0L))
            synchronized(r) { r.files?.close() } // all of it on the storage
            val target = r.target ?: return
            target.files.forEachIndexed { i, f -> if (r.offer.parts[i].size > 0) onWritten?.invoke(f) }
            val wrong = ArrayList<Int>()
            Files(r.offer.parts, target.files, writing = false).use { f ->
                val buffer = ByteArray(Wire.DATA)
                var toldAt = Wire.now()
                for (b in r.sums.indices) {
                    if (r.good[b]) continue
                    val sum = MessageDigest.getInstance("SHA-256")
                    var at = b * Row.BLOCK; val end = min(at + Row.BLOCK, r.row.size)
                    while (at < end) {
                        if (r.stopped) return
                        val n = min(Wire.DATA.toLong(), end - at).toInt()
                        var filled = 0
                        r.row.each(at, n) { part, place, k -> f.read(part, place, buffer, filled, k); filled += k }
                        sum.update(buffer, 0, n); at += n
                    }
                    if (sum.digest().hex() == r.sums[b]) r.good[b] = true else { wrong += b; r.sums[b] = null }
                    if (Wire.now() - toldAt > 400) { toldAt = Wire.now(); r.say(message("checking", "id" to r.id, "at" to at)); change(r.id) { it.copy(done = at) } }
                }
            }
            if (wrong.isNotEmpty()) {
                if (++r.rounds > 3) throw LinkException("What arrived is damaged. The storage may have a problem.")
                change(r.id) { it.copy(phase = Phase.MOVING) }
                more = true
                r.working = false // before the answer can come
                r.say(message("again", "id" to r.id, "blocks" to JSONArray(wrong)))
                return
            }
            synchronized(r) { if (r.stopped) return; r.target = null }
            try { target.finish() } catch (e: Exception) {
                runCatching { target.drop() }
                throw e
            }
            book.arrived(r.id)
            receiving.remove(r.id)
            r.say(message("done", "id" to r.id))
            change(r.id) { it.copy(phase = Phase.DONE, done = it.total) }
        } catch (e: Exception) {
            if (e !is LinkException) host.log("Checking", e)
            r.fail(e.message ?: "It can't be saved there")
        } finally { if (!more) { r.working = false; if (r.stopped) r.clean() } }
    }

    // ------------------------------------------------------------------ both

    internal fun onClosed(session: Session) {
        for (r in receiving.values) if (r.session === session) { r.session = null; r.lostAt = Wire.now(); change(r.id) { if (it.phase == Phase.MOVING) it.copy(phase = Phase.WAITING, lost = true, speed = 0) else it } }
    }

    private val before = HashMap<String, Long>()

    /** Once a second: how fast it goes, and whether somebody has stayed away for too long. */
    internal fun tick() {
        for (r in receiving.values) if (r.lostAt > 0 && !r.working && Wire.now() - r.lostAt > patienceMs) r.fail("The other device didn't come back")
        _all.value.forEach { t ->
            val b = before.put(t.id, t.done)
            if (t.phase != Phase.MOVING) return@forEach
            val now = if (b == null || b > t.done) 0 else t.done - b
            change(t.id) { it.copy(speed = if (it.speed == 0L) now else (it.speed * 6 + now * 4) / 10) }
        }
        before.keys.retainAll(_all.value.map { it.id }.toSet())
    }

    /** Stops a transfer, whichever side it's seen from. What was being sent stays as it was. */
    fun cancel(id: String) {
        sending[id]?.let { s ->
            s.stopped = true
            if (synchronized(queues) { queues[s.device]?.remove(s) == true }) { // not its turn yet
                sending.remove(id)
                _all.update { l -> l.filterNot { it.id == id } }
            }
        }
        receiving[id]?.let { r ->
            receiving.remove(id); r.stopped = true
            _all.update { l -> l.filterNot { it.id == id } }
            hub.work { r.say(message("no", "id" to id, "why" to "Cancelled on the other device")); r.clean() }
        }
    }

    internal fun cancelAll(device: String) = _all.value.filter { it.device == device && !it.phase.over }.forEach { cancel(it.id) }
    fun cancelAll() = _all.value.filter { !it.phase.over }.forEach { cancel(it.id) }

    private fun cleanTitle(name: String) = name.substringAfterLast('/').filter { !it.isISOControl() }.take(200)
}
