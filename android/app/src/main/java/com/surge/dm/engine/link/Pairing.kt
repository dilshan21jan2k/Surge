package com.surge.dm.engine.link

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private val random = SecureRandom()
internal fun randomBytes(n: Int) = ByteArray(n).also(random::nextBytes)

/**
 * What a device shows to be linked with: a QR code with everything in it ([text]), or six digits to type. It works once
 * and for a few minutes. Whoever scans it knows which certificate to expect, so nobody can step in between; [token] tells
 * this side that the other one has really seen the screen.
 */
class Invitation internal constructor(val id: String, val name: String, val addresses: List<String>, val port: Int, val token: String, val code: String, val until: Long) {
    val text: String get() = "$START?v=1&k=$id&t=$token&p=$port&a=${addresses.joinToString(",")}&n=${URLEncoder.encode(name, "UTF-8")}"

    companion object {
        private const val START = "surge://connect"
        const val MINUTES = 5

        internal fun newToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(16))
        internal fun newCode(): String = "%06d".format(random.nextInt(1_000_000))

        /** Null if it's some other code. */
        fun read(text: String): Invitation? = runCatching {
            if (!text.startsWith("$START?")) return null
            val fields = text.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val id = fields.getValue("k").lowercase()
            require(id.length == 64 && id.all { it in '0'..'9' || it in 'a'..'f' })
            val addresses = fields.getValue("a").split(',').filter { Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(it) }
            require(addresses.isNotEmpty() && fields.getValue("t").isNotBlank())
            Invitation(id, cleanName(URLDecoder.decode(fields["n"].orEmpty(), "UTF-8")), addresses.take(8), fields.getValue("p").toInt().also { require(it in 1..65535) }, fields.getValue("t"), "", Long.MAX_VALUE)
        }.getOrNull()
    }
}

/** A name that came from another device. */
internal fun cleanName(name: String): String = name.filter { !it.isISOControl() && it.category != CharCategory.FORMAT }.trim().take(40).trim().ifEmpty { "Surge" }

/**
 * Six typed digits prove to both sides that there is nobody in between, without telling them to one who is: the way
 * Bluetooth does it when a number is typed ("passkey entry"). It goes through the digits bit by bit. For each bit both
 * first commit themselves to it, and only then open up. Somebody in between has to guess each bit, and a wrong guess ends
 * it; the digits are only used once, so the bits learned until then are worth nothing. Both sides have to see to that:
 * the one that shows them makes new ones, and the one where they were typed doesn't try them again.
 */
internal class CodeCheck(private val wire: Wire, private val me: String, code: String) {
    private val number = code.toInt()
    /** The side where the digits were typed has opened up at least one bit. */
    var told = false
        private set

    /** Commits to one bit, and to the certificates that this side sees. */
    private fun seal(nonce: ByteArray, from: String, to: String, round: Int, bit: Int): String =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(nonce, "HmacSHA256")) }.doFinal("surge-code|$from|$to|$round|$bit".toByteArray()).hex()

    private fun tell(type: String, value: String) = wire.write(message(type, "v" to value))
    private fun hear(type: String): String {
        val m = wire.read().message ?: throw LinkException(WRONG)
        if (m.type != type) throw LinkException(WRONG)
        return m.getString("v")
    }
    private fun opens(nonce: String, sealed: String, round: Int): Boolean {
        val bytes = nonce.takeIf { it.length == 64 }?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray() ?: return false
        return MessageDigest.isEqual(seal(bytes, wire.peer, me, round, number shr round and 1).toByteArray(), sealed.toByteArray())
    }

    /** [asking]: this is the side where the digits were typed. */
    fun run(asking: Boolean): Boolean {
        for (round in 0 until BITS) {
            val nonce = randomBytes(32)
            val mine = seal(nonce, me, wire.peer, round, number shr round and 1)
            if (asking) {
                tell("seal", mine); val theirs = hear("seal")
                told = true; tell("open", nonce.hex()); if (!opens(hear("open"), theirs, round)) return false
            } else {
                val theirs = hear("seal"); tell("seal", mine)
                if (!opens(hear("open"), theirs, round)) return false
                tell("open", nonce.hex())
            }
        }
        return true
    }

    companion object {
        private const val BITS = 20
        const val WRONG = "That wasn't the code"
    }
}
