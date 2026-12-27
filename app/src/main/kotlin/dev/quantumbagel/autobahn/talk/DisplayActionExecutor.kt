// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec

/**
 * Runs an automation's action on the layout of the display it was asked for on, and says which. An action that names none
 * (made by an earlier build, or by hand) is for the car display, where automations run, and for the phone while no car is
 * connected. One that is for the car display does not change the phone instead when the car is not there, and neither does
 * one that runs just as the car connects: [awaitCar] returns once its display has opened.
 */
class DisplayActionExecutor(
    private val phone: ActionExecutor,
    private val car: ActionExecutor,
    private val carConnected: () -> Boolean,
    private val awaitCar: suspend () -> Unit = {},
    private val words: (TalkSurfaceKind) -> String,
) : ActionExecutor {
    override suspend fun execute(action: ActionSpec, context: ActionContext): ActionResult =
        run(action) { it.execute(action, context) }

    override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult =
        run(action) { it.execute(action, context, position) }

    private suspend fun run(action: ActionSpec, execute: suspend (ActionExecutor) -> ActionResult): ActionResult {
        val named = displayOf(action)
        if (named != TalkSurfaceKind.PHONE) awaitCar()
        val connected = carConnected()
        val display = named ?: if (connected) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE
        if (display == TalkSurfaceKind.CAR && !connected) return ActionResult.Failed("Your car display isn't connected.")
        val result = execute(on(display))
        if (!connected) return result
        return when (result) {
            is ActionResult.Done -> ActionResult.Done("On ${words(display)}: ${result.detail}")
            is ActionResult.Partial -> ActionResult.Partial("On ${words(display)}: ${result.detail}")
            is ActionResult.Failed -> result
        }
    }

    /**
     * Saved layouts, apps and themes are the same for both displays, so the phone can say what is wrong for a car that is
     * not there. Only what is on the car's layout is not known then.
     */
    override fun check(action: ActionSpec): ActionCheck {
        val connected = carConnected()
        val display = displayOf(action) ?: if (connected) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE
        val unknown = display == TalkSurfaceKind.CAR && !connected && action.command != ScreenEditorActionExecutor.FULL_SCREEN
        return (if (unknown) phone else on(display)).check(action)
    }

    override fun describe(action: ActionSpec): String {
        val display = displayOf(action) ?: return phone.describe(action)
        return "${on(display).describe(action)}, on ${words(display)}"
    }

    private fun on(display: TalkSurfaceKind) = if (display == TalkSurfaceKind.CAR) car else phone

    companion object {
        /** The action parameter that names the display. */
        const val DISPLAY: String = "display"

        /** What an action asked for on [display] says about it. */
        fun place(display: TalkSurfaceKind): Map<String, String> = mapOf(DISPLAY to display.name.lowercase())

        fun displayOf(action: ActionSpec): TalkSurfaceKind? =
            TalkSurfaceKind.entries.firstOrNull { it.name.equals(action.parameters[DISPLAY], ignoreCase = true) }
    }
}
