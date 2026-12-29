// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.ThemeRef

/** Everything the UI can ask the Home state holder to do. */
sealed interface HomeIntent

/** The controls on a pane in edit mode. */
enum class PaneAction { REPLACE, SWAP, FULLSCREEN, RESTORE, CLOSE, SETTINGS }

/**
 * What the dashboard surface itself emits, in any host (phone, car output, preview). Positions are in the
 * profile's dp, relative to the pane, so a host never needs to know how the surface was scaled.
 */
sealed interface SurfaceIntent : HomeIntent {
    data class RailTapped(val item: RailItem) : SurfaceIntent

    data class RailLongPressed(val item: RailItem) : SurfaceIntent

    data class PaneTapped(val pane: PaneId, val xDp: Double, val yDp: Double) : SurfaceIntent

    data class PaneLongPressed(val pane: PaneId) : SurfaceIntent

    /** A window was held with a key: edit mode, where the surface shows everything that can be done with [pane]. */
    data class WindowMenu(val pane: PaneId) : SurfaceIntent

    data class PaneControl(val pane: PaneId, val action: PaneAction) : SurfaceIntent

    /**
     * A divider moved by [deltaDp] along its split's axis since the last event of the same drag. Each one is a temporary
     * change of the live screen, so hosted apps are resized with it; a surface that previews the drag itself sends one
     * [EditIntent.MoveDivider] on release instead.
     */
    data class DividerDragged(val divider: DividerRef, val deltaDp: Double) : SurfaceIntent

    data object DividerReleased : SurfaceIntent

    /**
     * A finger went down in an app pane (the app gets the touch itself): keyboard focus follows the pane, and the
     * assistant's automated control of it stops without changing its selection.
     */
    data class AppPaneTouched(val pane: PaneId) : SurfaceIntent

    /**
     * The app pane's own buttons: opening the app as a normal app on this phone, Back into the pane when the app
     * opened another screen over itself, or a new attempt of an app that failed there.
     */
    data class AppPaneButton(val pane: PaneId, val action: AppPaneAction) : SurfaceIntent
}

/** [INSTALL] and [CHOOSE] are for an app window that cannot run here: get the app, or put something else in the window. */
enum class AppPaneAction { OPEN_ON_PHONE, BACK, RETRY, INSTALL, CHOOSE }

/** What `:windows` and the outcome notices report about app panes; handled where `:core`'s pane runtime lives. */
sealed interface AppPaneIntent : HomeIntent {
    /** One event from an `AppPane`, in whichever host composed it. */
    data class Event(val event: dev.quantumbagel.autobahn.windows.pane.PaneEvent) : AppPaneIntent

    /** The car picture appeared ([onCar] true) or went away. */
    data class Host(val onCar: Boolean) : AppPaneIntent

    /** A `:windows` notice (handed over or back, a retry after a missed deadline, ignored misuse). */
    data class Notice(val notice: dev.quantumbagel.autobahn.windows.pane.PaneNotice) : AppPaneIntent

    /** App windows mode changed; [on] is whether panes can run now. */
    data class Mode(val on: Boolean) : AppPaneIntent

    /**
     * The phone was unlocked: windows that failed because of the lock are tried again, and once [settled] also those
     * whose app has not come back into sight.
     */
    data class PhoneOpened(val settled: Boolean) : AppPaneIntent

    /** An app was chosen on the car display while the phone's lock keeps apps from running in windows. */
    data object PhoneLocked : AppPaneIntent

    /** Retry from a "saved, but the app did not appear" notice: the same content, a new attempt. */
    data class Retry(val requestId: String, val pane: PaneId) : AppPaneIntent

    /** Restore from that notice: the screen as it was before the edit, through the editor like any edit. */
    data class Restore(val requestId: String) : AppPaneIntent
}

/** Sheets over Home. Only one is open at a time. */
sealed interface Sheet {
    data object HomeMenu : Sheet

    data object AssistantOff : Sheet

    data object Screens : Sheet

    data object RecentApps : Sheet

