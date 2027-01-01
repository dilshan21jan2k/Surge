package com.surge.dm.engine.link

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** Something went wrong in a way the user should read. */
open class LinkException(message: String) : IOException(message)

/** The connection is gone. There may be another one in a moment. */
internal class Gone : IOException("The connection was lost")

/**
 * A connection between two devices. What goes over it: a kind (1 byte), a length (4 bytes) and the contents. Kind 1 is a
 * message (JSON with "t" saying what it is), kind 2 is data of a transfer: its number (4), the place (8), the bytes.
 */
internal class Wire(private val plain: Socket, private val socket: SSLSocket) : Closeable {
    val peer: String = Identity.peer(socket)
    val address: String = plain.inetAddress.hostAddress.orEmpty()

    private val input = DataInputStream(BufferedInputStream(socket.inputStream, 128 * 1024))
    private val output = socket.outputStream
    private val writing = Any()

    /** The longest message that's accepted. Somebody who isn't linked has nothing long to say. */
    @Volatile var longest = 8 * 1024
    @Volatile var heardAt = now()
        private set
    @Volatile var spokeAt = now()
        private set
    @Volatile var closed = false
        private set

    /** What arrived: a message, or data in [buffer]. */
    class Frame(val message: JSONObject?, val number: Int = 0, val place: Long = 0, val length: Int = 0)

    val buffer = ByteArray(DATA)

    /** Waits for the next frame. Only one thread reads. */
    fun read(): Frame {
        val kind = input.read()
        if (kind < 0) throw IOException("Closed")
        val length = input.readInt()
        val frame = when (kind) {
            MESSAGE -> {
                if (length !in 2..longest) throw IOException("Too long")
                Frame(try { JSONObject(String(ByteArray(length).also(input::readFully))) } catch (e: org.json.JSONException) { throw IOException("Not a message", e) })
            }
            DATA_FRAME -> {
                val n = length - 12
                if (longest < DATA || n !in 1..DATA) throw IOException("Not expected")
                val number = input.readInt(); val place = input.readLong()
                input.readFully(buffer, 0, n)
                Frame(null, number, place, n)
            }
            else -> throw IOException("Not understood")
        }
        heardAt = now()
        return frame
    }

    fun write(message: JSONObject) {
        val text = message.toString().toByteArray()
        send(ByteBuffer.allocate(HEAD + text.size).put(MESSAGE.toByte()).putInt(text.size).put(text).array(), HEAD + text.size)
    }

    /** [frame] has [DATA_HEAD] bytes free at its beginning, then [length] bytes of data. */
    fun write(number: Int, place: Long, frame: ByteArray, length: Int) {
        ByteBuffer.wrap(frame).put(DATA_FRAME.toByte()).putInt(length + 12).putInt(number).putLong(place)
        send(frame, DATA_HEAD + length)
    }

    private fun send(bytes: ByteArray, length: Int) {
        if (closed) throw Gone()
        try { synchronized(writing) { output.write(bytes, 0, length); output.flush() } } catch (_: IOException) { close(); throw Gone() }
        spokeAt = now()
    }

    private val pinging = AtomicBoolean()
    /** A sign of life, unless one is already waiting for its turn. */
    fun ping() { if (pinging.compareAndSet(false, true)) try { write(message("ping")) } finally { pinging.set(false) } }

    /** How long to wait for a sign of life. */
    fun patience(ms: Int) { socket.soTimeout = ms }

    /** The plain connection goes first: TLS wants to say goodbye, and would wait for a writer that is stuck. */
    override fun close() {
        if (closed) return
        closed = true
        runCatching { plain.close() }
        runCatching { socket.close() }
    }

    /** Closes once what was written has gone out. */
    fun closeGently() {
        if (closed) return
        closed = true
        thread(isDaemon = true) { runCatching { socket.close() } }.join(1_000)
        runCatching { plain.close() }
    }

    companion object {
        const val DATA = 256 * 1024
        private const val HEAD = 5
        const val DATA_HEAD = HEAD + 12
        private const val MESSAGE = 1
        private const val DATA_FRAME = 2
        fun now(): Long = System.nanoTime() / 1_000_000
    }
}

internal fun message(type: String, vararg more: Pair<String, Any?>) = JSONObject().apply { put("t", type); more.forEach { (k, v) -> put(k, v) } }
internal val JSONObject.type: String get() = optString("t")
