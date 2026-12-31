package com.surge.dm.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object NetworkMonitor {
    private val _online = MutableStateFlow(true)
    private val _metered = MutableStateFlow(false)
    val online: StateFlow<Boolean> = _online
    val metered: StateFlow<Boolean> = _metered

    fun init(ctx: Context, onChange: () -> Unit) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.let { read(it) } ?: run { _online.value = false }
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val before = _online.value to _metered.value
                read(caps)
                if (before != (_online.value to _metered.value)) onChange()
            }

            override fun onLost(network: Network) {
                _online.value = false
                onChange()
            }
        })
    }

    /** Tests run without a real network to watch. */
    internal fun setForTests(online: Boolean, metered: Boolean = false) {
        _online.value = online
        _metered.value = metered
    }

    private fun read(caps: NetworkCapabilities) {
        _online.value = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        _metered.value = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
