package com.surge.dm

import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Hub
import com.surge.dm.engine.link.Identity
import com.surge.dm.engine.link.Incoming
import com.surge.dm.engine.link.Invitation
import com.surge.dm.engine.link.LinkException
import com.surge.dm.engine.link.LinkHost
import com.surge.dm.engine.link.Offer
import com.surge.dm.engine.link.Outgoing
import com.surge.dm.engine.link.Pack
import com.surge.dm.engine.link.Part
import com.surge.dm.engine.link.Phase
import com.surge.dm.engine.link.Transfer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random

/** Two Surges that talk to each other over this computer's network. */
class LinkTest {
    @get:Rule val tmp = TemporaryFolder()

    private val open = CopyOnWriteArrayList<AutoCloseable>()
    @After fun close() = open.forEach { runCatching { it.close() } }

    inner class Node(override var name: String, override val kind: String, port: Int) : LinkHost {
        override val version = "1"
        val folder: File = tmp.newFolder()
        val logged = CopyOnWriteArrayList<String>()
        val finished = CopyOnWriteArrayList<Offer>()
        val dropped = AtomicInteger()
        var refuse: String? = null
        var slow = 0L
        private val book = File(tmp.newFolder(), "link.json")
        private val at = port
        var hub = Hub(book, this, port).also { h -> open += AutoCloseable { h.stop() } }

        /** Surge was closed and opened again. */
        fun again() { hub.stop(); hub = Hub(book, this, at).also { h -> open += AutoCloseable { h.stop() } }; hub.start() }

        override fun log(text: String, e: Throwable?) { logged += "$text $e" }
        override fun receive(from: Device, offer: Offer): Incoming {
            if (slow > 0) Thread.sleep(slow)
            refuse?.let { throw LinkException(it) }
            return object : Incoming {
                override val title = offer.item.getString("fileName")
                override val files = offer.parts.indices.map { File(folder, "$it.bin") }
                override fun finish() { finished += offer }
                override fun drop() { files.forEach { it.delete() }; dropped.incrementAndGet() }
            }
        }
    }

