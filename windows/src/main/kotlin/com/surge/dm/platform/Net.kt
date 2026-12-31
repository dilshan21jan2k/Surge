package com.surge.dm.platform

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Connections to web servers. Android's own ones are made by OkHttp, so the same is used here: unlike Java's, they
 * end at once when a download is paused, even if the server has gone quiet.
 */
object Net {
    /**
     * Java trusts the authorities it brings along. Virus scanners and offices that look into encrypted connections add
     * one of their own to Windows, which every browser accepts: so those that Windows trusts count too.
     */
    private class Trust(private val all: List<X509TrustManager>) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
            var first: CertificateException? = null
            for (t in all) try { t.checkServerTrusted(chain, type); return } catch (e: CertificateException) { if (first == null) first = e }
            throw first ?: CertificateException("No authorities to ask")
        }
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = all.first().checkClientTrusted(chain, type)
        override fun getAcceptedIssuers(): Array<X509Certificate> = all.flatMap { it.acceptedIssuers.asList() }.toTypedArray()
    }

    private fun trust(store: KeyStore?): X509TrustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
        init(store); trustManagers.first { it is X509TrustManager } as X509TrustManager
    }

    private val client: OkHttpClient by lazy {
        val b = OkHttpClient.Builder()
            // With HTTP/2, all the parts of a file would share one connection, and its speed.
            .protocols(listOf(Protocol.HTTP_1_1)).connectionPool(ConnectionPool(6, 60, TimeUnit.SECONDS))
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(true)
        if (Native.windows) runCatching {
            val all = listOf("Windows-ROOT", "Windows-ROOT-LOCALMACHINE").mapNotNull { name -> runCatching { trust(KeyStore.getInstance(name).apply { load(null, null) }) }.getOrNull() }
            val trust = Trust(listOf(trust(null)) + all)
            b.sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory, trust)
        }
        b.build()
    }

    fun open(url: URL): HttpURLConnection = Connection(url)

    /** The part of Java's connections that Surge uses, done by OkHttp. */
    private class Connection(url: URL) : HttpURLConnection(url) {
        private val asked = LinkedHashMap<String, String>()
        private var body: ByteArrayOutputStream? = null
        @Volatile private var call: Call? = null
        @Volatile private var answer: Response? = null
        @Volatile private var ended = false

        override fun setRequestProperty(key: String, value: String?) {
            asked.keys.firstOrNull { it.equals(key, true) }?.let(asked::remove)
            if (value != null) asked[key] = value
        }
        override fun getRequestProperty(key: String): String? = asked.entries.firstOrNull { it.key.equals(key, true) }?.value
        override fun getOutputStream(): OutputStream = body ?: ByteArrayOutputStream().also { body = it }
        override fun usingProxy() = false
        override fun connect() { response() }

        @Synchronized private fun response(): Response {
            answer?.let { return it }
            if (ended) throw IOException("Closed")
            val request = try {
                Request.Builder().url(url).apply {
                    asked.forEach { (k, v) -> header(k, v) }
                    method(requestMethod, body?.toByteArray()?.toRequestBody(asked["Content-Type"]?.toMediaTypeOrNull()) ?: if (requestMethod == "POST") ByteArray(0).toRequestBody() else null)
                }.build()
            } catch (e: IllegalArgumentException) { throw IOException("Not a proper web address or header: ${e.message}") }
            val c = client.newBuilder().connectTimeout(connectTimeout.toLong(), TimeUnit.MILLISECONDS).readTimeout(readTimeout.toLong(), TimeUnit.MILLISECONDS)
                .writeTimeout(readTimeout.toLong(), TimeUnit.MILLISECONDS).build().newCall(request)
            call = c
            if (ended) c.cancel()
            return c.execute().also { answer = it; connected = true; if (ended) it.close() }
        }

        override fun getResponseCode(): Int = response().code
        override fun getResponseMessage(): String = response().message
        override fun getHeaderField(name: String): String? = runCatching { response() }.getOrNull()?.header(name)
        override fun getHeaderFields(): Map<String?, List<String>> = LinkedHashMap<String?, List<String>>().also { m -> runCatching { response() }.getOrNull()?.headers?.toMultimap()?.let(m::putAll) }
        override fun getContentType(): String? = getHeaderField("Content-Type")
        override fun getContentLengthLong(): Long = getHeaderField("Content-Length")?.toLongOrNull() ?: -1
        override fun getInputStream(): InputStream {
            val r = response()
            if (r.code >= 400) throw if (r.code == 404 || r.code == 410) java.io.FileNotFoundException(url.toString()) else IOException("Server returned HTTP response code: ${r.code}")
            return r.body!!.byteStream()
        }
        override fun getErrorStream(): InputStream? = answer?.takeIf { it.code >= 400 }?.body?.byteStream()

        /** From any thread. A read that waits for the server ends with an error. */
        override fun disconnect() {
            ended = true
            call?.cancel()
            // A read may be going on in another thread; it sees the end by itself.
            runCatching { answer?.close() }
        }
    }
}
