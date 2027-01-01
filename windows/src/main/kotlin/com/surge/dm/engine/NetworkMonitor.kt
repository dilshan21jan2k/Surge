package com.surge.dm.engine

import com.surge.dm.engine.link.Link
import com.surge.dm.platform.Context
import com.surge.dm.platform.Win
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.concurrent.thread

object NetworkMonitor {
    private val _online = MutableStateFlow(true)
    private val _metered = MutableStateFlow(false)
    val online: StateFlow<Boolean> = _online
    val metered: StateFlow<Boolean> = _metered

    @Suppress("UNUSED_PARAMETER")
    fun init(ctx: Context, onChange: () -> Unit) {
        look()
        // Windows says when an address changes. Whether a network is metered can also be set by hand, so that is looked at now and then.
        thread(name = "network", isDaemon = true) {
            while (Win.awaitNetworkChange()) {
                Thread.sleep(1200) // several come at once
                look()
                onChange()
                Link.networkChanged()
            }
        }
        thread(name = "network cost", isDaemon = true) { while (true) { Thread.sleep(10_000); if (look()) onChange() } }
    }

    /** Tests run without a real network to watch. */
    internal fun setForTests(online: Boolean, metered: Boolean = false) {
        fixed = true
        _online.value = online
        _metered.value = metered
    }
    @Volatile private var fixed = false

    private fun look(): Boolean {
        if (fixed) return false
        val before = _online.value to _metered.value
        _online.value = Win.online()
        _metered.value = Win.metered()
        return before != (_online.value to _metered.value)
    }
}
