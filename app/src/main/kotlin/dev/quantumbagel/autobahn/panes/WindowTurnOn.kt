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

/** Where turning App windows on from a window stands: under way, or what is left to do on the phone. */
enum class HelperStep {
    /** Nothing to say: it was not asked for, or it can be done now. */
    NONE,
    STARTING,
    INSTALL_SHIZUKU,
    START_SHIZUKU,
    UPDATE_SHIZUKU,
    ALLOW,

    /** Shizuku runs as root or something else the helper does not run as. */
    RESTART_SHIZUKU,
    FAILED,
    ;

    /** Only the phone can take this further. */
    val onPhone: Boolean get() = this != NONE && this != STARTING

    companion object {
        fun of(state: ShizukuState): HelperStep = when (state) {
            ShizukuState.Checking, ShizukuState.Ready -> NONE
            ShizukuState.Starting, ShizukuState.Started -> STARTING
            ShizukuState.NotInstalled -> INSTALL_SHIZUKU
            ShizukuState.NotRunning -> START_SHIZUKU
            ShizukuState.TooOld -> UPDATE_SHIZUKU
            ShizukuState.NeedsPermission, is ShizukuState.Denied -> ALLOW
            ShizukuState.RunsAsRoot, is ShizukuState.OtherIdentity -> RESTART_SHIZUKU
            is ShizukuState.Failed -> FAILED
        }
    }
}

/**
 * "Turn on" pressed in a window, on either display. With Shizuku running and allowed, the press starts the helper from
 * there. Otherwise it opens the App windows page on the phone ([openPage]), and [step] is what the window says is left
 * to do; it follows Shizuku from then on until App windows is on.
 *
 * **Starting by itself.** Once somebody turned App windows on, the setup page starts the helper again without a press,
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
    }

    private val pressed = MutableStateFlow(false)
    private var press: Job? = null
    private val front = MutableStateFlow(false)
    private var automatic = true
    private val _startingItself = MutableStateFlow(false)

    /** A helper that outlived Autobahn's process connects first. Starting another would end it and its apps. */
    private val reconnecting = scope.launch { delay(RECONNECT_MS) }

    /** The helper is about to be started without a press. */
    val startingItself: StateFlow<Boolean> = _startingItself.asStateFlow()

    val step: StateFlow<HelperStep> = combine(pressed, shizuku.state) { asked, state ->
        HelperStep.of(state).takeIf { asked || it == HelperStep.STARTING } ?: HelperStep.NONE
    }.stateIn(scope, SharingStarted.Eagerly, HelperStep.NONE)

    init {
        scope.launchKept {
            mode.collectKept {
                shizuku.onMode(it.label())
                if (it is ModeState.On) {
                    pressed.value = false
                    shizuku.detach(this@WindowTurnOn)
                }
            }
        }
        scope.launchKept {
            mode.map { it is ModeState.On }.distinctUntilChanged().collectLatest { on ->
                if (!on) return@collectLatest
                // Also when it was started from a computer.
                if (!choice.keepOn()) choice.setKeepOn(true)
                delay(STEADY_MS)
                automatic = true
            }
        }
        scope.launchKept {
            combine(front, shizuku.state, mode) { inFront, state, mode ->
                inFront && state == ShizukuState.Ready && (mode == ModeState.Off || mode is ModeState.Lost)
            }.distinctUntilChanged().collectLatest { ready -> if (ready) startItself() }
        }
    }

    private suspend fun startItself() {
        if (!automatic || !choice.keepOn()) return
        _startingItself.value = true
        try {
            reconnecting.join()
            automatic = false
            shizuku.turnOnAndSettle()
        } finally {
            _startingItself.value = false
        }
    }

    /** The setup page is what the person looks at now, or no longer is. */
    fun inFront(now: Boolean) {
        front.value = now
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
            automatic = HelperStep.of(now).onPhone && now !is ShizukuState.Failed
            if (mode.value is ModeState.On || mode.value == ModeState.Connecting) return@launch
            pressed.value = true
            if (HelperStep.of(now).onPhone) openPage()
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
