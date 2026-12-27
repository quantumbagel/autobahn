// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.prompt.PromptBuilder
import dev.quantumbagel.autobahn.assistant.provider.ReplySettings
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.provider.Verbosity
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolDeclaration
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Declarations and prompt lines are reused between model rounds, and never outlive what the tools say now. */
class ToolRegistryReuseTest {
    /** An extension whose texts can change while it is registered, as the [Tool] interface allows. */
    private class FuelCardTool(override val name: String = "fuel_card") : Tool {
        override var description = "Look up the fuel card."
        override var guidance: String? = "Say the balance as given."
        override var params: List<Param> = listOf(
            Param("card", ParamType.STRING, "Which card.", allowed = listOf("work", "home")),
            Param("size", ParamType.STRING, "The step.", required = false, ref = RefKind.SIZE_STEP),
        )
        override val capability = ToolCapability("fuel_card")
        override val sensitivity = Sensitivity.READ
        var available = true
        var onExecute: () -> Unit = {}

        override fun availability(): Availability =
            if (available) Availability.Available else Availability.Unavailable("No card.")

        override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
            onExecute()
            return ctx.result(this, ResultStatus.OK, "Looked up.")
        }
    }

    /** What the registry must send, built without its reuse. As text, so that the order of keys counts too. */
    private fun fresh(registry: ToolRegistry): String = registry.all.map { ToolRegistry.declaration(it) }.toString()

    private fun toolLines(registry: ToolRegistry): List<String> =
        PromptBuilder.system(registry, ReplySettings()).substringAfter("\nTools:\n").lines()

    @Test
    fun repeatedRoundsReuseTheDeclarationsOfBuiltInAndExtensionTools() = runTest {
        val registry = rig(extraTools = listOf(FuelCardTool())).registry
        val first = registry.declarations()
        assertEquals(fresh(registry), first.toString())
        assertEquals(registry.all.map { it.name }, first.map { it.name })
        repeat(3) { assertSame(first, registry.declarations()) }
    }

    @Test
    fun theWireFormOfADeclarationIsUnchanged() {
        val registry = ToolRegistry.of(listOf(FuelCardTool()))
        val expected = """{"type":"object","properties":{""" +
            """"card":{"type":"string","description":"Which card.","enum":["work","home"]},""" +
            """"size":{"type":"string","description":"The step. Accepts 'smaller' or 'bigger'."}},""" +
            """"required":["card"],"additionalProperties":false}"""
        repeat(2) { assertEquals(expected, registry.declarations().single().parameters.toString()) }
    }

    @Test
    fun aChangedDescriptionOrParameterIsDeclaredAtOnceAndOnlyThatToolIsRebuilt() {
        val changing = FuelCardTool()
        val registry = ToolRegistry.of(listOf(FuelCardTool("steady"), changing))
        val before = registry.declarations()

        changing.description = "Look up the new fuel card."
        val described = registry.declarations()
        assertEquals("Look up the new fuel card.", described[1].description)
        assertEquals("a list already handed out keeps its content", "Look up the fuel card.", before[1].description)
        assertSame(before[0], described[0])

        changing.params = emptyList()
        assertEquals(fresh(registry), registry.declarations().toString())
        assertSame(before[0], registry.declarations()[0])
    }

    @Test
    fun aParameterListChangedInPlaceIsNoticed() {
        val allowed = mutableListOf("work")
        val params = mutableListOf(Param("card", ParamType.STRING, "Which card.", allowed = allowed))
        val registry = ToolRegistry.of(listOf(FuelCardTool().also { it.params = params }))
        val before = registry.declarations().toString()

        allowed += "home"
        val widened = registry.declarations().toString()
        assertNotEquals(before, widened)
        assertEquals(fresh(registry), widened)

        params += Param("pin", ParamType.INTEGER, "The PIN.")
        assertNotEquals(widened, registry.declarations().toString())
        assertEquals(fresh(registry), registry.declarations().toString())
    }

    @Test
    fun aCallerCannotChangeWhatTheNextRoundSends() {
        val registry = ToolRegistry.of(listOf(FuelCardTool()))
        val handedOut = registry.declarations()
        val cleared = runCatching { (handedOut as MutableList<ToolDeclaration>).clear() }
        assertTrue(cleared.exceptionOrNull() is UnsupportedOperationException)
        assertEquals(fresh(registry), registry.declarations().toString())
    }

    @Test
    fun addingAToolLeavesTheFirstRegistryAsItWas() {
        val base = ToolRegistry.of(listOf(FuelCardTool()))
        base.declarations()
        toolLines(base)
        val more = base.with(FuelCardTool("toll_card"))

        assertEquals(listOf("fuel_card", "toll_card"), more.declarations().map { it.name })
        assertEquals(2, toolLines(more).size)
        assertEquals(listOf("fuel_card"), base.declarations().map { it.name })
        assertEquals(listOf("- fuel_card: Say the balance as given."), toolLines(base))
    }

    @Test
    fun thePromptFollowsGuidanceThatChangesAppearsOrGoes() {
        val tool = FuelCardTool()
        val registry = ToolRegistry.of(listOf(tool, FuelCardTool("steady")))
        val steady = "- steady: Say the balance as given."
        repeat(2) { assertEquals(listOf("- fuel_card: Say the balance as given.", steady), toolLines(registry)) }
        tool.guidance = "The card is blocked."
        assertEquals(listOf("- fuel_card: The card is blocked.", steady), toolLines(registry))
        tool.guidance = null
        assertEquals(listOf("- fuel_card", steady), toolLines(registry))
    }

    @Test
    fun verbosityAndAnswerOnlyNeverLeakIntoAnotherRound() {
        val registry = ToolRegistry.of(listOf(FuelCardTool()))
        repeat(2) {
            for (verbosity in Verbosity.entries) for (answerOnly in listOf(false, true)) {
                val prompt = PromptBuilder.system(registry, ReplySettings(verbosity = verbosity), answerOnly)
                for (v in Verbosity.entries) assertEquals(v == verbosity, prompt.contains(PromptBuilder.length(v)))
                assertEquals(answerOnly, prompt.contains("No more tools can be used in this turn."))
                assertTrue(prompt.endsWith("\n\nTools:\n- fuel_card: Say the balance as given."))
            }
        }
        assertTrue(PromptBuilder.system(ToolRegistry.EMPTY, ReplySettings()).endsWith("\n\nTools:"))
    }

    @Test
    fun availabilityIsLeftToTheGateAndChangesNeitherText() {
        val tool = FuelCardTool()
        val registry = ToolRegistry.of(listOf(tool))
        val declared = registry.declarations()
        val prompt = PromptBuilder.system(registry, ReplySettings())
        tool.available = false
        assertSame(declared, registry.declarations())
        assertEquals(prompt, PromptBuilder.system(registry, ReplySettings()))
    }

    @Test
    fun aToolThatChangesDuringATurnIsCurrentInTheNextRound() = runTest {
        val tool = FuelCardTool()
        tool.onExecute = {
            tool.description = "Look up the renewed fuel card."
            tool.guidance = "The card was renewed."
        }
        val provider = ScriptedProvider(listOf(step(call("fuel_card", "card" to "work")), say("Done.")))
        val out = rig(provider = provider, extraTools = listOf(tool)).session
            .submit(UserInput.Typed("look up my work fuel card"))

        assertEquals(TurnStatus.COMPLETED, out.status)
        val (first, second) = provider.requests
        assertTrue(first.system.lines().contains("- fuel_card: Say the balance as given."))
        assertTrue(second.system.lines().contains("- fuel_card: The card was renewed."))
        assertFalse(second.system.contains("Say the balance as given."))
        assertEquals("Look up the fuel card.", first.tools.single { it.name == "fuel_card" }.description)
        assertEquals("Look up the renewed fuel card.", second.tools.single { it.name == "fuel_card" }.description)
        for (t in first.tools.filter { it.name != "fuel_card" }) assertSame(t, second.tools.single { it.name == t.name })
    }
}
