// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.PaneSlot
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.changedFrom
import dev.quantumbagel.autobahn.panes.AppPaneContext
import dev.quantumbagel.autobahn.panes.AppPaneSlot
import kotlinx.coroutines.CoroutineScope

internal fun List<String>.hasLayoutNamed(input: String): Boolean {
    val name = ScreenNames.normalize(input) ?: return false
    return any { ScreenNames.same(it, name) }
}

/** The driving decision as Home shows it. [summary] is the policy's own sentence. */
data class DriveStatus(
    val restricted: Boolean,
    val summary: String,
    val simulated: Boolean,
    /** Always false: driving state restricts nothing. [restricted] and [summary] still describe the real decision. */
    val homeRestricted: Boolean = false,
)

/**
 * The window that is open but off screen. [app] is its running attempt when it is an app window: the same number and
 * generation as before it was minimized, which is what keeps the app's task.
 */
data class MinimizedWindow(val pane: PaneId, val content: PaneContent, val app: AppPaneSlot? = null)

/**
 * Where each minimized window belongs on [profile]: the cell it had, and gets back when it is restored. `:windows` closes an app whose view leaves the composition, so a host that runs app windows live keeps them
 * composed under their pane ids at exactly this size, off screen and without input; another size would resize the app.
 */
fun ScreenDocument.minimizedSlots(solver: LayoutSolver, profile: DisplayProfile): List<PaneSlot> {
    // Each as the next one to come back, while the others are still away.
    return layout.minimizedPanes.mapNotNull { pane ->
        solver.solve(copy(layout = layout.restoring(pane), fullscreen = null), profile).pane(pane)
    }
}

/**
 * Undo on the edge, for a few seconds after something opened, closed or changed place: from revision [at], which is on screen, back to
 * [before]. Sizes and going to another set are not offered, and any other change ends it.
 */
data class UndoOffer(val before: Long, val at: Long)

/**
 * Everything one display draws, immutable: there is one of these for the phone and one for the car. [document] is the live
 * document of that display's editor. On the phone it is null only before the store has been read, which happens before
 * anything optional starts, and it is the car's while the phone arranges for the connected car. On the car it is null while
 * no car is connected.
 */
