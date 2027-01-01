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
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.home.HomeUiState

/**
 * The launcher starts on the companion unless the user chose the dashboard. A real car brings the
 * companion forward once per session. Disconnecting leaves the phone where the person put it.
 */
@Stable
class CarCompanionState internal constructor(
    open: Boolean = true,
    private var armed: Boolean = true,
    private var fromCompanion: Boolean = false,
) {
    var open: Boolean by mutableStateOf(open)
        private set

    fun show() {
        open = true
        fromCompanion = false
    }

    fun startDashboard() {
        open = false
        fromCompanion = false
    }

    fun showDashboard() {
        fromCompanion = true
        open = false
    }

    /** Whether Home draws the companion now. [phoneTalkOpen]: Talk is open on the phone, not on the car display. */
    fun visible(ui: HomeUiState, phoneTalkOpen: Boolean): Boolean =
        open && !phoneTalkOpen && ui.sheetFor(onCar = false) == null

    /** The dashboard handles its own windows, sheets and Talk first. */
    fun canReturn(car: CarStatus): Boolean = !open && (fromCompanion || !car.simulated && car.phase != CarLinkPhase.NONE)

    internal fun follow(car: CarStatus) {
        if (car.phase == CarLinkPhase.NONE) armed = true
        if (car.projecting && !car.simulated && armed) {
            armed = false
            show()
        }
    }

    internal companion object {
        val Saver: Saver<CarCompanionState, Any> = listSaver<CarCompanionState, Boolean>(
            save = { s -> listOf(s.open, s.armed, s.fromCompanion) },
            restore = { v -> CarCompanionState(open = v[0], armed = v[1], fromCompanion = v.getOrNull(2) == true) },
        )
    }
}

/** Follows the car for as long as the activity's content exists, also behind Settings and setup. */
@Composable
fun rememberCarCompanionState(container: AppContainer, startInDashboard: Boolean): CarCompanionState {
    val state = rememberSaveable(saver = CarCompanionState.Saver) {
        CarCompanionState(open = !startInDashboard).apply { follow(container.car.state.value) }
    }
    LaunchedEffect(state, container) {
        container.car.state.collect { state.follow(it) }
    }
    return state
}
