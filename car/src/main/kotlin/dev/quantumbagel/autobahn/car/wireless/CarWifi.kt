// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.wireless

import android.content.Context
import android.net.ConnectivityManager
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import dev.quantumbagel.autobahn.link.wireless.WirelessOffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.IOException

/** One local-only request. Keep it open for the lifetime of the sockets created on the returned [Network].
 * [onLost] runs on Android's connectivity callback thread, never for an explicit close or a rejected join. */
internal class CarWifi(context: Context, onLost: () -> Unit = {}) : Closeable {
    private val connectivity = checkNotNull(context.applicationContext.getSystemService(ConnectivityManager::class.java))
    private val connection = CarWifiJoin<Network>(onLost)

    suspend fun join(offer: WirelessOffer): Network = connection.await {
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(offer.ssid)
            .setWpa2Passphrase(offer.passphrase)
        offer.bssid?.let { specifier.setBssid(MacAddress.fromString(it)) }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier.build())
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = connection.available(network)
            override fun onUnavailable() = connection.unavailable()
            override fun onLost(network: Network) = connection.lost(network)
        }
        connectivity.requestNetwork(request, callback)
        Closeable {
            try {
                connectivity.unregisterNetworkCallback(callback)
            } catch (_: RuntimeException) {
                // Already released or permission withdrawn: still finish the wait and close the sockets.
            }
        }
    }

    fun isActive(): Boolean = connection.isActive()

    override fun close() = connection.close()
}

/** Keeps the radio from sleeping between pictures, which would hold up the first touch after a still one. Android grants it while its screen is on. */
internal fun quickWifi(context: Context): Closeable {
    val lock = context.applicationContext.getSystemService(WifiManager::class.java)
        ?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "autobahn:car")
    try {
        lock?.acquire()
    } catch (_: RuntimeException) {
        // Slower, and no reason to give up the connection.
    }
    return Closeable { if (lock?.isHeld == true) lock.release() }
}

/** The callback, cancellation and owner can all race, even before requestNetwork returns. Never hold the
 * lock while calling Android, resuming the caller or notifying the owner. */
internal class CarWifiJoin<N : Any>(private val onLost: () -> Unit) : Closeable {
    private val lock = Any()
    private var waiting: CompletableDeferred<N>? = null
    private var network: N? = null
    private var registration: Closeable? = null
    private var closed = false

    suspend fun await(register: () -> Closeable): N {
        val result = CompletableDeferred<N>()
        synchronized(lock) {
            check(!closed && waiting == null && network == null) { "One join per connection" }
            waiting = result
        }
        // Cancellation must also release the request between onAvailable and the waiting coroutine's
        // next dispatch. A child job stays cancellable through that gap, unlike the completed result.
        val guard = Job(currentCoroutineContext()[Job])
        guard.invokeOnCompletion { cause -> if (cause != null) close() }
        try {
            guard.ensureActive()
            val handle = register()
            val releaseNow = synchronized(lock) {
                if (!closed) registration = handle
                closed
            }
            if (releaseNow) handle.close()
            val selected = result.await()
            if (!isActive()) throw IOException("Car Wi-Fi closed before delivery")
            return selected
        } catch (failure: Throwable) {
            close()
            throw failure
        } finally {
            guard.complete()
        }
    }

    fun isActive(): Boolean = synchronized(lock) { network != null }

    fun available(value: N) {
        val caller = synchronized(lock) {
            if (closed || network == value) return
            val pending = waiting
            if (pending != null) {
                network = value
                waiting = null
            }
            pending
        }
        // A replacement best network cannot take over sockets bound to the original one.
        if (caller != null) caller.complete(value) else unavailable()
    }

    fun lost(value: N) {
        if (synchronized(lock) { network == value }) unavailable()
    }

    fun unavailable() {
        if (finish(IOException("Car Wi-Fi unavailable"))) onLost()
    }

    override fun close() {
        finish(CancellationException("Car Wi-Fi closed"))
    }

    /** Only the first terminal event can release the request. Returns whether it ended a live connection. */
    private fun finish(failure: Exception): Boolean {
        val handle: Closeable?
        val caller: CompletableDeferred<N>?
        val active: Boolean
        synchronized(lock) {
            if (closed) return false
            closed = true
            handle = registration
            registration = null
            caller = waiting
            waiting = null
            active = network != null
            network = null
        }
        handle?.close()
        caller?.completeExceptionally(failure)
        return active
    }
}
