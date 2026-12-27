// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.Surroundings
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a row of the Automations page says about its rule: what keeps it from working, what it waits for, what can be tried. */
class AutomationRowsTest {
    private val clock = ManualClock(10_000)
    private val registry = SignalRegistry.standard()
    private val monitor = DrivingMonitor(SignalStore(registry, clock), clock)
    private var result: ActionResult = ActionResult.Done()
    private val engine = AutomationEngine(
        registry, monitor, InMemoryRunLedger(), RecordingActionExecutor { result }, clock,
        surroundings = { Surroundings(dark = true) },
    )
    private val model = AutomationsModel(engine, registry, SyntheticDrives.ALL)

    private fun on(trigger: Trigger, condition: String? = null) {
        val rule = AutomationRule(
            "r", "Rule", trigger, listOfNotNull(condition?.let { Condition.Expr(it) }),
            listOf(ActionSpec("open_app", mapOf("package" to "x"), Allowance.ANY_STATE)), Limits(0),
        )
        engine.propose(rule)
        engine.approve(rule.id, rule.fingerprint)
    }

    private fun row(): RuleRow = model.snapshot().rules.single()

    private fun sample(kmh: Double, gear: GearPosition?) {
        val car = SignalSource.headUnit()
        monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(kmh, SignalUnit.KM_PER_H), car, clock.nowMs()))
        if (gear != null) monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(gear), car, clock.nowMs()))
    }

    private suspend fun driveAndPark() {
        monitor.onLink(LinkEvent.LinkUp("trip"))
        repeat(6) { clock.advance(250); sample(30.0, GearPosition.DRIVE); engine.tick() }
        repeat(10) { clock.advance(250); sample(0.0, GearPosition.PARK); engine.tick() }
    }

    @Test
    fun aFailedRunIsSaidInTheRowAndACompleteOneIsNot() = runTest {
        on(Trigger.BecameParked())
        assertNull(row().trouble)
        result = ActionResult.Failed("Turn on App windows to open Music.")
        driveAndPark()
        assertEquals("Didn't finish. Turn on App windows to open Music.", row().trouble)
        result = ActionResult.Done()
        driveAndPark()
        assertNull(row().trouble)
        assertEquals(2, row().history.size)
    }

    @Test
    fun aRuleThatNeverRanIsNotSaidToHaveRun() = runTest {
        on(Trigger.LightChanged(dark = true))
        engine.tick()
        assertEquals(listOf("Waiting for it to get light first."), row().now)
        assertTrue(row().history.isEmpty())
    }

    @Test
    fun aSkippedRunIsNotSaidToHaveRunEither() = runTest {
        on(Trigger.BecameParked(), "fuel_level < 20 %")
        driveAndPark()
        assertTrue(row().history.single().text.startsWith("Skipped."))
        assertTrue("${row().now}", "Waiting for your next drive." in row().now)
        assertTrue("${row().now}", row().now.none { "ran" in it })
    }

    @Test
    fun whetherParkIsConfirmedIsSaidOnlyWhereItMatters() = runTest {
        on(Trigger.SignalCrossed("fuel_level", Trigger.Direction.BELOW, 15.0))
        monitor.onLink(LinkEvent.LinkUp("trip"))
        sample(0.0, null)
        engine.tick()
        assertTrue("${row().now}", row().now.isNotEmpty() && row().now.none { "Park" in it })
        engine.delete("r")
        on(Trigger.BecameParked())
        engine.tick()
        assertTrue("${row().now}", row().now.any { "Can't confirm Park" in it })
    }

    @Test
    fun aStateIsNotRepeatedAsSomethingItWaitsFor() {
        on(Trigger.BecameParked())
        engine.pause("r")
        assertTrue(row().now.isEmpty())
    }

    @Test
    fun onlyADriveWithTheReadingsItAsksForIsOffered() {
        on(Trigger.BecameParked())
        assertEquals(SyntheticDrives.ALL.keys.sorted(), row().drives)
        engine.delete("r")
        on(Trigger.SignalSwitched("parking_brake", on = true))
        assertEquals(listOf(SyntheticDrives.DRIVE.name), row().drives)
        engine.delete("r")
        on(Trigger.BecameParked(), "fuel_level < 20 %")
        assertTrue(row().drives.isEmpty())
        assertEquals(listOf("fuel level"), row().drivesLack)
        engine.delete("r")
        on(Trigger.TimeOfDay(450))
        assertTrue("a drive has no clock", row().drives.isEmpty() && row().drivesLack.isEmpty())
    }

    @Test
    fun whatATestDriveSaidGoesWithAnEdit() = runTest {
        on(Trigger.BecameParked())
        var ui = model.onIntent(AutomationIntent.DryRun("r", SyntheticDrives.DRIVE.name), AutomationsUi())
        assertTrue(ui.dryRun!!, "It would run once" in ui.dryRun!!)
        ui = model.onIntent(AutomationIntent.Edit("r"), ui)
        ui = model.onIntent(AutomationIntent.ChangeDraft(ui.editor!!.draft.copy(trigger = Trigger.StartedDriving())), ui)
        ui = model.onIntent(AutomationIntent.SaveDraft(ui.editor!!.preview!!.fingerprint, turnOn = true), ui)
        assertNull(ui.dryRun)
    }
}
