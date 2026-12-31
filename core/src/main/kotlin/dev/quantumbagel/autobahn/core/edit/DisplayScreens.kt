// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.store.CarScreenStores
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.LoadReport
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.store.SharedNamesStore
import java.io.IOException

/**
 * A current layout for the phone and one for each car, each with its own editor and Undo.
 *
 * | Kept per display                                    | The same on all of them |
 * | --------------------------------------------------- | ----------------------- |
 * | the layout on screen, which saved one it came from, | the saved layouts       |
 * | the rail, full screen, history and Undo             | the theme               |
 *
 * The shared things live in the phone's store, and the theme is changed there only. A saved layout that is renamed or deleted
 * on one display is followed by all, also by a car that is not connected, whether the edit came through [submit] or straight
 * to a display's editor.
 *
 * Like [ScreenEditor], use it from one thread.
 *
 * @param phoneStore the store [phone] was opened on.
 * @param editorFor an editor on a store, with the host's checks and the display it is for, and its `look`.
 */
class DisplayScreens(
    val phone: ScreenEditor,
    private val phoneStore: ScreenStore,
    private val stores: CarScreenStores,
    private val clock: Clock = Clock.SYSTEM,
    private val editorFor: (car: String, store: ScreenStore, look: () -> ThemeRef) -> ScreenEditor,
) {
    private val cars = LinkedHashMap<String, ScreenEditor>()
    private val reports = HashMap<String, LoadReport.Recovered>()

    init {
        phone.committed = { op, names -> followed(phone, renamed(op, names)) }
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
        editorFor(car, SharedNamesStore(own, phoneStore), ::look).also { editor ->
            editor.committed = { op, names -> followed(editor, renamed(op, names)) }
        }
    }

    /** What was used instead when [car]'s file could not be read as it was opened; null when it could. */
    fun recovered(car: String): LoadReport.Recovered? = reports[car]

    private fun look(): ThemeRef = phone.live.theme

    /** Whether [EditOp.Undo] has something to take back on [car]'s display, or on the phone's when null. */
    fun undoAvailable(car: String?): Boolean = if (car == null) phone.undoAvailable else cars[car]?.undoAvailable == true

    /** [car] disconnected. What it showed is there the next time. */
    fun close(car: String) {
        val editor = cars.remove(car) ?: return
        editor.committed = null
        reports.remove(car)
    }

    /** The car is gone for good, with its layout. */
    fun forget(car: String) {
        cars.remove(car)?.committed = null
        stores.forget(car)
    }

    /**
     * Carries out [request] for the display of [car], or of the phone when null. Its base revision is the one that display
     * shows. Every display that shares what it changed has followed when this returns.
     */
    fun submit(car: String?, request: EditRequest): EditResult =
        (if (car == null) phone else checkNotNull(cars[car]) { "$car is not open" }).submit(request)

    private fun followed(from: ScreenEditor, change: NamedChange?) {
        (cars.values + phone).filter { it !== from }.forEach { it.follow(change) }
        if (change == null) return
        for (car in stores.cars() - cars.keys) {
            // Nobody looks at this one now. Its editor only lives as long as it takes to follow.
            try {
                editorFor(car, SharedNamesStore(stores.open(car) { phone.live }, phoneStore), ::look).follow(change)
            } catch (e: IOException) {
                // It keeps a name that no saved layout has, which every reader treats as no name.
            }
        }
    }

    private fun renamed(op: EditOp, before: List<String>): NamedChange? = when (op) {
        is EditOp.RenameScreen -> NamedChange.Rename(
            before.first { ScreenNames.same(it, op.from) }, checkNotNull(ScreenNames.normalize(op.to)),
        )

        is EditOp.DeleteScreen -> NamedChange.Delete(op.name)
        else -> null
    }
}
