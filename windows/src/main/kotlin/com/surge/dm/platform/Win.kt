package com.surge.dm.platform

/**
 * Windows itself: native/surgewin.c, and what stands in for it where there is no Windows (while testing).
 * Every call is safe to make anywhere; without the library it answers with "nothing" and does nothing.
 */
object Win {
    private val ready: Boolean by lazy { Native.windows && runCatching { Native.load("surgewin") }.isSuccess }
    private inline fun <T> ask(otherwise: T, call: () -> T): T = if (!ready) otherwise else try { call() } catch (_: UnsatisfiedLinkError) { otherwise }

    // ── The computer ──
    /** Windows's own number for the time since it was last started. 0 if it doesn't say. */
    fun bootId(): Int = ask(0) { nBootId() }
    /** A way to the internet exists (some network with a gateway). */
    fun online(): Boolean = ask(true) { nOnline() }
    fun metered(): Boolean = ask(false) { nMetered() }
    /** Returns once an address of this computer has changed: another network, a VPN, Wi-Fi gone. False if it can't tell. */
    fun awaitNetworkChange(): Boolean = ask(false) { nAwaitNetworkChange() }
    /** Keeps the computer from going to sleep by itself. Belongs to the thread that asks. */
    fun stayAwake(on: Boolean) = ask(Unit) { nStayAwake(on) }
    /** Milliseconds since the mouse or the keyboard was last used. */
    fun idleMs(): Long = ask(Long.MAX_VALUE) { nIdleMs() }
    /** A film, a game or a presentation fills the screen. */
    fun fullScreen(): Boolean = ask(false) { nFullScreen() }
    fun sleep(): Boolean = ask(false) { nSleep() }
    fun turnOff(): Boolean = ask(false) { nTurnOff() }

    // ── Look ──
    /** The accent colour as 0xRRGGBB, or -1. */
    fun accent(): Int = ask(-1) { nAccent() }
    fun dark(): Boolean = ask(false) { nDark() }
    /** The file of the picture on the desktop, or "#RRGGBB" if it only has a colour. */
    fun wallpaper(): String? = ask(null) { nWallpaper() }

    // ── Files ──
    /** "Downloads" can be moved to another disk; Windows knows where it is. */
    fun downloads(): String? = ask(null) { nDownloads() }
    fun open(path: String): Boolean = ask(false) { nOpen(path) }
    /** Opens the folder of a file, with the file selected. */
    fun reveal(path: String): Boolean = ask(false) { nReveal(path) }
    fun pickFolder(window: Long, from: String, title: String): String? = ask(null) { nPickFolder(window, from, title) }
    fun pickFile(window: Long, title: String, kind: String, pattern: String): String? = ask(null) { nPickFile(window, title, kind, pattern) }
    /** The picture Windows shows for a file: a program's icon, or with [preview] the first page of a document. Width, height, ARGB. */
    fun icon(path: String, side: Int, preview: Boolean): IntArray? = ask(null) { nIcon(path, side, preview) }

    // ── Settings of this user ──
    fun regText(key: String, name: String): String? = ask(null) { nRegText(key, name) }
    fun setRegText(key: String, name: String, value: String): Boolean = ask(false) { nSetRegText(key, name, value) }
    fun setRegEmpty(key: String, name: String): Boolean = ask(false) { nSetRegEmpty(key, name) }
    fun deleteReg(key: String, name: String): Boolean = ask(false) { nDeleteReg(key, name) }
    fun deleteRegTree(key: String): Boolean = ask(false) { nDeleteRegTree(key) }
    /** Tells Windows that programs for kinds of files or links have changed. */
    fun linksChanged() = ask(Unit) { nLinksChanged() }

