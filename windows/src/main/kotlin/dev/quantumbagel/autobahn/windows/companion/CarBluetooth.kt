// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Keeps music off the car's Bluetooth while the apps' sound goes there with the picture. A car that hears of a player over
 * both pauses it: a Honda Accord of 2026 did so within a tenth of a second, every time. Calls stay on Bluetooth.
 *
 * It's the switch for audio in Android's Bluetooth settings, which outlives this process. So what was switched off is noted
 * first and switched on again later, also by the next companion. What the person switched off stays off.
 */
internal class CarBluetooth(private val android: Android, private val log: (String) -> Unit) {
    interface Android {
        /** Null: not paired, or Android doesn't say. */
        fun musicAllowed(address: String): Boolean?
        fun allowMusic(address: String, allowed: Boolean): Boolean
        var note: String?
    }

    /** Any thread but the main one. */
    @Synchronized
    fun quiet(address: String) = attempt {
        if (android.note == address) return@attempt
        giveBack()
        if (android.musicAllowed(address) != true) return@attempt
        android.note = address
        if (android.allowMusic(address, false)) log("music leaves the car's Bluetooth") else android.note = null
    }

    @Synchronized
    fun restore() = attempt(::giveBack)

    private fun giveBack() {
        val address = android.note ?: return
        when (android.musicAllowed(address)) {
            // Bluetooth is off or doesn't answer: the note stays for the next time.
            null -> return
            false -> if (!android.allowMusic(address, true)) return
            true -> Unit
        }
        android.note = null
        log("music may use the car's Bluetooth again")
    }

    private fun attempt(block: () -> Unit) = try {
        block()
    } catch (e: Exception) {
        log("the car's Bluetooth: ${e.javaClass.simpleName}")
    } catch (e: LinkageError) {
        log("the car's Bluetooth: ${e.javaClass.simpleName}")
    }

    /** The profile for music, through calls that only the system and the shell may make. */
    class System(private val context: Context, private val file: File = File("/data/local/tmp/autobahn-car-bluetooth")) : Android {
        @delegate:SuppressLint("BlockedPrivateApi") // Blocked for apps. The companion is a process of the shell.
        private val adapter: BluetoothAdapter? by lazy {
            try {
                Class.forName("android.app.ActivityThread").getDeclaredMethod("initializeMainlineModules").apply { isAccessible = true }.invoke(null)
            } catch (_: ReflectiveOperationException) {
                // Done already, or not needed on this version.
            }
            context.getSystemService(BluetoothManager::class.java)?.adapter
        }

        override var note: String?
            get() = file.takeIf { it.exists() }?.readText()?.trim()?.takeIf(ADDRESS::matches)
            set(value) = if (value == null) file.delete().let { } else file.writeText(value)

        override fun musicAllowed(address: String): Boolean? = withMusic(address) { profile, device ->
            when (call(profile, "getConnectionPolicy", arrayOf(BluetoothDevice::class.java), device) as Int) {
                FORBIDDEN -> false
                ALLOWED -> true
                else -> null
            }
        }

        override fun allowMusic(address: String, allowed: Boolean): Boolean = withMusic(address) { profile, device ->
            val types = arrayOf(BluetoothDevice::class.java, Int::class.java)
            call(profile, "setConnectionPolicy", types, device, if (allowed) ALLOWED else FORBIDDEN) as Boolean
        } == true

        @Suppress("MissingPermission") // The shell has it.
        private fun <T> withMusic(address: String, block: (BluetoothProfile, BluetoothDevice) -> T): T? {
            val bluetooth = adapter?.takeIf { it.isEnabled } ?: return null
            val device = bluetooth.bondedDevices.firstOrNull { it.address == address } ?: return null
            val answer = ArrayBlockingQueue<BluetoothProfile>(1)
            val listener = object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    answer.offer(proxy)
                }

                override fun onServiceDisconnected(profile: Int) = Unit
            }
            if (!bluetooth.getProfileProxy(context, listener, BluetoothProfile.A2DP)) return null
            val profile = answer.poll(3, TimeUnit.SECONDS) ?: return null
            return try {
                block(profile, device)
            } finally {
                bluetooth.closeProfileProxy(BluetoothProfile.A2DP, profile)
            }
        }

        private fun call(on: Any, name: String, types: Array<Class<*>>, vararg args: Any): Any? = try {
            on.javaClass.getMethod(name, *types).apply { isAccessible = true }.invoke(on, *args)
        } catch (e: InvocationTargetException) {
            throw e.cause ?: e
        }

        private companion object {
            /** `BluetoothProfile.CONNECTION_POLICY_*`. */
            const val FORBIDDEN = 0
            const val ALLOWED = 100
        }
    }

    companion object {
        val ADDRESS = Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}")
    }
}
