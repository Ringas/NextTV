// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

internal class PlaybackNetwork(context: Context) {
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    /**
     * A disconnected Wi-Fi or an unplugged cable often leaves an "active" network
     * behind (Ethernet with no upstream, a stale Wi-Fi network that never
     * validated). Checking only for a non-null network made the player retry and
     * auto-hop through every channel with a black screen instead of telling the
     * viewer the network is gone.
     */
    val offline get() = !hasUsableNetwork()

    private fun hasUsableNetwork(): Boolean {
        val active = connectivity.activeNetwork ?: return false
        val capabilities = runCatching { connectivity.getNetworkCapabilities(active) }.getOrNull() ?: return false
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        // VALIDATED means the system actually reached the internet on this network.
        if (Build.VERSION.SDK_INT >= 23 && !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return false
        return true
    }

    fun callback(onLost: () -> Unit, onAvailable: () -> Unit) =
        object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) = onLost()
            override fun onAvailable(network: Network) = onAvailable()
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = onAvailable()
        }

    fun register(callback: ConnectivityManager.NetworkCallback) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 24) connectivity.registerDefaultNetworkCallback(callback)
            else connectivity.registerNetworkCallback(
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                callback,
            )
        }
    }

    fun unregister(callback: ConnectivityManager.NetworkCallback) {
        runCatching { connectivity.unregisterNetworkCallback(callback) }
    }
}

/** Connectivity state for empty/startup copy, updated as soon as the default network changes. */
@Composable
internal fun rememberNetworkOffline(): Boolean {
    val context = LocalContext.current
    val network = remember(context) { PlaybackNetwork(context) }
    var offline by remember(network) { mutableStateOf(network.offline) }
    DisposableEffect(network) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) { offline = true }
            override fun onAvailable(network: Network) { offline = false }
            override fun onUnavailable() { offline = true }
        }
        network.register(callback)
        onDispose { network.unregister(callback) }
    }
    return offline
}
