// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.day.Deadline
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.AnswerView
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Fact
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a turn's results put on the screen. The tools here have names nothing knows. */
class TalkCardsTest {
    private var results = 0

    private fun result(card: Card? = null, items: List<ResultItem> = emptyList()) = ToolResult(
        "res-${++results}", "tool_$results", ResultStatus.OK, "", 0, verified = true, items = items, selectable = items.isNotEmpty(), card = card,
    )

    private fun TalkUiState.after(vararg results: ToolResult, chosen: Selection? = null) = TalkReducer.turnFinished(
        this, TurnOutcome(1, 1, InputMode.TYPED, TurnStatus.COMPLETED, "", emptyList(), results.map { ToolExecution("", it.tool, null, it) }), chosen,
    )

    private val TalkUiState.cards get() = entries.mapNotNull { (it as? ConversationEntry.Shown)?.shown }

    @Test
    fun aCardForTheAnswerStandsInPlaceOfWhatWasFoundForIt() {
        val (found, other) = result(Card("Web", Card.Rows(listOf(Row("A page"))))) to result(Card("List", Card.Rows(listOf(Row("Milk")))))
        val answer = Card("Sources", Card.Rows(listOf(Row("The page"))))
        val turn = TurnOutcome(
            1, 1, InputMode.TYPED, TurnStatus.COMPLETED, "", emptyList(), listOf(found, other).map { ToolExecution("", it.tool, null, it) },
            answer = AnswerView(listOf(answer), setOf(found.resultId)),
        )
        assertEquals(listOf("List", "Sources"), TalkReducer.turnFinished(TalkUiState(), turn, null).cards.map { it.card.title })
    }

    @Test
    fun whoHearsIsSaidUntilTheFirstRequestAndAPausedMicrophoneAlwaysSaysWhy() {
        val open = TalkUiState(mic = MicState.LISTENING, recognition = RecognitionMode.RECOGNIZER_SERVICE)
        assertEquals(R.string.assistant_hears_phone_service, voiceNote(open.copy(firstTime = true), carMicrophone = false))
        assertNull(voiceNote(open, carMicrophone = false))
        assertEquals(R.string.assistant_mic_waits, voiceNote(open.copy(mic = MicState.MUTED_BY_POLICY), carMicrophone = false))
    }

    @Test
    fun aNewerCardAboutTheSameTakesThePlaceOfTheOldOne() {
        fun score(points: String) = Card("Game", Card.Facts(listOf(Fact(points, "Home"), Fact("3", "Away"))), about = "game:1")
        val list = Card("List", Card.Rows(listOf(Row("Milk"))))
        val once = TalkUiState().after(result(score("0")), result(list), result(score("7")))
        assertEquals(listOf(list, score("7")), once.cards.map { it.card })
        assertEquals(listOf(list, score("10")), once.after(result(score("10"))).cards.map { it.card })
    }

    @Test
    fun theTimersCardShowsTheTimersAsTheyAreNow() = runTest {
        val r = AssistantRig(
            { 1_000_000L + testScheduler.currentTime }, backgroundScope,
            provider = ScriptedProvider(listOf(ScriptedProvider.call("timer", obj("action" to "start", "seconds" to 300)), ScriptedProvider.say("All right."))),
        )
        val talk = TalkController(r.session, UiConfirmationPort {}, null, backgroundScope, day = r.day)
        fun end() = ((talk.state.value.cards.single().card.shape as Card.Facts).large.single()).endsAtMs
        talk.onIntent(TalkIntent.Send("set a timer for five minutes"))
        settle()
        val before = end()!!
        // Its own window did this, not the assistant.
        r.day.book.extend(r.day.book.view().timers.single().id, 120_000)
        settle()
        assertEquals(before + 120_000, end())
        r.day.book.stopTimers(setOf(r.day.book.view().timers.single().id))
        settle()
        assertNull(end())
        assertNull(talk.state.value.cards.single().card.action)
    }

