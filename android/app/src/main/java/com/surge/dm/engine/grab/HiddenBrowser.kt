package com.surge.dm.engine.grab

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.surge.dm.R
import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.stream.hostOf
import com.surge.dm.engine.stream.urlExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import org.json.JSONArray
import org.json.JSONObject

/** Something the browser noticed while a page ran. */
sealed interface Seen {
    /** A link the page used. */
    data class Link(val url: String, val why: Why, val name: String? = null, val type: String? = null, val page: String? = null) : Seen
    /** A page or frame as it looks now, after its scripts ran. */
    data class Html(val url: String, val html: String, val main: Boolean) : Seen
    /** Text the page's scripts got from their server. */
    data class Code(val url: String, val text: String) : Seen
}

/** Opens a page the way a browser does. Many sites only name their video once their scripts run. */
interface PageBrowser {
    val userAgent: String?
    fun cookies(url: String): String?
    fun visit(spec: RequestSpec): Flow<Seen>
}

/**
 * A real browser engine that works behind Surge's own screen: never shown, never heard, and closed after a few
 * seconds. It has no way into the app: the page can only hand over texts, which are treated as links to check.
 */
class HiddenBrowser(private val activity: Activity) : PageBrowser {
    @Volatile override var userAgent: String? = null
        private set

    override fun cookies(url: String): String? = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()?.ifBlank { null }

    /** A page's report as it came in. Pages can be big, so it's read outside the main thread. */
    private class Report(val text: String, val main: Boolean)

    override fun visit(spec: RequestSpec): Flow<Seen> = callbackFlow<Any> {
        val main = Handler(Looper.getMainLooper())
        // The phone's web engine may be missing or being updated right now: the rest of the scan still works.
        val web = runCatching { WebView(activity) }.getOrNull()
        if (web == null || runCatching { open(web, spec, main, { trySend(it) }, { close() }) }.isFailure) close()
        awaitClose {
            main.removeCallbacksAndMessages(null)
            web?.let(::closeWeb)
        }
    }.buffer(Channel.UNLIMITED).flowOn(Dispatchers.Main.immediate).mapNotNull { if (it is Report) read(it) else it as? Seen }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(web: WebView, spec: RequestSpec, main: Handler, send: (Any) -> Unit, done: () -> Unit) {
        val script = activity.resources.openRawResource(R.raw.collector).bufferedReader().use { it.readText() }
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Sites hand "; wv" browsers a cut-down page; this is the same engine as Chrome on this phone.
            userAgentString = spec.userAgent?.takeIf { it.isNotBlank() }
                ?: userAgentString.replace("; wv", "").replace(Regex(" Version/\\d+\\.\\d+"), "")
            userAgent = userAgentString
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) WebViewCompat.setAudioMuted(web, true)
        // Start clean: nothing a site stored during an earlier scan is known to the next one.
        val jar = CookieManager.getInstance()
        jar.removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        jar.setAcceptCookie(true)
        jar.setAcceptThirdPartyCookies(web, true)
        spec.cookies?.split(';')?.map { it.trim() }?.filter { '=' in it }?.forEach { jar.setCookie(spec.url, it) }

        val everyFrame = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        if (everyFrame) {
            WebViewCompat.addWebMessageListener(web, "surgeFound", setOf("*")) { _, message, _, isMain, _ ->
                // Pages can send anything, even things that aren't text.
                if (message.type == WebMessageCompat.TYPE_STRING) message.data?.let { send(Report(it, isMain)) }
            }
            WebViewCompat.addDocumentStartJavaScript(web, script, setOf("*"))
        }

