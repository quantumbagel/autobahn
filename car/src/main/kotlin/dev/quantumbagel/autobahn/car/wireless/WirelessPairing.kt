// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.wireless

import android.Manifest.permission
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.UUID

internal val PROJECTION_SERVICE = UUID.fromString("4de17a00-52cb-11e6-bdf4-0800200c9a66")
private val REVERSED_SERVICE = UUID.fromString("669a0c20-0008-f4bd-e611-cb52007ae14d")

/** Some Bluetooth stacks report the UUID in reverse byte order. Never gate a connection on the cache. */
internal fun hasProjectionService(ids: List<UUID>) = ids.any { it == PROJECTION_SERVICE || it == REVERSED_SERVICE }

/**
 * Optional pairing experiment for receivers that classify the mobile device by SDP. Not a standard
 * Android Auto phone profile. Android ties the SDP record to a secure server socket; we never accept
 * inbound sessions. WPP still dials the explicitly selected bonded car, after this record is gone.
 */
suspend fun withWirelessPairing(context: Context, settings: suspend () -> Unit): Boolean = withContext(Dispatchers.IO) {
    val adapter = checkNotNull(context.getSystemService(BluetoothManager::class.java)?.adapter)
    pairingWindow(register = { id ->
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(context, permission.BLUETOOTH_CONNECT) != PERMISSION_GRANTED
        ) throw SecurityException()
        check(adapter.isEnabled)
        adapter.listenUsingRfcommWithServiceRecord("Autobahn Wireless", id)
    }) {
        withContext(Dispatchers.Main.immediate) { settings() }
    }
}

// Acquire and release on the same side of the dispatcher switch, including cancelled UI handoffs.
internal suspend fun pairingWindow(register: (UUID) -> Closeable, settings: suspend () -> Unit): Boolean =
    register(PROJECTION_SERVICE).use {
        withTimeoutOrNull(120_000L) {
            settings()
            true
        } ?: false
    }
