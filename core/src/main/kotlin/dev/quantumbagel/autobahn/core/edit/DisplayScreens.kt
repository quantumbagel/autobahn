// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.store.CarScreenStores
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.LoadReport
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.store.SharedNamesStore
import java.io.IOException

/**
 * A current layout for the phone and one for each car, each with its own editor, unsaved changes and Undo.
 *
 * | Kept per display                                    | The same on all of them |
 * | --------------------------------------------------- | ----------------------- |
 * | the layout on screen, which saved one it came from, | the saved layouts       |
 * | the rail with its pins, full screen, unsaved        | the theme, except day   |
 * | changes, history and Undo                           | or night, see [open]    |
 *
 * The shared things live in the phone's store. An edit made on a car that changes the theme is therefore carried out by
 * the [phone]'s editor, and the car's Undo right after it takes back that edit and not an older one of the car's layout. A
 * saved layout that is renamed or deleted on one display is followed by all, also by a car that is not connected, whether
 * the edit came through [submit] or straight to a display's editor.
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

    /** Day or night as a car had it, until somebody chooses again on the phone. */
    private val modes = HashMap<String, ThemeMode>()
    private var phoneTheme = phone.live.theme
    private val reports = HashMap<String, LoadReport.Recovered>()

    /** What each open car last changed that is the phone's: the revision its Undo takes back there. */
    private val lookChanges = HashMap<String, Long>()

    init {
        phone.committed = { op, names ->
            val theme = phone.live.theme
            // Choosing the mode the phone has already is a choice too: the car has another one.
            if (theme.mode != phoneTheme.mode || (op is EditOp.SetTheme && theme == phoneTheme)) modes.clear()
            phoneTheme = theme
            followed(phone, renamed(op, names))
        }
    }

    /**
     * The editor of [car]'s display, from when it connects until [close]. [first] is what a car without a layout of its own
     * starts with: the layout chosen for it, or the phone's as it is. [mode] is day or night as this car had it, or null
     * for the phone's. Nothing of the phone's is touched. Throws [IOException] when the car's screen cannot be kept, as
     * opening the phone's does; with [kept] false it lasts until [close] and nothing is read or written.
     */
    fun open(
        car: String, mode: ThemeMode? = null, kept: Boolean = true, first: () -> ScreenDocument = { phone.live },
    ): ScreenEditor = cars.getOrPut(car) {
        val start = { first().copy(revision = 1, fullscreen = null) }
        val own = if (kept) stores.open(car, start) else InMemoryScreenStore(start(), clock)
        ((own as? FileScreenStore)?.loadReport as? LoadReport.Recovered)?.let { reports[car] = it }
        if (mode == null) modes.remove(car) else modes[car] = mode
        editorFor(car, SharedNamesStore(own, phoneStore)) { look(car) }.also { editor ->
            editor.committed = { op, names -> followed(editor, renamed(op, names)) }
        }
    }

    /** What was used instead when [car]'s file could not be read as it was opened; null when it could. */
    fun recovered(car: String): LoadReport.Recovered? = reports[car]

    private fun look(car: String): ThemeRef =
        phone.live.theme.let { theme -> modes[car]?.let { theme.copy(mode = it) } ?: theme }

    /** Whether [EditOp.Undo] has something to take back on [car]'s display, or on the phone's when null. */
    fun undoAvailable(car: String?): Boolean =
        if (car == null) phone.undoAvailable else cars[car]?.undoAvailable == true || undoesLook(car)

    private fun undoesLook(car: String): Boolean =
        cars[car]?.hasUnsavedChanges == false && lookChanges[car] == phone.live.revision && phone.undoAvailable

    /** [car] disconnected: what it showed is saved for the next time, and its unsaved changes with it. */
    fun close(car: String) {
        val editor = cars.remove(car) ?: return
        editor.committed = null
        reports.remove(car)
        lookChanges.remove(car)
        modes.remove(car)
        if (editor.hasUnsavedChanges) {
            editor.submit(EditRequest("close-$car-${editor.live.revision}", EditSource.SYSTEM, editor.live.revision, EditOp.Save))
        }
    }

    /** The car is gone for good, with its layout. */
    fun forget(car: String) {
        cars.remove(car)?.committed = null
        lookChanges.remove(car)
        modes.remove(car)
        stores.forget(car)
    }

    /**
     * Carries out [request] for the display of [car], or of the phone when null. Its base revision is the one that display
     * shows. Every display that shares what it changed has followed when this returns.
     */
    fun submit(car: String?, request: EditRequest): EditResult {
        val own = if (car == null) phone else checkNotNull(cars[car]) { "$car is not open" }
        val undoesLook = car != null && request.op == EditOp.Undo && undoesLook(car)
        val onPhone = car != null && (undoesLook || request.op is EditOp.SetTheme)
        val editor = if (onPhone) phone else own
        if (onPhone && request.baseRevision != own.live.revision) {
            // Judged by the display it was made on: the phone's numbers mean nothing to a car.
            return EditResult.Rejected(request.requestId, Stage.REVISION, "Your layout changed in the meantime. Check it and try again.")
        }
        val result = editor.submit(
            if (onPhone) request.copy(baseRevision = phone.live.revision, op = withoutOwnMode(car, request.op)) else request,
        )
        if (result is EditResult.Committed && car != null) {
            if (onPhone && !undoesLook) lookChanges[car] = phone.live.revision else lookChanges.remove(car)
        }
        return result
    }

    /** An accent or a wallpaper picked while [car]'s look is shown leaves day or night out of it: that one is the car's. */
    private fun withoutOwnMode(car: String?, op: EditOp): EditOp {
        if (car == null || op !is EditOp.SetTheme || car !in modes) return op
        val shown = look(car)
        return if (op.theme.mode != shown.mode || op.theme == shown) op
        else EditOp.SetTheme(op.theme.copy(mode = phone.live.theme.mode))
    }

    /**
     * Day or night on the display of [car] alone, or of the phone when null: for an automation, which is about one display.
     * Nobody chose a look for all of them, so an open car keeps the one it has when it is the phone's that changes. The
     * car's is not an edit and has no Undo; like the one it was opened with, it lasts until somebody chooses on the phone.
     * What was refused, or null when it is so now.
     */
    fun setMode(car: String?, mode: ThemeMode, requestId: String): EditResult.Rejected? {
        if (car != null) {
            val editor = checkNotNull(cars[car]) { "$car is not open" }
            modes[car] = mode
            editor.follow()
            return null
        }
        val theirs = cars.keys.associateWith { look(it).mode }
        val op = EditOp.SetTheme(phone.live.theme.copy(mode = mode))
        val result = phone.submit(EditRequest(requestId, EditSource.AUTOMATION, phone.live.revision, op))
        if (result is EditResult.Rejected) return result
        modes += theirs
        cars.values.forEach { it.follow() }
        return null
    }

    private fun followed(from: ScreenEditor, change: NamedChange?) {
        (cars.values + phone).filter { it !== from }.forEach { it.follow(change) }
        if (change == null) return
        for (car in stores.cars() - cars.keys) {
            // Nobody looks at this one now. Its editor only lives as long as it takes to follow.
            try {
                editorFor(car, SharedNamesStore(stores.open(car) { phone.live }, phoneStore)) { look(car) }.follow(change)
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
