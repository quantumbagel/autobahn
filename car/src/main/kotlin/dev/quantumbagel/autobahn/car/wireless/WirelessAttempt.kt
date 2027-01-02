// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.wireless

import android.Manifest.permission
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import androidx.core.content.ContextCompat
import dev.quantumbagel.autobahn.car.history.SetupFacts
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.transport.StreamTransport
import dev.quantumbagel.autobahn.link.wireless.WirelessOffer
import dev.quantumbagel.autobahn.link.wireless.WirelessSetup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket


/** The head unit advertises a Classic Bluetooth service, then supplies its own AP and TCP endpoint. */
internal fun wirelessAttempt(context: Context, car: PairedCar, timeoutMillis: Long) = WirelessAttempt(
    timeoutMillis = timeoutMillis,
    radio = {
        if (ContextCompat.checkSelfPermission(context, permission.BLUETOOTH_CONNECT) != PERMISSION_GRANTED) throw SecurityException()
        check(car.device.bondState == BluetoothDevice.BOND_BONDED)
        val socket = own(car.device.createRfcommSocketToServiceRecord(PROJECTION_SERVICE))
        socket.connect()
        WirelessSetup(socket.inputStream, socket.outputStream, phoneIdentity(context))
    },
    join = { offer ->
        val wifi = own(CarWifi(context) { end(WirelessProblem.WIFI_LOST) })
        // Never fall back to a default route or redirect unrelated traffic (maps, assistant) to the car.
        val network = wifi.join(offer)
        own(quickWifi(context))
        own(network.socketFactory.createSocket())
    },
)


/** One owner from the first blocking RFCOMM operation through the last projection byte. */
internal class WirelessAttempt(
    private val radio: WirelessAttempt.() -> WirelessSetup,
    private val join: suspend WirelessAttempt.(WirelessOffer) -> Socket,
    private val timeoutMillis: Long = SETUP_MILLIS,
) : Closeable {
    private val resources = mutableListOf<Closeable>()
    private var closed = false

    /** The car has everything it needs from Bluetooth, and so have we: from here on only the Wi-Fi socket matters. */
    private var radioDone = false
    @Volatile
    var problem: WirelessProblem? = null
        private set

    internal fun <T : Closeable> own(value: T): T {
        synchronized(resources) {
            if (!closed) {
                resources.add(value)
                return value
            }
        }
        value.close()
        throw IOException("Wireless setup ended")
    }

    suspend fun connect(owner: CoroutineScope, progress: (WirelessStage) -> Unit): WirelessPort {
        try {
            return withTimeout(timeoutMillis) {
                // Coroutine cancellation alone cannot interrupt an Android BluetoothSocket read or connect.
                val guard = Job(coroutineContext[Job])
                guard.invokeOnCompletion { cause ->
                    if (cause is TimeoutCancellationException) end(WirelessProblem.TIMEOUT)
                    else if (cause != null) close()
                }
                try {
                    progress(WirelessStage.BLUETOOTH)
                    val setup = withContext(Dispatchers.IO) { radio() }
                    // A car hangs up on a quiet phone, also while a person is still deciding here or in the car.
                    val pings = owner.launch(Dispatchers.IO) {
                        try {
                            setup.keepAlive()
                        } catch (_: IOException) {
                            // The reader notices too, and says what it means.
                        }
                    }
                    own(Closeable { pings.cancel() })
                    progress(WirelessStage.NEGOTIATING)
                    val offer = withContext(Dispatchers.IO) { setup.negotiate() }
                    // Keep answering the car while Android is waiting for the Wi-Fi approval dialog.
                    owner.launch(Dispatchers.IO) {
                        try {
                            setup.servePings()
                        } catch (_: Exception) {
                            // Rejection, restart or loss: never reuse a stale offer.
                        } finally {
                            pings.cancel()
                            if (!synchronized(resources) { radioDone }) end(WirelessProblem.RADIO_LOST)
                        }
                    }
                    progress(WirelessStage.WIFI)
                    val socket = withContext(Dispatchers.IO) {
                        val bound = try {
                            join(offer)
                        } catch (failure: IOException) {
                            setup.failed()
                            throw failure
                        }
                        setup.connected()
                        synchronized(resources) { radioDone = true }
                        bound
                    }
                    progress(WirelessStage.TCP)
                    withContext(Dispatchers.IO) {
                        socket.connect(InetSocketAddress(offer.address, offer.port), 8_000)
                        synchronized(resources) {
                            if (closed) throw IOException("Wireless setup ended")
                            WirelessPort(StreamTransport.of(socket))
                        }
                    }
                } finally {
                    guard.complete()
                }
            }
        } catch (failure: Throwable) {
            close()
            // Socket.close() can turn cancellation of a blocking read into EOF or an IOException.
            currentCoroutineContext().ensureActive()
            throw failure
        }
    }

    override fun close() = end(null)

    /** The first terminal cause wins; closing RFCOMM ourselves must not look like a radio loss. */
    internal fun end(cause: WirelessProblem?) {
        val release = synchronized(resources) {
            if (closed) return
            closed = true
            problem = cause
            resources.toList().also { resources.clear() }
        }
        for (resource in release.asReversed()) runCatching { resource.close() }
    }
}

