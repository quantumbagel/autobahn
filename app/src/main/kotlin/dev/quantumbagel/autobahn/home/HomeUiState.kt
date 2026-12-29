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
    val sheet: Sheet? = null,
    /**
     * Which display [sheet] was opened from, and so is drawn on: the car display (true) or the phone. A sheet opened
     * on the phone never covers the car display, and the other way round.
     */
    val sheetOnCar: Boolean = false,
    val notice: Notice? = null,
    val storeNotice: Notice? = null,
    val undoAvailable: Boolean = false,
    /** What can be taken back on the edge at this moment. */
    val offer: UndoOffer? = null,
    val unsaved: Boolean = false,
    val savedScreens: List<NamedScreen> = emptyList(),
    val drive: DriveStatus = DriveStatus(restricted = false, summary = "", simulated = false),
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
     * On the phone: the windows whose app is in the car's layout too, and so runs there while there is a car picture.
     */
    val appsElsewhere: Set<PaneId> = emptySet(),
    /** The car this is the display of, by its per-car key; null on the phone and while no car is connected. */
    val carKey: String? = null,
) {
    val namedScreens: List<String> get() = savedScreens.map { it.name }

    /**
     * App panes as the phone ([onPhone]) or the car picture draws them. The car picture always binds its app panes
     * (the same generation, so `:windows` hands a running app over to it). An app that is in both layouts the phone binds
     * meanwhile only where it was already showing it ([AppPanePresenter.render]'s `boundHere`): a phone view that let go
     * first would close the pane, and one that binds later would pull the app back from the car.
     */
    fun appContext(onPhone: Boolean): AppPaneContext = AppPaneContext(
        appPanes, appWindowsOn, appInteraction,
        liveHere = true,
        elsewhere = if (onPhone && appsOnCar) appsElsewhere else emptySet(),
        onPhone = onPhone,
    )

    /** The app of [pane] runs on the other display than this state's own ([onCar]). */
    fun runsElsewhere(pane: PaneId, onCar: Boolean): Boolean =
        appContext(onPhone = !onCar).let { !it.liveHere || pane in it.elsewhere }

    /** The sheet as the car display ([onCar]) or the phone shows it: only the one it was opened from. */
    fun sheetFor(onCar: Boolean): Sheet? = sheet?.takeIf { sheetOnCar == onCar }

}

/** The same picture, whatever it is called. */
internal fun DisplayProfile.sameSize(other: DisplayProfile): Boolean =
    widthPx == other.widthPx && heightPx == other.heightPx && densityDpi == other.densityDpi

/** Something Home starts only after the saved layout has been published (tickers, feeds, later: media, maps). */
fun interface OptionalService {
    fun start(scope: CoroutineScope)
}
