// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.provider.ModelMessage
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Several kept places fit: the person sees their names, the provider gets a ref for each, good for that question only. */
class SavedPlaceChoiceTest {
    private val oak = "Gym, 4 Oak Lane"
    private val elm = "Gym, 9 Elm Road"

    private fun go(place: String, param: String = "place") = step(call("navigate", param to place))

    private fun TestScope.gyms(
        vararg steps: ScriptStep,
        places: List<String> = listOf(oak, elm),
        answers: List<ConfirmationAnswer> = listOf(ConfirmationAnswer.APPROVED),
    ) = rig(
        provider = ScriptedProvider(steps.toList()), savedPlaces = places.map { SavedPlace(it) },
        confirmations = ScriptedConfirmations(*answers.toTypedArray()),
    )

    /** The refs of the question that these words lead to. */
    private suspend fun AssistantRig.asks(words: String = "go to the gym"): List<String> {
        val out = session.submit(UserInput.Typed(words))
        assertEquals(TurnStatus.CLARIFICATION, out.status)
        return out.clarification!!.candidates.map { it.ref }
    }

    private suspend fun AssistantRig.tries(words: String): ResultStatus =
        session.submit(UserInput.Typed(words)).exec("navigate").result.status

    @Test
    fun theProviderGetsRefsItCanAnswerWithAndNoName() = runTest {
        // The second call can only use what the provider was sent.
        val r = gyms(go("gym"), go("@{navigate.candidates[1].ref}"), say("On the way."))

        val which = r.session.submit(UserInput.Speech("go to the gym"))
        assertEquals(TurnStatus.CLARIFICATION, which.status)
        assertEquals("shown on the phone", listOf(oak, elm), which.clarification!!.candidates.map { it.label })
        assertTrue("nothing starts while it is unclear", r.navigation.requests.isEmpty())

        val out = r.session.submit(UserInput.Speech("the second one"))
        assertEquals(ResultStatus.OK, out.exec("navigate").result.status)
        assertEquals("Start navigation to $elm.", r.confirmations.asked.single().whatWillHappen)
        assertEquals(elm, r.navigation.requests.single().first.label)

        val requests = (r.provider as ScriptedProvider).requests
        assertEquals(3, requests.size)
        val sent = requests[1].messages.filterIsInstance<ModelMessage.ToolOutput>().single().content
        assertEquals("""[{"ref":"saved_place:1:1"},{"ref":"saved_place:1:2"}]""", sent["candidates"].toString())
        for (request in requests) for (secret in listOf("Oak Lane", "Elm Road")) {
            assertFalse("$secret was sent", secret in request.toString())
        }
    }

    @Test
    fun aRefMeansItsOwnPlaceAndIsAskedAboutEvenWhenThePersonSaysIt() = runTest {
        // "Gym" alone fits both places, so its name could never settle the question.
        val r = gyms(
            go("gym"), go("saved_place:1:1"), say("No."), go("saved_place:1:1", "address"), say("No."),
            go("saved_place:1:1"), say("Ok."),
            places = listOf("Gym", elm),
            answers = listOf(ConfirmationAnswer.DECLINED, ConfirmationAnswer.DECLINED, ConfirmationAnswer.APPROVED),
        )
        r.asks()
        assertEquals(ResultStatus.DECLINED, r.tries("navigate to saved_place:1:1"))
        assertEquals("as an address too", ResultStatus.DECLINED, r.tries("navigate to saved_place:1:1"))
        assertTrue(r.navigation.requests.isEmpty())
        assertEquals("a no leaves the question open", ResultStatus.OK, r.tries("navigate to saved_place:1:1"))
        assertEquals(List(3) { "Start navigation to Gym." }, r.confirmations.asked.map { it.whatWillHappen })
        assertEquals("Gym", r.navigation.requests.single().first.label)
    }

    @Test
    fun askingAgainClosesTheEarlierQuestionAndAChoiceClosesItsOwn() = runTest {
        val r = gyms(
            go("gym"), go("gym"), go("saved_place:1:2"), say("Which?"),
            go("saved_place:2:2"), say("Ok."), go("saved_place:2:2"), say("Which?"), go("gym"),
        )
        assertEquals(listOf("saved_place:1:1", "saved_place:1:2"), r.asks())
        assertEquals(listOf("saved_place:2:1", "saved_place:2:2"), r.asks())

        assertEquals("of the earlier question", ResultStatus.REJECTED, r.tries("the second one"))
        assertTrue("there is nothing to confirm", r.confirmations.asked.isEmpty())
        assertTrue(r.navigation.requests.isEmpty())

        assertEquals(ResultStatus.OK, r.tries("the second one"))
        assertEquals("already chosen", ResultStatus.REJECTED, r.tries("the second one again"))
        assertEquals(1, r.confirmations.asked.size)
        assertEquals(elm, r.navigation.requests.single().first.label)
        assertEquals("never used again", listOf("saved_place:3:1", "saved_place:3:2"), r.asks())
    }

    @Test
    fun endAndDisconnectCloseTheQuestionAndStopDoesNot() = runTest {
        val closing = listOf<Pair<String, (AssistantRig) -> Unit>>(
            "end" to { it.session.end() }, "disconnect" to { it.session.onDisconnect() },
        )
        for ((name, close) in closing) {
            val r = gyms(go("gym"), go("saved_place:1:1"), say("Which?"), go("gym"))
            r.asks()
            close(r)
            assertEquals(name, ResultStatus.REJECTED, r.tries("the first one"))
            assertTrue(name, r.confirmations.asked.isEmpty())
            assertTrue(name, r.navigation.requests.isEmpty())
            assertEquals(name, listOf("saved_place:2:1", "saved_place:2:2"), r.asks())
        }

        val r = gyms(go("gym"), go("saved_place:1:1"), say("Ok."))
        r.asks()
        r.session.stop()
        assertEquals(ResultStatus.OK, r.tries("the first one"))
    }

    @Test
    fun anUnknownRefIsNeitherANameNorAnAddress() = runTest {
        // Read as a name, the ref would be this very place.
        val r = gyms(
            go("saved_place:9:9"), say("No."), go("Saved_Place:9:9"), say("No."), go("saved_place:9:9", "address"), say("No."),
            places = listOf("Saved place 9 9"),
        )
        repeat(3) { assertEquals("$it", ResultStatus.REJECTED, r.tries("navigate to saved_place:9:9")) }
        assertTrue(r.confirmations.asked.isEmpty())
        assertTrue(r.navigation.requests.isEmpty())
    }

    /** What a tap on a choice does (`TalkController`): no result has that ref, so its label is sent as the person's words. */
    @Test
    fun aTapOnAChoiceSendsThatNameAsThePersonsOwnWordsAndClosesTheQuestion() = runTest {
        val r = gyms(go("gym"), go(elm), say("On the way."), go("saved_place:1:1"), say("Which?"))
        val picked = r.session.submit(UserInput.Typed("go to the gym")).clarification!!.candidates[1]
        assertNull(r.session.selection.findItem(picked.ref))

        r.session.submit(UserInput.Typed(picked.label))
        assertEquals(elm, r.navigation.requests.single().first.label)
        val requests = (r.provider as ScriptedProvider).requests
        assertEquals(elm, requests[1].messages.filterIsInstance<ModelMessage.User>().last().text)
        assertFalse("the other name stays here", requests.any { "Oak Lane" in it.toString() })

        assertEquals(ResultStatus.REJECTED, r.tries("the first one"))
        assertEquals(1, r.navigation.requests.size)
    }
}