/** The whole setup, the person's approval of the car's Wi-Fi included. */
internal const val SETUP_MILLIS = 90_000L

/** The same after a drop: Android remembers the approval, and nobody may be looking at the phone. */
internal const val RECONNECT_MILLIS = 45_000L

/**
 * The shared link controller takes the already-approved socket exactly once. A reconnect cannot reuse anything of it:
 * [renew] goes through the whole setup again.
 */
internal class WirelessPort(
    private var socket: StreamTransport?,
    private val renew: suspend () -> StreamTransport? = { null },
) : AccessoryPort {
    override val handoff = Mark.WIRELESS_HANDOFF
    override suspend fun requestPermission() = false
    override suspend fun open(): StreamTransport? = socket.also { socket = null }
    override suspend fun reopen(): StreamTransport? = renew()
    override val reopenWaitMillis = RECONNECT_MILLIS + 5_000
}

/**
 * One wireless car from its selection to the end: the first setup, and for each reconnect a new one after everything of
 * the last (Bluetooth, Wi-Fi request, socket) is closed. [create] gets the time a setup may take; [ready] false: the
 * phone cannot connect now, so an attempt fails at once.
 */
internal class WirelessConnection(
    private val owner: CoroutineScope,
    private val ready: () -> Boolean = { true },
    private val clock: MonotonicClock = MonotonicClock.SYSTEM,
    private val create: (timeoutMillis: Long) -> WirelessAttempt,
) : Closeable {
    private val lock = Any()
    private var current: WirelessAttempt? = null
    private var earlier: WirelessProblem? = null
    private var closed = false
    private var beganAt = 0L
    private var steps = emptyList<Pair<WirelessStage, Long>>()

    /** The latest setup, for the history: its steps so far and what ended it. */
    val facts: SetupFacts get() = synchronized(lock) { SetupFacts(steps, current?.problem) }

    /** Why the latest setup or its network ended by itself, or an earlier one if the latest does not say. */
    val problem: WirelessProblem? get() = synchronized(lock) { current?.problem ?: earlier }

    suspend fun connect(progress: (WirelessStage) -> Unit): WirelessPort {
        val first = next(SETUP_MILLIS).connect(owner) { note(it); progress(it) }
        note(WirelessStage.SESSION)
        return WirelessPort(first.open()) {
            if (!ready()) null
            else next(RECONNECT_MILLIS).connect(owner, ::note).open().also { note(WirelessStage.SESSION) }
        }
    }

    private fun note(stage: WirelessStage) = synchronized(lock) { steps = steps + (stage to clock.nowMillis() - beganAt) }

    private fun next(timeoutMillis: Long): WirelessAttempt {
        val old = synchronized(lock) { current }
        old?.close()
        val fresh = create(timeoutMillis)
        synchronized(lock) {
            if (closed) throw IOException("Wireless setup ended")
            earlier = old?.problem ?: earlier
            current = fresh
            beganAt = clock.nowMillis()
            steps = emptyList()
        }
        return fresh
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            current
        }?.close()
    }
}
