// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** The car coming and going, the time of day, the light and on/off readings; and rules that run without a car. */
class AwayTriggersTest {
    private val registry = SignalRegistry.standard()
    private val clock = ManualClock(1_000)
    private val monitor = DrivingMonitor(SignalStore(registry, clock), clock)
    private val executor = RecordingActionExecutor()
    private var now: LocalDateTime? = LocalDateTime.of(2026, 12, 24, 7, 58) // a Thursday
    private var dark: Boolean? = false
    private val ledger = InMemoryRunLedger()
    private val engine = AutomationEngine(
        registry, monitor, ledger, executor, clock, surroundings = { Surroundings(now, dark) },
        reading = { id ->
            if (id == Signals.FUEL_RANGE) ActionCheck.Refused("No car sends the fuel range.")
            else if (id == Signals.FUEL_LEVEL) ActionCheck.Note("Not every car sends its fuel level.")
            else ActionCheck.Fine
        },
    )
    private val ran get() = executor.calls.size

    private fun rule(trigger: Trigger, conditions: List<Condition> = emptyList(), limits: Limits = Limits(0)) =
        AutomationRule("r", "Rule", trigger, conditions, listOf(ActionSpec("notice", allowance = Allowance.ANY_STATE)), limits)

    private fun turnOn(rule: AutomationRule) {
        check(engine.propose(rule) is RuleChange.Changed)
        check(engine.approve(rule.id, engine.preview(rule.id)!!.fingerprint) is RuleChange.Changed)
    }

    private suspend fun look(afterMs: Long = 250) {
        clock.advance(afterMs)
        engine.tick()
    }

    private suspend fun at(hour: Int, minute: Int, day: Int = 24) {
        now = LocalDateTime.of(2026, 12, day, hour, minute)
        look()
    }

    private fun put(id: SignalId, value: SignalValue) {
        monitor.onSample(SignalSample(id, value, SignalSource.headUnit(), clock.nowMs()))
    }

    // ---------------------------------------------------------------------------------------- the car

    @Test
    fun connectingFiresOncePerSessionAndADropIsNotANewOne() = runTest {
        turnOn(rule(Trigger.CarConnected))
        look()
        monitor.onLink(LinkEvent.LinkUp("a"))
        look()
        look()
        assertEquals(1, ran)
        monitor.onLink(LinkEvent.LinkDown("a"))
        look()
        monitor.onLink(LinkEvent.LinkUp("a"))
        look()
        assertEquals("the same session came back", 1, ran)
        monitor.onLink(LinkEvent.SurfaceReleased("a"))
        look()
        monitor.onLink(LinkEvent.LinkUp("b"))
        look()
        assertEquals(2, ran)
    }

    @Test
    fun aRuleTurnedOnInTheCarWaitsForTheNextConnection() = runTest {
        monitor.onLink(LinkEvent.LinkUp("a"))
        look()
        clock.advance(100)
        turnOn(rule(Trigger.CarConnected))
        look()
        assertEquals(0, ran)
        monitor.onLink(LinkEvent.LinkUp("b"))
        look()
        assertEquals(1, ran)
    }

    @Test
    fun theCarLeavingFiresWithoutACarAndStillKnowsWhatTheCarLastSaid() = runTest {
        turnOn(rule(Trigger.CarDisconnected, listOf(Condition.Expr("fuel_level < 20 %"))))
        monitor.onLink(LinkEvent.LinkUp("a"))
        put(Signals.FUEL_LEVEL, SignalValue.Numeric(12.0, SignalUnit.PERCENT))
        look()
        monitor.onLink(LinkEvent.LinkDown("a"))
        look()
        assertEquals("a drop may come back", 0, ran)
        monitor.onLink(LinkEvent.SurfaceReleased("a"))
        look()
        assertEquals(1, ran)
        assertEquals("a", executor.calls.single().context.sessionId)
        assertEquals("Ran when your car disconnected.", engine.history("r").single().sentence)
        look()
        assertEquals(1, ran)
    }

    // ---------------------------------------------------------------------------------------- the time

