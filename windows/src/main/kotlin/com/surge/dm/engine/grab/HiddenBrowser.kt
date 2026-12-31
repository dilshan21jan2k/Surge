package com.surge.dm.engine.grab

import com.surge.dm.engine.RequestSpec
import com.surge.dm.engine.stream.hostOf
import com.surge.dm.engine.stream.urlExtension
import com.surge.dm.platform.Native
import com.surge.dm.platform.Win
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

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
 * The browser that every Windows has (Edge, or else Chrome), working behind Surge's own window: never shown, never heard,
 * and closed after a few seconds. It gets an empty folder of its own each time, so it knows nothing of the user's
 * browser: no sign-ins, no history. The page can only hand over texts, which are treated as links to check.
 */
class HiddenBrowser(private val folder: File) : PageBrowser {
    @Volatile override var userAgent: String? = null
        private set
    /** What the last page asked browsers to remember. */
    @Volatile private var jar: List<JSONObject> = emptyList()

    override fun cookies(url: String): String? {
        val u = runCatching { URI(url) }.getOrNull() ?: return null
        val host = u.host ?: return null
        val path = u.rawPath.orEmpty().ifEmpty { "/" }
        return jar.filter { c ->
            val d = c.optString("domain")
            (if (d.startsWith(".")) host == d.drop(1) || host.endsWith(d) else host == d) && path.startsWith(c.optString("path", "/")) && (!c.optBoolean("secure") || u.scheme == "https")
        }.joinToString("; ") { it.optString("name") + "=" + it.optString("value") }.ifBlank { null }
    }

    /** A page's report as it came in. Pages can be big, so it's read outside the browser's own thread. */
    private class Report(val text: String, val main: Boolean)