data class HomeUiState(
    val profile: DisplayProfile,
    val ready: Boolean = false,
    val document: ScreenDocument? = null,
    val editing: Boolean = false,
    val swapSource: PaneId? = null,
    val sheet: Sheet? = null,
    /**
     * Which display [sheet] was opened from, and so is drawn on: the car display (true) or the phone. A sheet opened
     * on the phone never covers the car display, and the other way round.
     */
    val sheetOnCar: Boolean = false,
    /** Which display edit mode was entered from: only that one draws the editing controls. */
    val editingOnCar: Boolean = false,
    val notice: Notice? = null,
    val storeNotice: Notice? = null,
    val undoAvailable: Boolean = false,
    /** What can be taken back on the edge at this moment. */
    val offer: UndoOffer? = null,
    val unsaved: Boolean = false,
    val savedScreens: List<NamedScreen> = emptyList(),
    val drive: DriveStatus = DriveStatus(restricted = false, summary = "", simulated = false),
    val pinCandidates: List<LaunchableApp>? = null,
    /** Every app pane on the live screen, with its `:windows` id and current attempt. */
    val appPanes: Map<PaneId, dev.quantumbagel.autobahn.panes.AppPaneSlot> = emptyMap(),
    /** The app pane holding keyboard focus, or null. */
    val focusedApp: PaneId? = null,
    /**
     * Whether a hosted app may be operated now (`:vehicle`'s gate for arbitrary app interaction), as last published.
     * False until the first decision arrives. Panes do not rely on it for input: `:windows` asks the live gate at
     * every event (`AppInteractionGate`); this is for what the screen says.
     */
    val appInteraction: Boolean = false,
    /** Whether App windows mode is on (apps can run in panes). */
    val appWindowsOn: Boolean = false,
    /** The car picture is composed ([AppPaneIntent.Host]). */
    val appsOnCar: Boolean = false,
    /**
     * On the phone: the windows whose app is in the car's layout too, and so runs there while there is a car picture. Null
     * while the phone draws the car's own layout: then every app is there.
     */
    val appsElsewhere: Set<PaneId>? = emptySet(),
    /** The car this is the display of, by its per-car key; null on the phone and while no car is connected. */
    val carKey: String? = null,
    /** What edit mode arranges for (this phone unless the person picked a car). */
    val arranging: Arranging = Arranging(),
    /**
     * `:core`'s fit problems of the live screen on this device's own display (after a rotation, a smaller window or
     * an imported screen), so Home can say why panes are cramped; empty when it fits.
     */
    val displayProblems: List<String> = emptyList(),
    /** Ancestors on this display only, nearest last. Close and Home discard the whole path. */
    val sheetParents: List<Sheet> = emptyList(),
) {
    /** Only a drill-down adds a level. A different rail action replaces the current path. */
    internal fun parentsFor(next: Sheet): List<Sheet> {
        val current = sheet ?: return emptyList()
        if (current == next) return sheetParents
        val nested = when (current) {
            Sheet.HomeMenu -> next == Sheet.Screens || next == Sheet.AssistantOff ||
                next is Sheet.PlaceApp || next is Sheet.OpenOnPhone || next is Sheet.WindowOptions
            Sheet.EditTools -> next == Sheet.Screens || next == Sheet.PinPicker || next == Sheet.EditingFor ||
                next is Sheet.ContentPicker
            Sheet.Screens -> next == Sheet.SaveAs || next is Sheet.RenameLayout || next == Sheet.RecentApps ||
                next is Sheet.WindowOptions
            Sheet.RecentApps -> next is Sheet.WindowOptions
            is Sheet.WindowOptions -> next is Sheet.PlaceApp && next.packageName == current.app.packageName
            is Sheet.ContentPicker -> next is Sheet.PickerApps && next.pane == current.pane ||
                next is Sheet.TileSettings && next.pane == current.pane && next.tileId != null
            else -> false
        }
        return if (nested) sheetParents + current else emptyList()
    }

    internal fun withoutSheets() = copy(sheet = null, sheetParents = emptyList())
    val namedScreens: List<String> get() = savedScreens.map { it.name }

    /** The saved layout on screen when it was changed since it was saved ([EditIntent.UpdateScreen], [EditIntent.RevertScreen]). */
    val changedLayout: String? get() = document?.changedFrom(savedScreens)?.name

    /** The minimized windows, the latest first, to offer [EditIntent.RestorePane] for (Overview, the window menu, Apps, a pin). */
    val minimizedWindows: List<MinimizedWindow>
        get() {
            val layout = document?.layout ?: return emptyList()
            return layout.minimizedPanes.mapNotNull { pane ->
                layout.content(pane)?.let { MinimizedWindow(pane, it, appPanes[pane]) }
            }
        }

    /** The one minimized last. */
    val minimized: MinimizedWindow? get() = minimizedWindows.firstOrNull()

    /**
     * App panes as the phone ([onPhone]) or the car picture draws them. The car picture always binds its app panes
     * (the same generation, so `:windows` hands a running app over to it). An app that is in both layouts the phone binds
     * meanwhile only where it was already showing it ([AppPanePresenter.render]'s `boundHere`): a phone view that let go
     * first would close the pane, and one that binds later would pull the app back from the car.
     */
    fun appContext(onPhone: Boolean): AppPaneContext = AppPaneContext(
        appPanes, appWindowsOn, appInteraction,
        liveHere = !onPhone || appsElsewhere != null,
        elsewhere = if (onPhone && appsOnCar) appsElsewhere.orEmpty() else emptySet(),
        onPhone = onPhone,
    )

    /** The app of [pane] runs on the other display than this state's own ([onCar]). */
    fun runsElsewhere(pane: PaneId, onCar: Boolean): Boolean =
        appContext(onPhone = !onCar).let { !it.liveHere || pane in it.elsewhere }

    /**
     * What the rail shows besides its items. Back does something when there is a step to take back: a sheet, an edit,
     * a swap, a window in front, an app with focus, or Talk open on this surface ([talkOpen]). A pinned app is marked
     * while it is in a window and while that window is in front; one that is no longer installed is dimmed (known
     * once the apps were listed).
     */
    /** The sheet as the car display ([onCar]) or the phone shows it: only the one it was opened from. */
    fun sheetFor(onCar: Boolean): Sheet? = sheet?.takeIf { sheetOnCar == onCar }

    /** Whether the car display ([onCar]) or the phone draws the editing controls: the one edit mode was entered from. */
    fun editingOn(onCar: Boolean): Boolean = editing && editingOnCar == onCar

    fun railStatus(talkOpen: Boolean, onCar: Boolean = false): dev.quantumbagel.autobahn.render.RailStatus {
        val doc = document
        val apps = doc?.layout?.panes.orEmpty().mapNotNull { p ->
            val app = p.content as? dev.quantumbagel.autobahn.core.screen.PaneContent.App ?: return@mapNotNull null
            if (app.mode != dev.quantumbagel.autobahn.core.screen.HostingMode.EMBEDDED) return@mapNotNull null
            app.packageName to when {
                p.id == doc?.fullscreen -> RailAppState.FRONT
                doc?.layout?.isMinimized(p.id) == true -> RailAppState.MINIMIZED
                else -> RailAppState.IN_WINDOW
            }
        }.toMap()
        val installed = pinCandidates?.map { it.packageName }?.toSet()
        val unavailable = if (installed == null) emptySet() else
            doc?.rail?.shortcuts.orEmpty().map { it.packageName }.filter { it !in installed }.toSet()
        return dev.quantumbagel.autobahn.render.RailStatus(
            canGoBack = talkOpen || sheetFor(onCar) != null || editingOn(onCar) || doc?.fullscreen != null ||
                    focusedApp != null,
            homeOpen = sheetFor(onCar) != null,
            talkOpen = talkOpen,
            apps = apps,
            unavailable = unavailable,
        )
    }
}

