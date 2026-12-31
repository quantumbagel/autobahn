// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.replay

import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec

/** One call a [RecordingActionExecutor] saw. */
data class RecordedAction(val action: ActionSpec, val context: ActionContext, val position: ActionPosition)

/** An [ActionExecutor] that does nothing, records every call and answers with [respond]. */
class RecordingActionExecutor(
    private val respond: (ActionSpec) -> ActionResult = { ActionResult.Done() },
) : ActionExecutor {
    private val recorded = ArrayList<RecordedAction>()

    val calls: List<RecordedAction> get() = synchronized(recorded) { recorded.toList() }

    override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult {
        synchronized(recorded) { recorded += RecordedAction(action, context, position) }
        return respond(action)
    }
}
