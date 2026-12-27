// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.rail

import dev.quantumbagel.autobahn.assistant.port.RailNavigator
import dev.quantumbagel.autobahn.assistant.session.AssistantSession

/**
 * Home, Back and Stop from the rail, the steering wheel or the phone. None of them suspends or waits on the assistant:
 * Home and Back go straight to the shell, and Stop only cancels (cancellation never waits for a hung provider or
 * tool). They work the same whether the assistant is idle, busy or hung.
 *
 * @param confine when given, Stop and Talk are handed to it instead of calling the session on the caller's thread
 *   (the session is confined to one dispatcher; a host that may be called from any thread passes its own poster).
 *   [talk] then returns whether a session exists; a refusal shows on the microphone indicator.
 */
class RailCommands(
    private val navigator: RailNavigator,
    private val session: AssistantSession?,
    private val confine: ((() -> Unit) -> Unit)? = null,
    private val onTalk: (() -> Unit)? = null,
    private val onStop: (() -> Unit)? = null,
) {
    fun home() = navigator.home()

    fun back() = navigator.back()

    fun stop() {
        val s = session ?: return
        val action = onStop ?: s::stop
        confine?.invoke(action) ?: action()
    }

    fun talk(): Boolean {
        val s = session ?: return false
        val c = confine ?: return s.talk()
        c { onTalk?.invoke() ?: s.talk() }
        return true
    }
}
