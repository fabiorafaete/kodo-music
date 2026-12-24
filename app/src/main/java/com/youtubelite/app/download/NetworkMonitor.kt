package com.youtubelite.app.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class NetworkMonitor(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val _state = MutableStateFlow(read(manager?.getNetworkCapabilities(manager.activeNetwork)))
    val state: StateFlow<NetState> = _state.asStateFlow()

    init {
        manager?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                _state.value = read(caps)
            }

            override fun onLost(network: Network) {
                _state.value = NetState(online = false, wifi = false)
            }
        })
    }

    private fun read(caps: NetworkCapabilities?) = NetState(
        online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
        wifi = caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    )
}
