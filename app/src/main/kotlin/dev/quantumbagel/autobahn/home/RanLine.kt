// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Trigger

/** How far an automation's work has come, as far as it can be seen. */
enum class RanState { WAITS, DONE, FAILED }

/** What can be pressed beside the line. [HOLD] is no button: the knob rests on the one that is there, so the line stays a little longer. */
enum class RanPress { UNDO, AGAIN, HOLD }

/** One line about an automation that ran: why and what it did. Each display has its own, for what happened there. */
data class RanLine(
    val id: Long,
    val text: String,
    /** What started it, and the action the line is about. */
    val trigger: Trigger,
    val action: ActionSpec,
    val state: RanState,
    val press: RanPress? = null,
    /** The windows that [RanPress.UNDO] puts back. */
    val offer: UndoOffer? = null,
) {
    /** The button that is there at layout [revision]. Once somebody changed the windows, there is nothing to put back. */
    fun pressAt(revision: Long?): RanPress? = press?.takeIf { it != RanPress.UNDO || offer == null || offer.at == revision }
}
