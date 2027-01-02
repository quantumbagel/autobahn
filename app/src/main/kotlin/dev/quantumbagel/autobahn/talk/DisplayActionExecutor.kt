// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec

/**
 * Runs an automation's action on the car's display while one is connected, else on the phone's, and says so where it was
 * the car's. One that runs just as the car connects waits with [awaitCar] until that display has opened.
 */
class DisplayActionExecutor(
    private val phone: ActionExecutor,
    private val car: ActionExecutor,
    private val carConnected: () -> Boolean,
    private val awaitCar: suspend () -> Unit = {},
    /** The car's display in words that follow "on". */
    private val carWords: () -> String,
) : ActionExecutor {
    override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult {
        // RunLines pins the target and waits for its editor before recording the layout for Undo.
        val onCar = context.onCar ?: carConnected()
        if (context.onCar == null) awaitCar()
        if (!context.current() || onCar && !carConnected()) return ActionResult.Failed("The car display isn't available.")
        if (!onCar) return phone.execute(action, context, position)
        return when (val result = car.execute(action, context, position)) {
            is ActionResult.Done -> ActionResult.Done("On ${carWords()}: ${result.detail}")
            is ActionResult.Partial -> ActionResult.Partial("On ${carWords()}: ${result.detail}")
            is ActionResult.Failed -> result
        }
    }

    /** Apps are the same for both displays, so the phone can say what is wrong for a car that is not there. */
    override fun check(action: ActionSpec): ActionCheck = (if (carConnected()) car else phone).check(action)

    override fun describe(action: ActionSpec): String = phone.describe(action)
}
