// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RulePreviewTest {
    private val registry = SignalRegistry.standard()

    private val rule = parkRule(conditions = listOf(Condition.Expr("speed < 5 km/h and fuel_level > 20 %")))

    @Test
    fun thePreviewSaysTheTriggerTheConditionsAndTheActionsInWords() {
        val preview = RulePreviewer.preview(rule, registry)
        assertEquals("When you park", preview.trigger)
        assertEquals(listOf("Only if the speed is below 5 km/h and the fuel level is above 20 %"), preview.conditions)
        assertEquals(listOf("open_app (app=example, pane=right), only in Park"), preview.actions)
        assertEquals("At most every 1 min.", preview.limits)
        assertEquals(ApprovalState.UNAPPROVED, preview.state)
        assertTrue(preview.notes.contains("Nothing happens until you approve it."))
        assertTrue(preview.notes.contains("If a reading is missing or too old, it doesn't run."))
        assertTrue(preview.notes.contains("It counts once Park holds for 1 s after driving. Connecting while parked doesn't count."))
        assertEquals(rule.fingerprint, preview.fingerprint)
    }

    @Test
    fun theTextFormIsReadable() {
        val text = RulePreviewer.preview(rule, registry).text()
        assertTrue(text, text.startsWith("Rule on-park. Not approved yet.\nWhen you park\n"))
        assertTrue(text.contains("\nOnly if the speed is below 5 km/h and the fuel level is above 20 %\n"))
        assertTrue(text.contains("\nopen_app (app=example, pane=right), only in Park\n"))
        assertTrue(text.contains("\nAt most every 1 min.\n"))
        assertTrue(RulePreviewer.preview(parkRule(), registry).text().lines().none { it.startsWith("Only if") })
    }

    @Test
    fun theStateFollowsApprovalAndPause() {
        val approved = rule.approvedAs("user", 0)
        assertEquals(ApprovalState.APPROVED, RulePreviewer.preview(approved, registry).state)
        assertEquals(ApprovalState.PAUSED, RulePreviewer.preview(approved.copy(paused = true), registry).state)
        assertEquals(ApprovalState.UNAPPROVED, RulePreviewer.preview(approved.copy(limits = Limits(1)), registry).state)
    }

    @Test
    fun otherTriggersAndLimitsAreDescribed() {
        assertEquals(
            "When you start driving",
            RulePreviewer.describeTrigger(Trigger.StartedDriving(500), registry),
        )
        assertEquals(
            "When fuel level falls below 15 %",
            RulePreviewer.describeTrigger(Trigger.SignalCrossed("fuel_level", Trigger.Direction.BELOW, 15.0), registry),
        )
        assertEquals(
            "When outside temperature rises above 30.5 °C",
            RulePreviewer.describeTrigger(
                Trigger.SignalCrossed("outside_temp", Trigger.Direction.ABOVE, 30.5),
                registry
            ),
        )
        assertEquals("Once per trip.", RulePreviewer.describeLimits(Limits(0, true)))
        assertEquals("No limit.", RulePreviewer.describeLimits(Limits(0)))
        assertEquals("At most every 90 s.", RulePreviewer.describeLimits(Limits(90_000)))
        assertEquals("At most every 10 min. Once per trip.", RulePreviewer.describeLimits(Limits(600_000, true)))
        assertEquals("At most every 2 h.", RulePreviewer.describeLimits(Limits(7_200_000)))
    }

    @Test
    fun anAnyStateActionIsLabelledAsSuch() {
        val preview = RulePreviewer.preview(
            rule.copy(actions = listOf(ActionSpec("show_notice", emptyMap(), Allowance.ANY_STATE))), registry,
        )
        assertEquals(listOf("show_notice"), preview.actions)
        assertTrue(preview.notes.none { it.contains("won't run while you're driving") })
    }

    @Test
    fun anExecutorCanDescribeItsOwnCommands() {
        val executor = object : ActionExecutor {
            override suspend fun execute(action: ActionSpec, context: ActionContext): ActionResult = ActionResult.Done()

            override fun describe(action: ActionSpec): String =
                "Open ${action.parameters["app"]} on the ${action.parameters["pane"]}"
        }
        val preview = RulePreviewer.preview(rule, registry, executor)
        assertEquals(
            "Open example on the right, only in Park",
            preview.actions.single()
        )
    }
}