        val start = hostOf(spec.url)
        var settled = false
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                request(request, send)
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url.startsWith("magnet:", true)) { send(Seen.Link(url, Why.LINK)); return true }
                if (!url.startsWith("http")) return true
                if (Ext.known(urlExtension(url))) { send(Seen.Link(url, Why.LINK, page = spec.url)); return true }
                // Redirects while the page opens are fine. Later ones are adverts, or lead away from the page that was asked for.
                return request.isForMainFrame && settled && site(hostOf(url)) != site(start)
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (!everyFrame) view.evaluateJavascript(script, null)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (!everyFrame) view.evaluateJavascript(script, null)
                if (!settled) {
                    settled = true
                    main.postDelayed(done, AFTER_LOAD_MS)
                }
            }

            override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String?, realm: String?) {
                // Only the site the login was typed in for, and only once.
                if (!spec.user.isNullOrEmpty() && host?.removePrefix("www.") == start && handler.useHttpAuthUsernamePassword()) handler.proceed(spec.user, spec.pass.orEmpty())
                else handler.cancel()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
                done() // a page too heavy for the phone: only the scan ends, not Surge
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(v: WebView?, u: String?, m: String?, r: JsResult): Boolean { r.cancel(); return true }
            override fun onJsConfirm(v: WebView?, u: String?, m: String?, r: JsResult): Boolean { r.cancel(); return true }
            override fun onJsBeforeUnload(v: WebView?, u: String?, m: String?, r: JsResult): Boolean { r.confirm(); return true }
            override fun onJsPrompt(v: WebView?, u: String?, m: String?, d: String?, r: JsPromptResult): Boolean { r.cancel(); return true }
            override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        // The page started a download by itself.
        web.setDownloadListener(DownloadListener { url, _, _, mime, _ ->
            if (url.startsWith("http")) send(Seen.Link(url, Why.BUTTON, type = mime, page = spec.url))
        })
        web.isFocusable = false
        web.isFocusableInTouchMode = false
        web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // Under everything else in the window: the engine only runs a page at full speed if it counts as on screen.
        activity.findViewById<ViewGroup>(android.R.id.content).addView(
            web, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        if (!everyFrame) {
            fun poll() {
                web.evaluateJavascript("JSON.stringify((window.__surge||[]).splice(0))") { r ->
                    runCatching {
                        val list = JSONArray(JSONArray("[$r]").getString(0))
                        for (i in 0 until list.length()) send(Report(list.getString(i), true))
                    }
                }
                main.postDelayed(::poll, 1000)
            }
            main.postDelayed(::poll, 1500)
        }
        main.postDelayed(done, LIMIT_MS)
        web.loadUrl(spec.url, buildMap { putAll(spec.headers); spec.referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) } })
    }

    private fun closeWeb(web: WebView) {
        web.stopLoading()
        web.setDownloadListener(null)
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
    }

    private fun read(r: Report): Seen? {
        val o = runCatching { JSONObject(r.text) }.getOrNull() ?: return null
        val page = o.optString("p")
        return when (o.optString("t")) {
            "html" -> Seen.Html(page, o.optString("b"), r.main)
            "code" -> Seen.Code(page, o.optString("b"))
            "url" -> Seen.Link(o.optString("u"), Why.MEDIA, o.optString("n").ifBlank { null }, if (o.optString("h") == "stream") STREAM_TYPE else null, page)
            else -> null
        }
    }

    companion object {
        const val STREAM_TYPE = "application/x-mpegurl"
        private const val LIMIT_MS = 25_000L
        private const val AFTER_LOAD_MS = 11_000L

        /** Looks at one request of the page. Players give themselves away by how they ask. */
        private fun request(r: WebResourceRequest, send: (Seen) -> Unit) {
            if (r.isForMainFrame || !r.method.equals("GET", true)) return
            val headers = r.requestHeaders.orEmpty()
            requested(r.url.toString(), headers)?.let(send)
        }

        internal fun requested(url: String, headers: Map<String, String>): Seen.Link? {
            if (!url.startsWith("http") || Direct.isStreamPiece(url)) return null
            fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value.orEmpty()
            val ext = urlExtension(url)
            val page = header("Referer").ifBlank { null }
            if (ext in Ext.STREAM || Regex("(?i)\\.(m3u8|mpd)([?&/]|$)|[?&](format|type)=(m3u8|mpd|hls|dash)").containsMatchIn(url)) return Seen.Link(url, Why.MEDIA, type = STREAM_TYPE, page = page)
            // <video> and <audio> ask for the plain bytes, from the start on.
            val player = header("Accept-Encoding").startsWith("identity;q=1") || header("Range").startsWith("bytes=0-")
            if (ext in Ext.VIDEO || ext in Ext.AUDIO || player) return Seen.Link(url, Why.MEDIA, page = page)
            return null
        }

        /** "a.b.example.co.uk" → "example.co.uk", good enough to tell sites apart. */
        internal fun site(host: String): String {
            val p = host.split('.')
            if (p.size <= 2) return host
            return p.takeLast(if (p.last().length == 2 && p[p.size - 2].length <= 3) 3 else 2).joinToString(".")
        }
    }
}
