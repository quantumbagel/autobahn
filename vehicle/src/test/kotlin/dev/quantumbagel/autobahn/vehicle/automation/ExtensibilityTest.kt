// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.Rig
import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.ExprResult
import dev.quantumbagel.autobahn.vehicle.expr.ExprValue
import dev.quantumbagel.autobahn.vehicle.expr.Expression
import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingReason
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.replay.TimelineParse
import dev.quantumbagel.autobahn.vehicle.replay.TimelineParser
import dev.quantumbagel.autobahn.vehicle.signals.Freshness
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A new signal is one descriptor in the registry. These tests add one (`coolant_temp`) and use it everywhere,
 * without a line changed in the store, the policy, the expression evaluator or the engine.
 */
class ExtensibilityTest {
    private val coolant = SignalId("coolant_temp")
    private val registry = SignalRegistry.standard().with(
        SignalDescriptor(coolant, "Coolant temperature", ValueKind.NUMBER, SignalUnit.CELSIUS, freshnessMs = 30_000),
    )

    private val celsius = { x: Double -> SignalValue.Numeric(x, SignalUnit.CELSIUS) }

    @Test
    fun theStoreAgesAndReportsTheNewSignal() {
        val rig = Rig(registry)
        rig.connect()
        rig.put(coolant, celsius(92.5))
        val reading = rig.store.snapshot().reading(coolant)
        assertEquals(celsius(92.5), reading.value)
        assertEquals(SignalUnit.CELSIUS, reading.unit)
        assertEquals(0L, reading.ageMs)
        rig.advance(30_001)
        assertEquals(Freshness.STALE, rig.store.snapshot().reading(coolant).freshness)
    }

    @Test
    fun theStandardRegistryStillRejectsIt() {
        val standard = Rig()
        assertTrue(
            standard.put(
                coolant,
                celsius(92.5)
            ) is dev.quantumbagel.autobahn.vehicle.signals.AcceptResult.Rejected
        )
    }

    @Test
    fun expressionsCanReadItByNameWithUnits() {
        val rig = Rig(registry)
        rig.connect()
        rig.put(coolant, celsius(105.0))
        val expression = (Expression.compile(
            "coolant_temp > 100 °C and coolant_temp < 230 °F",
            ExprNames.of(registry)
        ) as ExprResult.Ok).value
        assertEquals(setOf("coolant_temp"), expression.readings)
        val value = expression.evaluate(VehicleExprInputs(rig.monitor.view()))
        assertEquals(ExprValue.Flag(true), value)

        rig.advance(60_000)
        val stale = expression.evaluate(VehicleExprInputs(rig.monitor.view()))
        assertTrue(stale is ExprValue.Unknown)
        assertTrue((stale as ExprValue.Unknown).reason.contains("coolant_temp is too old"))
    }

    @Test
    fun rulesCanBeValidatedPreviewedAndFiredOnIt() = runTest {
        val rule = AutomationRule(
            id = "overheat", name = "Overheating",
            trigger = Trigger.SignalCrossed("coolant_temp", Trigger.Direction.ABOVE, 105.0),
            conditions = listOf(Condition.Expr("coolant_temp >= 105 °C")),
            actions = listOf(ActionSpec("show_notice", mapOf("text" to "Engine hot"), Allowance.ANY_STATE)),
            limits = Limits(0),
        )
        assertEquals(emptyList<RuleProblem>(), RuleValidator.validate(rule, registry))
        assertTrue(RuleValidator.validate(rule, SignalRegistry.standard()).isNotEmpty())
        assertEquals("When coolant temperature rises above 105 °C", RulePreviewer.describeTrigger(rule.trigger, registry))

        val timeline = (TimelineParser.parse(
            """
            @format autobahn-timeline 1
            0 link up s1
            0-3000/1000 gear drive car
            0-3000/1000 speed 60 car
            0 coolant_temp 90 car
            2000 coolant_temp 108 car
            """.trimIndent(),
            registry,
        ) as TimelineParse.Parsed).timeline
        val s = ReplaySession(timeline, registry).also { it.install(rule) }
        s.runToEnd()
        assertEquals(1, s.recorder.calls.size)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), s.monitor.decision.value)
    }

    @Test
    fun theTimelineParserOnlyKnowsTheSignalWhenItIsRegistered() {
        val text = "@format autobahn-timeline 1\n0 coolant_temp 90 car"
        assertTrue(TimelineParser.parse(text, SignalRegistry.standard()) is TimelineParse.Failed)
        assertTrue(TimelineParser.parse(text, registry) is TimelineParse.Parsed)
    }

    @Test
    fun theSafetyDecisionIsUnchangedByTheExtraSignal() = runTest {
        val plain = ReplaySession(fixture("acceptance-drive-light-gap-park"), SignalRegistry.standard())
        val extended = ReplaySession(fixture("acceptance-drive-light-gap-park"), registry)
        plain.runTo("repeated")
        extended.runTo("repeated")
        assertEquals(plain.monitor.decision.value, extended.monitor.decision.value)
    }
}
