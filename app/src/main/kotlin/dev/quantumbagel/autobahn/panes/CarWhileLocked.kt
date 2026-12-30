// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarLinkSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold

/**
 * One stay with one car: from its connection until that is over for good. A drop that `:link` brings back [overWireless] is
 * the same stay, with the car the phone is paired to. Every session over a cable is one of its own: no head unit proves
 * which one it is, and nobody can tell where the cable leads now.
 */
internal data class CarStay(val number: Int = 0, val generation: Int = 0, val on: Boolean = false) {
    fun next(state: ProjectionState, overWireless: Boolean): CarStay {
        val here = CarLinkSnapshot.of(state).phase != CarLinkPhase.NONE
        val same = on && (state.generation == generation || overWireless && state.link.reconnect > 0)
        return CarStay(if (same || !here) number else number + 1, state.generation, here)
    }
}

/**
 * Asks `:windows` to let the apps in the car's windows go on behind the phone's lock, for as long as the person allows it
 * and a car stays. What becomes of it is the companion's decision ([dev.quantumbagel.autobahn.windows.WindowHost.whileLocked]).
 */
internal class CarWhileLocked(
    private val allowed: Flow<Boolean>,
    private val car: Flow<ProjectionState>,
    private val overWireless: () -> Boolean,
    /** The car is there (true), or it isn't or may not any more. */
    private val ask: (Boolean) -> Unit,
) {
    suspend fun follow() {
        var asked: Int? = null
        combine(allowed, car.runningFold(CarStay()) { stay, state -> stay.next(state, overWireless()) }) { yes, stay -> stay.number.takeIf { yes && stay.on } }
            .distinctUntilChanged().map { stay ->
                if (asked != null) ask(false)
                asked = stay
                if (stay != null) ask(true)
            }.collect {}
    }
}
