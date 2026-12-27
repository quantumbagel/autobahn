// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.EndpointField
import dev.quantumbagel.autobahn.assistant.android.settings.InMemoryKeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.ui.ConversationEntry
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.FakeRailNavigator
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.gate.GateStage
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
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
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ExtraToolsTest {
    /** An app's tool, as the app would write one. Counts executions so a gate bypass would show. */
    private class AppTool(
        override val name: String,
        override val sensitivity: Sensitivity = Sensitivity.READ,
        private val assessment: Assessment = Assessment(),
    ) : Tool {
        var runs = 0
        override val description = "An app tool for tests."
        override val params = listOf(Param("what", ParamType.STRING, "What to look up.", required = false))
        override val capability = ToolCapability("app_extra")

        override fun assess(args: ToolArgs, ctx: ToolContext) = assessment

        override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
            runs++
            return ctx.result(
                this, ResultStatus.OK, "Found one fuel stop.",
                items = listOf(ResultItem("stop-1", "fuel_stop", mapOf("name" to JsonPrimitive("Example Fuel Stop")))),
                selectable = true,
            )
        }
    }

    private val fuel = AppTool("fuel_stops")
    private val coffee = AppTool(
        "order_coffee", Sensitivity.CONSEQUENTIAL,
        Assessment(consequence = Consequence(ConsequenceKind.SPEND_MONEY, "Order one coffee, charged to your card.")),
    )
    private val wash =
        AppTool("book_car_wash", Sensitivity.CHANGE, Assessment(driving = Capability.DETAILED_LAYOUT_EDITING))

    private class Live(
        val runtime: AssistantRuntime,
        val platform: AssistantRuntimeTest.CountingPlatform,
        val monitor: DrivingMonitor
    )

    private fun toolCall(name: String) =
        """{"choices":[{"message":{"content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"$name","arguments":"{}"}}]}}]}"""

    private fun say(text: String) = """{"choices":[{"message":{"content":"$text"}}]}"""

    /** A configured, switched-on runtime whose provider is the platform's recording HTTP port, scripted per request. */
    private fun TestScope.live(
        extra: List<Tool>,
        enabled: Boolean = true,
        answers: (Int, HttpRequest) -> String,
    ): Live {
        val kv = InMemoryKeyValueStore()
        if (enabled) AssistantSettingsStore(kv).update { it.copy(enabled = true) }
        val platform = AssistantRuntimeTest.CountingPlatform(backgroundScope, kv)
        platform.http.respond = { r -> HttpResponse(200, answers(platform.http.requests.size, r)) }
        val clock = Clock { testScheduler.currentTime }
        val vclock = VehicleClock { testScheduler.currentTime }
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        val tiles = TileRegistry.builtIn()
        val editor = ScreenEditor(
            InMemoryScreenStore(Screens.row(listOf("tile:media")), clock), tiles, clock, { DisplayProfiles.WIDE_CAR },
            VehicleBridge.parkGate { monitor },
        )
        val runtime = AssistantRuntime(
            platform, backgroundScope,
            AssistantDeps(
                editor = { editor }, tiles = tiles, profile = { DisplayProfiles.WIDE_CAR }, monitor = monitor,
                rail = FakeRailNavigator(), clock = clock, extraTools = extra,
            ),
        )
        if (enabled) {
            runtime.onSettingsIntent(
                SettingsIntent.SetEndpoint(
                    EndpointField.PROVIDER,
                    "https://llm.example.test/v1/chat/completions"
                )
            )
            runtime.onSettingsIntent(SettingsIntent.SetModel("model-x"))
            runtime.onSettingsIntent(SettingsIntent.SetStreaming(false))
            runtime.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, TEST_KEY))
        }
        settle()
        return Live(runtime, platform, monitor)
    }

    @Test
    fun `an extra tool is declared, callable in a conversation, and its result reaches the Talk state`() = runTest {
        val l = live(listOf(fuel)) { n, _ -> if (n == 1) toolCall("fuel_stops") else say("There is one fuel stop.") }
        val session = l.runtime.session!!
        assertNotNull(session.registry["fuel_stops"])
        l.runtime.onTalkIntent(TalkIntent.Send("where can I get fuel"))
        settle()
        assertEquals(1, fuel.runs)
        val first = l.platform.http.requests.first().body
        assertTrue("the provider was told about the tool", first.contains("\"fuel_stops\""))
        val talk = l.runtime.talk.value
        assertEquals("There is one fuel stop.", talk.entries.filterIsInstance<ConversationEntry.Reply>().last().text)
        val group = talk.entries.filterIsInstance<ConversationEntry.Results>().single().group
        assertEquals("fuel_stops", group.tool)
        assertEquals(listOf("Example Fuel Stop"), group.rows.map { it.title })
        l.runtime.close()
    }

    @Test
    fun `a consequential extra tool asks for confirmation and does nothing on no`() = runTest {
        val l = live(listOf(coffee)) { n, _ -> if (n == 1) toolCall("order_coffee") else say("Not ordered.") }
        l.runtime.onTalkIntent(TalkIntent.Send("order me a coffee"))
        settle()
        val asked = l.runtime.talk.value.confirmation!!
        assertEquals("Order one coffee, charged to your card.", asked.whatWillHappen)
        assertEquals(ConsequenceKind.SPEND_MONEY, asked.kind)
        l.runtime.onTalkIntent(TalkIntent.Answer(asked.id, approved = false))
        settle()
        assertEquals(0, coffee.runs)
        val e = l.runtime.session!!.lastOutcome!!.executions.single()
        assertEquals(ResultStatus.DECLINED, e.result.status)
        assertEquals(GateStage.CONFIRMATION, e.blockedAt)
        l.runtime.close()
    }

    @Test
    fun `an extra tool that declares a driving capability runs while driving`() = runTest {
        val l = live(listOf(wash)) { n, _ -> if (n == 1) toolCall("book_car_wash") else say("Booked.") }
        val now = testScheduler.currentTime
        l.monitor.onLink(LinkEvent.LinkUp("car-1"))
        l.monitor.onSample(
            SignalSample(
                Signals.GEAR,
                SignalValue.Gear(GearPosition.DRIVE),
                SignalSource.headUnit(),
                now
            )
        )
        l.monitor.onSample(
            SignalSample(
                Signals.SPEED,
                SignalValue.Numeric(50.0, SignalUnit.KM_PER_H),
                SignalSource.headUnit(),
                now
            )
        )
        l.runtime.onTalkIntent(TalkIntent.Send("book a car wash"))
        settle()
        val e = l.runtime.session!!.lastOutcome!!.executions.single()
        assertTrue(l.monitor.recheck().decision.restricted)
        assertEquals(ResultStatus.OK, e.result.status)
        assertNull(e.blockedAt)
        assertEquals(1, wash.runs)
        l.runtime.close()
    }

    @Test
    fun `a name that is a built-in tool, a duplicate or an invalid name is refused when the deps are built`() =
        runTest {
            fun deps(tools: List<Tool>) = AssistantDeps(
                editor = { null }, tiles = TileRegistry.builtIn(), profile = { DisplayProfiles.WIDE_CAR },
                monitor = DrivingMonitor(
                    SignalStore(SignalRegistry.standard(), VehicleClock { 0 }),
                    VehicleClock { 0 }),
                rail = FakeRailNavigator(), extraTools = tools,
            )
            try {
                deps(listOf(AppTool("web_search")))
                fail("a built-in name must be refused")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message, e.message!!.contains("collide with built-in tools: web_search"))
            }
            try {
                deps(listOf(AppTool("fuel_stops"), AppTool("fuel_stops")))
                fail("a duplicate must be refused")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message, e.message!!.contains("fuel_stops is already registered"))
            }
            try {
                deps(listOf(AppTool("Fuel Stops")))
                fail("an invalid name must be refused")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message, e.message!!.contains("tool name must match"))
            }
            deps(emptyList())
        }

    @Test
    fun `the built-in name list is exactly what the full standard registry registers`() = runTest {
        val rig = AssistantRig({ testScheduler.currentTime }, backgroundScope)
        assertEquals(rig.registry.all.map { it.name }.toSet(), BuiltInToolNames.ALL)
    }

    @Test
    fun `the default empty list leaves the manifest unchanged, and the assistant off registers nothing`() = runTest {
        val plain = live(emptyList()) { _, _ -> say("hi") }.runtime.session!!.registry.declarations()
        val with = live(listOf(fuel, coffee)) { _, _ -> say("hi") }.runtime.session!!.registry.declarations()
        assertTrue(plain.map { it.name }.all { it in BuiltInToolNames.ALL })
        assertEquals(plain.toSet(), with.filter { it.name !in setOf("fuel_stops", "order_coffee") }.toSet())
        assertEquals(2, with.size - plain.size)

        val off = live(listOf(fuel), enabled = false) { _, _ -> say("hi") }
        assertNull(off.runtime.session)
        off.runtime.onTalkIntent(TalkIntent.Send("where can I get fuel"))
        settle()
        assertTrue("created: ${off.platform.created}", off.platform.created.isEmpty())
        assertTrue(off.platform.http.requests.isEmpty())
        assertEquals(0, fuel.runs)
        assertFalse(off.runtime.isLive)
    }

    @Test
    fun `the assembled registry is the standard one plus the extras`() {
        val a = AssistantRuntime.assemble(
            dev.quantumbagel.autobahn.assistant.tool.ToolRegistry.of(listOf(AppTool("x_tool"))),
            dev.quantumbagel.autobahn.assistant.android.ports.AppPaneHosting.NONE,
            dev.quantumbagel.autobahn.assistant.android.ports.AndroidAppCatalog(
                object : dev.quantumbagel.autobahn.assistant.android.ports.PackageSource {
                    override fun entries() = emptyList<dev.quantumbagel.autobahn.assistant.android.ports.PackageEntry>()
                },
                { dev.quantumbagel.autobahn.assistant.android.ports.DisplayMode.LOCAL },
                { null },
                { dev.quantumbagel.autobahn.assistant.android.control.UnavailableAppControl() },
                { _, _ -> false },
                "p",
                Clock { 0 },
            ),
            listOf(fuel),
        )
        assertEquals(setOf("x_tool", "fuel_stops"), a.all.map { it.name }.toSet())
    }
}
