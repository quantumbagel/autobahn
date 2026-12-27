// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.wireless

import android.Manifest.permission
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.service.CarProjectionService
import dev.quantumbagel.autobahn.car.service.ForegroundOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class WirelessStage { IDLE, BLUETOOTH, NEGOTIATING, WIFI, TCP, SESSION }

enum class WirelessProblem { START_REFUSED, PERMISSION, BLUETOOTH_OFF, WIFI_OFF, TIMEOUT, RADIO_LOST, WIFI_LOST }

/** The one thing to put right first: without the permission the radios cannot even be used. */
internal fun obstacle(permitted: Boolean, bluetoothOn: Boolean, wifiOn: Boolean): WirelessProblem? = when {
    !permitted -> WirelessProblem.PERMISSION
    !bluetoothOn -> WirelessProblem.BLUETOOTH_OFF
    !wifiOn -> WirelessProblem.WIFI_OFF
    else -> null
}

data class WirelessStatus(
    val stage: WirelessStage,
    val failure: WirelessStage? = null,
    val problem: WirelessProblem? = null,
    /** Cumulative milliseconds since manual selection, not a device identifier or wall time. */
    val milestones: Map<WirelessStage, Long> = emptyMap(),
) {
    val active: Boolean get() = stage != WirelessStage.IDLE
}

/** A short-lived picker item. Neither the selection nor credentials belong in service intents or diagnostics. */
class PairedCar internal constructor(
    val name: String,
    val address: String,
    internal val device: BluetoothDevice,
    val projectionServiceSeen: Boolean,
)

/** Manual starts only. The private service consumes a selection once, never replays one after process death. */
object WirelessProjection {
    private val status = MutableStateFlow(WirelessStatus(WirelessStage.IDLE))
    val state: StateFlow<WirelessStatus> = status.asStateFlow()
    private var selectedAt = 0L
    private var pending: PairedCar? = null

    fun requiredPermissions(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= 31) add(permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) {
            add(permission.NEARBY_WIFI_DEVICES)
        } else {
            add(permission.ACCESS_COARSE_LOCATION)
            add(permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 37) add(permission.ACCESS_LOCAL_NETWORK)
    }.toTypedArray()

    internal fun permitted(context: Context) = requiredPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PERMISSION_GRANTED
    }

    /** What on this phone stands in the way of wireless right now, or null. */
    fun obstacle(context: Context): WirelessProblem? = obstacle(
        permitted(context),
        bluetoothOn = context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true,
        wifiOn = context.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled == true,
    )

    fun paired(context: Context): List<PairedCar> {
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(context, permission.BLUETOOTH_CONNECT) != PERMISSION_GRANTED
        ) throw SecurityException()
        val adapter = checkNotNull(context.getSystemService(BluetoothManager::class.java)?.adapter)
        check(adapter.isEnabled)
        return adapter.bondedDevices.map { device ->
            val seen = hasProjectionService(device.uuids.orEmpty().map { it.uuid })
            PairedCar(device.name.orEmpty(), device.address, device, seen)
        }.sortedWith(compareBy({ it.name }, { it.address }))
    }

    /** Cars that worked over wireless before, for a one-tap connection; see [KnownCars]. */
    fun known(context: Context): KnownCars = KnownCars.of(context)

    @MainThread
    fun start(context: Context, car: PairedCar): Boolean {
        if (state.value.active || CarProjection.state.value.link.isLive || !CarProjection.carModeAllowed() ||
            !permitted(context)
        ) return false
        pending = car
        selectedAt = SystemClock.elapsedRealtime()
        status.value = WirelessStatus(WirelessStage.BLUETOOTH)
        if (CarProjectionService.startWireless(context) is ForegroundOutcome.Started) return true
        finish(WirelessStage.BLUETOOTH, WirelessProblem.START_REFUSED)
        return false
    }

    @MainThread
    internal fun takeSelection(): PairedCar? = pending.also { pending = null }

    @MainThread
    internal fun advance(stage: WirelessStage) {
        val elapsed = SystemClock.elapsedRealtime() - selectedAt
        status.value = WirelessStatus(stage, milestones = status.value.milestones + (stage to elapsed))
    }

    @MainThread
    internal fun finish(failure: WirelessStage? = null, problem: WirelessProblem? = null) {
        pending = null
        val marks = if (failure == null) emptyMap() else status.value.milestones +
            (WirelessStage.IDLE to (SystemClock.elapsedRealtime() - selectedAt))
        status.value = WirelessStatus(WirelessStage.IDLE, failure, problem, marks)
    }
}