    data class WindowOptions(val app: LaunchableApp) : Sheet

    data object SaveAs : Sheet

    /** Rename on the car display, where Android's dialog keyboard is unavailable. */
    data class RenameLayout(val from: String) : Sheet

    data object PinPicker : Sheet

    data class ContentPicker(val pane: PaneId) : Sheet

    data class PickerApps(val pane: PaneId) : Sheet

    /** Configure the current tile, or [tileId] from the picker before putting it in the window. */
    data class TileSettings(val pane: PaneId, val tileId: String? = null) : Sheet

    /** Typing a destination for the Places tile (text entry: only while `:vehicle` permits it). */
    data object Destination : Sheet

    /**
     * Choose a target on the live dashboard or its compact map. Nothing is replaced until a window is chosen.
     */
    data class PlaceApp(val packageName: String, val label: String) : Sheet

    /**
     * A pinned app was tapped on the car display while apps cannot run in windows: asked first, because the app would
     * open on the phone, not on the display the person is touching.
     */
    data class OpenOnPhone(val packageName: String, val label: String) : Sheet

    /** While editing on the phone: which display the edits are for ([Arranging.targets]). */
    data object EditingFor : Sheet

    /** Layout-wide actions behind the rail's More button, while editing. */
    data object EditTools : Sheet
}

sealed interface ShellIntent : HomeIntent {
    /** The host's display (or a forced preset) changed. */
    data class ProfileChanged(val profile: DisplayProfile) : ShellIntent

    /**
     * Edit mode on the display this comes from. Declined while the other one is editing: an edit is ended only where it
     * was started.
     */
    data object EnterEdit : ShellIntent

    /**
     * Edit mode on the phone for the connected car's own display ([ArrangeTarget.CONNECTED_CAR]), in one step: declined as
     * a whole when the car no longer shows a picture of [display]'s size, or while the car display is editing.
     */
    data class EditCar(val display: DisplayProfile) : ShellIntent

    /** Leaves edit mode; nothing happens when it is the other display that is editing. */
    data object ExitEdit : ShellIntent

    data class OpenSheet(val sheet: Sheet) : ShellIntent

    /**
     * An app chosen from the Home panel's list: it opens exactly as a pinned app on the rail does (its window, a
     * window to choose, or the phone).
     */
    data class OpenApp(val packageName: String, val label: String) : ShellIntent

    /** The person confirmed opening a pinned app on the phone from the car display ([Sheet.OpenOnPhone]). */
    data class LaunchOnPhone(val packageName: String, val label: String) : ShellIntent

    data object CloseSheet : ShellIntent

    /** The apps on this device changed ([AppList]). Ignored until Home has asked for them itself. */
    data class AppsChanged(val apps: List<LaunchableApp>) : ShellIntent

    /** Home already dismissed a transient window. Restore the dashboard without opening Apps. */
    data object ReturnHome : ShellIntent

    data class DismissNotice(val id: Long) : ShellIntent

    /**
     * Back, one step: go up or close the sheet, else Back into the focused app pane, else cancel a swap, else leave edit mode,
     * else restore from full screen; otherwise nothing. The phone's Back, the rail and the car's BACK key send this.
     */
    data object Back : ShellIntent

    /**
     * While editing: arrange the screen for [target]. For a car, Home draws the dashboard at that car preset
     * (letterboxed) and plans every edit on it, so a car that is not connected can be arranged; leaving edit mode goes
     * back to this phone. For the connected car it is that car's own size, as it is when this is handled.
     */
    data class ArrangeFor(val target: ArrangeTarget) : ShellIntent

    /**
     * Gives the shape being arranged its own arrangement (a copy of what it shows now), or with [own] false lets it
     * share the next broader one again. The wide arrangement is always its own.
     */
    data class OwnArrangement(val own: Boolean) : ShellIntent
}

/** What "Arrange for" can arrange: this phone, the connected car's own display, or one of `:core`'s two car presets. */
enum class ArrangeTarget { THIS_PHONE, CONNECTED_CAR, WIDE_CAR, COMPACT_CAR }