    @Test
    fun aTimeOfDayComesOnceOnItsDaysWithNoCar() = runTest {
        turnOn(rule(Trigger.TimeOfDay(8 * 60, listOf(1, 2, 3, 4, 5))))
        at(7, 59)
        assertEquals(0, ran)
        at(8, 0)
        at(8, 1)
        assertEquals(1, ran)
        // The clock is set back, and in autumn an hour comes twice.
        at(7, 30)
        at(8, 0)
        assertEquals("once a day", 1, ran)
        at(7, 59, day = 26)
        at(8, 0, day = 26)
        assertEquals("not on a Saturday", 1, ran)
        at(7, 59, day = 28)
        at(8, 3, day = 28)
        assertEquals("a few minutes late still counts", 2, ran)
        assertEquals("Ran at 08:00.", engine.history("r").first().sentence)
    }

    @Test
    fun aTimeThatPassedWhileThePhoneSleptIsRecordedAndNotMadeUpFor() = runTest {
        turnOn(rule(Trigger.TimeOfDay(8 * 60)))
        at(7, 0)
        at(9, 30)
        assertEquals(0, ran)
        val missed = engine.history("r").single()
        assertEquals(HoldReason.MISSED, missed.holdReason)
        assertEquals("Skipped. The phone was asleep at 08:00.", missed.sentence)
        assertEquals("it does not use up the wait", true, engine.explain("r")!!.has<Reason.Armed>())
    }

    @Test
    fun timeAcrossMidnightAndTurningOnAfterTheTime() = runTest {
        now = LocalDateTime.of(2026, 12, 24, 23, 58)
        turnOn(rule(Trigger.TimeOfDay(23 * 60 + 59)))
        look()
        at(0, 1, day = 25)
        assertEquals("due yesterday, two minutes ago", 1, ran)
        engine.pause("r")
        at(23, 59, day = 25)
        engine.resume("r")
        look()
        assertEquals("its minute was already there when it was turned on", 1, ran)
    }

    // ---------------------------------------------------------------------------------------- the light

    @Test
    fun theCarsNightSettingComesBeforeThePhones() = runTest {
        turnOn(rule(Trigger.LightChanged(dark = true)))
        look()
        dark = true
        look()
        assertEquals("the phone went dark with no car", 1, ran)
        monitor.onLink(LinkEvent.LinkUp("a"))
        put(Signals.NIGHT, SignalValue.Flag(false))
        look()
        put(Signals.NIGHT, SignalValue.Flag(true))
        look()
        assertEquals("then the car's own", 2, ran)
        look(60_000)
        assertEquals(2, ran)
    }

    @Test
    fun whatTheLightAlreadyWasDoesNotFire() = runTest {
        dark = true
        turnOn(rule(Trigger.LightChanged(dark = true)))
        look()
        look()
        assertEquals(0, ran)
    }

    // ---------------------------------------------------------------------------------------- on and off

    @Test
    fun aReadingThatTurnsOnFiresOnlyOnTheChange() = runTest {
        turnOn(rule(Trigger.SignalSwitched("fuel_low", true)))
        monitor.onLink(LinkEvent.LinkUp("a"))
        put(Signals.FUEL_LOW, SignalValue.Flag(true))
        look()
        assertEquals("already so when the car connected", 0, ran)
        put(Signals.FUEL_LOW, SignalValue.Flag(false))
        look()
        put(Signals.FUEL_LOW, SignalValue.Flag(true))
        look()
        look()
        assertEquals(1, ran)
        assertEquals("Ran when fuel got low.", engine.history("r").first().sentence)
    }

    // ---------------------------------------------------------------------------------------- without a car

    @Test
    fun runsWithoutACarHaveKeysOfTheirOwn() = runTest {
        turnOn(rule(Trigger.TimeOfDay(8 * 60), limits = Limits(0, oncePerTrip = true)))
        at(7, 59)
        at(8, 0)
        monitor.onLink(LinkEvent.LinkUp("a"))
        at(9, 0)
        monitor.onLink(LinkEvent.SurfaceReleased("a"))
        at(7, 59, day = 25)
        at(8, 0, day = 25)
        val keys = engine.history("r").map { it.key }
        assertEquals("another stretch without a car is another trip", 2, ran)
        assertTrue("$keys", keys.all { it.sessionId.startsWith("away-") })
        assertNotEquals(keys[0].sessionId, keys[1].sessionId)
    }

