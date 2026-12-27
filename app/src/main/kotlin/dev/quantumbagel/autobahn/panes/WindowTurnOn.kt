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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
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
 * Like the page, which uses the same [shizuku], this starts the helper only because somebody pressed Turn on: never by
 * itself, not after a restart and not when Shizuku comes up. Main thread.
 */
class WindowTurnOn(
    val shizuku: ShizukuController,
    val mode: StateFlow<ModeState>,
    private val scope: CoroutineScope,
    private val openPage: () -> Unit,
) {
    private val pressed = MutableStateFlow(false)
    private var press: Job? = null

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
    }

    fun turnOn() {
        if (press?.isActive == true || mode.value is ModeState.On) return
        press = scope.launch {
            shizuku.attach(this@WindowTurnOn)
            val now = shizuku.turnOnAndSettle()
            if (mode.value is ModeState.On || mode.value == ModeState.Connecting) return@launch
            pressed.value = true
            if (HelperStep.of(now).onPhone) openPage()
        }
    }

    /** The page itself, for a state no press can change. */
    fun details() = openPage()
}
