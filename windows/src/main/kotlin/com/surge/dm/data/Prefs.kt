package com.surge.dm.data

import com.surge.dm.platform.Context
import com.surge.dm.platform.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private lateinit var sp: SharedPreferences

/** Every setting registers itself here, so Prefs.init() reads all of them back and none is forgotten after a restart. */
private val registry = mutableListOf<() -> Unit>()

class IntPref(private val key: String, default: Int) {
    private val state = MutableStateFlow(default)
    init { registry += ::load }
    val flow: StateFlow<Int> = state
    val value: Int get() = state.value
    fun load() { state.value = sp.getInt(key, state.value) }
    fun set(v: Int) { state.value = v; sp.edit().putInt(key, v).apply() }
}

class BoolPref(private val key: String, default: Boolean) {
    private val state = MutableStateFlow(default)
    init { registry += ::load }
    val flow: StateFlow<Boolean> = state
    val value: Boolean get() = state.value
    fun load() { state.value = sp.getBoolean(key, state.value) }
    fun set(v: Boolean) { state.value = v; sp.edit().putBoolean(key, v).apply() }
}

class LongPref(private val key: String, default: Long) {
    private val state = MutableStateFlow(default)
    init { registry += ::load }
    val flow: StateFlow<Long> = state
    val value: Long get() = state.value
    fun load() { state.value = sp.getLong(key, state.value) }
    fun set(v: Long) { state.value = v; sp.edit().putLong(key, v).apply() }
}

class StringPref(private val key: String, default: String) {
    private val state = MutableStateFlow(default)
    init { registry += ::load }
    val flow: StateFlow<String> = state
    val value: String get() = state.value
    fun load() { state.value = sp.getString(key, null) ?: state.value }
    fun set(v: String) { state.value = v; sp.edit().putString(key, v).apply() }
}

object Prefs {
    /** 0 = follow system, 1 = light, 2 = dark */
    val theme = IntPref("theme", 1)
    /** Which of ui/theme/Colors. Empty: not chosen yet, which means Slate. */
    val colors = StringPref("colors", "")
    /** How 1.0.0 kept that choice: the accent colour of Windows, or not. */
    val dynamicColor = BoolPref("dynamicColor", false)
    /** The colour found in the wallpaper, and which one that was: not looked for again at every start. */
    val wallpaper = StringPref("wallpaper", "")
    val pureBlack = BoolPref("pureBlack", false)
    /** false = Google Sans Flex (the default), true = Windows's own font. */
    val systemFont = BoolPref("systemFont", false)
    val seedWhenFinished = BoolPref("seedWhenFinished", false)
    /** Upload to other peers while a torrent is still downloading. Off: Surge only takes. */
    val seedWhileDownloading = BoolPref("seedWhileDownloading", false)

    val threads = IntPref("threads", 8)
    val maxConcurrent = IntPref("maxConcurrent", 3)
    val smartSplit = BoolPref("smartSplit", true)
    val retries = IntPref("retries", 5)
    /** Try failed downloads again by themselves, with growing pauses, instead of stopping. */
    val autoRetry = BoolPref("autoRetry", true)
    /** Continue downloads that were running when the app was closed by the system. */
    val autoResume = BoolPref("autoResume", true)
    /** Newest crash or ANR the user has already been told about (time in ms). */
    val crashSeenAt = LongPref("crashSeenAt", 0)
    val notifyComplete = BoolPref("notifyComplete", true)

    /** KB/s, 0 = unlimited */
    val speedLimitKb = IntPref("speedLimitKb", 0)
    val wifiOnly = BoolPref("wifiOnly", false)

    val downloadDir = StringPref("downloadDir", "")
    /** The kind of file and the kbps chosen for songs the last time. */
    val soundFormat = StringPref("soundFormat", SoundFormat.M4A.name)
    val m4aRate = IntPref("m4aRate", SoundFormat.BEST)
    val opusRate = IntPref("opusRate", SoundFormat.BEST)
    val mp3Rate = IntPref("mp3Rate", SoundFormat.BEST)

    /** Scheduling: start kept downloads at [startAt], stop and shut down at [stopAt] (minutes after midnight). */
    val scheduleStart = BoolPref("scheduleStart", false)
    val startAt = IntPref("startAt", 60)
    val scheduleStop = BoolPref("scheduleStop", false)
    val stopAt = IntPref("stopAt", 7 * 60)
    /** After the last download: 0 nothing, 1 close Surge, 2 sleep, 3 turn off the computer. */
    val whenDone = IntPref("whenDone", 0)

    // Windows
    val magnetLinks = BoolPref("magnetLinks", true)
    val torrentFiles = BoolPref("torrentFiles", true)
    /** Offer to download links that are copied anywhere. */
    val watchCopied = BoolPref("watchCopied", true)
    val startWithWindows = BoolPref("startWithWindows", false)
    /** New versions of Surge are fetched in the background. Off: Surge only says that there is one. */
    val autoUpdate = BoolPref("autoUpdate", true)
    /** The computer doesn't go to sleep while something downloads. */
    val keepAwake = BoolPref("keepAwake", true)
    /** Where the window was: left, top, width, height, and 1 if it filled the screen. */
    val window = StringPref("window", "")
    /** The side bar shows words beside its icons, as long as the window is wide enough. */
    val sideOpen = BoolPref("sideOpen", true)
    /** How wide the user made it (dp), and the other columns as thousandths of the room there is. 0: as Surge thinks best. */
    val sideWidth = IntPref("sideWidth", 0)
    val detailsWidth = IntPref("detailsShare", 0)
    val progressWidth = IntPref("progressWidth", 0)
    val addedWidth = IntPref("addedWidth", 0)

    /** What other devices call this one. Empty: the name that Windows gave it. */
    val deviceName = StringPref("deviceName", "")
    /** Take what linked devices send without asking first. */
    val receiveFreely = BoolPref("receiveFreely", true)
    /** Where that goes. Empty: where downloads go. */
    val receiveDir = StringPref("receiveDir", "")

    val torrentConnections = IntPref("torrentConnections", 200)
    val sequential = BoolPref("sequential", false)

    fun init(context: Context, defaultDir: String) {
        sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        registry.forEach { it() }
        if (downloadDir.value.isBlank()) downloadDir.set(defaultDir)
    }
}
