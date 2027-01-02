// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.android.settle
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.tool.AnswerView
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.CardAction
import dev.quantumbagel.autobahn.assistant.tool.Fact
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a turn's results put on the screen. The tools here have names nothing knows. */
@OptIn(ExperimentalCoroutinesApi::class)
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
    fun besideTheEdgesMicrophoneTheFieldHasNoneAndStopsOnce() {
        val ready = TalkUiState(TalkAvailability.READY)
        assertEquals(listOf(TalkButton.TALK), fieldButtons(ready, talkBeside = false))
        for (mic in listOf(MicState.OFF, MicState.REQUESTING, MicState.LISTENING, MicState.HEARING_SPEECH))
            assertEquals("$mic", emptyList<TalkButton>(), fieldButtons(ready.copy(mic = mic), talkBeside = true))
        assertEquals(listOf(TalkButton.STOP_SPEAKING), fieldButtons(ready.copy(mic = MicState.SPEAKING), talkBeside = true))
        assertEquals(listOf(TalkButton.STOP), fieldButtons(ready.copy(busy = true), talkBeside = true))
    }

    @Test
    fun whoHearsIsSaidUntilTheFirstRequestAndAPausedMicrophoneAlwaysSaysWhy() {
        val open = TalkUiState(mic = MicState.LISTENING, recognition = RecognitionMode.RECOGNIZER_SERVICE)
        assertEquals(R.string.assistant_hears_phone_service, voiceNote(open.copy(firstTime = true), carMicrophone = false))
        assertEquals(R.string.assistant_hears_car_service, voiceNote(open.copy(firstTime = true), carMicrophone = true))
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
    fun theCardOfWhatWasTakenBackGoes() {
        val (place, other) = result(Card("Anna's", Card.Text("5 Example Lane"))) to result(Card("Music", Card.Text("jazz")))
        val undone = TalkUiState().after(place, other).after(result().copy(gone = setOf(place.resultId)))
        assertEquals(listOf("Music"), undone.cards.map { it.card.title })
    }

    @Test
    fun underAnAnswerStandsOnlyWhatDidntWork() = runTest {
        val r = AssistantRig(
            { 1_000_000L + testScheduler.currentTime }, backgroundScope, provider = ScriptedProvider(
                listOf(
                    ScriptedProvider.call("web_search", obj("query" to "tram")), ScriptedProvider.call("clock", obj("seconds" to 300)),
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
        val missing = "The page couldn't be read. The site didn't answer in time."
        assertTrue("the phone reports the timer handoff and the failure", "I asked your clock app" in reply.text && missing in reply.text)
        assertEquals("nothing is told twice", emptyList<String>(), extraLines(reply))
        assertEquals("an omitted failure still appears below the reply", listOf(missing), extraLines(reply.copy(text = reply.text.replace(missing, ""))))
        assertEquals("without an answer all of it is told", 3, extraLines(reply.copy(text = "", seen = emptySet())).size)
    }

    @Test
    fun tryAgainAsksTheSameAgainUnlessSomethingWasBegun() = runTest {
        val fails = ScriptedProvider.call("installed_apps", obj()) to ScriptStep.Moves(listOf(Move.Die))
        val provider = ScriptedProvider(
            listOf(fails.first, fails.second, ScriptedProvider.say("Two apps."), ScriptedProvider.call("undo", obj()), fails.second),
        )
        val r = AssistantRig({ 1_000_000L + testScheduler.currentTime }, backgroundScope, provider = provider)
        val talk = TalkController(r.session, UiConfirmationPort {}, null, backgroundScope)
        r.session.startTurn(UserInput.Speech("which apps do I have"))
        settle()
        talk.onIntent(retryIntent(talk.state.value)!!)
        settle()
        assertEquals("which apps do I have", (provider.requests.last().messages.last { it is ModelMessage.User } as ModelMessage.User).text)
        assertEquals("who spoke hears the answer", "Two apps.", r.audio.spoken.last())
        assertNull(retryIntent(talk.state.value))

        talk.onIntent(TalkIntent.Send("put that back how it was"))
        settle()
        assertNotNull(talk.state.value.failure)
        assertNull("it could be done twice", retryIntent(talk.state.value))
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
        val pick = TalkIntent.Pick(talk.state.value.clarification!!.candidates[1], aloud = true)
        talk.onIntent(pick)
        settle()
        assertEquals("All right.", r.audio.spoken.last())
        assertEquals("Old mill school", talk.state.value.entries.filterIsInstance<ConversationEntry.You>().last().text)
        assertEquals("the second one", (provider.requests.last().messages.last() as ModelMessage.User).text)

        talk.onIntent(TalkIntent.Write("private draft"))
        talk.displayChanged(null)
        talk.onIntent(pick)
        settle()
        assertEquals(emptyList<ConversationEntry>(), talk.state.value.entries)
        assertNull(talk.state.value.write)
        assertNull(r.session.lastOutcome)
        assertNull(r.session.selection.activeSet)
        assertEquals(emptyList<ModelMessage>(), r.session.messages)
    }

    @Test
    fun aClaimBeforeTheToolCallNeverAppearsInTalk() = runTest {
        val provider = ScriptedProvider(listOf(ScriptStep.Moves(listOf(Move.Say("Sent!"), Move.Hang))))
        val r = AssistantRig({ 1_000_000L + testScheduler.currentTime }, backgroundScope, provider = provider)
        val talk = TalkController(r.session, UiConfirmationPort {}, null, backgroundScope)
        talk.onIntent(TalkIntent.Send("text Sam that I'm coming"))
        settle()
        assertEquals(emptyList<ConversationEntry.Reply>(), talk.state.value.entries.filterIsInstance<ConversationEntry.Reply>())
        talk.onIntent(TalkIntent.End)
    }

    @Test
    fun pressingACarCardSpeaksTheOutcomeAndADiscardedCardDoesNothing() = runTest {
        val r = AssistantRig({ 1_000_000L + testScheduler.currentTime }, backgroundScope)
        val action = CardAction("Open", "web_open", obj("link" to "https://example.test/"))
        val initial = TalkUiState(TalkAvailability.READY).after(result(Card("A page", Card.Text("News"), action = action)))
        val talk = TalkController(r.session, UiConfirmationPort {}, null, backgroundScope, initial)
        val press = TalkIntent.Press(action, aloud = true)
        talk.onIntent(press)
        settle()
        assertEquals(r.session.lastOutcome!!.reply, r.audio.spoken.single())
        talk.displayChanged(null)
        talk.onIntent(press)
        settle()
        assertNull(r.session.lastOutcome)
        assertEquals(1, r.audio.spoken.size)
    }

    @Test
    fun aPickedAppIsToldFromAnotherOfTheSameName() = runTest {
        val provider = ScriptedProvider(listOf(ScriptedProvider.call("window_place", obj("app" to "Smart Home")), ScriptedProvider.say("It's open.")))
        val r = AssistantRig({ 1_000_000L + testScheduler.currentTime }, backgroundScope, provider = provider)
        for (it in listOf("one", "two")) r.apps.install(InstalledApp("com.example.$it", "Smart Home", runsInWindow = true, mediaBrowsable = false, controlMechanism = null))
        val talk = TalkController(r.session, UiConfirmationPort {}, null, backgroundScope)
        talk.onIntent(TalkIntent.Send("open Smart Home"))
        settle()
        talk.onIntent(TalkIntent.Pick(talk.state.value.clarification!!.candidates[1]))
        settle()
        assertEquals("Smart Home", talk.state.value.entries.filterIsInstance<ConversationEntry.You>().last().text)
        assertEquals("Smart Home (com.example.two)", r.session.messages.filterIsInstance<ModelMessage.User>().last().text)
    }
}