    @Test
    fun aRunWithoutACarIsNotDroppedWhenOneConnectsFirstAndACarsRunIs() = runTest {
        turnOn(rule(Trigger.TimeOfDay(8 * 60)))
        engine.step()
        now = LocalDateTime.of(2026, 12, 24, 8, 0)
        clock.advance(250)
        val pending = engine.step().pending.single()
        monitor.onLink(LinkEvent.LinkUp("a"))
        assertTrue((engine.execute(pending) as RunOutcome.Finished).record.status.carriedOut)

        engine.edit("r", RuleEdit(trigger = Trigger.CarConnected))
        engine.approve("r", engine.preview("r")!!.fingerprint)
        clock.advance(250)
        monitor.onLink(LinkEvent.LinkUp("b"))
        val connected = engine.step().pending.single()
        monitor.onLink(LinkEvent.SurfaceReleased("b"))
        assertEquals(HoldReason.SESSION_ENDED, (engine.execute(connected) as RunOutcome.Finished).record.holdReason)
    }

    @Test
    fun onlyInParkNeverRunsWithoutACar() = runTest {
        val parkOnly = rule(Trigger.TimeOfDay(8 * 60)).let {
            it.copy(actions = it.actions.map { a -> a.copy(allowance = Allowance.VERIFIED_PARK_ONLY) })
        }
        turnOn(parkOnly)
        at(7, 59)
        at(8, 0)
        assertEquals(0, ran)
        assertEquals("No car was connected, so Park couldn't be confirmed.", engine.history("r").single().detail)
    }

    // ---------------------------------------------------------------------------------------- before approval

    @Test
    fun aReadingThatCannotArriveIsRefusedAndAnUncertainOneExplained() {
        engine.propose(rule(Trigger.SignalCrossed("fuel_range", Trigger.Direction.BELOW, 50.0)))
        val refused = engine.preview("r")!!
        assertEquals(listOf("No car sends the fuel range."), refused.problems)
        assertTrue(engine.approve("r", refused.fingerprint) is RuleChange.Invalid)
        engine.edit("r", RuleEdit(trigger = Trigger.CarConnected, conditions = listOf(Condition.Expr("fuel_level < 9 %"))))
        val explained = engine.preview("r")!!
        assertTrue(explained.problems.isEmpty())
        assertTrue(explained.notes.contains("Not every car sends its fuel level."))
    }

    @Test
    fun theNewTriggersAreDescribedValidatedAndSurviveTheFile() {
        val said = mapOf(
            Trigger.CarConnected to "When your car connects",
            Trigger.CarDisconnected to "When your car disconnects",
            Trigger.TimeOfDay(485, listOf(5, 1)) to "At 08:05 on Monday and Friday",
            Trigger.TimeOfDay(0) to "At 00:00 every day",
            Trigger.TimeOfDay(60, listOf(6, 7)) to "At 01:00 on weekends",
            Trigger.LightChanged(false) to "When it gets light",
            Trigger.SignalSwitched("parking_brake", false) to "When the parking brake turns off",
        )
        for ((trigger, text) in said) {
            assertEquals(text, RulePreviewer.describeTrigger(trigger, registry))
            assertTrue(RuleValidator.validate(rule(trigger), registry).isEmpty())
        }
        val rules = said.keys.mapIndexed { i, t -> rule(t).copy(id = "r$i") }
        assertEquals(rules, (RuleBookJson.decode(RuleBookJson.encode(rules)) as Decoded.Ok).value)
        for (bad in listOf(Trigger.TimeOfDay(1440), Trigger.TimeOfDay(5, listOf(8)), Trigger.SignalSwitched("speed", true))) {
            assertEquals("$bad", 1, RuleValidator.validate(rule(bad), registry).size)
        }
    }

    @Test
    fun aBusyRuleDoesNotPushOutWhatHappenedToTheOthers() {
        fun record(rule: String, edge: Int) = RunRecord(RunKey(rule, "s", edge), 1, 0, RunStatus.EXECUTED, "")
        val records = (1..5).map { record("quiet", it) } + (1..200).map { record("busy", it) }
        val kept = RunRetention.DEFAULT.retain(records).groupingBy { it.key.ruleId }.eachCount()
        assertEquals(5, kept["quiet"])
        assertTrue("$kept", kept.getValue("busy") <= 51)
    }
}