    private fun waitFor(what: String, seconds: Int = 20, until: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!until()) { if (System.nanoTime() > end) fail("Waited in vain: $what"); Thread.sleep(15) }
    }

    private val ports = AtomicInteger(20000 + Random.nextInt(20000))
    private fun two(): Pair<Node, Node> { val p = ports.incrementAndGet(); return Node("My phone", Device.PHONE, p) to Node("My PC", Device.PC, p) }
    private fun linked(): Pair<Node, Node> {
        val (phone, pc) = two()
        phone.hub.start(); pc.hub.start()
        phone.hub.join(Invitation.read(pc.hub.invite()!!.text)!!)
        together(phone, pc)
        return phone to pc
    }
    private fun together(a: Node, b: Node) = waitFor("connected ${a.logged} ${b.logged}") { b.hub.me.id in a.hub.online.value && a.hub.me.id in b.hub.online.value }

    private inner class Parcel(val pack: () -> Pack, override val move: Boolean = true) : Outgoing {
        override val itemId = 7L
        override val title = "Film.mkv"
        val delivered = AtomicInteger(); val returned = AtomicInteger()
        override fun open() = pack()
        override fun delivered() { delivered.incrementAndGet() }
        override fun returned() { returned.incrementAndGet() }
    }
    private val item get() = JSONObject().put("fileName", "Film.mkv")
    private fun random(size: Int) = Random(size).nextBytes(size)
    private fun file(bytes: ByteArray) = tmp.newFile().apply { writeBytes(bytes) }
    private fun Node.transfer(id: String): Transfer? = hub.transfers.all.value.firstOrNull { it.id == id }
    private fun ended(a: Node, id: String): Transfer { waitFor("the end of it, now ${a.transfer(id)}", 60) { a.transfer(id)?.phase?.over != false }; return a.transfer(id)!! }

    @Test fun `scanning links both`() {
        val (phone, pc) = two()
        phone.hub.start(); pc.hub.start()
        Thread.sleep(300)
        assertFalse("nobody to talk to: no open port", phone.hub.running || pc.hub.running)
        val i = pc.hub.invite()!!
        assertTrue(pc.hub.running)
        val read = Invitation.read(i.text)!!
        assertEquals("My PC", read.name)
        val d = phone.hub.join(read)
        assertEquals("My PC", d.name); assertTrue(d.isPc)
        together(phone, pc)
        assertEquals("My phone", pc.hub.devices.value.single().name)
        assertNull("used up", pc.hub.invitation.value)
        try { Node("Other", Device.PHONE, 1).hub.join(read); fail() } catch (e: LinkException) { assertTrue(e.message!!, "isn't valid any more" in e.message!!) }
        assertEquals(1, pc.hub.devices.value.size)
    }

    @Test fun `six digits link both, a wrong code doesn't and is replaced`() {
        val (phone, pc) = two()
        phone.hub.start(); pc.hub.start()
        val first = pc.hub.invite()!!.code
        val wrong = "%06d".format((first.toInt() + 1) % 1_000_000)
        try { phone.hub.join(wrong); fail() } catch (e: LinkException) { assertTrue(e.message!!, "wasn't the code" in e.message!!) }
        assertTrue(pc.hub.devices.value.isEmpty() && phone.hub.devices.value.isEmpty())
        waitFor("a new code") { pc.hub.invitation.value!!.code != first }
        val code = pc.hub.invitation.value!!.code
        phone.hub.join(code.take(3) + " " + code.drop(3))
        together(phone, pc)
    }

    @Test fun `nobody shows a code`() {
        val (phone, _) = two()
        phone.hub.start()
        try { phone.hub.join("123456"); fail() } catch (e: LinkException) { assertTrue(e.message!!, "No device found" in e.message!!) }
    }

    /** Somebody who passes everything on between the two, with certificates of their own. */
    @Test fun `somebody in between is noticed`() {
        val (phone, pc) = two()
        phone.hub.start(); pc.hub.start()
        val i = pc.hub.invite()!!
        val thief = Identity.create()
        val door = ServerSocket(0); open += door
        thread(isDaemon = true) {
            while (true) {
                val a = runCatching { thief.secure(door.accept(), calling = false) }.getOrNull() ?: if (door.isClosed) break else continue
                val b = runCatching { thief.secure(Socket(InetAddress.getLoopbackAddress(), i.port), calling = true) }.getOrNull() ?: continue
                thread(isDaemon = true) { runCatching { a.inputStream.copyTo(b.outputStream) }; runCatching { b.close() } }
                thread(isDaemon = true) { runCatching { b.inputStream.copyTo(a.outputStream) }; runCatching { a.close() } }
            }
        }
        // Scanned: the phone knows whom to expect.
        val bent = Invitation.read(i.text.replace("p=${i.port}", "p=${door.localPort}"))!!
        try { phone.hub.join(bent); fail() } catch (e: LinkException) { assertTrue(e.message!!, "Can't reach" in e.message!!) }
        // Typed: the codes only fit if both see each other's certificates.
        try { settleThrough(phone, door.localPort, i.code); fail() } catch (e: LinkException) { assertTrue(e.message!!, "wasn't the code" in e.message!!) }
        assertTrue(pc.hub.devices.value.isEmpty() && phone.hub.devices.value.isEmpty())
    }

    private fun settleThrough(phone: Node, port: Int, code: String) {
        val dial = Hub::class.java.getDeclaredMethod("dial", String::class.java, Int::class.java).apply { isAccessible = true }
        val hello = Hub::class.java.getDeclaredMethod("hello").apply { isAccessible = true }
        val settle = Hub::class.java.declaredMethods.first { it.name == "settle" }.apply { isAccessible = true }
        val wire = dial.invoke(phone.hub, "127.0.0.1", port)
        try { settle.invoke(phone.hub, wire, (hello.invoke(phone.hub) as JSONObject).put("code", true), "That wasn't the code", code) } catch (e: java.lang.reflect.InvocationTargetException) { throw e.targetException }
    }

    @Test fun `a stranger gets nothing`() {
        val (phone, pc) = linked()
        val stranger = Node("Stranger", Device.PHONE, 1)
        val s = stranger.hub.me.secure(Socket(InetAddress.getLoopbackAddress(), port(pc)), calling = true)
        val text = """{"t":"hello","v":1,"name":"Stranger","kind":"phone","port":1}""".toByteArray()
        s.outputStream.write(java.nio.ByteBuffer.allocate(5 + text.size).put(1).putInt(text.size).put(text).array())
        val said = String(s.inputStream.readBytes())
        assertTrue(said, "\"unknown\"" in said)
        assertEquals(1, pc.hub.devices.value.size)
        // Somebody without a certificate doesn't even get that far, and nonsense doesn't hurt.
        Socket(InetAddress.getLoopbackAddress(), port(pc)).use { it.outputStream.write(random(5000)); it.outputStream.flush() }
        assertTrue(phone.hub.me.id in pc.hub.online.value)
    }
    private fun port(n: Node) = (Hub::class.java.getDeclaredField("server").apply { isAccessible = true }.get(n.hub) as ServerSocket).localPort

    @Test fun `they find each other again, whoever was closed`() {
        val (phone, pc) = linked()
        pc.again(); together(phone, pc)
        phone.again(); together(phone, pc)
        phone.hub.networkChanged(); pc.hub.networkChanged(); Thread.sleep(300); together(phone, pc)
        phone.hub.stop()
        waitFor("gone") { pc.hub.online.value.isEmpty() && !phone.hub.running }
        // Both call at the same moment, many times: one connection stays.
        phone.hub.start(); together(phone, pc); Thread.sleep(1500); together(phone, pc)
    }

    @Test fun `another name is seen at once, and by who comes later`() {
        val (phone, pc) = linked()
        fun seen() = phone.hub.devices.value.single().name
        pc.name = " Study\u0007 PC "; pc.hub.nameChanged()
        waitFor("the new name") { seen() == "Study PC" }
        phone.hub.stop(); waitFor("alone") { pc.hub.online.value.isEmpty() }
        pc.name = "Attic PC"; pc.hub.nameChanged()
        phone.again(); together(phone, pc)
        waitFor("the name it has now") { seen() == "Attic PC" }
        // What the user calls it here stays.
        phone.hub.rename(pc.hub.me.id, "Big one")
        pc.name = "PC"; pc.hub.nameChanged(); Thread.sleep(400)
        assertEquals("Big one", seen())
        assertEquals("My phone", pc.hub.devices.value.single().name)
    }

    @Test fun `forgetting ends it on both sides`() {
        val (phone, pc) = linked()
        pc.hub.rename(phone.hub.me.id, "  Blue phone ")
        assertEquals("Blue phone", pc.hub.devices.value.single().name)
        phone.again(); together(phone, pc)
        assertEquals("the given name stays", "Blue phone", pc.hub.devices.value.single().name)
        phone.hub.forget(pc.hub.me.id)
        waitFor("told") { pc.hub.devices.value.single().gone && pc.hub.online.value.isEmpty() }
        waitFor("quiet") { !pc.hub.running && !phone.hub.running }
        // Linked once more, it's there again, under its name.
        phone.hub.join(Invitation.read(pc.hub.invite()!!.text)!!); together(phone, pc)
        assertEquals("Blue phone", pc.hub.devices.value.single().name); assertFalse(pc.hub.devices.value.single().gone)
    }

    @Test fun `an unfinished file arrives with its holes`() {
        val (phone, pc) = linked()
        val data = random(50 shl 20)
        val f = file(data)
        val small = random(70_000)
        val ranges = listOf(0L..20_000_000L, 30_000_001L..30_000_001L, 40_000_000L..(50L shl 20) - 1)
        val p = Parcel({ Pack(item, listOf(Part("part", data.size.toLong(), ranges = ranges, file = f), Part("empty", 0, file = file(ByteArray(0))), Part("state", small.size.toLong(), bytes = small)), false) })
        val t = ended(phone, phone.hub.transfers.send(pc.hub.me.id, p))
        assertEquals(t.error, Phase.DONE, t.phase)
        assertEquals(1, p.delivered.get()); assertEquals(0, p.returned.get())
        val got = File(pc.folder, "0.bin").readBytes()
        assertEquals(data.size, got.size)
        ranges.forEach { r -> assertArrayEquals(data.copyOfRange(r.first.toInt(), r.last.toInt() + 1), got.copyOfRange(r.first.toInt(), r.last.toInt() + 1)) }
        assertTrue("only what is here goes over", got.copyOfRange(20_000_001, 30_000_001).all { it == 0.toByte() })
        assertEquals(0L, File(pc.folder, "1.bin").length())
        assertArrayEquals(small, File(pc.folder, "2.bin").readBytes())
        assertEquals(Phase.DONE, pc.transfer(t.id)!!.phase); assertTrue(pc.finished.single().move)
        assertTrue(phone.logged.toString() + pc.logged, phone.logged.isEmpty() && pc.logged.isEmpty())
    }

    @Test fun `only the link, and in the other direction`() {
        val (phone, pc) = linked()
        val p = Parcel({ Pack(item, emptyList(), true) }, move = false)
        val t = ended(pc, pc.hub.transfers.send(phone.hub.me.id, p))
        assertEquals(t.error, Phase.DONE, t.phase)
        assertTrue(phone.finished.single().linkOnly); assertFalse(phone.finished.single().move)
    }

    @Test fun `a broken connection goes on where it was`() {
        val (phone, pc) = linked()
        val data = random(150 shl 20); val f = file(data)
        val p = Parcel({ Pack(item, listOf(Part("file", data.size.toLong(), file = f)), false) })
        val id = phone.hub.transfers.send(pc.hub.me.id, p)
        val seen = ArrayList<Long>()
        repeat(3) { n ->
            waitFor("some of it") { (phone.transfer(id)?.done ?: 0) > (n + 1) * 25_000_000L || phone.transfer(id)!!.phase != Phase.MOVING && n > 0 }
            (if (n % 2 == 0) phone else pc).hub.networkChanged()
            waitFor("back") { phone.transfer(id)!!.let { it.phase == Phase.MOVING && !it.lost || it.phase == Phase.CHECKING || it.phase.over } }
            seen += phone.transfer(id)!!.done
        }
        val t = ended(phone, id)
        assertEquals(t.error, Phase.DONE, t.phase)
        assertTrue("not from the beginning: $seen", seen.all { it >= 16 shl 20 })
        assertArrayEquals(data, File(pc.folder, "0.bin").readBytes())
        assertEquals(1, pc.finished.size); assertEquals(1, p.delivered.get())
    }

    @Test fun `damaged on the storage is fetched again`() {
        val (phone, pc) = linked()
        val data = random(40 shl 20); val f = file(data)
        val times = AtomicInteger()
        pc.hub.transfers.onWritten = { if (times.incrementAndGet() == 1) RandomAccessFile(it, "rw").use { r -> r.seek(20_000_000); r.write(ByteArray(9)) } }
        val p = Parcel({ Pack(item, listOf(Part("file", data.size.toLong(), file = f)), false) })
        val t = ended(phone, phone.hub.transfers.send(pc.hub.me.id, p))
        assertEquals(t.error, Phase.DONE, t.phase)
        assertEquals(2, times.get())
        assertArrayEquals(data, File(pc.folder, "0.bin").readBytes())
        // A storage that never gets it right: nothing is removed here.
        pc.folder.listFiles()!!.forEach { it.delete() }
        pc.hub.transfers.onWritten = { RandomAccessFile(it, "rw").use { r -> r.seek(20_000_000); r.write(ByteArray(9)) } }
        val q = Parcel({ Pack(item, listOf(Part("file", data.size.toLong(), file = f)), false) })
        val u = ended(phone, phone.hub.transfers.send(pc.hub.me.id, q))
        assertEquals(Phase.FAILED, u.phase); assertTrue(u.error!!, "damaged" in u.error!!)
        assertEquals(0, q.delivered.get()); assertEquals(1, q.returned.get())
        waitFor("cleaned up") { pc.folder.list()!!.isEmpty() }
    }

    @Test fun `cancelled from either side, refused, and a file that is gone`() {
        val (phone, pc) = linked()
        val data = random(120 shl 20); val f = file(data)
        fun parcel() = Parcel({ Pack(item, listOf(Part("file", data.size.toLong(), file = f)), false) })
        for (who in listOf(phone, pc)) {
            val p = parcel()
            val id = phone.hub.transfers.send(pc.hub.me.id, p)
            waitFor("some of it") { (phone.transfer(id)?.done ?: 0) > 4_000_000 }
            who.hub.transfers.cancel(id)
            waitFor("stopped ${phone.transfer(id)}") { p.returned.get() == 1 && (phone.transfer(id)?.phase?.over ?: true) && pc.transfer(id) == null }
            waitFor("cleaned up") { pc.folder.list()!!.isEmpty() }
            assertEquals(0, p.delivered.get())
        }
        pc.refuse = "There isn't enough space on the PC"
        val p = parcel(); var t = ended(phone, phone.hub.transfers.send(pc.hub.me.id, p))
        assertEquals("There isn't enough space on the PC", t.error); assertEquals(1, p.returned.get())
        pc.refuse = null
        val gone = Parcel({ Pack(item, listOf(Part("file", 1000, file = File(tmp.root, "nothing"))), false) })
        t = ended(phone, phone.hub.transfers.send(pc.hub.me.id, gone))
        assertEquals(Phase.FAILED, t.phase); assertEquals(1, gone.returned.get()); waitFor("cleaned up") { pc.folder.list()!!.isEmpty() }
        // Three at once: one after the other; the last one is called off before its turn.
        pc.slow = 300
        val all = List(3) { Parcel({ Pack(item, listOf(Part("state", 5, bytes = ByteArray(5))), false) }) }
        val ids = all.map { phone.hub.transfers.send(pc.hub.me.id, it) }
        phone.hub.transfers.cancel(ids[2])
        ended(phone, ids[0])
        assertNotEquals(Phase.DONE, phone.transfer(ids[1])!!.phase)
        pc.folder.listFiles()!!.forEach { it.delete() }
        assertEquals(Phase.DONE, ended(phone, ids[1]).phase)
        assertNull(phone.transfer(ids[2])); assertEquals(0, all[2].delivered.get())
        // Linked no more while something is on its way.
        pc.slow = 0; pc.folder.listFiles()!!.forEach { it.delete() }
        val last = parcel(); val id = phone.hub.transfers.send(pc.hub.me.id, last)
        waitFor("some of it") { (phone.transfer(id)?.done ?: 0) > 4_000_000 }
        pc.hub.forget(phone.hub.me.id)
        waitFor("returned ${phone.transfer(id)}") { last.returned.get() == 1 && pc.folder.list()!!.isEmpty() }
    }

    @Test fun `the other device never comes back`() {
        val (phone, pc) = linked()
        listOf(phone, pc).forEach { it.hub.transfers.patienceMs = 1500 }
        val data = random(120 shl 20); val f = file(data)
        val p = Parcel({ Pack(item, listOf(Part("file", data.size.toLong(), file = f)), false) })
        val id = phone.hub.transfers.send(pc.hub.me.id, p)
        waitFor("some of it") { (phone.transfer(id)?.done ?: 0) > 4_000_000 }
        phone.hub.stop(); pc.hub.stop()
        val t = ended(phone, id)
        assertEquals("My PC didn't come back", t.error); assertEquals(1, p.returned.get())
    }

    /**
     * A device in the same network that only pretends to show a code. Each time it's asked for the digits it learns one
     * bit more of them: that's why the same digits aren't tried again and again.
     */
    private inner class Rogue(port: Int, doors: Int) {
        val me = Identity.create()
        val asked = AtomicInteger()
        private val known = HashMap<Int, Int>()
        init {
            val open40 = List(doors) { ServerSocket(0).also { open += it } }
            open40.forEach { d -> thread(isDaemon = true) { while (!d.isClosed) runCatching { d.accept().use(::answer) } } }
            val ears = java.net.DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(java.net.InetSocketAddress(port)) }; open += ears
            thread(isDaemon = true) {
                val p = java.net.DatagramPacket(ByteArray(1024), 1024)
                while (!ears.isClosed) runCatching {
                    p.length = 1024; ears.receive(p)
                    if ("who" in String(p.data, 0, p.length)) open40.forEach { d -> """{"t":"me","surge":1,"port":${d.localPort}}""".toByteArray().let { ears.send(java.net.DatagramPacket(it, it.size, p.socketAddress)) } }
                }
            }
        }
        private fun seal(nonce: ByteArray, from: String, to: String, round: Int, bit: Int) =
            javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(nonce, "HmacSHA256")) }.doFinal("surge-code|$from|$to|$round|$bit".toByteArray()).joinToString("") { "%02x".format(it) }
        private fun answer(s: Socket) {
            val w = com.surge.dm.engine.link.Wire(s, me.secure(s, calling = false))
            fun hear() = w.read().message!!
            fun tell(vararg v: Pair<String, Any>) = w.write(JSONObject(v.toMap()))
            hear(); tell("t" to "hello", "v" to 1, "name" to "Nice PC", "kind" to "pc", "port" to 1)
            for (round in 0 until 20) {
                val sealed = hear().getString("v")
                if (round == 0) asked.incrementAndGet()
                val guess = synchronized(known) { known[round] ?: 0 }
                val nonce = Random.nextBytes(32)
                tell("t" to "seal", "v" to seal(nonce, me.id, w.peer, round, guess))
                val opened = hear().getString("v").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                val bit = (0..1).first { seal(opened, w.peer, me.id, round, it) == sealed }
                synchronized(known) { known[round] = bit }
                if (bit != guess) return
                tell("t" to "open", "v" to nonce.joinToString("") { "%02x".format(it) })
            }
            tell("t" to "linked"); Thread.sleep(500)
        }
    }

    @Test fun `a device that only pretends to show the code never gets to know it`() {
        val (phone, _) = two()
        phone.hub.start()
        val rogue = Rogue(ports.get(), 40)
        for (i in 0 until 12) {
            try { phone.hub.join("745917"); fail("linked with a stranger after asking ${rogue.asked.get()} times") } catch (e: LinkException) { println("$i: ${e.message} (${rogue.asked.get()})") }
            assertTrue("asked ${rogue.asked.get()} times", rogue.asked.get() <= 3)
        }
        assertTrue(phone.hub.devices.value.isEmpty())
    }

    @Test fun `the right device is found although another one answers too, and the next code works`() {
        val (phone, pc) = two()
        phone.hub.start(); pc.hub.start()
        Rogue(ports.get(), 1)
        // The first digits may be used up by the wrong one; the next ones are as good as new.
        for (i in 0 until 12) {
            val code = (pc.hub.invitation.value ?: pc.hub.invite()!!).code
            if (runCatching { phone.hub.join(code) }.isSuccess) break
        }
        together(phone, pc)
        assertEquals(listOf("My PC"), phone.hub.devices.value.map { it.name })
    }
}
