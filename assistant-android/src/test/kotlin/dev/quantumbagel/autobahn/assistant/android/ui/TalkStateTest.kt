// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.fake.FakePlaces
import dev.quantumbagel.autobahn.assistant.fake.FixedToday
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.ConfirmationRequest
import dev.quantumbagel.autobahn.assistant.port.DayHours
import dev.quantumbagel.autobahn.assistant.port.OpenInterval
import dev.quantumbagel.autobahn.assistant.port.PlaceRecord
import dev.quantumbagel.autobahn.assistant.port.WeeklyHours
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.Clarification
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tools.StandardPorts
import dev.quantumbagel.autobahn.assistant.tools.StandardTools
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek

class TalkStateTest {
    private val saturday = { opens: Int, closes: Int ->
        WeeklyHours(
            mapOf(
                DayOfWeek.SATURDAY to DayHours.Open(
                    listOf(
                        OpenInterval(
                            opens,
                            closes
                        )
                    )
                )
            )
        )
    }
    private val gardens = listOf(
        PlaceRecord(
            "garden-a",
            "Example Botanical Garden",
            "1 Park Road, Columbus, Ohio",
            39.96,
            -83.00,
            saturday(540, 1020),
            "https://places.example.org/garden-a",
            "garden"
        ),
        PlaceRecord(
            "garden-b",
            "Sample Conservatory",
            "2 Glass Street, Columbus, Ohio",
            null,
            null,
            saturday(600, 1200),
            "https://places.example.org/garden-b",
            "garden"
        ),
    )