/**
 * [intent] from a surface drawn at [display] rather than at the phone's profile (the car output). Taps, drags and
 * edits it causes are hit-tested, scaled and planned on [display], so the car behaves as if it were the only screen.
 */
data class OnDisplay(val display: DisplayProfile, val intent: HomeIntent) : HomeIntent

/**
 * [edit] of the connected car's layout, asked for on the phone (the companion page). What there is to say about it is said
 * on the phone; declined when no car is connected.
 */
data class ForCar(val edit: EditIntent) : HomeIntent

/** The connected car's own display: its current layout opens with it, and is kept when it goes. The phone's stays as it is. */
sealed interface CarScreenIntent : HomeIntent {
    /**
     * The car [key] shows our picture at [display]'s size. A car that has no layout of its own yet starts with the first of
     * the saved layouts [first] that there is, or with the phone's. [mode] is day or night as this car had it last.
     */
    data class Connected(
        val key: String,
        val display: DisplayProfile,
        val first: List<String> = emptyList(),
        val mode: dev.quantumbagel.autobahn.core.screen.ThemeMode? = null,
    ) : CarScreenIntent

    /** The session is over. A dropped link that may come back is not. */
    data object Gone : CarScreenIntent

    /** The person removed the car [key] in Settings: its current layout goes too. Not while that car is connected. */
    data class Forget(val key: String) : CarScreenIntent
}

/**
 * An edit the app makes on its own (source SYSTEM): the layout a car is to open with. It shows no notice either
 * way (the caller decides what a refusal means: a restore the driving check refuses waits for Park); [onResult] gets
 * the editor's answer on the editor's worker.
 */
data class SystemEdit(
    val edit: EditIntent,
    val onResult: ((dev.quantumbagel.autobahn.core.edit.EditResult) -> Unit)? = null,
) : HomeIntent

/** Intents that become exactly one [dev.quantumbagel.autobahn.core.edit.EditRequest] ([IntentTranslator]). */
sealed interface EditIntent : HomeIntent {
    data class ChooseContent(val pane: PaneId, val content: PaneContent) : EditIntent

    /** Any two windows that are shown trade places; each place keeps its size. */
    data class SwapPanes(val first: PaneId, val second: PaneId) : ArrangeIntent

    /**
     * Moves [pane] along the whole outer [edge] of the display it is sent from (START is left, END is right). Offer
     * START and END on landscape, TOP and BOTTOM on portrait.
     */
    data class DockPane(val pane: PaneId, val edge: Side) : ArrangeIntent

    /** Takes [pane] off screen without closing it ([HomeUiState.minimizedWindows]). */
    data class MinimizePane(val pane: PaneId) : ArrangeIntent

    /** Puts a minimized [pane] back in its place. Closes a sheet it was sent from, so the window is seen. */
    data class RestorePane(val pane: PaneId) : ArrangeIntent

    /**
     * A finished divider drag or one step of it, saved as a single change: [deltaDp] from where the divider is in the
     * document of [shownRevision]. Refused when the layout has changed since, because [divider] is a position and may
     * mean another one now. A cancelled drag sends nothing.
     */
    data class MoveDivider(val divider: DividerRef, val deltaDp: Double, val shownRevision: Long) : ArrangeIntent

    /** Makes the two sides of [divider] as equal as their minimums allow. [shownRevision] as in [MoveDivider]. */
    data class BalanceDivider(val divider: DividerRef, val shownRevision: Long) : ArrangeIntent

    data class ClosePane(val pane: PaneId) : EditIntent

    /**
     * The windows of [root], and only those, in [set], or in the one on screen: what a line, a hand or a tap came to. [new] is what is not
     * open yet. Refused when the layout is not the one of [shownRevision] any more.
     */
    data class Arrange(
        val root: dev.quantumbagel.autobahn.core.screen.LayoutNode,
        val new: Map<PaneId, PaneContent> = emptyMap(),
        val ground: PaneId? = null,
        val set: Int? = null,
        val shownRevision: Long,
    ) : ArrangeIntent

