package com.surge.dm.engine.link

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

// Everything in this folder except Link.kt and Pack.kt is plain Java without Android, and the same in Surge for Windows.

internal fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run { parts.forEach(::update); digest() }
internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

/**
 * Who this Surge is for the devices it's linked with: a key of its own, and the certificate around it that TLS asks for.
 * Nobody vouches for the certificate. Its fingerprint, [id], is what the other device remembers when they are linked, and
 * from then on only the one who has the key can be that device.
 */
class Identity private constructor(private val key: PrivateKey, private val certificate: X509Certificate) {
    val id: String = fingerprint(certificate)

    val keyBytes: ByteArray get() = key.encoded
    val certificateBytes: ByteArray get() = certificate.encoded

    /**
     * TLS as usual, except that both sides show a certificate and neither is refused here: a stranger's fingerprint is
     * only known once the connection stands. Whoever uses a connection has to look at [peer] before anything else.
     */
    private val tls: SSLContext = SSLContext.getInstance("TLS").apply {
        init(arrayOf(object : X509ExtendedKeyManager() {
            private fun fits(type: String?) = type == null || type.startsWith("EC")
            override fun chooseClientAlias(types: Array<String>?, issuers: Array<Principal>?, s: Socket?) = ALIAS
            override fun chooseServerAlias(type: String?, issuers: Array<Principal>?, s: Socket?) = ALIAS.takeIf { fits(type) }
            override fun chooseEngineClientAlias(types: Array<String>?, issuers: Array<Principal>?, e: SSLEngine?) = ALIAS
            override fun chooseEngineServerAlias(type: String?, issuers: Array<Principal>?, e: SSLEngine?) = ALIAS.takeIf { fits(type) }
            override fun getClientAliases(type: String?, issuers: Array<Principal>?) = arrayOf(ALIAS)
            override fun getServerAliases(type: String?, issuers: Array<Principal>?) = arrayOf(ALIAS)
            override fun getCertificateChain(alias: String?) = arrayOf(certificate)
            override fun getPrivateKey(alias: String?) = key
        }), arrayOf(object : X509ExtendedTrustManager() {
            private fun check(chain: Array<X509Certificate>?) {
                val c = chain?.firstOrNull() ?: throw CertificateException("No certificate")
                c.verify(c.publicKey)
            }
            override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?) = check(chain)
            override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?) = check(chain)
            override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?, s: Socket?) = check(chain)
            override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?, s: Socket?) = check(chain)
            override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?, e: SSLEngine?) = check(chain)
            override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?, e: SSLEngine?) = check(chain)
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }), SecureRandom())
    }

    /** Puts TLS over a connection that stands. [calling]: this side opened it. Shakes hands before it returns. */
    internal fun secure(plain: Socket, calling: Boolean): SSLSocket {
        val s = tls.socketFactory.createSocket(plain, plain.inetAddress.hostAddress, plain.port, true) as SSLSocket
        s.useClientMode = calling
        if (!calling) s.needClientAuth = true
        s.enabledProtocols = s.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        s.startHandshake()
        return s
    }

    companion object {
        private const val ALIAS = "surge"

        fun fingerprint(c: X509Certificate): String = sha256(c.encoded).hex()

        /** The fingerprint of the device at the other end. */
        internal fun peer(s: SSLSocket): String = fingerprint(s.session.peerCertificates[0] as X509Certificate)

        fun of(key: ByteArray, certificate: ByteArray) = Identity(
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(key)),
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certificate)) as X509Certificate,
        )

        fun create(): Identity {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            // X.509 by hand: neither Java nor Android offers to make one.
            val name = Der.seq(Der.tlv(0x31, Der.seq(Der.oid(85, 4, 3), Der.tlv(0x0C, "Surge".toByteArray()))))
            val algorithm = Der.seq(Der.oid(42, 840, 10045, 4, 3, 2)) // ECDSA with SHA-256
            val valid = Der.seq(Der.tlv(0x17, "250101000000Z".toByteArray()), Der.tlv(0x18, "99991231235959Z".toByteArray()))
            val serial = Der.tlv(0x02, BigInteger(127, SecureRandom()).add(BigInteger.ONE).toByteArray())
            val body = Der.seq(Der.tlv(0xA0, Der.tlv(0x02, byteArrayOf(2))), serial, algorithm, name, valid, name, pair.public.encoded)
            val signature = Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(body) }.sign()
            return of(pair.private.encoded, Der.seq(body, algorithm, Der.tlv(0x03, byteArrayOf(0), signature)))
        }
    }
}

/** As much of ASN.1's DER as a certificate needs. */
private object Der {
    fun tlv(tag: Int, vararg parts: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        val length = parts.sumOf { it.size }
        write(tag)
        if (length < 128) write(length) else {
            val bytes = BigInteger.valueOf(length.toLong()).toByteArray().dropWhile { it == 0.toByte() }
            write(0x80 or bytes.size); bytes.forEach { write(it.toInt()) }
        }
        parts.forEach { write(it) }
    }.toByteArray()

    fun seq(vararg parts: ByteArray) = tlv(0x30, *parts)

    /** [first] is the first two numbers put together, as DER does it. */
    fun oid(first: Int, vararg rest: Int): ByteArray = tlv(0x06, ByteArrayOutputStream().apply {
        write(first)
        for (n in rest) {
            var shift = 28
            while (shift > 0 && n ushr shift == 0) shift -= 7
            while (shift >= 0) { write((n ushr shift and 0x7F) or if (shift > 0) 0x80 else 0); shift -= 7 }
        }
    }.toByteArray())
}
