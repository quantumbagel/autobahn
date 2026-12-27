// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.control.UnavailableAppControl
import dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.fake.FixedToday
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.gate.CapabilitySwitch
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.policy.Capability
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
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek

/**
 * `AppWindowsTools` decorates `layout_place` and `installed_apps` by delegation. These tests pin that a decorated tool
 * meets the session's gate (availability → app permission → confirmation) exactly as the undecorated one: same stage
 * stops it, same confirmation asked once, never executed when blocked.
 */
class AppWindowsGateTest {
    private val hosting = object : AppPaneHosting {
        override fun embedded(): EmbeddedPanes = EmbeddedPanes.Off
        override fun systemSplit() = false
    }

    private fun catalog() = AndroidAppCatalog(
        object : PackageSource {
            override fun entries() = listOf(
                PackageEntry(
                    "org.example.clock",
                    "Example Clock",
                    launchable = true,
                    mediaBrowserService = false
                )
            )
        },
        { DisplayMode.LOCAL },
        { null },
        { UnavailableAppControl() },
        { _, _ -> false },
        "dev.quantumbagel.autobahn",
        Clock { 0 },
        hosting = hosting,
    )

    /** A stand-in under a decorated name, with the sensitivity and assessment a test needs; counts runs. */
    private class Stand(override val name: String, override val sensitivity: Sensitivity, private val a: Assessment) :
        Tool {
        var runs = 0
        override val description = "stand-in"
        override val params = emptyList<dev.quantumbagel.autobahn.assistant.tool.Param>()
        override val capability = ToolCapability.LAYOUT

        override fun assess(args: ToolArgs, ctx: ToolContext) = a

        override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
            runs++
            return ctx.result(this, ResultStatus.OK, "ran")
        }
    }

    private class Outcome(val execution: ToolExecution, val asked: List<String>)

    private suspend fun TestScope.run(
        registry: (DashboardHost, AndroidAppCatalog, DrivingMonitor, Clock) -> ToolRegistry,
        call: String,
        args: kotlinx.serialization.json.JsonObject = obj(),
        switches: CapabilitySwitch = CapabilitySwitch.ALL_ON,
        driving: Boolean = false,
        answer: ConfirmationAnswer = ConfirmationAnswer.DECLINED,
    ): Outcome {
        val clock = Clock { testScheduler.currentTime }
        val vclock = VehicleClock { testScheduler.currentTime }
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        if (driving) {
            val now = testScheduler.currentTime
            monitor.onLink(LinkEvent.LinkUp("car-1"))
            monitor.onSample(
                SignalSample(
                    Signals.GEAR,
                    SignalValue.Gear(GearPosition.DRIVE),
                    SignalSource.headUnit(),
                    now
                )
            )
            monitor.onSample(
                SignalSample(
                    Signals.SPEED,
                    SignalValue.Numeric(50.0, SignalUnit.KM_PER_H),
                    SignalSource.headUnit(),
                    now
                )
            )
        }
        val tiles = TileRegistry.builtIn()
        val editor = ScreenEditor(
            InMemoryScreenStore(Screens.row(listOf("tile:media")), clock), tiles, clock, { DisplayProfiles.WIDE_CAR },
            VehicleBridge.parkGate { monitor },
        )
        val dashboard = DashboardHost(editor, tiles, { DisplayProfiles.WIDE_CAR })
        val catalog = catalog()
        val confirmations = ScriptedConfirmations(default = answer)
        val session = AssistantSession(
            ScriptedProvider().enqueue(ScriptedProvider.call(call, args), ScriptedProvider.say("done")),
            registry(dashboard, catalog, monitor, clock), monitor, confirmations, clock, backgroundScope,
            dashboard = dashboard, apps = catalog, switches = switches,
        )
        val e = session.submit(UserInput.Typed("put Clock next to the media tile")).executions.single()
        return Outcome(e, confirmations.asked.map { it.whatWillHappen })
    }

    private fun standard(d: DashboardHost, c: AndroidAppCatalog, m: DrivingMonitor, clock: Clock) =
        StandardTools.registry(StandardPorts(apps = c, today = FixedToday(DayOfWeek.SATURDAY)), clock, m, d, null, null)

    private val plain =
        { d: DashboardHost, c: AndroidAppCatalog, m: DrivingMonitor, clock: Clock -> standard(d, c, m, clock) }
    private val decorated = { d: DashboardHost, c: AndroidAppCatalog, m: DrivingMonitor, clock: Clock ->
        AppWindowsTools.adapt(standard(d, c, m, clock), hosting, c)
    }

    private fun assertSameGate(a: Outcome, b: Outcome) {
        assertEquals(a.execution.blockedAt, b.execution.blockedAt)
        assertEquals(a.execution.result.status, b.execution.result.status)
        assertEquals(a.asked, b.asked)
    }

    private val placeClock = obj("content" to "app:org.example.clock", "beside" to "p1")

    @Test
    fun `a switched-off capability stops the decorated tools at availability, like the plain ones`() = runTest {
        val off = CapabilitySwitch { it != ToolCapability.LAYOUT && it != ToolCapability.APP_CATALOG }
        for (call in listOf("layout_place" to placeClock, "installed_apps" to obj())) {
            val p = run(plain, call.first, call.second, switches = off)
            val d = run(decorated, call.first, call.second, switches = off)
            assertEquals(GateStage.AVAILABILITY, d.execution.blockedAt)
            assertSameGate(p, d)
            assertTrue(
                "no App windows hint, so the decorator never ran",
                d.execution.result.facts[AppWindowsTools.FIELD] == null
            )
        }
    }

    @Test
    fun `nothing blocks - the decorated tools run after every stage and ask nothing extra`() = runTest {
        val d = run(decorated, "layout_place", placeClock)
        assertNull(d.execution.blockedAt)
        assertEquals("the hint comes from execute, after the gate", ResultStatus.UNSUPPORTED, d.execution.result.status)
        assertTrue(d.asked.isEmpty())
        val apps = run(decorated, "installed_apps")
        assertNull(apps.execution.blockedAt)
        assertTrue(apps.asked.isEmpty())
    }

    @Test
    fun `a consequential tool under a decorated name is confirmed once, the same as undecorated`() = runTest {
        for (name in listOf("layout_place", "installed_apps")) {
            val ask = Assessment(consequence = Consequence(ConsequenceKind.SPEND_MONEY, "Spend nothing, in a test."))
            for (answer in listOf(ConfirmationAnswer.DECLINED, ConfirmationAnswer.APPROVED)) {
                val sp = Stand(name, Sensitivity.CONSEQUENTIAL, ask)
                val sd = Stand(name, Sensitivity.CONSEQUENTIAL, ask)
                val p = run({ _, _, _, _ -> ToolRegistry.of(listOf(sp)) }, name, answer = answer)
                val d = run(
                    { _, c, _, _ -> AppWindowsTools.adapt(ToolRegistry.of(listOf(sd)), hosting, c) },
                    name,
                    answer = answer
                )
                assertSameGate(p, d)
                assertEquals("asked exactly once", listOf("Spend nothing, in a test."), d.asked)
                assertEquals(sp.runs, sd.runs)
                assertEquals(if (answer == ConfirmationAnswer.APPROVED) 1 else 0, sd.runs)
                if (answer == ConfirmationAnswer.DECLINED) assertEquals(GateStage.CONFIRMATION, d.execution.blockedAt)
            }
        }
    }

    @Test
    fun `a layout tool under a decorated name runs while driving, the same as undecorated`() = runTest {
        for (name in listOf("layout_place", "installed_apps")) {
            val editing = Assessment(driving = Capability.DETAILED_LAYOUT_EDITING)
            val sp = Stand(name, Sensitivity.CHANGE, editing)
            val sd = Stand(name, Sensitivity.CHANGE, editing)
            val p = run({ _, _, _, _ -> ToolRegistry.of(listOf(sp)) }, name, driving = true)
            val d = run(
                { _, c, _, _ -> AppWindowsTools.adapt(ToolRegistry.of(listOf(sd)), hosting, c) },
                name,
                driving = true
            )
            assertSameGate(p, d)
            assertNull(d.execution.blockedAt)
            assertEquals(ResultStatus.OK, d.execution.result.status)
            assertEquals(1, sp.runs)
            assertEquals(1, sd.runs)
        }
    }
}
