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

/**
 * 「本地网络还能不能用」的判定。
 *
 * 旧实现只判 `activeNetwork != null`：网线拔掉、Wi-Fi 失联而系统还没把 network
 * 置成 lost 时，网络对象仍然在，播放器就把「网络没了」当成「这条线路坏了」——
 * 一路自动换线、自动跳台，观众看到的是一屏接一屏的黑。
 *
 * 现在改成看「网络对象 + 传输类型 + 真实拿到的地址」：
 *  - 没有 activeNetwork，或对象上没有任何传输类型 → 不可用；
 *  - 没拿到地址，或只拿到 169.254.x / fe80:: 这类链路本地地址 → 不可用；
 *  - 其余都算可用。
 *
 * 刻意**不**使用 [NetworkCapabilities.NET_CAPABILITY_VALIDATED]：它验证的是外网通不通，
 * 而本应用的源大量是 192.168.x 内网网关。外网断了、内网还好着的时候，用它判会把
 * 能播的台判成断网。外网状态只做失败归因（[PlaybackNetwork.internetValidated]），
 * 永远不拿它挡播放。
 */
internal fun localNetworkUsable(hasNetwork: Boolean, transports: Int, addresses: List<String>): Boolean {
    if (!hasNetwork) return false
    if (transports <= 0) return false
    if (addresses.isEmpty()) return false
    return addresses.any { isUsableAddress(it) }
}

/** 链路本地地址（169.254.x / fe80::）代表「网卡在线但没拿到地址」，等于不可用。 */
internal fun isUsableAddress(address: String): Boolean {
    val host = address.substringBefore('%').trim()
    if (host.isEmpty()) return false
    if (host.startsWith("169.254.")) return false
    if (host.startsWith("fe80:", ignoreCase = true)) return false
    return true
}

internal class PlaybackNetwork(context: Context) {
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    val offline get() = !localNetworkUsable()

    /**
     * 外网是否真的通。只用于把起播失败归因成「网络问题」并给出提示，
     * 不参与「这个台能不能播」的判断——内网源不需要外网。
     */
    val internetValidated: Boolean
        get() {
            val active = connectivity.activeNetwork ?: return false
            val capabilities = runCatching { connectivity.getNetworkCapabilities(active) }.getOrNull() ?: return false
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
            if (Build.VERSION.SDK_INT >= 23 && !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return false
            return true
        }

    private fun localNetworkUsable(): Boolean {
        val active = connectivity.activeNetwork ?: return false
        val capabilities = runCatching { connectivity.getNetworkCapabilities(active) }.getOrNull() ?: return false
        val transports = listOf(
            NetworkCapabilities.TRANSPORT_WIFI,
            NetworkCapabilities.TRANSPORT_ETHERNET,
            NetworkCapabilities.TRANSPORT_CELLULAR,
        ).count { capabilities.hasTransport(it) }
        val addresses = runCatching {
            connectivity.getLinkProperties(active)?.linkAddresses?.mapNotNull { it.address?.hostAddress }
        }.getOrNull().orEmpty()
        return localNetworkUsable(hasNetwork = true, transports = transports, addresses = addresses)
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
    val playbackNetwork = remember(context) { PlaybackNetwork(context) }
    var offline by remember(playbackNetwork) { mutableStateOf(playbackNetwork.offline) }
    DisposableEffect(playbackNetwork) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) { offline = true }
            override fun onAvailable(network: Network) { offline = playbackNetwork.offline }
            override fun onUnavailable() { offline = true }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { offline = playbackNetwork.offline }
        }
        playbackNetwork.register(callback)
        onDispose { playbackNetwork.unregister(callback) }
    }
    return offline
}