    @Test
    fun theRemindersCardShowsTheRemindersAsTheyAreNow() = runTest {
        val r = AssistantRig(
            { 1_000_000L + testScheduler.currentTime }, backgroundScope,
            provider = ScriptedProvider(listOf(ScriptedProvider.call("reminder", obj("action" to "add", "text" to "Call Sam", "in_seconds" to 600)), ScriptedProvider.say("All right."))),
        )
        val talk = TalkController(r.session, UiConfirmationPort {}, null, backgroundScope, day = r.day)
        fun row() = (talk.state.value.cards.single().card.shape as Card.Rows).rows.single()
        talk.onIntent(TalkIntent.Send("remind me to call Sam in ten minutes"))
        settle()
        val before = row().detail!!
        val id = r.day.book.view().reminders.single().id
        r.day.book.later(id, Deadline.after(3_600_000, r.day.now()))
        settle()
        assertTrue(row().detail!!, row().title == "Call Sam" && row().detail != before && row().detail!!.startsWith("Again"))
        r.day.book.remove(id)
        settle()
        assertEquals("No reminders", row().title)
    }

    @Test
    fun aLineAboutALookUpGoesWhereWhatItFoundIsThere() = runTest {
        val r = AssistantRig(
            { 1_000_000L + testScheduler.currentTime }, backgroundScope, provider = ScriptedProvider(
                listOf(
                    ScriptedProvider.call("web_search", obj("query" to "tram")), ScriptedProvider.call("timer", obj("action" to "start", "seconds" to 300)),
                    ScriptedProvider.call("web_read", obj("link" to "https://gone.example.test/")), ScriptedProvider.say("It opened."),
                ),
            ),
        )
        r.publish("https://a.example.test/", "Tram", "The tram opened today.", null, "It opened.")
        val talk = TalkController(r.session, UiConfirmationPort {}, null, backgroundScope)
        talk.onIntent(TalkIntent.Send("when does the tram open? look at https://gone.example.test/ too, and set a timer for five minutes"))
        settle()
        val reply = talk.state.value.entries.filterIsInstance<ConversationEntry.Reply>().last()
        assertEquals(reply.report.toString(), 3, reply.report.size)
        assertEquals(reply.report.drop(1).map(::reportLine), extraLines(reply))
    }

    @Test
    fun whatCanBeChosenIsShownWithoutACardToo() {
        val items = listOf("a" to "Garden", "b" to "Park").map { (id, name) -> ResultItem(id, "thing", mapOf("name" to JsonPrimitive(name))) }
        val found = result(items = items)
        val state = TalkUiState().after(found, result(Card("Nothing", Card.Rows(emptyList()))), chosen = Selection.Item(found.resultId, "b"))
        val shown = state.cards.single()
        assertEquals(listOf("Garden", "Park"), (shown.card.shape as Card.Rows).rows.map { it.title })
        assertEquals("b", shown.chosen)
        assertNull(TalkReducer.select(state, null).cards.single().chosen)
    }

    @Test
    fun aPickedChoiceThatStaysOnThePhoneIsShownByNameAndSentByItsPlace() = runTest {
        val provider = ScriptedProvider(listOf(ScriptedProvider.call("navigate", obj("place" to "school")), ScriptedProvider.say("All right.")))
        val r = AssistantRig(
            { 1_000_000L + testScheduler.currentTime }, backgroundScope, provider = provider,
            savedPlaces = listOf(SavedPlace("Juniper school"), SavedPlace("Old mill school")),
        )
        r.kept = setOf(PrivateData.PLACES_AND_ROUTE)
        val talk = TalkController(r.session, UiConfirmationPort {}, null, backgroundScope)
        talk.onIntent(TalkIntent.Send("take me to school"))
        settle()
        talk.onIntent(TalkIntent.Pick(talk.state.value.clarification!!.candidates[1]))
        settle()
        assertEquals("Old mill school", talk.state.value.entries.filterIsInstance<ConversationEntry.You>().last().text)
        assertEquals("the second one", (provider.requests.last().messages.last() as ModelMessage.User).text)
    }
}
