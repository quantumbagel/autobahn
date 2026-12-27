// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.state.LinkState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformWhile

/**
 * Whether the current session waits for the car to show the phone's picture (`CarSession.awaitingVideoFocus`): video
 * was started and the car shows its own screen (reverse camera, radio, its home page), before the first picture or
 * after it took its screen back. Each session's flow ends when that session ends, so an ended session is not held.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun awaitingCarScreen(sessions: StateFlow<CarSession?>): Flow<Boolean> = sessions.flatMapLatest { s ->
    if (s == null) {
        flowOf(false)
    } else {
        combine(s.awaitingVideoFocus, s.state) { awaiting, st -> awaiting to (st is LinkState.Ended) }
            .transformWhile { (awaiting, ended) ->
                emit(awaiting && !ended)
                !ended
            }
    }
}.distinctUntilChanged()

/** The phone UI's phase for [st]; [awaitingCarScreen] (see [awaitingCarScreen]) only counts while a session is up. */
internal fun phaseOf(st: LinkState, awaitingCarScreen: Boolean): Phase = when (st) {
    LinkState.Idle -> Phase.IDLE
    LinkState.WaitingForAccessory -> Phase.WAITING_FOR_CAR
    LinkState.WaitingForPermission -> Phase.ASKING_PERMISSION
    is LinkState.Opening -> if (st.isReconnecting) Phase.RECONNECTING else Phase.OPENING
    is LinkState.Connecting -> when {
        awaitingCarScreen -> Phase.WAITING_FOR_CAR_SCREEN
        st.isReconnecting -> Phase.RECONNECTING
        else -> Phase.CONNECTING
    }
    is LinkState.Streaming -> if (awaitingCarScreen) Phase.WAITING_FOR_CAR_SCREEN else Phase.PROJECTING
    is LinkState.Reconnecting -> Phase.RECONNECTING
    is LinkState.Stopping -> Phase.STOPPING
    is LinkState.Ended -> Phase.ENDED
}
