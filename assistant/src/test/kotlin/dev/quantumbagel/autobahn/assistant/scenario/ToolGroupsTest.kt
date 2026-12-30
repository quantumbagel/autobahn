// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.examples.ReadOutTool
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which tools a request declares, over a conversation. */
class ToolGroupsTest {
    private val ScriptedProvider.tools get() = requests.last().tools.map { it.name }

    @Test
    fun aRequestDeclaresEveryToolThatWorksInOneOrderForTheWholeConversation() = runTest {
        val provider = ScriptedProvider()
        val r = rig(provider = provider)
        suspend fun ask(words: String, vararg calls: String): List<String> {
            calls.forEach { provider.enqueue(step(call(it, "query" to "garden", "near" to "Columbus"))) }
            provider.enqueue(say("ok"))
            r.session.submit(UserInput.Typed(words))
            return provider.tools
        }

        val first = ask("can you stop the song for a moment?")
        assertEquals("nothing is left to ask for", r.registry.all.map { it.name }.toSet(), first.toSet())
        assertTrue("${first.size}", first.size <= 50)
        for (words in listOf("open PodCatch whenever I park", "Zapami\u0119taj, \u017ce pij\u0119 czarn\u0105 kaw\u0119")) assertEquals("what a service cached stays good", first, ask(words))
        assertEquals(first, ask("gardens in Columbus?", "places_search"))
        // Every request sends this. A tool explains itself in few words.
        val size = provider.requests.last().tools.sumOf { it.description.length + it.parameters.toString().length }
        assertTrue("$size", size < 45_000)
        assertTrue("a new tool explains itself, not the instructions", provider.requests.last().system.length < 3_500)
    }

    @Test
    fun whatIsOffIsToldWithWhereToTurnItOnInsteadOfDeclared() = runTest {
        val provider = ScriptedProvider(listOf(say("ok"), say("ok")))
        val r = rig(provider = provider)
        r.web.available = false
        r.places.available = false
        r.navigation.available = false
        r.control.off = "Assisted control is off. Turn it on in Assistant settings."
        r.session.submit(UserInput.Typed("szukaj w internecie"))
        val off = provider.requests.single()
        assertEquals(emptyList<String>(), listOf("web_search", "places_search", "app_action").filter { it in provider.tools })
        assertFalse("nor are the tools for places that can't be found", "place_hours" in provider.tools)
        assertEquals(
            listOf(
                "- searching the web: No web search service is set up. One can be added in Assistant settings, Search.",
                "- searching for places: No places service is set up. One can be added in Assistant settings, Search.",
                "- starting navigation: No navigation app is available.",
                "- using the app: Assisted control is off. Turn it on in Assistant settings.",
            ),
            off.system.lines().takeLastWhile { it.startsWith("- ") },
        )
        r.web.available = true
        r.session.submit(UserInput.Typed("a teraz?"))
        assertTrue("web_search" in provider.tools)
    }

    private fun example(name: String, group: ToolGroup): Tool = object : Tool by ReadOutTool(name, OutsideText.MESSAGE, { listOf("x") }) {
        override val group = group
    }

    /** Above the limit the model asks for a group, whatever language the person speaks. */
    @Test
    fun withSixtyToolsARequestStaysSmallAndTheGroupUnusedForLongestLeavesFirst() = runTest {
        val topics = listOf("messages", "calendar", "news", "timers", "weather", "lists", "calls")
        val more = topics.flatMap { t -> (1..5).map { example("${t}_$it", ToolGroup("x$t", "read and change $t")) } }
        val provider = ScriptedProvider()
        val r = rig(provider = provider, extraTools = more, confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED))
        assertTrue("${r.registry.all.size}", r.registry.all.size >= 60)
        suspend fun ask(words: String, vararg calls: Pair<String, String?>): List<String> {
            for ((tool, group) in calls) provider.enqueue(step(call(tool, *listOfNotNull(group?.let { "group" to it }).toTypedArray())))
            provider.enqueue(say("ok"))
            r.session.submit(UserInput.Typed(words))
            return provider.tools
        }

        val plain = ask("pause the music")
        assertTrue("$plain", plain.size <= 16 && plain.last() == "more_tools")
        assertTrue(provider.requests.last().tools.sumOf { it.description.length + it.parameters.toString().length } < 14_000)
        provider.enqueue(step(call("more_tools", "group" to "memory")), step(call("remember_preference", "key" to "kawa", "value" to "czarna")), say("Zapami\u0119tane."))
        val out = r.session.submit(UserInput.Typed("Zapami\u0119taj, \u017ce pij\u0119 czarn\u0105 kaw\u0119"))
        assertEquals("nobody is told of it", listOf("remember_preference"), out.executions.map { it.tool })
        assertEquals("czarna", r.memory.view().single().value)
        assertEquals("at the end, so that what was there keeps its place", plain.dropLast(1), provider.tools.take(plain.size - 1))
        assertFalse("what is there isn't offered again", "memory:" in provider.requests.last().tools.last().description)
        assertTrue("a follow-up says nothing of what it is about", "remember_preference" in ask("and that I like it hot"))

        for (t in topics) {
            val now = ask("my $t", "more_tools" to "x$t")
            assertTrue("$now", "${t}_1" in now && now.size <= 31)
        }
        assertTrue("the last two stay", "lists_1" in provider.tools && "calls_1" in provider.tools)
        assertFalse("the first is gone", "messages_1" in provider.tools)
        assertTrue("and can be had again", "xmessages:" in provider.requests.last().tools.last().description)
        ask("Ugotuj obiad", "more_tools" to "cooking")
        val answer = provider.requests.last().messages.filterIsInstance<ModelMessage.ToolOutput>().last().content.toString()
        assertTrue(answer, "There is no such group" in answer && "automations" in answer)

        r.session.end()
        assertEquals("a new conversation", plain, ask("hello"))
        assertEquals("declared or not, a tool runs", TurnStatus.COMPLETED, run { ask("go on", "timers_3" to null); r.session.lastOutcome!!.status })
        assertTrue("and its group is what this is about", "timers_1" in provider.tools)
        provider.enqueue(step(call("places_search", "query" to "garden", "near" to "Columbus")))
        assertTrue("found places can be compared at once", "places_compare" in ask("gardens in Columbus?"))
    }
}
