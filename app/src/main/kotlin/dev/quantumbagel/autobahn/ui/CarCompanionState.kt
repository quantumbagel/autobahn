// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.home.HomeUiState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Which of the two things the phone's Home shows: the companion or the phone dashboard. It opens the companion once
 * per car session, when the car's picture appears, and leaves it when the session is over, unless that failed and the
 * page says why. [showDashboard] holds for the rest of that session, also through a dropped link; [show] goes back.
 *
 * Settings and edit mode need no return address here. Settings is another route, and edit mode, sheets and Talk are
 * drawn by the phone dashboard: [visible] steps aside while one of them is open and is true again once it closes.
 */
@Stable
class CarCompanionState internal constructor(
    open: Boolean = false,
    private var armed: Boolean = true,
) {
    var open: Boolean by mutableStateOf(open)
        private set

    fun show() {
        open = true
    }

    fun showDashboard() {
        open = false
    }

    /** Whether Home draws the companion now. [phoneTalkOpen]: Talk is open on the phone, not on the car display. */
    fun visible(ui: HomeUiState, phoneTalkOpen: Boolean): Boolean =
        open && !phoneTalkOpen && !ui.editingOn(onCar = false) && ui.sheetFor(onCar = false) == null

    /** Whether Back on the bare phone dashboard goes to the companion: only while a car session is there to control. */
    fun canReturn(car: CarStatus): Boolean = !open && !car.simulated && car.phase != CarLinkPhase.NONE

    /** Whether a car display has been on since the last time there was none. */
    internal val shownCar: Boolean get() = !armed

    /**
     * A simulated car never opens the page by itself; [show] does. [explains]: the session that is over leaves something to
     * say. A page opened without a car stays: whoever opened it may be connecting one.
     */
    internal fun follow(car: CarStatus, explains: Boolean = false) {
        when {
            car.phase == CarLinkPhase.NONE -> {
                if (shownCar && !explains) open = false
                armed = true
            }

            car.projecting -> {
                if (armed && !car.simulated) open = true
                armed = false
            }
        }
    }

    internal companion object {
        val Saver: Saver<CarCompanionState, Any> = listSaver<CarCompanionState, Boolean>(
            save = { s -> listOf(s.open, s.armed) },
            restore = { v -> CarCompanionState(open = v[0], armed = v[1]) },
        )
    }
}

/** Follows the car for as long as the activity's content exists, also behind Settings and setup. */
@Composable
fun rememberCarCompanionState(container: AppContainer): CarCompanionState {
    val state = rememberSaveable(saver = CarCompanionState.Saver) { CarCompanionState() }
    LaunchedEffect(state, container) {
        container.car.state.collectLatest { car ->
            if (car.phase != CarLinkPhase.NONE || !state.shownCar) return@collectLatest state.follow(car)
            // Wireless says a moment after its session whether that failed.
            withTimeoutOrNull(WIRELESS_ENDS_MILLIS) { WirelessProjection.state.first { !it.active } }
            state.follow(car, explains = companionStays(container.carSources.value.state.value, WirelessProjection.state.value))
        }
    }
    return state
}

private const val WIRELESS_ENDS_MILLIS = 1_000L