    data class VisitSet(val set: Int) : ArrangeIntent

    data class NewSet(val content: PaneContent, val shown: Boolean = true) : ArrangeIntent

    /** Its apps stay open. */
    data class CloseSet(val set: Int) : ArrangeIntent

    data class MoveSet(val set: Int, val to: Int) : ArrangeIntent

    /** Closes an app in every set. It goes on out of sight until Undo has gone. */
    data class CloseApp(val pane: PaneId) : ArrangeIntent

    /** Undo as the edge offers it for a few seconds ([UndoOffer]): the display as it was before that one change. */
    data class TakeBack(val offer: UndoOffer) : ArrangeIntent

    /** A new empty window at the end of the layout, to fill next. */
    data object AddWindow : EditIntent

    data class Fullscreen(val pane: PaneId) : EditIntent

    data object ExitFullscreen : EditIntent

    data class Pin(val packageName: String, val label: String?) : EditIntent

    data class Unpin(val itemId: String) : EditIntent

    data object Undo : EditIntent

    data object Save : EditIntent

    data class SaveAs(val name: String) : EditIntent

    data class SwitchTo(val name: String) : EditIntent

    /** Saves what is on screen over the saved layout [name] it came from. */
    data class UpdateScreen(val name: String) : EditIntent

    /** Brings back the saved layout [name] over the changes made to it since. */
    data class RevertScreen(val name: String) : EditIntent

    /** The saved copy of [name] as it was before an update: that update's Undo. What is on screen stays. */
    data class RestoreSaved(val name: String, val layout: dev.quantumbagel.autobahn.core.screen.ScreenLayout) : EditIntent

    data class RenameScreen(val from: String, val to: String) : EditIntent

    /** Deleting cannot be undone: `:core` refuses it unless [confirmed] (the person said yes to the question). */
    data class DeleteScreen(val name: String, val confirmed: Boolean) : EditIntent

    data object Reset : EditIntent

    data class SetTheme(val theme: ThemeRef) : EditIntent

    data class SetDock(val position: DockPosition) : EditIntent

    /** Hands the rail edge back to the display's shape: the side, and the bottom on portrait. */
    data object UseDefaultDock : EditIntent

    /** Sets ([root]) or removes (null) the arrangement a display [shape] has of its own. */
    data class SetShapeArrangement(
        val shape: dev.quantumbagel.autobahn.core.screen.DisplayShape,
        val root: dev.quantumbagel.autobahn.core.screen.LayoutNode?,
    ) : EditIntent

    /** A divider drag step, already converted to the editor's dp; always a temporary change. */
    data class Resize(val divider: DividerRef, val deltaDp: Double) : EditIntent

    /**
     * Replaces the whole live layout with [layout] (a starting layout, the developer's test layout), keeping the rail
     * and the look; Undo brings the old one back. [announce] false skips the "Layout changed" notice (first-launch
     * setup applies a layout while another screen is in front).
     */
    data class UseLayout(
        val layout: dev.quantumbagel.autobahn.core.screen.ScreenLayout,
        val announce: Boolean = true,
    ) : EditIntent
}

/** The edits the dashboard surface itself can send: each is one saved change that Undo takes back in one step. */
sealed interface ArrangeIntent : EditIntent, SurfaceIntent

/** One-off requests to the host that are not state (launching another app). */
sealed interface HomeEffect {
    data class LaunchApp(val packageName: String, val label: String) : HomeEffect

    /** Show the app's page in the store, on the phone. */
    data class InstallApp(val packageName: String, val label: String) : HomeEffect
}

/** How a pinned app on the rail stands now, so the rail can show it. */
enum class RailAppState {
    /** Pinned, nothing more. */
    IDLE,

    /** It is in a window of this layout. */
    IN_WINDOW,

    /** Its window fills the screen now. */
    FRONT,

    /** Its window is minimized: the app is still open, and tapping the pin restores it. */
    MINIMIZED,
}
