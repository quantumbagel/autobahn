// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.quantumbagel.autobahn.carlink.CarKeysFor
import dev.quantumbagel.autobahn.carlink.CarProfiles
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where [CarDisplays] keeps one line of text per car. */
interface CarDisplayStore {
    var lastCar: String?
    fun all(): Map<String, String>

    /** Null removes it. */
    fun put(car: String, display: String?)
}

class SharedPreferencesCarDisplayStore(private val prefs: SharedPreferences) : CarDisplayStore {
    override var lastCar: String?
        get() = prefs.getString(LAST_CAR, null)
        set(value) = prefs.edit { putString(LAST_CAR, value) }

    override fun all(): Map<String, String> =
        prefs.all.filterKeys { it != LAST_CAR }.mapNotNull { (car, display) -> (display as? String)?.let { car to it } }.toMap()

    override fun put(car: String, display: String?) = prefs.edit {
        if (display == null) remove(car) else putString(car, display)
    }

    companion object {
        private const val LAST_CAR = "last_car"
        const val FILE: String = "autobahn-car-displays"
    }
}

/** One car that has connected: its per-car [key], and its display under the name the car gave itself. */
data class KnownCarDisplay(val key: String, val display: DisplayProfile) {
    /** Null: it gave none. */
    val name: String? get() = display.name.takeUnless { it == CarProfiles.NAME }
}

/** A result even when the phone has never connected to a car. */
class LastDisplay(val car: KnownCarDisplay?)

/**
 * Every car that has connected, with its display as it was the last time: the list of cars on the Car page. A
 * simulated car is nobody's. [open] runs on the first use.
 */
class CarDisplays(open: () -> CarDisplayStore) {
    private val store by lazy(open)
    private val known by lazy { store.all().mapNotNull { (key, text) -> read(text)?.let { key to it } }.toMap(LinkedHashMap()) }

    @Synchronized
    fun cars(): List<KnownCarDisplay> = known.map { (key, display) -> KnownCarDisplay(key, display) }.sortedBy { it.display.name }

    private val previous = MutableStateFlow<LastDisplay?>(null)
    val lastDisplay = previous.asStateFlow()

    /** Older installs may have one known display but no saved order. */
    private fun publishLast() {
        val key = store.lastCar?.takeIf { it in known } ?: known.keys.singleOrNull()
        previous.value = LastDisplay(key?.let { KnownCarDisplay(it, known.getValue(it)) })
    }

    /** The car whose picture was up last since Autobahn started, also a simulated one. */
    @Volatile
    var latest: String? = null
        private set

    @Synchronized
    fun follow(car: CarStatus) {
        // The first emission loads the saved display on the editor worker, even without a car.
        if (previous.value == null) publishLast()
        val picture = car.profile ?: return
        if (!car.projecting) return
        val key = CarKeysFor.preferences(car.identity, picture)
        latest = key
        if (car.simulated) return
        val display = picture.copy(name = car.carName?.takeIf { it.isNotBlank() } ?: known[key]?.name ?: CarProfiles.NAME)
        if (previous.value?.car?.key == key && known[key] == display) return
        if (known[key] != display) {
            known[key] = display
            store.put(key, write(display))
        }
        store.lastCar = key
        publishLast()
    }

    /** The session of a car that was forgotten after it. What it said of itself is still there and must not bring it back. */
    @Volatile
    var forgottenSession: Int? = null
        private set

    /** The car is not the person's any more. It is known again if it connects. [session]: the last one, if it was this car's. */
    @Synchronized
    fun forget(key: String?, session: Int?) {
        if (session != null) forgottenSession = session
        if (latest == key) latest = null
        if (key != null && store.lastCar == key) store.lastCar = null
        if (key != null && known.remove(key) != null) store.put(key, null)
        publishLast()
    }

    private fun write(d: DisplayProfile) =
        "${d.widthPx}x${d.heightPx}@${d.densityDpi}${if (d.driverOnRight) RIGHT else ""} ${d.name}"

    private fun read(text: String): DisplayProfile? {
        val m = FORM.matchEntire(text) ?: return null
        val (width, height, density, right, name) = m.destructured
        return DisplayProfile(name, width.toInt(), height.toInt(), density.toInt(), driverOnRight = right.isNotEmpty())
    }

    private companion object {
        val FORM = Regex("""([1-9]\d{0,4})x([1-9]\d{0,4})@([1-9]\d{0,3})(r?) (.+)""")

        /** After the density of a car whose driver sits on the right. */
        const val RIGHT = "r"
    }
}
