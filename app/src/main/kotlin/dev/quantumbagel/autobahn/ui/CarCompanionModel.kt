// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.carlink.CarScreenPresenter
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout

import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument

import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState

/** The car session as the companion words it. Everything but [NONE] owns something that Stop ends. */
internal enum class CompanionLink { NONE, CONNECTING, WAITING, CONNECTED, RECONNECTING, STOPPING }

internal enum class CompanionTransport { USB, WIRELESS, SIMULATED }

/** The controls that are not always on the companion. Settings and Phone dashboard are. */
internal enum class CompanionAction { SWITCH_LAYOUT, EDIT_LAYOUT, FIND_CAR, STOP }

/** [wirelessActive]: wireless setup owns the connection before the projection itself has a live link. */
internal fun companionLink(phase: Phase, wirelessActive: Boolean): CompanionLink = when (phase) {
    Phase.IDLE, Phase.ENDED -> if (wirelessActive) CompanionLink.CONNECTING else CompanionLink.NONE
    Phase.WAITING_FOR_CAR, Phase.ASKING_PERMISSION, Phase.OPENING, Phase.CONNECTING -> CompanionLink.CONNECTING
    Phase.WAITING_FOR_CAR_SCREEN -> CompanionLink.WAITING
    Phase.PROJECTING -> CompanionLink.CONNECTED
    Phase.RECONNECTING -> CompanionLink.RECONNECTING
    Phase.STOPPING -> CompanionLink.STOPPING
}

/**
 * What the page offers. [hasLayout]: the car's picture and the saved screens are both known. Edit layout is there also while
 * the car display edits: the tap then says so. [stoppable] is false only for a simulated session nobody gave a way to stop:
 * a Stop that does nothing is worse than none.
 */
internal fun companionActions(
    link: CompanionLink,
    hasLayout: Boolean,
    carMode: Boolean,
    stoppable: Boolean,
): Set<CompanionAction> = buildSet {
    if (link != CompanionLink.NONE && stoppable) add(CompanionAction.STOP)
    if (hasLayout && (link == CompanionLink.CONNECTED || link == CompanionLink.WAITING)) {
        add(CompanionAction.SWITCH_LAYOUT)
        add(CompanionAction.EDIT_LAYOUT)
    }
    if (link == CompanionLink.NONE && carMode) add(CompanionAction.FIND_CAR)
}

/** The parts of [ProjectionState] the page shows. The full state changes four times a second while projecting. */
internal data class CompanionSession(
    val phase: Phase,
    val microphoneOpen: Boolean,
    /** Why the last session failed, or that touch is off; null after a plain Stop or unplug. */
    val reason: String?,
    val fixes: List<String>,
    /** The car shows the picture and never turned touch on. */
    val touchOff: Boolean = false,
)

internal fun companionSession(state: ProjectionState): CompanionSession {
    val view = CarScreenPresenter.status(state)
    val gaveUp = (state.link as? LinkState.Ended)?.let { it.attempts > 0 } == true
    val expected = !gaveUp && CarScreenPresenter.diagnosis(state)?.code in EXPECTED_ENDS
    val touchOff = touchIsOff(state)
    // A drive can pass without a touch: that none came yet is no news.
    val silent = expected || (state.phase == Phase.PROJECTING && !touchOff)
    return CompanionSession(
        state.phase,
        state.microphoneOpen,
        view.reason.takeUnless { silent },
        if (silent) emptyList() else view.fixes,
        touchOff,
    )
}

/**
 * Whether the page has something to explain now that the session is over. Otherwise it goes with the car: Stop, a pulled
 * cable and a car that ended it need no words.
 */
internal fun companionStays(state: ProjectionState, wireless: WirelessStatus): Boolean =
    wireless.failure != null || (companionSession(state).reason != null && !endedAsExpected(state))

private val EXPECTED_ENDS = setOf(DiagnosisCode.STOPPED_BY_USER.code, DiagnosisCode.DETACHED.code)

@StringRes
internal fun companionStatus(link: CompanionLink, phase: Phase, transport: CompanionTransport): Int = when (link) {
    CompanionLink.NONE -> R.string.car_phase_idle
    CompanionLink.CONNECTING -> when (phase) {
        Phase.WAITING_FOR_CAR -> R.string.car_phase_waiting
        Phase.ASKING_PERMISSION -> R.string.car_phase_permission
        else -> R.string.car_phase_connecting
    }

    CompanionLink.WAITING -> R.string.car_phase_car_screen
    CompanionLink.CONNECTED -> when (transport) {
        CompanionTransport.USB -> R.string.car_companion_usb
        CompanionTransport.WIRELESS -> R.string.car_companion_wireless
        CompanionTransport.SIMULATED -> R.string.car_companion_simulated
    }

    CompanionLink.RECONNECTING -> R.string.car_phase_reconnecting
    CompanionLink.STOPPING -> R.string.car_phase_stopping
}