    override fun visit(spec: RequestSpec): Flow<Seen> = callbackFlow<Any> {
        val exe = program()
        // Without a browser the rest of the scan still works.
        val run = if (exe == null) null else runCatching { Run(exe, spec, { trySend(it) }, { close() }) }.getOrNull()
        if (run == null) close()
        else {
            launch { delay(LIMIT_MS); close() }
            launch(Dispatchers.IO) { if (runCatching { run.open() }.isFailure) close() }
        }
        awaitClose { run?.let { r -> thread(name = "browser end", isDaemon = true) { r.end() } } }
    }.buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO).mapNotNull { if (it is Report) read(it) else it as? Seen }

    /** One visit: the browser's process, and the line to it (Chrome's DevTools protocol). */
    private inner class Run(exe: File, private val spec: RequestSpec, private val send: (Any) -> Unit, private val done: () -> Unit) {
        private val home = File(folder, "visit-${System.nanoTime()}").apply { mkdirs() }
        private val process: Process = ProcessBuilder(
            exe.path, "--headless=new", "--remote-debugging-port=0", "--user-data-dir=${home.path}", "--no-first-run", "--no-default-browser-check", "--mute-audio", "--autoplay-policy=no-user-gesture-required",
            "--block-new-web-contents", "--disable-extensions", "--disable-sync", "--disable-background-networking", "--disable-component-update", "--disable-default-apps", "--disable-breakpad", "--disable-gpu", "--disable-notifications", "--deny-permission-prompts",
            "--no-pings", "--window-size=1280,900", "--disable-features=Translate,MediaRouter,OptimizationHints,msEdgeFirstRunExperience,msImplicitSignin", *extra, "about:blank",
        ).redirectErrorStream(true).start().also { p -> p.outputStream.close(); thread(name = "browser output", isDaemon = true) { runCatching { p.inputStream.use { i -> val b = ByteArray(8192); while (i.read(b) >= 0) Unit } } } }
        private var socket: WebSocket? = null
        private val number = AtomicInteger()
        private val waiting = ConcurrentHashMap<Int, (JSONObject) -> Unit>()
        private val outbox = LinkedBlockingQueue<String>()
        @Volatile private var ended = false

        private val script = HiddenBrowser::class.java.getResource("/collector.js")!!.readText()
        private val start = hostOf(spec.url)
        @Volatile private var settled = false
        @Volatile private var mainSession = ""
        @Volatile private var mainFrame = ""
        private val asked = ConcurrentHashMap<String, JSONObject>()
        private val tried = ConcurrentHashMap.newKeySet<String>()

        fun open() {
            val port = File(home, "DevToolsActivePort")
            val until = System.nanoTime() + 12_000_000_000L
            var lines: List<String> = emptyList()
            while (lines.size < 2) {
                if (System.nanoTime() > until || !process.isAlive || ended) throw java.io.IOException("the browser didn't start")
                lines = runCatching { port.readLines() }.getOrDefault(emptyList())
                if (lines.size < 2) Thread.sleep(40)
            }
            val http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(5)).build()
            val s = http.newWebSocketBuilder().buildAsync(URI("ws://127.0.0.1:${lines[0].trim()}${lines[1].trim()}"), object : WebSocket.Listener {
                private val text = StringBuilder()
                override fun onText(w: WebSocket, part: CharSequence, last: Boolean): CompletionStage<*>? {
                    text.append(part)
                    if (last) { val t = text.toString(); text.setLength(0); runCatching { heard(JSONObject(t)) } }
                    w.request(1)
                    return null
                }
                override fun onClose(w: WebSocket, code: Int, why: String): CompletionStage<*>? { done(); return null }
                override fun onError(w: WebSocket, e: Throwable) = done()
            }).get(8, TimeUnit.SECONDS)
            socket = s
            // One message at a time, as the socket wants it.
            thread(name = "browser input", isDaemon = true) { runCatching { while (!ended) { val m = outbox.poll(1, TimeUnit.SECONDS) ?: continue; s.sendText(m, true).get(10, TimeUnit.SECONDS) } } }
            tell("Browser.getVersion") { v ->
                userAgent = spec.userAgent?.takeIf { it.isNotBlank() } ?: v.optString("userAgent").replace("Headless", "")
                tell("Browser.setDownloadBehavior", JSONObject().put("behavior", "deny").put("eventsEnabled", true))
                tell("Target.getTargets") { t ->
                    val page = t.getJSONArray("targetInfos").let { l -> (0 until l.length()).map(l::getJSONObject) }.first { it.optString("type") == "page" }
                    tell("Target.attachToTarget", JSONObject().put("targetId", page.getString("targetId")).put("flatten", true)) { a ->
                        mainSession = a.getString("sessionId")
                        prepare(mainSession)
                        val cookies = JSONArray()
                        spec.cookies?.split(';')?.map { it.trim() }?.filter { '=' in it }?.forEach {
                            cookies.put(JSONObject().put("name", it.substringBefore('=')).put("value", it.substringAfter('=')).put("url", spec.url))
                        }
                        // Only once they are there does the page open.
                        tell("Storage.setCookies", JSONObject().put("cookies", cookies)) { navigate() }
                    }
                }
            }
        }

        private fun navigate() {
            val go = JSONObject().put("url", spec.url)
            spec.referer?.takeIf { it.isNotBlank() }?.let { go.put("referrer", it).put("referrerPolicy", "unsafeUrl") } // as it was given, whatever kind of link follows
            tell("Page.navigate", go, mainSession) { r ->
                mainFrame = r.optString("frameId")
                if (r.has("errorText") && r.optString("errorText") != "net::ERR_ABORTED") done()
            }
        }

        /** Every page, and every frame of another site in it, is told the same before it runs. */
        private fun prepare(session: String) {
            tell("Network.enable", session = session)
            tell("Page.enable", session = session)
            tell("Network.setUserAgentOverride", JSONObject().put("userAgent", userAgent), session)
            if (session == mainSession && spec.headers.isNotEmpty()) tell("Network.setExtraHTTPHeaders", JSONObject().put("headers", JSONObject(spec.headers as Map<*, *>)), session)
            // Without this, pages wouldn't get the way to send something back.
            tell("Runtime.enable", session = session)
            tell("Runtime.addBinding", JSONObject().put("name", "__surgeSend"), session)
            tell("Page.addScriptToEvaluateOnNewDocument", JSONObject().put("source", "(function(){var s=window.__surgeSend;if(!s)return;try{delete window.__surgeSend}catch(e){}window.surgeFound={postMessage:function(m){if(typeof m==='string')s(m)}}})();\n$script"), session)
            tell("Fetch.enable", JSONObject().put("handleAuthRequests", !spec.user.isNullOrEmpty()).put("patterns", JSONArray().put(JSONObject().put("resourceType", "Document"))), session)
            tell("Target.setAutoAttach", JSONObject().put("autoAttach", true).put("waitForDebuggerOnStart", true).put("flatten", true), session)
            tell("Runtime.runIfWaitingForDebugger", session = session)
        }

        private fun tell(method: String, params: JSONObject = JSONObject(), session: String? = null, then: ((JSONObject) -> Unit)? = null) {
            val n = number.incrementAndGet()
            if (then != null) waiting[n] = then
            outbox += JSONObject().put("id", n).put("method", method).put("params", params).apply { session?.let { put("sessionId", it) } }.toString()
        }

        private fun heard(o: JSONObject) {
            if (o.has("id")) { waiting.remove(o.getInt("id"))?.let { w -> w(o.optJSONObject("result") ?: JSONObject()) }; return }
            val p = o.optJSONObject("params") ?: return
            val session = o.optString("sessionId")
            when (o.optString("method")) {
                "Target.attachedToTarget" -> prepare(p.getString("sessionId"))
                "Runtime.bindingCalled" -> if (p.optString("name") == "__surgeSend") send(Report(p.optString("payload"), session == mainSession))
                "Network.requestWillBeSent" -> {
                    val r = p.getJSONObject("request")
                    if (p.optString("type") != "Document" && r.optString("method") == "GET") {
                        asked[p.getString("requestId")] = r
                        requested(r.getString("url"), headers(r), p.optString("type") == "Media")?.let(send)
                    }
                }
                // What really goes out. Players give themselves away by how they ask.
                "Network.requestWillBeSentExtraInfo" -> asked[p.optString("requestId")]?.let { r -> requested(r.getString("url"), headers(p), false)?.let(send) }
                "Fetch.requestPaused" -> {
                    val r = p.getJSONObject("request"); val url = r.getString("url")
                    val main = session == mainSession && p.optString("frameId") == mainFrame
                    val id = JSONObject().put("requestId", p.getString("requestId"))
                    val known = Ext.known(urlExtension(url)) && url != spec.url
                    if (known) send(Seen.Link(url, Why.LINK, page = spec.url))
                    // Redirects while the page opens are fine. Later ones are adverts, or lead away from the page that was asked for.
                    if (known || main && settled && site(hostOf(url)) != site(start)) tell("Fetch.failRequest", id.put("errorReason", "Aborted"), session)
                    else tell("Fetch.continueRequest", id, session)
                }
                "Fetch.authRequired" -> {
                    // Only the site the login was typed in for, and only once.
                    val from = p.optJSONObject("authChallenge")?.optString("origin").orEmpty()
                    val ok = hostOf(from) == start && tried.add(from)
                    val answer = if (ok) JSONObject().put("response", "ProvideCredentials").put("username", spec.user).put("password", spec.pass.orEmpty()) else JSONObject().put("response", "CancelAuth")
                    tell("Fetch.continueWithAuth", JSONObject().put("requestId", p.getString("requestId")).put("authChallengeResponse", answer), session)
                }
                "Page.frameRequestedNavigation" -> p.optString("url").let { if (it.startsWith("magnet:", true)) send(Seen.Link(it, Why.LINK)) }
                "Page.javascriptDialogOpening" -> tell("Page.handleJavaScriptDialog", JSONObject().put("accept", p.optString("type") == "beforeunload"), session)
                // The page started a download by itself.
                "Browser.downloadWillBegin" -> p.optString("url").let { if (it.startsWith("http") && it != spec.url) send(Seen.Link(it, Why.BUTTON, p.optString("suggestedFilename").ifBlank { null }, page = spec.url)) }
                "Page.loadEventFired" -> if (session == mainSession && !settled) {
                    settled = true
                    thread(name = "browser wait", isDaemon = true) {
                        runCatching {
                            // Cookies too: some appear only after a moment.
                            for (t in 1..5) { Thread.sleep(AFTER_LOAD_MS / 5); if (ended) return@thread; remember() }
                            Thread.sleep(150)
                        }
                        done()
                    }
                }
                "Inspector.targetCrashed" -> done() // a page too heavy: only the scan ends, not Surge
            }
        }

        private fun remember() = tell("Storage.getCookies") { r -> jar = r.optJSONArray("cookies")?.let { l -> List(l.length()) { l.getJSONObject(it) } }.orEmpty() }

        private fun headers(o: JSONObject): Map<String, String> = o.optJSONObject("headers")?.let { h -> h.keySet().associateWith { h.optString(it) } }.orEmpty()

        fun end() {
            ended = true
            runCatching { socket?.sendText("""{"id":999999,"method":"Browser.close"}""", true)?.get(1, TimeUnit.SECONDS) }
            if (!runCatching { process.waitFor(2, TimeUnit.SECONDS) }.getOrDefault(false)) {
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
            }
            runCatching { socket?.abort() }
            // Windows lets go of a program's files a moment after its end.
            repeat(10) { if (home.deleteRecursively()) return; Thread.sleep(300) }
        }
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
        /** For tests, which may run where the browser needs other words. */
        internal var extra: Array<String> = emptyArray()
        internal var path: File? = null

        /** Edge comes with Windows. Any other browser of the same family does as well. */
        fun program(): File? {
            path?.let { return it }
            if (!Native.windows) return null
            for (name in listOf("msedge.exe", "chrome.exe", "brave.exe")) for (root in listOf("HKLM", "HKCU"))
                Win.regText("$root\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths\\$name", "")?.trim('"')?.let(::File)?.takeIf { it.isFile }?.let { return it }
            return listOf("ProgramFiles(x86)", "ProgramFiles", "LOCALAPPDATA").mapNotNull(System::getenv).flatMap { listOf(File(it, "Microsoft/Edge/Application/msedge.exe"), File(it, "Google/Chrome/Application/chrome.exe")) }.firstOrNull { it.isFile }
        }

        /** Visits that ended without cleaning up, because Surge was ended. */
        fun clean(folder: File) { folder.listFiles { f -> f.name.startsWith("visit-") }?.forEach { it.deleteRecursively() } }

        internal fun requested(url: String, headers: Map<String, String>, media: Boolean = false): Seen.Link? {
            if (!url.startsWith("http") || Direct.isStreamPiece(url)) return null
            fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value.orEmpty()
            val ext = urlExtension(url)
            val page = header("Referer").ifBlank { null }
            if (ext in Ext.STREAM || Regex("(?i)\\.(m3u8|mpd)([?&/]|$)|[?&](format|type)=(m3u8|mpd|hls|dash)").containsMatchIn(url)) return Seen.Link(url, Why.MEDIA, type = STREAM_TYPE, page = page)
            // <video> and <audio> ask for the plain bytes, from the start on.
            val player = media || header("Accept-Encoding").startsWith("identity;q=1") || header("Range").startsWith("bytes=0-")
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
