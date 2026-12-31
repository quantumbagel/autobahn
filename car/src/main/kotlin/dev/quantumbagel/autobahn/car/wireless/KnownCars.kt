// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.wireless

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A car that showed our picture over wireless before. [address] is its Bluetooth address: it stays in this phone's
 * private storage and belongs in no log, history, export or backup.
 */
data class KnownCar(val address: String, val name: String, val lastUsedAt: Long) {
    override fun toString(): String = "KnownCar(redacted)"
}

/** The cars to offer "Connect to …" for, newest first. Nothing here ever connects by itself. */
class KnownCars internal constructor(private val store: Store, private val now: () -> Long = System::currentTimeMillis) {
    internal interface Store {
        fun read(): Map<String, String>
        fun write(address: String, value: String?)
    }

    private val _cars = MutableStateFlow<List<KnownCar>>(emptyList())

    /** Empty until [load] has run once. */
    val cars: StateFlow<List<KnownCar>> = _cars.asStateFlow()

    /** Reads the stored cars. Touches the disk the first time: call off the main thread. */
    @Synchronized
    fun load() {
        _cars.value = store.read().mapNotNull { (address, value) -> decode(address, value) }.sortedByDescending { it.lastUsedAt }
    }

    /** The car at [address] works over wireless. Keeps the newest [LIMIT] cars. */
    @Synchronized
    fun remember(address: String, name: String) {
        load()
        store.write(address, "${now()}|${clean(name)}")
        _cars.value.filter { it.address != address }.drop(LIMIT - 1).forEach { store.write(it.address, null) }
        load()
    }

    @Synchronized
    fun forget(address: String) {
        store.write(address, null)
        load()
    }

    /** Every car called [name]. Two of a kind differ in nothing else that people see. */
    @Synchronized
    fun forgetNamed(name: String) {
        load()
        _cars.value.filter { it.name == clean(name) }.forEach { store.write(it.address, null) }
        load()
    }

    private fun clean(name: String) = name.filterNot(Char::isISOControl).trim().take(MAX_NAME)

    private fun decode(address: String, value: String): KnownCar? {
        val at = value.substringBefore('|', "").toLongOrNull() ?: return null
        return KnownCar(address, value.substringAfter('|'), at)
    }

    companion object {
        const val LIMIT: Int = 8
        private const val MAX_NAME = 64
        private const val FILE = "autobahn-known-cars"

        @Volatile
        private var instance: KnownCars? = null

        /** One list for the process: the service writes it, the phone's pages show it. Opens nothing until used. */
        fun of(context: Context): KnownCars = instance ?: synchronized(this) {
            instance ?: KnownCars(PreferencesStore(context.applicationContext)).also { instance = it }
        }
    }

    private class PreferencesStore(private val context: Context) : Store {
        private val prefs: SharedPreferences by lazy { context.getSharedPreferences(FILE, Context.MODE_PRIVATE) }

        override fun read(): Map<String, String> =
            prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

        override fun write(address: String, value: String?) = prefs.edit {
            if (value == null) remove(address) else putString(address, value)
        }
    }
}
