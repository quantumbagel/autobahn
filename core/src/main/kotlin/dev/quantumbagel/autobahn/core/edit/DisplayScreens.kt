// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.store.CarScreenStores
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.LoadReport
import dev.quantumbagel.autobahn.core.store.ScreenStore
import java.io.IOException

/**
 * A current layout for the phone and one for each car, each with its own editor and Undo.
 *
 * The windows, the sets, the rail, full screen, history and Undo are kept per display. The theme is the same on all of them: it
 * lives in the phone's store and is changed there only, and the cars follow, whether the edit came through [submit] or straight
 * to the phone's editor.
 *
 * Like [ScreenEditor], use it from one thread.
 *
 * @param editorFor an editor on a store, with the host's checks and the display it is for, and its `look`.
 */
class DisplayScreens(
    val phone: ScreenEditor,
    private val stores: CarScreenStores,
    private val clock: Clock = Clock.SYSTEM,
    private val editorFor: (car: String, store: ScreenStore, look: () -> ThemeRef) -> ScreenEditor,
) {
    private val cars = LinkedHashMap<String, ScreenEditor>()
    private val reports = HashMap<String, LoadReport.Recovered>()

    init {
        phone.committed = { cars.values.forEach { it.follow() } }
    }

    /**
     * The editor of [car]'s display, from when it connects until [close]. [first] is what a car without a layout of its own
     * starts with. Nothing of the phone's is touched. Throws [IOException] when the car's screen cannot be kept, as
     * opening the phone's does; with [kept] false it lasts until [close] and nothing is read or written.
     */
    fun open(car: String, kept: Boolean = true, first: () -> ScreenDocument): ScreenEditor = cars.getOrPut(car) {
        val start = { first().copy(revision = 1, fullscreen = null) }
        val own = if (kept) stores.open(car, start) else InMemoryScreenStore(start(), clock)
        ((own as? FileScreenStore)?.loadReport as? LoadReport.Recovered)?.let { reports[car] = it }
        editorFor(car, own, ::look)
    }

    /** What was used instead when [car]'s file could not be read as it was opened; null when it could. */
    fun recovered(car: String): LoadReport.Recovered? = reports[car]

    private fun look(): ThemeRef = phone.live.theme

    /** Whether [EditOp.Undo] has something to take back on [car]'s display, or on the phone's when null. */
    fun undoAvailable(car: String?): Boolean = if (car == null) phone.undoAvailable else cars[car]?.undoAvailable == true

    /** [car] disconnected. What it showed is there the next time. */
    fun close(car: String) {
        if (cars.remove(car) != null) reports.remove(car)
    }

    /** The car is gone for good, with its layout. */
    fun forget(car: String) {
        cars.remove(car)
        stores.forget(car)
    }

    /**
     * Carries out [request] for the display of [car], or of the phone when null. Its base revision is the one that display
     * shows. Every display that shares what it changed has followed when this returns.
     */
    fun submit(car: String?, request: EditRequest): EditResult =
        (if (car == null) phone else checkNotNull(cars[car]) { "$car is not open" }).submit(request)
}
