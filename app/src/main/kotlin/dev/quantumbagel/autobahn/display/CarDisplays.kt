// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.quantumbagel.autobahn.carlink.CarKeysFor
import dev.quantumbagel.autobahn.carlink.CarProfiles
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile

/** Where [CarDisplays] keeps one line of text per car. */
interface CarDisplayStore {
    fun all(): Map<String, String>

    /** Null removes it. */
    fun put(car: String, display: String?)
}

class SharedPreferencesCarDisplayStore(private val prefs: SharedPreferences) : CarDisplayStore {
    override fun all(): Map<String, String> =
        prefs.all.mapNotNull { (car, display) -> (display as? String)?.let { car to it } }.toMap()

    override fun put(car: String, display: String?) = prefs.edit {
        if (display == null) remove(car) else putString(car, display)
    }

    companion object {
        const val FILE: String = "autobahn-car-displays"
    }
}

/** One car that has connected: its per-car [key], and its display under the name the car gave itself. */
data class KnownCarDisplay(val key: String, val display: DisplayProfile)

/**
 * The display of every car that has connected, as it was the last time. These are displays the person really has, so a
 * layout must keep fitting them after the car is gone. A simulated car is nobody's. [open] runs on the first use.
 */
class CarDisplays(open: () -> CarDisplayStore) {
    private val store by lazy(open)
    private val known by lazy { store.all().mapNotNull { (key, text) -> read(text)?.let { key to it } }.toMap(LinkedHashMap()) }

    @Synchronized
    fun cars(): List<KnownCarDisplay> = known.map { (key, display) -> KnownCarDisplay(key, display) }.sortedBy { it.display.name }

    fun all(): List<DisplayProfile> = cars().map { it.display }

    @Synchronized
    fun follow(car: CarStatus) {
        val picture = car.profile ?: return
        if (!car.projecting || car.simulated) return
        val key = CarKeysFor.preferences(car.identity, picture)
        val display = picture.copy(name = car.carName?.takeIf { it.isNotBlank() } ?: known[key]?.name ?: CarProfiles.NAME)
        if (known[key] == display) return
        known[key] = display
        store.put(key, write(display))
    }

    /** The car is not the person's any more: layouts need not fit it. It is known again if it connects. */
    @Synchronized
    fun forget(key: String) {
        if (known.remove(key) != null) store.put(key, null)
    }

    // An earlier build that reads the mark takes the display for unreadable, and knows it again when the car connects.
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
