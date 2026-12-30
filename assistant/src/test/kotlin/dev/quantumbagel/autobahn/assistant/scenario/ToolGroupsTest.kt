// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.examples.ReadOutTool
import dev.quantumbagel.autobahn.assistant.metrics.Counter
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
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which tools a request declares, over a conversation. */
class ToolGroupsTest {
    private val ScriptedProvider.tools get() = requests.last().tools.map { it.name }

    @Test
    fun toolsComeWithTheWordsTheNamesAndTheResultsTheyAreForAndStayForTheFollowUp() = runTest {
        val provider = ScriptedProvider()
        val r = rig(provider = provider)
        r.editor.submit(EditRequest("s", EditSource.TOUCH, r.editor.live.revision, EditOp.SaveAs("Dojazd")))
        suspend fun ask(words: String, vararg calls: String): List<String> {
            calls.forEach { provider.enqueue(step(call(it, "query" to "garden", "near" to "Columbus"))) }
            provider.enqueue(say("ok"))
            r.session.submit(UserInput.Typed(words))
            return provider.tools
        }

        val first = ask("can you stop the song for a moment?")
        assertTrue("$first", first.size <= 16 && first.last() == "more_tools")
        val rules = ask("open PodCatch whenever I park")
        assertEquals("at the end, so that what was there keeps its place", first.dropLast(1), rules.take(first.size - 1))
        assertTrue("$rules", "automation_propose" in rules)
        assertFalse("what is there isn't offered again", "automations:" in provider.requests.last().tools.last().description)
        assertEquals("a follow-up says nothing of what it is about", rules, ask("and only once a day"))

        // The name of something they made, in a language nothing here knows.
        assertTrue("layout_open" in ask("prze\u0142\u0105cz na dojazd"))
        assertFalse("place_hours" in provider.tools)
        assertTrue("found places can be compared at once", "places_compare" in ask("gardens in Columbus?", "places_search"))

        r.session.end()
        assertEquals("a new conversation", first, ask("hello"))
        r.session.localFirst = true
        r.session.submit(UserInput.Typed("switch to my Dojazd layout"))
        assertTrue("what the phone did by itself was talked about too", "layout_manage" in ask("now get rid of it"))
    }

    @Test
    fun aGroupThatNoWordBroughtIsHadForOneRequestInAnyLanguage() = runTest {
        val provider = ScriptedProvider(listOf(
            step(call("more_tools", "group" to "memory")), step(call("remember_preference", "key" to "kawa", "value" to "czarna")), say("Zapami\u0119tane."),
            step(call("more_tools", "group" to "cooking")), say("Nie umiem."),
        ))
        val r = rig(provider = provider, confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED))
        val out = r.session.submit(UserInput.Typed("Zapami\u0119taj, \u017ce pij\u0119 czarn\u0105 kaw\u0119"))
        assertTrue("memory:" in provider.requests[0].tools.last().description)
        assertFalse(provider.requests[0].tools.any { it.name == "remember_preference" })
        assertTrue(provider.requests[1].tools.any { it.name == "remember_preference" })
        assertEquals(TurnStatus.COMPLETED, out.status)
        assertEquals("nobody is told of it", listOf("remember_preference"), out.executions.map { it.tool })
        assertEquals("czarna", r.memory.view().single().value)

        r.session.submit(UserInput.Typed("Ugotuj obiad"))
        val answer = provider.requests.last().messages.filterIsInstance<ModelMessage.ToolOutput>().last().content.toString()
        assertTrue(answer, "There is no such group" in answer && "automations" in answer)
        assertEquals(2, r.metrics.snapshot().counters[Counter.TOOL_GROUPS_ASKED_FOR]?.toInt())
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
        assertFalse("nor are the tools for places that can't be found offered", "places:" in off.tools.last().description)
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

    @Test
    fun withSixtyToolsARequestStaysSmallAndTheGroupUnusedForLongestLeavesFirst() = runTest {
        val topics = listOf("messages", "calendar", "news", "timers", "weather", "lists", "calls")
        val more = topics.flatMap { t -> (1..5).map { example("${t}_$it", ToolGroup(t, "read and change $t", t)) } }
        val provider = ScriptedProvider()
        val r = rig(provider = provider, extraTools = more)
        assertTrue("${r.registry.all.size}", r.registry.all.size >= 60)
        suspend fun ask(words: String): List<String> {
            provider.enqueue(say("ok"))
            r.session.submit(UserInput.Typed(words))
            return provider.tools
        }

        val plain = ask("pause the music")
        assertTrue("$plain", plain.size <= 16)
        // It was 23,400 with 36 tools.
        assertTrue(provider.requests.last().tools.sumOf { it.description.length + it.parameters.toString().length } < 14_000)
        assertTrue("a new tool explains itself, not the instructions", provider.requests.last().system.length < 3_500)
        for (t in topics) {
            val now = ask("my $t")
            assertTrue("$now", "${t}_1" in now && now.size <= 31)
        }
        assertTrue("the last two stay", "lists_1" in provider.tools && "calls_1" in provider.tools)
        assertFalse("the first is gone", "messages_1" in provider.tools)
        assertTrue("and can be had again", "messages:" in provider.requests.last().tools.last().description)

        // Everything asked for at once is there, however much it is.
        assertTrue(ask(topics.joinToString(" and ")).containsAll(topics.map { "${it}_1" }))
        r.session.end()
        ask("hello")
        provider.enqueue(step(call("timers_3")), say("ok"))
        val undeclared = r.session.submit(UserInput.Typed("go on"))
        assertEquals("declared or not, a tool runs", TurnStatus.COMPLETED, undeclared.status)
        assertTrue("and its group is what this is about", "timers_1" in provider.tools)
    }
}