/**
 * "Arrange for" while editing. [profile] is the display Home draws and plans on (null: this phone as it is). [own] is
 * whether that display's shape has an arrangement of its own; if not, [sharesWith] is the shape whose arrangement it
 * shows (and changes when edited). [problems] are `:core`'s fit problems of the live screen on that display.
 * [connected] is the car display there is now, if any.
 */
data class Arranging(
    val target: ArrangeTarget = ArrangeTarget.THIS_PHONE,
    val profile: DisplayProfile? = null,
    val shape: dev.quantumbagel.autobahn.core.screen.DisplayShape? = null,
    val own: Boolean = true,
    val sharesWith: dev.quantumbagel.autobahn.core.screen.DisplayShape? = null,
    val problems: List<String> = emptyList(),
    val connected: DisplayProfile? = null,
) {
    /**
     * The car being arranged is gone or has another size now. It stays drawn as it was and window edits are declined,
     * until it is back or the person picks a display: an edit never moves to a display it was not made on.
     */
    val lost: Boolean
        get() = target == ArrangeTarget.CONNECTED_CAR && (connected == null || profile == null || !connected.sameSize(profile))

    /** What can be picked: the connected car only while there is one. */
    val targets: List<ArrangeTarget>
        get() = ArrangeTarget.entries.filter { it != ArrangeTarget.CONNECTED_CAR || connected != null || target == it }
}

/** The same picture, whatever it is called. */
internal fun DisplayProfile.sameSize(other: DisplayProfile): Boolean =
    widthPx == other.widthPx && heightPx == other.heightPx && densityDpi == other.densityDpi

/** Something Home starts only after the saved layout has been published (tickers, feeds, later: media, maps). */
fun interface OptionalService {
    fun start(scope: CoroutineScope)
}
