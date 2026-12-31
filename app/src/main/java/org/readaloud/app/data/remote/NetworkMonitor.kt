// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Observes connectivity so the UI can show offline banners and switch to cached data. */
interface NetworkMonitor {
    val isOnline: Flow<Boolean>

    /**
     * Reactive Wi-Fi state (F4.9/M20): the copy queue's "Waiting for Wi-Fi"
     * must appear and clear LIVE, not on the next recomposition.
     */
    val isOnWifiFlow: Flow<Boolean>

    fun isCurrentlyOnline(): Boolean

    /** True when the active network is Wi-Fi (gates "upload over Wi-Fi only"). */
    fun isOnWifi(): Boolean
}

class ConnectivityManagerNetworkMonitor(context: Context) : NetworkMonitor {

    private val connectivityManager =
        context.getSystemService(ConnectivityManager::class.java)

    /** INTERNET alone is true behind a captive portal; VALIDATED (M3) means traffic actually flows. */
    private fun NetworkCapabilities.usable(): Boolean =
        hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    private fun NetworkCapabilities.onWifi(): Boolean = hasTransport(NetworkCapabilities.TRANSPORT_WIFI)

    override val isOnline: Flow<Boolean> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Review round 3, m1: nothing emitted here - a fresh network
                // is not validated yet; its capabilities callback follows and
                // carries the verdict.
            }

            override fun onLost(network: Network) {
                // Review round 3, m1: the default network is GONE - offline
                // until another one validates; no activeNetwork query inside
                // the callback.
                trySend(false)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(capabilities.usable())
            }
        }
        // The DEFAULT network callback (review round 2, item 9): tracks THE
        // system's active network instead of every INTERNET-capable network,
        // so a background Wi-Fi network's capabilities cannot flip the flow.
        connectivityManager.registerDefaultNetworkCallback(callback)
        trySend(isCurrentlyOnline())
        awaitClose { connectivityManager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    override val isOnWifiFlow: Flow<Boolean> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(capabilities.onWifi())
            }

            override fun onLost(network: Network) {
                trySend(false)
            }
        }
        connectivityManager.registerDefaultNetworkCallback(callback)
        trySend(isOnWifi())
        awaitClose { connectivityManager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    override fun isCurrentlyOnline(): Boolean {
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.usable()
    }

    override fun isOnWifi(): Boolean {
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.onWifi()
    }
}