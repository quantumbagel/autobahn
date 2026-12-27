// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.vehicle.automation.ActionCheck
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.RunKey
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** An automation changes the display it was asked for on, and says which. */
class DisplayActionExecutorTest {
    private var connected = true
    private val ran = mutableListOf<String>()

    private fun on(name: String) = object : ActionExecutor {
        override suspend fun execute(action: ActionSpec, context: ActionContext): ActionResult {
            ran += name
            return if (action.parameters["name"] == "Gone") ActionResult.Failed("It is gone.") else ActionResult.Done("Layout changed.")
        }

        override fun describe(action: ActionSpec) = "switch to ${action.parameters["name"]}"

        override fun check(action: ActionSpec): ActionCheck = ActionCheck.Refused("asked the $name")
    }

    private val executor = DisplayActionExecutor(on("phone"), on("car"), { connected }) {
        if (it == TalkSurfaceKind.CAR) "your car display" else "your phone"
    }

    private fun switch(name: String = "Work", on: TalkSurfaceKind? = null) = ActionSpec(
        "switch_screen", mapOf("name" to name) + (on?.let(DisplayActionExecutor::place) ?: emptyMap()), Allowance.ANY_STATE,
    )

    private suspend fun run(action: ActionSpec) = executor.execute(action, CONTEXT)

    @Test
    fun itRunsOnTheDisplayItNamesAndSaysWhich() = runTest {
        assertEquals(ActionResult.Done("On your phone: Layout changed."), run(switch(on = TalkSurfaceKind.PHONE)))
        assertEquals(ActionResult.Done("On your car display: Layout changed."), run(switch(on = TalkSurfaceKind.CAR)))
        assertEquals(ActionResult.Failed("It is gone."), run(switch("Gone", TalkSurfaceKind.CAR)))
        assertEquals(listOf("phone", "car", "car"), ran)
        assertEquals("switch to Work, on your car display", executor.describe(switch(on = TalkSurfaceKind.CAR)))
        assertEquals("switch to Work, on your phone", executor.describe(switch(on = TalkSurfaceKind.PHONE)))
    }

    @Test
    fun oneThatNamesNoneIsForTheCarAndForThePhoneWithoutOne() = runTest {
        run(switch())
        connected = false
        assertEquals("one display needs no name", ActionResult.Done("Layout changed."), run(switch()))
        assertEquals(listOf("car", "phone"), ran)
        assertEquals("switch to Work", executor.describe(switch()))
    }

    @Test
    fun oneForTheCarNeverChangesThePhoneInstead() = runTest {
        connected = false
        assertEquals(ActionResult.Failed("Your car display isn't connected."), run(switch(on = TalkSurfaceKind.CAR)))
        assertEquals(emptyList<String>(), ran)
    }

    @Test
    fun aRuleForACarThatIsNotThereIsCheckedByWhatBothDisplaysShare() {
        fun asked(command: String, on: TalkSurfaceKind?) = (executor.check(
            ActionSpec(command, on?.let(DisplayActionExecutor::place) ?: emptyMap()),
        ) as ActionCheck.Refused).why
        assertEquals("asked the car", asked("switch_screen", null))
        assertEquals("asked the phone", asked("switch_screen", TalkSurfaceKind.PHONE))
        connected = false
        assertEquals("the saved layouts are the same", "asked the phone", asked("switch_screen", TalkSurfaceKind.CAR))
        assertEquals("only the car knows its windows", "asked the car", asked("full_screen", TalkSurfaceKind.CAR))
        assertEquals("asked the phone", asked("full_screen", null))
    }

    private companion object {
        val CONTEXT = ActionContext(RunKey("rule", "s1", 1), "s1", DrivingDecision.OffTrip, 0)
    }
}