/** What is happening while the car shows no picture of ours, or null when the status line says it all. */
@StringRes
internal fun companionDetail(link: CompanionLink, phase: Phase, wireless: WirelessStatus): Int? = when (link) {
    CompanionLink.CONNECTING -> if (wireless.active) wirelessDetail(wireless, phase) else when (phase) {
        Phase.WAITING_FOR_CAR -> R.string.car_phase_waiting_detail
        Phase.ASKING_PERMISSION -> R.string.projection_usb_wait
        else -> R.string.car_phase_connecting_detail
    }

    CompanionLink.WAITING -> R.string.car_phase_car_screen_detail
    CompanionLink.STOPPING -> R.string.car_phase_stopping_detail
    CompanionLink.NONE, CompanionLink.CONNECTED, CompanionLink.RECONNECTING -> null
}

/** The page's one status line, and the [step] the person has to take, if there is one. */
internal data class CompanionWords(@param:StringRes val status: Int, @param:StringRes val step: Int? = null)

/**
 * What the page says about the connection, once. [companionStatus] and [companionDetail] say it in two lines, for a panel
 * that has no other sign of it. While stopping, the microphone line stays until the microphone is really closed.
 */
internal fun companionWords(
    link: CompanionLink, phase: Phase, transport: CompanionTransport, wireless: WirelessStatus,
): CompanionWords = when {
    link == CompanionLink.NONE -> CompanionWords(R.string.car_companion_none)
    link == CompanionLink.WAITING -> CompanionWords(R.string.car_phase_car_screen_detail)
    link != CompanionLink.CONNECTING -> CompanionWords(companionStatus(link, phase, transport))
    // Android may ask here, so it is more than a step to wait for.
    wireless.stage == WirelessStage.WIFI -> CompanionWords(R.string.car_phase_connecting, R.string.car_wireless_wifi)
    wireless.active -> CompanionWords(
        wirelessDetail(wireless, phase)?.takeUnless { it == R.string.car_phase_connecting_detail } ?: R.string.car_phase_connecting,
    )

    phase == Phase.ASKING_PERMISSION -> CompanionWords(R.string.car_companion_allow, R.string.car_companion_allow_wait)
    else -> CompanionWords(companionStatus(link, phase, transport))
}

/**
 * One window of a preview, as fractions of the window area. [tile] is the id of one of Autobahn's own tiles; for an app
 * or a widget it is null, so a preview cannot say which one it is.
 */
internal data class WindowShape(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val tile: String?,
    val empty: Boolean,
)

/** Where the windows are on one display, without the rail: rectangles only, never content, names or pictures. */
internal data class LayoutGeometry(val ratio: Float, val windows: List<WindowShape>)

/** Null when the display has no room for windows. */
internal fun SolvedLayout.geometry(): LayoutGeometry? {
    val area = contentDp
    if (area.width <= 0.0 || area.height <= 0.0) return null
    return LayoutGeometry(
        ratio = (area.width / area.height).toFloat(),
        windows = panes.map { pane ->
            val b = pane.boundsDp
            WindowShape(
                x = ((b.x - area.x) / area.width).toFloat(),
                y = ((b.y - area.y) / area.height).toFloat(),
                width = (b.width / area.width).toFloat(),
                height = (b.height / area.height).toFloat(),
                tile = (pane.content as? PaneContent.Tile)?.tileId,
                empty = pane.content == PaneContent.Empty,
            )
        },
    )
}

/**
 * The layouts to choose from, in their saved order so a choice does not move when it is picked. A live layout that is
 * not a saved one comes first, without a name.
 */
internal fun companionLayouts(document: ScreenDocument, saved: List<NamedScreen>): List<OverviewLayout> {
    val rows = overviewLayouts(document, saved)
    if (rows.first().name == null) return rows
    return saved.mapNotNull { screen -> rows.firstOrNull { it.name == screen.name } }
}

/**
 * Opens edit mode on the phone for [car] itself, at its own size and shape. One intent, so it is declined as a whole:
 * a tap on a page that shows a car display which has gone or changed since opens nothing.
 */
internal fun editFor(car: DisplayProfile): List<HomeIntent> = listOf(ShellIntent.EditCar(car))
