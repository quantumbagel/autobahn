// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ThemeRef

/** Everything the UI can ask the Home state holder to do. */
sealed interface HomeIntent

/**
 * What the dashboard surface itself emits, in any host (phone, car output). Positions are in the
 * profile's dp, relative to the pane, so a host never needs to know how the surface was scaled.
 */
sealed interface SurfaceIntent : HomeIntent {
    data class RailTapped(val item: RailItem) : SurfaceIntent

    data class PaneTapped(val pane: PaneId, val xDp: Double, val yDp: Double) : SurfaceIntent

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

/**
 * [INSTALL] and [CLOSE] are for an app window that cannot run here: get the app, or close it. [OPEN_ON_PHONE] and [INSTALL] do
 * nothing for the car display: the phone is put away there.
 */
enum class AppPaneAction { OPEN_ON_PHONE, BACK, RETRY, INSTALL, CLOSE }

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
     * whose app has not come back into sight. [onCarOnly]: it is still locked, but the car's windows go on.
     */
    data class PhoneOpened(val settled: Boolean, val onCarOnly: Boolean = false) : AppPaneIntent

    /** Autobahn is in front on the phone again: what was opened full screen from its window is tried there again. */
    data object CameBack : AppPaneIntent
}

/** What is asked over the windows, one at a time. */
sealed interface Sheet {
    /** The apps, asked for by a key or by the assistant: the desk answers with its set view and closes this. */
    data object HomeMenu : Sheet

    data object AssistantOff : Sheet

    /** Choose which live session the edge and playback keys control. */
    data object Players : Sheet

    /** Actions for the window in a set's picture. A later layout may reuse the pane number. */
    data class Window(val set: Int, val pane: PaneId, val label: String, val revision: Long) : Sheet
}

sealed interface ShellIntent : HomeIntent {
    /** The host's display (or a forced preset) changed. */
    data class ProfileChanged(val profile: DisplayProfile) : ShellIntent

    data class OpenSheet(val sheet: Sheet) : ShellIntent

    /** All launches use the same placement, whether requested by hand, by voice or by a link. */
    data class OpenApp(val packageName: String, val label: String) : ShellIntent

    data object CloseSheet : ShellIntent

    /** A page of ours was closed by this press. Nothing more opens. */
    data object ReturnHome : ShellIntent

    data class DismissNotice(val id: Long) : ShellIntent

    /** Back, one step: Talk, a question, else into the app that was touched last. The phone's Back and the car's key and button send this. */
    data object Back : ShellIntent
}

/**
 * [intent] from a surface drawn at [display] rather than at the phone's profile (the car output). Taps, drags and
 * edits it causes are hit-tested, scaled and planned on [display], so the car behaves as if it were the only screen.
 */
data class OnDisplay(val display: DisplayProfile, val intent: HomeIntent) : HomeIntent

/** The connected car's own display: its current layout opens with it, and is kept when it goes. The phone's stays as it is. */
sealed interface CarScreenIntent : HomeIntent {
    /**
     * The car [key] shows our picture at [display]'s size. A car that has no layout of its own yet starts with visible windows that fit.
     */
    data class Connected(val key: String, val display: DisplayProfile) : CarScreenIntent

    /** The session is over. A dropped link that may come back is not. */
    data object Gone : CarScreenIntent

    /** The person removed the car [key] in Settings: its current layout goes too. Not while that car is connected. */
    data class Forget(val key: String) : CarScreenIntent
}

/** Intents that become exactly one [dev.quantumbagel.autobahn.core.edit.EditRequest] ([IntentTranslator]). */
sealed interface EditIntent : HomeIntent {
    data class ChooseContent(val pane: PaneId, val content: PaneContent) : EditIntent

    /** Any two windows that are shown trade places; each place keeps its size. */
    data class SwapPanes(val first: PaneId, val second: PaneId) : ArrangeIntent

    /** Replace this arrangement. An app moved from another set leaves [from] in the same edit. */
    data class Arrange(
        val root: dev.quantumbagel.autobahn.core.screen.LayoutNode,
        val new: Map<PaneId, PaneContent> = emptyMap(),
        val ground: PaneId? = null,
        val set: Int? = null,
        val shownRevision: Long,
        val moved: PaneId? = null,
        val from: Int? = null,
        /** The destination filled the screen while the app was still in hand. */
        val visit: Boolean = false,
    ) : ArrangeIntent

    /** An app out of one set, which goes with the last of them. It stays open. */
    data class TakeOut(val pane: PaneId, val set: Int, val shownRevision: Long? = null) : ArrangeIntent

    data class VisitSet(val set: Int) : ArrangeIntent

    data class NewSet(
        val content: PaneContent, val shown: Boolean = true, val from: Int? = null, val before: Int? = null,
        val shownRevision: Long? = null,
    ) : ArrangeIntent

    /** Its apps stay open. */
    data class CloseSet(val set: Int, val shownRevision: Long? = null) : ArrangeIntent

    data class MoveSet(val set: Int, val to: Int, val shownRevision: Long? = null) : ArrangeIntent

    /** Closes an app in every set. It goes on out of sight until Undo has gone. */
    data class CloseApp(val pane: PaneId, val shownRevision: Long? = null) : ArrangeIntent

    /** Undo as the edge offers it for a few seconds ([UndoOffer]): the display as it was before that one change. */
    data class TakeBack(val offer: UndoOffer) : ArrangeIntent

    /** A new empty window at the end of the layout, to fill next. */
    data object AddWindow : EditIntent

    data class Fullscreen(val pane: PaneId) : EditIntent

    data object ExitFullscreen : EditIntent

    data object Undo : EditIntent

    /** Undo only the edit named by the notice the person actually pressed. */
    data class UndoNotice(val id: Long, val revision: Long?) : EditIntent

    data object Reset : EditIntent

    data class SetTheme(val theme: ThemeRef) : EditIntent

    data class SetDock(val position: DockPosition) : EditIntent

    /** Hands the rail edge back to the display's shape: the side, and the bottom on portrait. */
    data object UseDefaultDock : EditIntent

    /**
     * Replaces the whole live layout with [layout] (the developer's test layout), keeping the rail
     * and the look; Undo brings the old one back. [announce] false skips the "Layout changed" notice.
     */
    data class UseLayout(
        val layout: dev.quantumbagel.autobahn.core.screen.ScreenLayout,
        val announce: Boolean = true,
    ) : EditIntent
}

/** The edits the dashboard surface itself can send: each is one saved change that Undo takes back in one step. */
sealed interface ArrangeIntent : EditIntent, SurfaceIntent

/** One-off requests to the host that are not state (launching another app). They open on the phone, so none comes from the car display. */
sealed interface HomeEffect {
    data class LaunchApp(val packageName: String, val label: String) : HomeEffect

    /** Show the app's page in the store, on the phone. */
    data class InstallApp(val packageName: String, val label: String) : HomeEffect
}