    private class Live(scope: TestScope, provider: ScriptedProvider, places: List<PlaceRecord>) {
        val clock = Clock { scope.testScheduler.currentTime }
        private val vclock = VehicleClock { scope.testScheduler.currentTime }
        val memory = LongTermMemory(InMemoryPreferenceStore(), clock)
        lateinit var controller: TalkController
        val confirmations = UiConfirmationPort { controller.confirmationChanged(it) }
        val session = AssistantSession(
            provider,
            StandardTools.registry(
                StandardPorts(places = FakePlaces(places, clock), today = FixedToday(DayOfWeek.SATURDAY)),
                clock, DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock), null, null, memory,
            ),
            DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock),
            confirmations, clock, scope.backgroundScope, memory = memory,
        )

        init {
            controller = TalkController(session, confirmations, null, scope.backgroundScope)
        }

        val state get() = controller.state.value
    }

    @Test
    fun `typed turns share the conversation and results become tappable lists`() = runTest {
        val provider = ScriptedProvider().enqueue(
            ScriptedProvider.call(
                "places_search",
                obj("query" to "botanical gardens", "near" to "Columbus, Ohio", "open_on" to "saturday")
            ),
            ScriptedProvider.say("I found two gardens open on Saturday."),
        )
        val live = Live(this, provider, gardens)
        live.controller.onIntent(TalkIntent.Send("Find two botanical gardens in Columbus, Ohio, open Saturday"))
        settle()
        val entries = live.state.entries
        assertEquals(ConversationEntry.You::class, entries[0]::class)
        assertEquals(InputMode.TYPED, (entries[0] as ConversationEntry.You).mode)
        assertEquals("I found two gardens open on Saturday.", (entries[1] as ConversationEntry.Reply).text)
        val group = (entries[2] as ConversationEntry.Results).group
        assertEquals(ResultKind.PLACES, group.kind)
        assertTrue(group.verified)
        assertEquals(listOf("garden-a", "garden-b"), group.rows.map { it.itemId })
        assertEquals("https://places.example.org/garden-a", group.rows[0].sourceUrl)
        assertTrue(group.rows[0].detail!!.contains("09:00-17:00"))
        assertFalse(live.state.busy)
        assertNull(live.state.selection)

        // A tap changes the selection through the session's own tap API.
        live.controller.onIntent(TalkIntent.TapResult(group.resultId, "garden-b"))
        assertEquals(Selection.Item(group.resultId, "garden-b"), live.session.selection.selected)
        assertEquals(group.resultId to "garden-b", live.state.selection)
        live.controller.onIntent(TalkIntent.TapResult(group.resultId, "garden-a"))
        assertEquals(group.resultId to "garden-a", live.state.selection)
        val rows = (live.state.entries[2] as ConversationEntry.Results).group.rows
        assertEquals(listOf(true, false), rows.map { it.selected })

        live.controller.onIntent(TalkIntent.TapResult("gone", "garden-a"))
        assertEquals(TalkNotice.SELECTION_REFUSED, live.state.notice)
    }

    @Test
    fun `the confirmation shows what will happen and anything but yes is no`() = runTest {
        val provider = ScriptedProvider().enqueue(
            ScriptedProvider.call("remember_preference", obj("key" to "weekend screen", "value" to "wide layout")),
            ScriptedProvider.say("Not kept."),
        )
        val live = Live(this, provider, gardens)
        live.controller.onIntent(TalkIntent.Send("Remember that I like the wide layout on weekends"))
        settle()
        val shown = live.state.confirmation!!
        assertEquals(ConsequenceKind.REMEMBER_PREFERENCE, shown.kind)
        assertEquals("Remember weekend screen: wide layout.", shown.whatWillHappen)
        // Dismissing the dialog sends "approved = false".
        live.controller.onIntent(TalkIntent.Answer(shown.id, approved = false))
        settle()
        assertNull(live.state.confirmation)
        assertTrue("nothing was kept", live.memory.view().isEmpty())
        val turn = live.state.entries.filterIsInstance<ConversationEntry.Reply>().last()
        assertEquals("Not confirmed. Nothing was done.", turn.text)
        assertEquals(turn.text, (live.session.messages.last() as dev.quantumbagel.autobahn.assistant.provider.ModelMessage.Assistant).text)
    }

    @Test
    fun `an unanswered confirmation times out as no, and stop dismisses it`() = runTest {
        var shown: ConfirmationUi? = null
        val port = UiConfirmationPort(timeoutMs = 10_000) { shown = it }
        val request = ConfirmationRequest(
            ConsequenceKind.START_NAVIGATION,
            "navigate",
            "Start navigation to Example Botanical Garden."
        )
        val waiting = async { port.confirm(request) }
        settle(100)
        assertEquals("Start navigation to Example Botanical Garden.", shown!!.whatWillHappen)
        port.answer(shown!!.id + 1, approved = true) // a stale dialog's answer is ignored
        settle(20_000)
        assertEquals(ConfirmationAnswer.TIMED_OUT, waiting.await())
        assertNull(shown)

        val provider =
            ScriptedProvider().enqueue(ScriptedProvider.call("remember_preference", obj("key" to "k", "value" to "v")))
        val live = Live(this, provider, gardens)
        live.controller.onIntent(TalkIntent.Send("remember k"))
        settle()
        assertTrue(live.state.confirmation != null)
        live.controller.onIntent(TalkIntent.Stop)
        settle()
        assertNull("Stop closes the dialog", live.state.confirmation)
        assertTrue(live.memory.view().isEmpty())
        assertTrue("the conversation stays after Stop", live.state.entries.isNotEmpty())
        live.controller.onIntent(TalkIntent.End)
        assertTrue("End clears it", live.state.entries.isEmpty())
    }

    @Test
    fun `a clarification is shown with its candidates and a pick selects and answers`() = runTest {
        val live = Live(
            this, ScriptedProvider().enqueue(
                ScriptedProvider.call("places_search", obj("query" to "gardens", "open_on" to "saturday")),
                ScriptedProvider.say("Found them."),
                ScriptedProvider.say("Example Botanical Garden closes at 17:00."),
            ), gardens
        )
        live.controller.onIntent(TalkIntent.Send("find gardens"))
        settle()
        val group = (live.state.entries.last() as ConversationEntry.Results).group

        val outcome = TurnOutcome(
            turnId = 9, generation = 9, mode = InputMode.SPEECH, status = TurnStatus.CLARIFICATION, reply = "",
            report = emptyList(), executions = emptyList(),
            clarification = Clarification(
                "Which one do you mean?",
                listOf(Candidate("garden-a", "Example Botanical Garden"), Candidate("garden-b", "Sample Conservatory")),
                "navigate",
                stale = false
            ),
        )
        val asked = TalkReducer.turnFinished(live.state, outcome, null)
        assertEquals("Which one do you mean?", (asked.entries.last() as ConversationEntry.Reply).text)
        assertEquals(2, asked.clarification!!.candidates.size)

        live.controller.onIntent(TalkIntent.Pick(Candidate("garden-a", "Example Botanical Garden")))
        settle()
        assertEquals(Selection.Item(group.resultId, "garden-a"), live.session.selection.selected)
        val you = live.state.entries.filterIsInstance<ConversationEntry.You>().last()
        assertEquals("Example Botanical Garden", you.text)
        assertNull("the next turn clears the question", live.state.clarification)
    }

    @Test
    fun `streamed reply text is assembled into one entry and an unverified result is marked`() {
        var s = TalkUiState(availability = TalkAvailability.READY)
        s = TalkReducer.youSaid(s, "why do leaves turn red", InputMode.SPEECH)
        s = TalkReducer.replyDelta(s, "Because ")
        s = TalkReducer.replyDelta(s, "of anthocyanins.")
        assertEquals(2, s.entries.size)
        val unverified = dev.quantumbagel.autobahn.assistant.tool.ToolResult(
            "r1",
            "web_search",
            ResultStatus.OK,
            "1 web results.",
            5,
            verified = false,
            unverifiedReason = "the service gave no dates",
            items = listOf(
                dev.quantumbagel.autobahn.assistant.tool.ResultItem(
                    "web-1",
                    "web_page",
                    mapOf(
                        "title" to kotlinx.serialization.json.JsonPrimitive("Leaves"),
                        "url" to kotlinx.serialization.json.JsonPrimitive("https://botany.example.org/leaves")
                    )
                )
            ),
            selectable = true,
        )
        val outcome = TurnOutcome(
            1, 1, InputMode.SPEECH, TurnStatus.COMPLETED, "Because of anthocyanins.", listOf("web_search: ok"),
            listOf(dev.quantumbagel.autobahn.assistant.session.ToolExecution("c1", "web_search", null, unverified)),
        )
        s = TalkReducer.turnFinished(s, outcome, null)
        assertEquals(3, s.entries.size)
        val reply = s.entries[1] as ConversationEntry.Reply
        assertEquals("Because of anthocyanins.", reply.text)
        assertFalse(reply.streaming)
        assertEquals(listOf("web_search: ok"), reply.report)
        val group = (s.entries[2] as ConversationEntry.Results).group
        assertFalse(group.verified)
        assertEquals("the service gave no dates", group.unverifiedReason)
        assertEquals("https://botany.example.org/leaves", group.rows.single().sourceUrl)
        s = TalkReducer.ended(s)
        assertTrue(s.entries.isEmpty())
    }
}