    // ── Windows (the kind with a frame) ──
    /** Takes the title bar away and lets Surge paint there. The frame around the window, for changing its size, stays. */
    fun dress(window: Long): Boolean = ask(false) { nDress(window) }
    /** Pixels, from the window's left top: what can be dragged ([top] high, without [holes]), and where Surge paints the buttons for minimize, maximize and close. */
    fun titleBar(window: Long, top: Int, holes: IntArray, buttons: IntArray) = ask(Unit) { nTitleBar(window, top, holes, buttons) }
    fun frameColor(window: Long, dark: Boolean) = ask(Unit) { nFrameColor(window, dark) }
    fun toFront(window: Long) = ask(Unit) { nToFront(window) }
    /** The bar behind Surge's picture in the taskbar: 0..1, or below 0 for none. [state]: 0 normal, 1 paused, 2 error. */
    fun taskbar(window: Long, share: Float, state: Int) = ask(Unit) { nTaskbar(window, share, state) }
    /** A window that is only there to be looked at: it doesn't take the keyboard away, and isn't in the taskbar. */
    fun quiet(window: Long) = ask(Unit) { nQuiet(window) }

    // ── What other programs tell Surge ──
    interface Listener {
        /** Something was copied. */
        fun copied()
        /** Surge was started again, with these words. False: this Surge is closing, the new one should go on by itself. */
        fun started(words: String): Boolean
        /** Windows is about to end the session. Return when everything is saved. */
        fun ending()
        /** The colours were changed. */
        fun colors()
        /** Windows itself watches the buttons of the window (for its layouts): 0 nothing, 1-3 the mouse is on one of them, 4-6 it's pressed. */
        fun buttons(state: Int)
    }
    /** Listens until the program ends. Has its own thread. */
    fun listen(to: Listener) { ask(Unit) { Thread({ nListen(to) }, "windows").apply { isDaemon = true }.start() } }
    /** Text on the clipboard, if no program marked it as secret (password managers do). */
    fun clipboard(): String? = ask(null) { nClipboard() }

    @JvmStatic private external fun nBootId(): Int
    @JvmStatic private external fun nOnline(): Boolean
    @JvmStatic private external fun nMetered(): Boolean
    @JvmStatic private external fun nAwaitNetworkChange(): Boolean
    @JvmStatic private external fun nStayAwake(on: Boolean)
    @JvmStatic private external fun nIdleMs(): Long
    @JvmStatic private external fun nFullScreen(): Boolean
    @JvmStatic private external fun nSleep(): Boolean
    @JvmStatic private external fun nTurnOff(): Boolean
    @JvmStatic private external fun nAccent(): Int
    @JvmStatic private external fun nDark(): Boolean
    @JvmStatic private external fun nWallpaper(): String?
    @JvmStatic private external fun nDownloads(): String?
    @JvmStatic private external fun nOpen(path: String): Boolean
    @JvmStatic private external fun nReveal(path: String): Boolean
    @JvmStatic private external fun nPickFolder(window: Long, from: String, title: String): String?
    @JvmStatic private external fun nPickFile(window: Long, title: String, kind: String, pattern: String): String?
    @JvmStatic private external fun nIcon(path: String, side: Int, preview: Boolean): IntArray?
    @JvmStatic private external fun nRegText(key: String, name: String): String?
    @JvmStatic private external fun nSetRegText(key: String, name: String, value: String): Boolean
    @JvmStatic private external fun nSetRegEmpty(key: String, name: String): Boolean
    @JvmStatic private external fun nDeleteReg(key: String, name: String): Boolean
    @JvmStatic private external fun nDeleteRegTree(key: String): Boolean
    @JvmStatic private external fun nLinksChanged()
    @JvmStatic private external fun nDress(window: Long): Boolean
    @JvmStatic private external fun nTitleBar(window: Long, top: Int, holes: IntArray, buttons: IntArray)
    @JvmStatic private external fun nFrameColor(window: Long, dark: Boolean)
    @JvmStatic private external fun nToFront(window: Long)
    @JvmStatic private external fun nTaskbar(window: Long, share: Float, state: Int)
    @JvmStatic private external fun nQuiet(window: Long)
    @JvmStatic private external fun nListen(to: Listener)
    @JvmStatic private external fun nClipboard(): String?
}

/** Which start of the computer this is. Data written shortly before it lost power may be gone, so it matters. */
object Boot {
    var id: Int = run {
        if (Native.windows) Win.bootId().takeIf { it != 0 } ?: ((System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 300_000).toInt()
        else runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().hashCode() }.getOrDefault(0)
    }
        @VisibleForTesting internal set
}
