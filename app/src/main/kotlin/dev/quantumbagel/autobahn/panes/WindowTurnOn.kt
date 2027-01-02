// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.label
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuController
import dev.quantumbagel.autobahn.windows.shizuku.ShizukuState
import kotlinx.coroutines.CoroutineScope

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * "Turn on" pressed in a window on the phone. With Shizuku running and allowed, the press starts the helper from there.
 * Otherwise it opens the App windows page ([openPage]), which says what is left to do. A window on the car display has no such
 * button: the phone is put away there.
 *
 * **Starting by itself.** With the grant already in place, either display can start the helper without a press
 * while it is in front ([inFront]) and Shizuku is ready. Never in the background, never after [turnOff], and only once:
 * another automatic start needs a press or a helper that stayed for [STEADY_MS], so a failing one is not started over and
 * over. Main thread.
 */
class WindowTurnOn(
    val shizuku: ShizukuController,
    val mode: StateFlow<ModeState>,
    private val scope: CoroutineScope,
    private val choice: Choice,
    private val stopHelper: () -> Unit,
    private val openPage: () -> Unit,
) {
    /** Whether App windows is to be kept on, as stored. */
    interface Choice {
        suspend fun keepOn(): Boolean
        fun setKeepOn(on: Boolean)

        /** The helper runs, whoever started it. */
        fun ran() = Unit
    }

    private var press: Job? = null
    private val front = MutableStateFlow(emptySet<AppDisplay>())
    private val carPage = Any()
    private var automatic = true
    private val _startingItself = MutableStateFlow(false)

    /** A helper that outlived Autobahn's process connects first. Starting another would end it and its apps. */
    private val reconnecting = scope.launch { delay(RECONNECT_MS) }

    /** The helper is about to be started without a press. */
    val startingItself: StateFlow<Boolean> = _startingItself.asStateFlow()

    /** The helper is being started, by whichever press. */
    val starting: StateFlow<Boolean> = shizuku.state.map { it == ShizukuState.Starting || it == ShizukuState.Started }
        .stateIn(scope, SharingStarted.Eagerly, false)

    init {
        scope.launchKept {
            mode.collectKept {
                shizuku.onMode(it.label())
                if (it is ModeState.On) shizuku.detach(this@WindowTurnOn)
            }
        }
        scope.launchKept {
            mode.map { it is ModeState.On }.distinctUntilChanged().collectLatest { on ->
                if (!on) return@collectLatest
                choice.ran()
                // Also when it was started from a computer.
                if (!choice.keepOn()) choice.setKeepOn(true)
                delay(STEADY_MS)
                automatic = true
            }
        }
        scope.launchKept {
            combine(front, shizuku.state, mode) { inFront, state, mode ->
                inFront.isNotEmpty() && state == ShizukuState.Ready && (mode == ModeState.Off || mode is ModeState.Lost)
            }.distinctUntilChanged().collectLatest { ready -> if (ready) startItself() }
        }
    }

    private suspend fun startItself() {
        if (!automatic || !choice.keepOn()) return
        _startingItself.value = true
        try {
            reconnecting.join()
            if (!choice.keepOn() || !automatic || front.value.isEmpty() || mode.value is ModeState.On || mode.value == ModeState.Connecting) return
            automatic = false
            shizuku.turnOnAndSettle()
        } finally {
            _startingItself.value = false
        }
    }

    /** The setup page is what the person looks at now, or no longer is. */
    fun inFront(now: Boolean, onCar: Boolean = false) {
        // The phone has the interactive setup page. The car just observes an existing grant.
        if (onCar) {
            if (now) shizuku.attach(carPage) else shizuku.detach(carPage)
        }
        val display = AppDisplay.of(onCar)
        front.value = if (now) front.value + display else front.value - display
    }

    /**
     * A button of the page's Shizuku steps was pressed. One that leads to Shizuku (Allow, Open Shizuku) asks for the start
     * after it, too.
     */
    fun asked() {
        choice.setKeepOn(true)
        automatic = shizuku.state.value.let { it != ShizukuState.Ready && it !is ShizukuState.Failed }
    }

    /** Off until somebody turns it on again. */
    fun turnOff() {
        automatic = false
        choice.setKeepOn(false)
        stopHelper()
    }

    fun turnOn() {
        if (press?.isActive == true || mode.value is ModeState.On) return
        choice.setKeepOn(true)
        automatic = false
        press = scope.launch {
            shizuku.attach(this@WindowTurnOn)
            val now = shizuku.turnOnAndSettle()
            automatic = now != ShizukuState.Ready && now !is ShizukuState.Failed
            if (mode.value is ModeState.On || mode.value == ModeState.Connecting) return@launch
            if (now != ShizukuState.Ready) openPage()
        }
    }

    /** The page itself, for a state no press can change. */
    fun details() = openPage()

    companion object {
        /** The helper looks for Autobahn every second. */
        const val RECONNECT_MS = 3_000L
        const val STEADY_MS = 60_000L
    }
}
